package services.gui;

import daos.common.ComponentDao;
import daos.common.StudyDao;
import exceptions.common.ConflictException;
import exceptions.common.ForbiddenException;
import exceptions.common.ImportExportException;
import general.common.Common;
import general.common.JpaTransactions;
import http.common.Http.Context;
import json.common.DomainJsonMapper;
import models.common.Component;
import models.common.Study;
import models.common.User;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.mockito.MockedStatic;
import play.test.Helpers;
import services.gui.importexport.*;
import testutils.gui.JPAMocker;
import utils.common.IOUtils;
import utils.common.ZipUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static auth.gui.AuthAction.SIGNEDIN_USER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for StudyArchiveImportExport (uses Mockito to isolate dependencies).
 */
public class StudyArchiveImportExportTest {

    private static MockedStatic<Common> commonStatic;
    private static MockedStatic<ZipUtil> zipStatic;

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private final JpaTransactions transactions = org.mockito.Mockito.mock(JpaTransactions.class);
    private AuthorizationService authorizationService;
    private StudyService studyService;
    private ComponentService componentService;
    private DomainJsonMapper domainJsonMapper;
    private IOUtils ioUtils;
    private StudyAssetsDirectoryService studyAssetsDirs;
    private StudyImportExportFileOperations files;
    private StudyDao studyDao;
    private ComponentDao componentDao;
    private StudyDeserializer studyDeserializer;
    private StudyArchiveImportExport studyArchiveImportExport;
    private User user;

    @BeforeClass
    @SuppressWarnings("ResultOfMethodCallIgnored")
    public static void initStatics() {
        commonStatic = mockStatic(Common.class);
        commonStatic.when(Common::getStudyArchiveSuffix).thenReturn("jzip");

        zipStatic = mockStatic(ZipUtil.class);
        zipStatic.when(() -> ZipUtil.unzip(any(Path.class), any(Path.class), anyLong(), anyInt())).thenCallRealMethod();
        // For zipping, we don't need to really zip - just no-op
        zipStatic.when(() -> ZipUtil.zipFiles(anyList(), any(Path.class))).thenAnswer(invocation -> null);
    }

    @AfterClass
    public static void tearDownStatics() {
        if (zipStatic != null) zipStatic.close();
        if (commonStatic != null) commonStatic.close();
    }

    @SuppressWarnings("ResultOfMethodCallIgnored")
    @Before
    public void setup() {
        String tmp = temporaryFolder.getRoot().getAbsolutePath();
        commonStatic.when(Common::getStudyArchiveMaxEntries).thenReturn(2);
        commonStatic.when(Common::getStudyArchiveMaxPropertiesSize).thenReturn(2L);
        commonStatic.when(Common::getStudyArchiveMaxSize).thenReturn(1024L);
        commonStatic.when(Common::getTmpPath).thenReturn(tmp);
        commonStatic.when(Common::getStudyAssetsRootPath).thenReturn(tmp);
        commonStatic.when(Common::getResultUploadsPath).thenReturn(tmp);

        authorizationService = mock(AuthorizationService.class);
        studyService = mock(StudyService.class);
        BatchService batchService = mock(BatchService.class);
        componentService = mock(ComponentService.class);
        domainJsonMapper = mock(DomainJsonMapper.class);
        ioUtils = mock(IOUtils.class);
        studyAssetsDirs = mock(StudyAssetsDirectoryService.class);
        files = mock(StudyImportExportFileOperations.class, RETURNS_DEEP_STUBS);
        studyDao = mock(StudyDao.class);
        componentDao = mock(ComponentDao.class);
        studyDeserializer = mock(StudyDeserializer.class);

        StudyImportService studyImportService = new StudyImportService(transactions, studyService, batchService,
                componentService, studyAssetsDirs, studyDao, componentDao, studyDeserializer);
        studyArchiveImportExport = new StudyArchiveImportExport(transactions, authorizationService, studyService,
                domainJsonMapper, ioUtils, studyAssetsDirs, studyDao, studyImportService, new StudyArchiveImportStorage(), files);

        user = new User();
        user.setUsername("tester");
        user.setName("Tester");

        JPAMocker.mockTransactions(null, transactions);

        Context.setCurrent(new Context(Helpers.fakeRequest().build()));
        Context.current().args().put(SIGNEDIN_USER, user);
    }

