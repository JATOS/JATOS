package services.gui;

import daos.common.BatchDao;
import daos.common.ComponentDao;
import daos.common.StudyDao;
import exceptions.common.ForbiddenException;
import exceptions.common.ImportExportException;
import exceptions.common.NotFoundException;
import http.common.Http.Context;
import models.common.Batch;
import models.common.Component;
import models.common.Study;
import models.common.Study.GroupSessionWriteScope;
import models.common.User;
import org.assertj.core.api.Fail;
import org.junit.Assert;
import org.junit.Test;
import play.test.Helpers;
import services.gui.importexport.StudyArchiveImportExport;
import testutils.JatosTest;
import utils.common.IOUtils;

import javax.inject.Inject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static auth.gui.AuthAction.SIGNEDIN_USER;
import static exceptions.common.JatosException.unchecked;
import static org.assertj.core.api.Assertions.assertThat;
import static services.gui.importexport.StudyArchiveImportExport.SESSION_TEMP_IMPORT_STUDY_DIR;

/**
 * Tests for StudyArchiveImportExport
 */
public class StudyArchiveImportExportIntegrationTest extends JatosTest {

    @Inject
    private StudyArchiveImportExport studyArchiveImportExport;

    @Inject
    private StudyDao studyDao;

    @Inject
    private ComponentDao componentDao;

    @Inject
    private BatchDao batchDao;

    @Inject
    private IOUtils ioUtils;
    @Inject
    private StudyAssetsDirectoryService studyAssetsDirs;

    @Inject
    private StudyService studyService;

    @Inject
    private general.common.JpaTransactions transactions;

    @Test
    public void newImportAssetsAreRemovedOnRollbackAndStagingIsPreserved() {
        Context.current().args().put(SIGNEDIN_USER, admin);
        studyArchiveImportExport.importStudy(exampleStudyArchive());
        Path staging = IOUtils.tmpDir().resolve(Context.current().response()
                .getSession(SESSION_TEMP_IMPORT_STUDY_DIR).orElseThrow());
        Assert.assertThrows(IllegalStateException.class, () ->
                transactions.withTransaction((java.util.function.Consumer<jakarta.persistence.EntityManager>) em -> {
                    studyArchiveImportExport.importStudyConfirmed(false, false, false, true);
                    throw new IllegalStateException("rollback");
                }));
        assertThat(studyAssetsDirs.exists("potatoCompass")).isFalse();
        assertThat(Files.isDirectory(staging.resolve("content/potatoCompass"))).isTrue();
        assertThat(studyDao.findByUuid("74ce92a5-2250-445e-be6d-efd5ddbc9e61")).isEmpty();
        studyArchiveImportExport.cleanupAfterStudyImport();
    }

    @Test
    public void rollbackRestoresInstalledAssetsPropertiesAndReleasesLock() throws Exception {
        Long id = importExampleStudy();
        alterStudy(id);
        Context.setCurrent(new Context(Helpers.fakeRequest().build()));
        Context.current().args().put(SIGNEDIN_USER, admin);
        Path folder = studyAssetsDirs.resolve("another_example_dirname");
        Path marker = Files.writeString(folder.resolve("original.txt"), "preserve");
        Path changed = Files.writeString(folder.resolve("css/demographics.css"), "original css");
        studyArchiveImportExport.importStudy(exampleStudyArchive());
        try {
            var failure = Assert.assertThrows(IllegalStateException.class, () ->
                    transactions.withTransaction((java.util.function.Consumer<jakarta.persistence.EntityManager>) em -> {
                        Study updated = studyArchiveImportExport.importStudyConfirmed(false, false, true, true);
                        assertThat(updated.getTitle()).isEqualTo("Potato Compass");
                        assertThat(marker).doesNotExist();
                        assertThat(changed).isRegularFile();
                        throw new IllegalStateException("force rollback");
                    }));
            assertThat(failure).hasMessage("force rollback");
            assertThat(Files.readString(marker)).isEqualTo("preserve");
            assertThat(Files.readString(changed)).isEqualTo("original css");
            assertThat(studyDao.findById(id).getTitle()).isEqualTo("Another Title");
            assertThat(IOUtils.generateStudyAssetsPath("potatoCompass")).doesNotExist();
            assertNoReplacementBackup(folder);
            // Retry also verifies that the per-study lock was released.
            studyArchiveImportExport.importStudyConfirmed(false, false, true, true);
            assertThat(marker).doesNotExist();
            assertThat(Files.readString(changed)).isNotEqualTo("original css");
            assertNoReplacementBackup(folder);
        } finally {
            studyArchiveImportExport.cleanupAfterStudyImport();
        }
    }