    @After
    public void tearDown() {
        Context.clear();
    }

    private Study exampleUploadedStudy() {
        Study s = new Study();
        s.setUuid("u-123");
        s.setTitle("My Study");
        s.setDirName("assetsA");
        // Add one component to also exercise checkForExistingComponents()
        Component c = new Component();
        c.setUuid("c-1");
        c.setTitle("Comp1");
        c.setStudy(s);
        s.getComponentList().add(c);
        return s;
    }

    private Path createArchive(int expandedBytes) throws IOException {
        Path file = temporaryFolder.newFile("upload.zip").toPath();
        try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
            zip.putNextEntry(new ZipEntry("study.jas"));
            zip.write(new byte[expandedBytes]);
            zip.putNextEntry(new ZipEntry("assets/"));
        }
        return file;
    }

    @Test
    public void oversizedExtractionRemovesPartialImport() throws IOException {
        Path archive = createArchive(1025);
        assertThat(Files.size(archive)).isLessThan(1024L);
        Assert.assertThrows(ImportExportException.class, () -> studyArchiveImportExport.importStudy(archive));
        assertNoPendingImport(archive);
    }

    @SuppressWarnings("ResultOfMethodCallIgnored")
    @Test
    public void entryLimitIncludesDirectoriesAndRemovesPendingImport() throws IOException {
        commonStatic.when(Common::getStudyArchiveMaxEntries).thenReturn(1);
        Path archive = createArchive(2);
        Assert.assertThrows(ImportExportException.class, () -> studyArchiveImportExport.importStudy(archive));
        verifyNoInteractions(studyDeserializer);
        assertNoPendingImport(archive);
    }

    @Test
    public void oversizedPropertiesAreRejectedBeforeDeserialization() throws IOException {
        Path archive = createArchive(3);
        when(ioUtils.findFiles(any(Path.class), eq(""), eq("jas"))).thenCallRealMethod();
        var error = Assert.assertThrows(ImportExportException.class, () -> studyArchiveImportExport.importStudy(archive));
        assertThat(error.getMessage()).contains(".jas");
        verifyNoInteractions(studyDeserializer);
        assertNoPendingImport(archive);
    }

    private void assertNoPendingImport(Path archive) throws IOException {
        assertThat(Context.current().response().getSession(StudyArchiveImportExport.SESSION_TEMP_IMPORT_STUDY_DIR)).isEmpty();
        try (var files = Files.list(IOUtils.tmpDir())) {
            assertThat(files).containsExactly(archive);
        }
    }

    private Path prepareFakeUploadAndDeserializierer(Study uploadedStudy) throws Exception {
        Path fakeZip = createArchive(2);

        // When finding files for .jas inside the temp unzip dir, return a temp .jas file
        when(ioUtils.findFiles(any(Path.class), anyString(), anyString())).thenAnswer(inv -> {
            Path dir = inv.getArgument(0);
            Path jas = dir.resolve("study.jas");
            Files.createDirectories(jas.getParent());
            Files.writeString(jas, "{}");
            return new Path[]{jas};
        });

        when(studyDeserializer.deserialize(any(Path.class))).thenReturn(uploadedStudy);

        // No existing components with same UUID in another study
        when(componentDao.findByUuid(anyString())).thenReturn(Optional.empty());

        return fakeZip;
    }

    private static class TempUnzipped {
        final Path dir; // unzipped root
        final Path assetsSubdir;
        final Path jasFile;

        TempUnzipped(Path dir, Path assetsSubdir, Path jasFile) {
            this.dir = dir;
            this.assetsSubdir = assetsSubdir;
            this.jasFile = jasFile;
        }
    }

    private TempUnzipped createUnzippedDirWithSingleAssetsDirAndJas() throws IOException {
        Path root = new StudyArchiveImportStorage().prepare(path -> path);
        Files.createDirectories(root);
        Path assets = root.resolve("assets");
        Files.createDirectories(assets);
        Path jas = root.resolve("study.jas");
        Files.writeString(jas, "{}");
        return new TempUnzipped(root, assets, jas);
    }

    private Study makeStudy(String uuid, Long id, String title, String dirName) {
        Study s = new Study();
        s.setUuid(uuid);
        s.setId(id);
        s.setTitle(title);
        s.setDirName(dirName);
        return s;
    }

    @Test
    public void importStudy_newStudy_returnsExpectedJsonAndSetsSession() throws Exception {
        Study uploaded = exampleUploadedStudy();
        Path fakeZip = prepareFakeUploadAndDeserializierer(uploaded);

        when(studyDao.findByUuid("u-123")).thenReturn(Optional.empty());
        when(studyAssetsDirs.exists("assetsA")).thenReturn(false);

        var preview = studyArchiveImportExport.importStudy(fakeZip);

        assertThat(preview.studyExists()).isEqualTo(Boolean.FALSE);
        assertThat(preview.uuid()).isEqualTo("u-123");
        assertThat(preview.uploadedStudyTitle()).isEqualTo("My Study");
        assertThat(preview.uploadedDirName()).isEqualTo("assetsA");
        assertThat(preview.uploadedDirExists()).isEqualTo(Boolean.FALSE);

        // Session contains generated temp dir name
        String tempDirName = Context.current().response()
                .getSession(StudyArchiveImportExport.SESSION_TEMP_IMPORT_STUDY_DIR).orElseThrow();
        assertThat(tempDirName).isNotEmpty();
        assertThat(Context.current().response().getSession(StudyArchiveImportExport.SESSION_IMPORT_EXPECTED_STUDY_ID)).contains("new");

        // Cleanup should clear the session
        studyArchiveImportExport.cleanupAfterStudyImport();
        assertThat(Context.current().response()
                .getSession(StudyArchiveImportExport.SESSION_TEMP_IMPORT_STUDY_DIR).isPresent()).isFalse();
        assertThat(Context.current().response().getSession(StudyArchiveImportExport.SESSION_IMPORT_EXPECTED_STUDY_ID)).isEmpty();
    }

    @Test
    public void confirmationRejectsStudyCreatedAfterPreview() throws Exception {
        assertImportConflict(null, makeStudy("u-123", 10L, "Created", "created"));
    }

    @Test
    public void confirmationRejectsStudyDeletedAfterPreview() throws Exception {
        assertImportConflict(makeStudy("u-123", 10L, "Original", "original"), null);
    }

    @Test
    public void confirmationRejectsStudyRecreatedWithSameUuid() throws Exception {
        assertImportConflict(makeStudy("u-123", 10L, "Original", "original"),
                makeStudy("u-123", 11L, "Replacement", "replacement"));
    }

    private void assertImportConflict(Study before, Study after) throws Exception {
        Path archive = prepareFakeUploadAndDeserializierer(exampleUploadedStudy());
        when(studyDao.findByUuid("u-123")).thenReturn(Optional.ofNullable(before)).thenReturn(Optional.ofNullable(after));
        when(ioUtils.findDirectories(any(Path.class))).thenReturn(new Path[0]);
        if (before != null) when(authorizationService.isMemberOrSuperuser(before, user)).thenReturn(true);
        studyArchiveImportExport.importStudy(archive);
        try {
            Assert.assertThrows(ConflictException.class, () ->
                    studyArchiveImportExport.importStudyConfirmed(false, false, true, true));
            verify(files, never()).lock(anyLong());
            verify(studyService, never()).createAndPersistStudy(any());
        } finally {
            studyArchiveImportExport.cleanupAfterStudyImport();
        }
    }

    @Test
    public void confirmationRejectsMissingExpectedStudyId() throws Exception {
        studyArchiveImportExport.importStudy(prepareFakeUploadAndDeserializierer(exampleUploadedStudy()));
        Context.current().response().removeSession(StudyArchiveImportExport.SESSION_IMPORT_EXPECTED_STUDY_ID);
        try {
            Assert.assertThrows(ConflictException.class, () ->
                    studyArchiveImportExport.importStudyConfirmed(false, false, true, true));
        } finally {
            studyArchiveImportExport.cleanupAfterStudyImport();
        }
    }

    @Test
    public void cancellationClearsExpectedStudyId() throws Exception {
        studyArchiveImportExport.importStudy(prepareFakeUploadAndDeserializierer(exampleUploadedStudy()));
        studyArchiveImportExport.cancelStudyImport();
        assertThat(Context.current().response().getSession(StudyArchiveImportExport.SESSION_IMPORT_EXPECTED_STUDY_ID)).isEmpty();
    }

    @Test(expected = ForbiddenException.class)
    public void importStudy_whenStudyExistsAndUserNotMember_forbidden() throws Exception {
        Study uploaded = exampleUploadedStudy();
        Path fakeZip = prepareFakeUploadAndDeserializierer(uploaded);

        // The study to be uploaded exists already but does not has the user as a member
        Study existing = new Study();
        existing.setUuid("u-123");
        when(studyDao.findByUuid("u-123")).thenReturn(Optional.of(existing));
        when(studyAssetsDirs.exists("assetsA")).thenReturn(true);

        // The existing study does not have the user as a member (has no members at all).
        // Therefore, ForbiddenException is expected.
        studyArchiveImportExport.importStudy(fakeZip);
    }

    @Test
    public void createStudyExportZipFile_shouldCallJsonAndZip_andReturnFile() throws Exception {
        // Given
        Study s = new Study();
        s.setTitle("Cool Study");
        s.setDirName("dir1");
        when(studyDao.findByIdWithComponentsAndBatches(1L)).thenReturn(s);
        when(ioUtils.generateFileName("Cool Study")).thenReturn("Cool_Study");

        // We simulate that DomainJsonMapper writes out a file successfully. The service creates a temp file and
        // calls DomainJsonMapper.studyAsJsonForIO(study, thatFile). We don't need to do anything besides verify.

        // When
        Path zip = studyArchiveImportExport.createStudyExportZipFile(1L);

        // Then
        assertThat(zip).isNotNull();
        assertThat(Files.exists(zip)).isTrue(); // created as a temp file by the method
        verify(domainJsonMapper).studyAsJsonForIO(eq(s), any(Path.class));
        // ZipUtil.zipFiles called
        zipStatic.verify(() -> ZipUtil.zipFiles(anyList(), eq(zip)));

        // Cleanup
        Files.deleteIfExists(zip);
    }

    @Test
    public void importStudyConfirmed_overwriteExistingStudy_moveAssets_andUpdateWithoutDirName_whenKeepCurrentAssetsName() throws Exception {
        // Arrange
        TempUnzipped temp = createUnzippedDirWithSingleAssetsDirAndJas();
        // put temp dir name into session
        Context.current().response()
                .putSession(StudyArchiveImportExport.SESSION_TEMP_IMPORT_STUDY_DIR, temp.dir.getParent().getFileName().toString());
        Context.current().response().putSession(StudyArchiveImportExport.SESSION_IMPORT_EXPECTED_STUDY_ID, "10");

        Study uploaded = makeStudy("uuid-1", null, "Uploaded", "uploadedDir");
        Study current = makeStudy("uuid-1", 10L, "Current", "currentDir");
        // one matching component to trigger update path
        Component upComp = new Component();
        upComp.setUuid("c-1");
        uploaded.addComponent(upComp);
        Component curComp = new Component();
        curComp.setUuid("c-1");
        current.addComponent(curComp);

        when(ioUtils.findFiles(eq(temp.dir), eq(""), eq("jas"))).thenReturn(new Path[]{temp.jasFile});
        when(studyDeserializer.deserialize(temp.jasFile)).thenReturn(uploaded);
        when(studyDao.findByUuid("uuid-1")).thenReturn(Optional.of(current));
        when(ioUtils.findDirectories(temp.dir)).thenReturn(new Path[]{temp.assetsSubdir});

        // Act
        Study importedStudy = studyArchiveImportExport.importStudyConfirmed(false, false,
                true, true);

        // Assert
        assertThat(importedStudy).isEqualTo(current);
        assertThat(importedStudy.getId()).isEqualTo(10L);
        // permissions checked
        verify(authorizationService).canUserAccessStudy(eq(current), eq(user), eq(true));
        verify(files).replaceAssets(temp.assetsSubdir, "currentDir");
        verify(studyAssetsDirs, never()).remove(anyString());
        // properties updated without changing dir name
        verify(studyService).updateStudyWithoutDirName(eq(current), eq(uploaded));
        // components updating called (we verify the interactions of componentService indirectly)
        verify(componentService, atLeastOnce()).updateProperties(any(Component.class), any(Component.class));
        verify(studyDao).merge(eq(current));

        // no rename of assets dir should be tried in overwrite case
        verify(studyAssetsDirs, never()).previewName(anyString(), anyString(), anyString());
    }

    @Test
    public void importStudyConfirmed_createNewStudy_whenNotExisting_andRenameAssetsIfNeeded() throws Exception {
        // Arrange
        TempUnzipped temp = createUnzippedDirWithSingleAssetsDirAndJas();
        Context.current().response()
                .putSession(StudyArchiveImportExport.SESSION_TEMP_IMPORT_STUDY_DIR, temp.dir.getParent().getFileName().toString());
        Context.current().response().putSession(StudyArchiveImportExport.SESSION_IMPORT_EXPECTED_STUDY_ID, "new");

        Study uploaded = makeStudy("uuid-2", null, "Uploaded2", "uploadedDir");
        when(ioUtils.findFiles(eq(temp.dir), eq(""), eq("jas"))).thenReturn(new Path[]{temp.jasFile});
        when(studyDeserializer.deserialize(temp.jasFile)).thenReturn(uploaded);
        when(studyDao.findByUuid("uuid-2")).thenReturn(Optional.empty());
        when(studyAssetsDirs.exists("uploadedDir")).thenReturn(true);
        when(studyAssetsDirs.reserve("uploadedDir", "uuid-2", "Uploaded2")).thenReturn("uploadedDir_uuid2");
        when(ioUtils.findDirectories(temp.dir)).thenReturn(new Path[]{temp.assetsSubdir});

        Study persisted = makeStudy("uuid-2", 42L, "Persisted", "uploadedDir_uuid2");
        when(studyService.createAndPersistStudy(any(Study.class))).thenReturn(persisted);

        // Act
        Study importedStudy = studyArchiveImportExport.importStudyConfirmed(false, false, false, true);

        // Assert
        assertThat(importedStudy).isEqualTo(persisted);
        assertThat(importedStudy.getId()).isEqualTo(42L);
        // assets copied into reserved directory
        verify(studyAssetsDirs).copyContents(eq(temp.assetsSubdir), eq("uploadedDir_uuid2"));
        // study persisted with possibly renamed dir name
        org.mockito.ArgumentCaptor<Study> studyCaptor = org.mockito.ArgumentCaptor.forClass(Study.class);
        verify(studyService).createAndPersistStudy(studyCaptor.capture());
        assertThat(studyCaptor.getValue().getDirName()).isEqualTo("uploadedDir_uuid2");
    }

    @Test(expected = RuntimeException.class)
    public void importStudyConfirmed_throwsIfNoTempDirInSession() {
        // no session set
        studyArchiveImportExport.importStudyConfirmed(false, false, false, true);
    }

    @Test(expected = ForbiddenException.class)
    public void importStudyConfirmed_overwrite_existingStudy_forbidden() throws Exception {
        // Arrange
        TempUnzipped temp = createUnzippedDirWithSingleAssetsDirAndJas();
        Context.current().response()
                .putSession(StudyArchiveImportExport.SESSION_TEMP_IMPORT_STUDY_DIR, temp.dir.getParent().getFileName().toString());
        Context.current().response().putSession(StudyArchiveImportExport.SESSION_IMPORT_EXPECTED_STUDY_ID, "77");
        Study uploaded = makeStudy("uuid-3", null, "U", "udir");
        Study current = makeStudy("uuid-3", 77L, "C", "cdir");
        when(ioUtils.findFiles(eq(temp.dir), eq(""), eq("jas"))).thenReturn(new Path[]{temp.jasFile});
        when(studyDeserializer.deserialize(temp.jasFile)).thenReturn(uploaded);
        when(studyDao.findByUuid("uuid-3")).thenReturn(Optional.of(current));
        doThrow(new ForbiddenException("no")).when(authorizationService).canUserAccessStudy(eq(current), eq(user), eq(true));

        // Act
        studyArchiveImportExport.importStudyConfirmed(false, false, true, true);
    }
}