    @Test
    public void importedNameIsTransactionalEvenWhenKeepingProperties() throws Exception {
        Long id = importExampleStudy();
        alterStudy(id);
        Context.setCurrent(new Context(Helpers.fakeRequest().build()));
        Context.current().args().put(SIGNEDIN_USER, admin);
        Path installed = studyAssetsDirs.resolve("another_example_dirname");
        Path marker = Files.writeString(installed.resolve("original.txt"), "preserve");
        Path imported = IOUtils.generateStudyAssetsPath("potatoCompass");
        studyArchiveImportExport.importStudy(exampleStudyArchive());
        try {
            Assert.assertThrows(IllegalStateException.class, () ->
                    transactions.withTransaction((java.util.function.Consumer<jakarta.persistence.EntityManager>) em -> {
                        Study updated = studyArchiveImportExport.importStudyConfirmed(true, false, false, true);
                        assertThat(updated.getDirName()).isEqualTo("potatoCompass");
                        assertThat(imported.resolve("css/demographics.css")).isRegularFile();
                        assertThat(marker).isRegularFile();
                        throw new IllegalStateException("force rollback");
                    }));
            assertThat(imported).doesNotExist();
            assertThat(studyDao.findById(id).getDirName()).isEqualTo("another_example_dirname");
            assertThat(Files.readString(marker)).isEqualTo("preserve");

            studyArchiveImportExport.importStudyConfirmed(true, false, false, true);
            assertThat(installed).doesNotExist();
            Study updated = studyDao.findById(id);
            assertThat(updated.getTitle()).isEqualTo("Another Title");
            assertThat(updated.getDirName()).isEqualTo("potatoCompass");
        } finally {
            studyArchiveImportExport.cleanupAfterStudyImport();
        }
    }

    @Test
    public void occupiedImportedNameLeavesBothFoldersUntouched() throws Exception {
        Long id = importExampleStudy();
        alterStudy(id);
        Context.setCurrent(new Context(Helpers.fakeRequest().build()));
        Context.current().args().put(SIGNEDIN_USER, admin);
        Path occupied = Files.createDirectory(IOUtils.generateStudyAssetsPath("potatoCompass"));
        Path marker = Files.writeString(occupied.resolve("other.txt"), "preserve");
        studyArchiveImportExport.importStudy(exampleStudyArchive());
        try {
            Assert.assertThrows(exceptions.common.ConflictException.class, () ->
                    studyArchiveImportExport.importStudyConfirmed(false, false, false, true));
            assertThat(Files.readString(marker)).isEqualTo("preserve");
            assertThat(occupied.resolve("css")).doesNotExist();
            assertThat(studyDao.findById(id).getDirName()).isEqualTo("another_example_dirname");
            assertThat(ioUtils.checkFileInStudyAssetsDirExists("another_example_dirname", "css/demographics.css")).isTrue();
        } finally {
            studyArchiveImportExport.cleanupAfterStudyImport();
        }
    }

    private void assertNoReplacementBackup(Path folder) throws Exception {
        try (Stream<Path> paths = Files.list(folder.getParent())) {
            assertThat(paths.noneMatch(p -> p.getFileName().toString().startsWith(".study-import-export-"))).isTrue();
        }
    }

    @Test
    public void missingDirectoryNameUsesTitleAndUuidInPreviewAndImport() throws Exception {
        Context.current().args().put(SIGNEDIN_USER, admin);
        Path archive = Files.createTempFile("missing-name-", ".jzip");
        try {
            try (var zip = new java.util.zip.ZipOutputStream(Files.newOutputStream(archive))) {
                zip.putNextEntry(new java.util.zip.ZipEntry("study.jas"));
                zip.write("""
                        {"version":3,"data":{"uuid":"74ce92a5-2250-445e-be6d-efd5ddbc9e61","title":"记忆 Test"}}
                        """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            var preview = studyArchiveImportExport.importStudy(archive);
            assertThat(preview.uploadedDirName()).isEqualTo("记忆_Test_74ce92a5");
            Study imported = studyArchiveImportExport.importStudyConfirmed(false, false, false, false);
            assertThat(imported.getDirName()).isEqualTo(preview.uploadedDirName());
            assertThat(studyAssetsDirs.resolve(imported.getDirName())).isEmptyDirectory();
        } finally {
            studyArchiveImportExport.cleanupAfterStudyImport();
            Files.deleteIfExists(archive);
        }
    }

    @Test
    public void propertiesOnlyUpdatePreservesInstalledFilesAndNameEvenWhenRenameRequested() throws Exception {
        Long id = importExampleStudy();
        Context.setCurrent(new Context(Helpers.fakeRequest().build()));
        Context.current().args().put(SIGNEDIN_USER, admin);
        Path folder = studyAssetsDirs.resolve("potatoCompass");
        Path marker = Files.writeString(folder.resolve("installed.txt"), "keep");
        Path archive = Files.createTempFile("properties-only-", ".jzip");
        try {
            try (var zip = new java.util.zip.ZipOutputStream(Files.newOutputStream(archive))) {
                zip.putNextEntry(new java.util.zip.ZipEntry("study.jas"));
                zip.write("""
                        {"version":3,"data":{"uuid":"74ce92a5-2250-445e-be6d-efd5ddbc9e61",
                         "title":"Updated title","dirName":"different"}}
                        """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            var preview = studyArchiveImportExport.importStudy(archive);
            assertThat(preview.assetsAvailable()).isEqualTo(false);
            studyArchiveImportExport.importStudyConfirmed(false, false, false, true);
            Study updated = studyDao.findById(id);
            assertThat(updated.getTitle()).isEqualTo("Updated title");
            assertThat(updated.getDirName()).isEqualTo("potatoCompass");
            assertThat(Files.readString(marker)).isEqualTo("keep");
            assertThat(folder.resolve("css/demographics.css")).isRegularFile();
            assertThat(IOUtils.generateStudyAssetsPath("different")).doesNotExist();
        } finally {
            studyArchiveImportExport.cleanupAfterStudyImport();
            Files.deleteIfExists(archive);
        }
    }

    @Test
    public void exportedEmptyFolderClearsInstalledAssetsOnlyWhenSelected() throws Exception {
        Context.current().args().put(SIGNEDIN_USER, admin);
        var props = new models.gui.StudyProperties();
        props.setTitle("Empty assets");
        Study study = studyService.createAndPersistStudyAndAssetsDir(props, true);
        Path folder = studyAssetsDirs.resolve(study.getDirName());
        Path archive = studyArchiveImportExport.createStudyExportZipFile(study.getId());
        try {
            Path marker = Files.writeString(folder.resolve("installed.txt"), "keep");
            var preview = studyArchiveImportExport.importStudy(archive);
            assertThat(preview.assetsAvailable()).isEqualTo(true);
            assertThat(preview.assetsEmpty()).isEqualTo(true);
            studyArchiveImportExport.importStudyConfirmed(false, true, true, true);
            assertThat(Files.readString(marker)).isEqualTo("keep");

            studyArchiveImportExport.importStudy(archive);
            studyArchiveImportExport.importStudyConfirmed(true, false, true, true);
            assertThat(folder).isEmptyDirectory();
            assertNoReplacementBackup(folder);
        } finally {
            studyArchiveImportExport.cleanupAfterStudyImport();
            Files.deleteIfExists(archive);
        }
    }

    private Path exampleStudyArchive() {
        return Path.of(general.common.Common.getBasepath(), TEST_RESOURCES_POTATO_COMPASS_JZIP);
    }

    @Test
    public void importStudy_newStudy_returnsExpectedJsonAndSetsSession() {
        Context.current().args().put(SIGNEDIN_USER, admin);

        Path file = exampleStudyArchive();
        var preview = studyArchiveImportExport.importStudy(file);

        assertThat(preview.studyExists()).isEqualTo(Boolean.FALSE);
        assertThat(preview.uuid()).isEqualTo("74ce92a5-2250-445e-be6d-efd5ddbc9e61");
        assertThat(preview.uploadedStudyTitle()).isEqualTo("Potato Compass");
        assertThat(preview.uploadedDirName()).isEqualTo("potatoCompass");
        assertThat(preview.uploadedDirExists()).isEqualTo(Boolean.FALSE);

        // Session should contain temp dir name and that dir should exist in tmp
        String tempDirName = Context.current().response().getSession(SESSION_TEMP_IMPORT_STUDY_DIR).orElseThrow();
        assertThat(tempDirName).isNotEmpty();
        Path tmpDir = IOUtils.tmpDir().resolve(tempDirName);
        assertThat(Files.exists(tmpDir)).isTrue();

        // Cleanup temp dir and session
        studyArchiveImportExport.cleanupAfterStudyImport();

        assertThat(Files.exists(tmpDir)).isFalse();
        assertThat(Context.current().response().getSession(SESSION_TEMP_IMPORT_STUDY_DIR).isPresent()).isFalse();

    }

    @Test
    public void importStudy_whenStudyExistsAndUserNotMember_forbidden() {
        // First, import the study via API to persist it
        Long studyId = importExampleStudy();
        Study existing = getStudy(studyId);

        // Now try to import the same archive with a user that is no member
        Context.setCurrent(new Context(Helpers.fakeRequest().build()));
        User otherUser = createUser("foo@foo.org");
        Context.current().args().put(SIGNEDIN_USER, otherUser);

        try {
            studyArchiveImportExport.importStudy(exampleStudyArchive());
            Fail.fail();
        } catch (ForbiddenException e) {
            // expected
        }
        // Just to ensure the existing study is indeed there
        assertThat(existing.getId()).isEqualTo(studyId);
    }

    @Test
    public void importStudyConfirmed_withoutPriorImport_throwsIOException() {
        Context.current().args().put(SIGNEDIN_USER, admin);
        try {
            studyArchiveImportExport.importStudyConfirmed(false, false, false, false);
            Fail.fail();
        } catch (ImportExportException e) {
            // expected
        } catch (ForbiddenException | NotFoundException e) {
            Fail.fail();
        }
    }

    @Test
    public void importStudyConfirmed_newStudy_successful() {
        Context.current().args().put(SIGNEDIN_USER, admin);

        // First stage: upload/import to prepare temp dir and session
        studyArchiveImportExport.importStudy(exampleStudyArchive());

        // Confirm import: for a new study keepProperties=false, keepAssets=false, keepCurrentAssetsName=false, renameAssets=false
        Study newStudy = studyArchiveImportExport.importStudyConfirmed(false, false, false, false);
        assertThat(newStudy).isNotNull();
        assertThat(newStudy.getId()).isPositive();

        // Study should be persisted
        checkExampleStudyPropertiesAndAssets(newStudy.getId(), "potatoCompass");

        // Clean up remaining temp dir/session if any
        studyArchiveImportExport.cleanupAfterStudyImport();
    }

    /**
     * Import a uploaded study: there are 5 possible cases: (udir - name of uploaded study asset dir, cdir - name of
     * current study asset dir)
     *
     * Test 5) !study exists - !udir exists : new study - write both
     */
    @Test
    public void importNewStudy() {
        Context.current().args().put(SIGNEDIN_USER, admin);

        // Import part 1: call importStudy()
        Path file = exampleStudyArchive();
        var preview = studyArchiveImportExport.importStudy(file);

        // Check returned JSON object
        assertThat(preview.studyExists()).isEqualTo(Boolean.FALSE);
        assertThat(preview.uuid()).isEqualTo("74ce92a5-2250-445e-be6d-efd5ddbc9e61");
        assertThat(preview.currentDirName()).isNull();
        assertThat(preview.uploadedStudyTitle()).isEqualTo("Potato Compass");
        assertThat(preview.uploadedDirName()).isEqualTo("potatoCompass");
        assertThat(preview.uploadedDirExists()).isEqualTo(Boolean.FALSE);

        // Import part 2: call importStudyConfirmed()
        Study study = studyArchiveImportExport.importStudyConfirmed(false, false, false, false);

        // Check properties and assets of imported study
        checkExampleStudyPropertiesAndAssets(study.getId(), "potatoCompass");
    }


    /**
     * Import a uploaded study: there are 5 possible cases: (udir - name of uploaded study asset dir, cdir - name of
     * current study asset dir)
     *
     * Test 1) study exists  -  udir exists - udir == cdir User chooses to overwrite properties and assets dir
     */
    @Test
    public void importStudyOverwritePropertiesAndAssets() {
        // Import study and alter it, so we have something to overwrite later on
        Long studyId = importExampleStudy();
        alterStudy(studyId);

        Context.setCurrent(new Context(Helpers.fakeRequest().build()));
        Context.current().args().put(SIGNEDIN_USER, admin);

        // Import part 1: call importStudy()
        Path file = exampleStudyArchive();
        var preview = studyArchiveImportExport.importStudy(file);

        // Check returned JSON object
        assertThat(preview.studyExists()).isEqualTo(Boolean.TRUE);
        assertThat(preview.uuid()).isEqualTo("74ce92a5-2250-445e-be6d-efd5ddbc9e61");
        assertThat(preview.currentDirName()).isEqualTo("another_example_dirname");

        assertThat(preview.uploadedStudyTitle()).isEqualTo("Potato Compass");
        assertThat(preview.uploadedDirName()).isEqualTo("potatoCompass");
        assertThat(preview.uploadedDirExists()).isEqualTo(Boolean.FALSE);

        // Import part 2: call importStudyConfirmed(): Allow properties and assets to be overwritten
        studyArchiveImportExport.importStudyConfirmed(false, false, false, true);

        // Check properties and assets of updated study
        checkExampleStudyPropertiesAndAssets(studyId, "potatoCompass");
        assertThat(studyAssetsDirs.exists("another_example_dirname")).isFalse();
    }

    /**
     * Import a uploaded study: there are 5 possible cases: (udir - name of uploaded study asset dir, cdir - name of
     * current study asset dir)
     *
     * Test 1) study exists  -  udir exists - udir == cdir User chooses to keep properties and overwrite assets dir
     */
    @Test
    public void importStudyKeepPropertiesOverwriteAssets() {
        // Import study and alter it, so we have something to overwrite later on
        Long studyId = importExampleStudy();
        alterStudy(studyId);

        Context.setCurrent(new Context(Helpers.fakeRequest().build()));
        Context.current().args().put(SIGNEDIN_USER, admin);

        // Import part 1: call importStudy()
        Path file = exampleStudyArchive();
        studyArchiveImportExport.importStudy(file);

        // Import part 2: call importStudyConfirmed(): Keep properties but allow assets to be overwritten
        studyArchiveImportExport.importStudyConfirmed(true, false, true, true);

        // Check that properties are unchanged but assets are changed
        Study updatedStudy = studyDao.findById(studyId);
        assertThat(updatedStudy.getTitle()).isEqualTo("Another Title");

        assertThat(updatedStudy.getDirName()).isEqualTo("another_example_dirname");
        assertThat(studyAssetsDirs.exists(updatedStudy.getDirName())).isTrue();
    }

    /**
     * Import a uploaded study: there are 5 possible cases: (udir - name of uploaded study asset dir, cdir - name of
     * current study asset dir)
     *
     * Test 1) study exists  -  udir exists - udir == cdir User chooses to overwrite properties and keep assets dir
     */
    @Test
    public void importStudyOverwritePropertiesKeepAssets() {
        // Import study and alter it, so we have something to overwrite later on
        Long studyId = importExampleStudy();
        alterStudy(studyId);

        Context.setCurrent(new Context(Helpers.fakeRequest().build()));
        Context.current().args().put(SIGNEDIN_USER, admin);

        // Import part 1: call importStudy()
        Path file = exampleStudyArchive();
        studyArchiveImportExport.importStudy(file);

        // Import part 2: call importStudyConfirmed(): Keep properties but allow assets to be overwritten
        studyArchiveImportExport.importStudyConfirmed(false, true, false, true);

        // Check that properties are unchanged but assets are changed
        Study importedStudy = studyDao.findById(studyId);
        assertThat(importedStudy.getTitle()).isEqualTo("Potato Compass");
        assertThat(importedStudy.getDirName()).isEqualTo("another_example_dirname");
        assertThat(studyAssetsDirs.exists(importedStudy.getDirName())).isTrue();
    }

    /**
     * Import a uploaded study: there are 5 possible cases: (udir - name of uploaded study asset dir, cdir - name of
     * current study asset dir)
     *
     * Test 4) !study exists -  udir exists Should rename uploaded dir (generate new dir name)
     */
    @Test
    public void importStudyStudyNewButDirExists() {
        // Import study and alter it, so we have something to overwrite later on
        Long studyId = importExampleStudy();

        Context.setCurrent(new Context(Helpers.fakeRequest().build()));
        Context.current().args().put(SIGNEDIN_USER, admin);

        // Create and persist a study with a UUID different from the study to be imported but the same study assets name (dirName)
        // We have to change the UUIDs of the study and its components and batches
        Study study = studyDao.findByIdWithComponentsAndBatches(studyId);
        study.setUuid("123");
        Component component1 = study.getComponentList().getFirst();
        component1.setUuid("123");
        componentDao.merge(component1);
        Component component2 = study.getComponentList().get(1);
        component2.setUuid("456");
        componentDao.merge(component2);
        Component component3 = study.getComponentList().get(2);
        component3.setUuid("789");
        componentDao.merge(component3);
        Batch batch = study.getBatchList().getFirst();
        batch.setUuid("123");
        batchDao.merge(batch);
        studyDao.merge(study);

        // Import part 1: call importStudy()
        Path file = exampleStudyArchive();
        var preview = studyArchiveImportExport.importStudy(file);

        // Check returned JSON object
        assertThat(preview.studyExists()).isEqualTo(Boolean.FALSE);
        assertThat(preview.uuid()).isEqualTo("74ce92a5-2250-445e-be6d-efd5ddbc9e61");
        assertThat(preview.uploadedStudyTitle()).isEqualTo("Potato Compass");
        assertThat(preview.uploadedDirName()).isEqualTo("potatoCompass");
        assertThat(preview.uploadedDirExists()).isEqualTo(Boolean.TRUE);

        assertThat(preview.newDirName()).isEqualTo("potatoCompass_74ce92a5");

        // Import part 2: call importStudyConfirmed(): allow renaming of uploaded assets dir
        studyArchiveImportExport.importStudyConfirmed(false, false, false, true);

        Study importedStudy = studyDao.findByUuid("74ce92a5-2250-445e-be6d-efd5ddbc9e61").orElseThrow();
        // Check that properties are unchanged
        assertThat(importedStudy.getTitle()).isEqualTo("Potato Compass");
        // The confirmed directory matches the preview.
        assertThat(importedStudy.getDirName()).isEqualTo("potatoCompass_74ce92a5");
        assertThat(studyAssetsDirs.exists(importedStudy.getDirName())).isTrue();
    }

    @Test
    public void occupiedUuidFolderUsesTitleInPreviewAndImport() throws Exception {
        checkOccupiedImport("74ce92a5-2250-445e-be6d-efd5ddbc9e61", "记忆_Test_74ce92a5");
    }

    @Test
    public void occupiedUuidSuffixIsExtendedInPreviewAndImport() throws Exception {
        checkOccupiedImport("Memory_Test_74ce92a5", "Memory_Test_74ce92a52");
    }

    private void checkOccupiedImport(String directory, String expected) throws Exception {
        Context.current().args().put(SIGNEDIN_USER, admin);
        String uuid = "74ce92a5-2250-445e-be6d-efd5ddbc9e61";
        studyAssetsDirs.create(directory);
        Path archive = Files.createTempFile("legacy-study-", ".jzip");
        try {
            try (var zip = new java.util.zip.ZipOutputStream(Files.newOutputStream(archive))) {
                zip.putNextEntry(new java.util.zip.ZipEntry("study.jas"));
                zip.write(play.libs.Json.newObject().put("version", "3")
                        .set("data", play.libs.Json.newObject().put("uuid", uuid).put("dirName", directory)
                                .put("title", "记忆 / Test")).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                zip.putNextEntry(new java.util.zip.ZipEntry(directory + "/index.html"));
                zip.write(42);
            }
            var preview = studyArchiveImportExport.importStudy(archive);
            assertThat(preview.newDirName()).isEqualTo(expected);
            Study imported = studyArchiveImportExport.importStudyConfirmed(false, false, false, true);
            assertThat(imported.getDirName()).isEqualTo(preview.newDirName());
            assertThat(ioUtils.checkFileInStudyAssetsDirExists(imported.getDirName(), "index.html")).isTrue();
            assertThat(IOUtils.generateStudyAssetsPath(directory)).isEmptyDirectory();
        } finally {
            studyArchiveImportExport.cleanupAfterStudyImport();
            Files.deleteIfExists(archive);
        }
    }

    @Test
    public void collisionAfterPreviewExtendsSuffixAndPreservesExistingAssets() throws Exception {
        Context.current().args().put(SIGNEDIN_USER, admin);
        studyAssetsDirs.create("potatoCompass");
        var preview = studyArchiveImportExport.importStudy(exampleStudyArchive());
        String proposed = preview.newDirName();
        assertThat(proposed).isEqualTo("potatoCompass_74ce92a5");
        studyAssetsDirs.create(proposed);
        Path existing = IOUtils.generateStudyAssetsPath(proposed);
        Files.writeString(existing.resolve("existing.txt"), "keep");

        Study imported = studyArchiveImportExport.importStudyConfirmed(false, false, false, true);

        assertThat(studyDao.findById(imported.getId()).getDirName()).isEqualTo("potatoCompass_74ce92a52");
        assertThat(ioUtils.checkFileInStudyAssetsDirExists(imported.getDirName(), "css/demographics.css")).isTrue();
        assertThat(Files.readString(existing.resolve("existing.txt"))).isEqualTo("keep");
        assertThat(existing.resolve("css")).doesNotExist();
    }

    @Test
    public void cleanupAfterStudyImport_removesTempDirAndSession() {
        Context.current().args().put(SIGNEDIN_USER, admin);

        studyArchiveImportExport.importStudy(exampleStudyArchive());

        String tempDirName = Context.current().response().getSession(SESSION_TEMP_IMPORT_STUDY_DIR).orElseThrow();
        Path tmpDir = IOUtils.tmpDir().resolve(tempDirName);
        assertThat(Files.exists(tmpDir)).isTrue();

        studyArchiveImportExport.cleanupAfterStudyImport();

        assertThat(Files.exists(tmpDir)).isFalse();
        // Cleanup clears the session as well as the files.
        assertThat(Context.current().response().getSession(SESSION_TEMP_IMPORT_STUDY_DIR).isPresent()).isFalse();
    }

    @Test
    public void createStudyExportZipFile_createsZip() throws Exception {
        Long studyId = importExampleStudy();

        Path zip = studyArchiveImportExport.createStudyExportZipFile(studyId);
        assertThat(zip).isNotNull();
        assertThat(Files.exists(zip)).isTrue();
        assertThat(Files.size(zip)).isGreaterThan(0L);
        // sanity: it should be a ZIP file by extension and magic bytes
        assertThat(zip.getFileName().toString()).endsWith("." + general.common.Common.getStudyArchiveSuffix());
        byte[] header = Files.readAllBytes(zip.toAbsolutePath());
        // ZIP files start with 'PK' signature
        assertThat(header[0]).isEqualTo((byte) 'P');
        assertThat(header[1]).isEqualTo((byte) 'K');
    }

    @SuppressWarnings("SameParameterValue")
    private void checkExampleStudyPropertiesAndAssets(Long studyId, String expectedName) {
        Study updatedStudy = studyDao.findByIdWithUsersAndComponents(studyId);
        assertThat(updatedStudy).isNotNull();
        assertThat(updatedStudy.getId()).isPositive();
        assertThat(updatedStudy.getUuid()).isEqualTo("74ce92a5-2250-445e-be6d-efd5ddbc9e61");
        assertThat(updatedStudy.getTitle()).isEqualTo("Potato Compass");
        assertThat(updatedStudy.getDescription()).isEqualTo("This is the example used in the tutorial YouTube video");
        assertThat(updatedStudy.getStudyInput()).isNull(); // This example doesn't have JSON data
        assertThat(updatedStudy.getComponentList().size()).isEqualTo(3);
        assertThat(updatedStudy.getComponent(1).getTitle()).isEqualTo("Demographics ");
        assertThat(updatedStudy.getLastComponent().orElseThrow().getTitle()).isEqualTo("Drag and Drop Potatoes (results in JSON)");
        assertThat(updatedStudy.getUserList().contains(admin)).isTrue();

        assertThat(updatedStudy.getDirName()).isEqualTo(expectedName);
        assertThat(studyAssetsDirs.exists(updatedStudy.getDirName())).isTrue();

        // Check the number of files and directories in the study assets
        try (Stream<Path> stream = unchecked(() -> Files.list(studyAssetsDirs.resolve(updatedStudy.getDirName())))) {
            long numOfFiles = stream.count();
            assertThat(numOfFiles).isEqualTo(6);
        }
    }

    private void alterStudy(Long studyId) {
        jpaApi.withTransaction((em) -> {
            Study study = studyDao.findById(studyId);

            study.setTitle("Another Title");
            study.setDescription("Another description");
            study.setStudyInput("{\"a\": 123}");
            study.setStudyEntryMsg("Another study entry msg");
            study.setActive(false);
            study.setGroupStudy(true);
            study.setGroupSessionWriteScope(GroupSessionWriteScope.MEMBER);
            study.setLinearStudy(true);
            study.setAllowPreview(true);
            study.getComponentList().removeFirst();
            study.getLastComponent().orElseThrow().setTitle("Another Component Title");

            studyDao.merge(study);
            studyService.rename(study, "another_example_dirname");
        });
    }
}
