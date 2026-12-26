package services.gui.importexport;

import com.fasterxml.jackson.databind.JsonNode;
import daos.common.StudyDao;
import exceptions.common.ConflictException;
import exceptions.common.ForbiddenException;
import exceptions.common.ImportExportException;
import exceptions.common.JatosException;
import general.common.ApiEnvelope.ErrorCode;
import general.common.Common;
import general.common.JpaTransactions;
import http.common.Http.Context;
import json.common.DomainJsonMapper;
import messaging.common.RequestScopeMessaging;
import models.common.Study;
import models.common.User;
import play.Logger;
import play.Logger.ALogger;
import services.gui.AuthorizationService;
import services.gui.StudyAssetsDirectoryService;
import services.gui.StudyService;
import utils.common.IOUtils;
import utils.common.ZipUtil;

import javax.inject.Inject;
import javax.inject.Singleton;
import javax.validation.ValidationException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static auth.gui.AuthAction.SIGNEDIN_USER;
import static exceptions.common.JatosException.unchecked;
import static general.common.ApiEnvelope.ErrorCode.IO_ERROR;

/**
 * Handles JATOS study archive imports and exports.
 */
@Singleton
public class StudyArchiveImportExport {

    private static final ALogger LOGGER = Logger.of(StudyArchiveImportExport.class);

    public static final String SESSION_TEMP_IMPORT_STUDY_DIR = "tempImportStudyDir";
    public static final String SESSION_IMPORT_EXPECTED_STUDY_ID = "importExpectedStudyId";

    private final JpaTransactions transactions;
    private final AuthorizationService authorizationService;
    private final StudyService studyService;
    private final DomainJsonMapper domainJsonMapper;
    private final IOUtils ioUtils;
    private final StudyAssetsDirectoryService studyAssetsDirectoryService;
    private final StudyDao studyDao;
    private final StudyImportService studyImportService;
    private final StudyArchiveImportStorage studyArchiveImportStorage;
    private final StudyImportExportFileOperations studyImportExportFileOperations;

    @Inject
    public StudyArchiveImportExport(JpaTransactions transactions,
                                    AuthorizationService authorizationService,
                                    StudyService studyService,
                                    DomainJsonMapper domainJsonMapper,
                                    IOUtils ioUtils,
                                    StudyAssetsDirectoryService studyAssetsDirectoryService,
                                    StudyDao studyDao,
                                    StudyImportService studyImportService,
                                    StudyArchiveImportStorage studyArchiveImportStorage,
                                    StudyImportExportFileOperations studyImportExportFileOperations) {
        this.transactions = transactions;
        this.authorizationService = authorizationService;
        this.studyService = studyService;
        this.domainJsonMapper = domainJsonMapper;
        this.ioUtils = ioUtils;
        this.studyAssetsDirectoryService = studyAssetsDirectoryService;
        this.studyDao = studyDao;
        this.studyImportService = studyImportService;
        this.studyArchiveImportStorage = studyArchiveImportStorage;
        this.studyImportExportFileOperations = studyImportExportFileOperations;
    }

    public record StudyImportPreview(boolean studyExists, String uuid, String uploadedStudyTitle,
                                     String uploadedDirName, boolean uploadedDirExists,
                                     String currentDirName,
                                     Boolean assetsAvailable, Boolean assetsEmpty, String newDirName) {}

    /**
     * Stages an uploaded study archive for confirmation and stores the pending upload reference in the session. Unpacks
     * the archive, reads the study properties, and checks for component conflicts and permission to overwrite an
     * installed study with the same UUID.
     *
     * A study matches by UUID. Directory names are checked against the study assets root. For updates, the preview
     * reports whether the archive's assets directory is missing, empty, or populated.
     *
     * <ol>
     *   <li>Existing study, archive names the installed directory. Preview the update using the installed name.</li>
     *   <li>Existing study, archive names a different directory whose name is already in use.
     *       The GUI keeps the installed directory name.</li>
     *   <li>Existing study, archive names a directory that is free or omits the name. Preview the update
     *       using the installed name.</li>
     *   <li>New study, requested directory name is taken. Propose an available name.</li>
     *   <li>New study, requested directory name is free or absent. Preview the requested name if supplied,
     *       or propose one based on the study title and UUID.</li>
     * </ol>
     */
    public StudyImportPreview importStudy(Path file) {
        cleanupAfterStudyImport();
        return studyArchiveImportStorage.prepare(tempUnzippedStudyDir -> {
            unzipUploadedFile(file, tempUnzippedStudyDir);
            Study uploadedStudy = deserializeStudy(tempUnzippedStudyDir);

            studyImportService.checkForExistingComponents(uploadedStudy);

            Optional<Study> currentStudy = studyDao.findByUuid(uploadedStudy.getUuid());
            String uploadedName = uploadedStudy.getDirName();
            boolean uploadedDirExists = uploadedName != null && studyAssetsDirectoryService.exists(uploadedName);
            User signedinUser = Context.current().args().get(SIGNEDIN_USER);
            if (currentStudy.isPresent() && !authorizationService.isMemberOrSuperuser(currentStudy.get(), signedinUser)) {
                throw new ForbiddenException("Import failed: the study already exists, but you are not a member and " +
                        "therefore cannot overwrite it. You may import the study into another JATOS instance, clone it " +
                        "there, then export and re-import it here.");
            }

            Boolean assetsAvailable = null;
            Boolean assetsEmpty = null;
            if (currentStudy.isPresent()) {
                Path assets = archiveAssets(tempUnzippedStudyDir);
                assetsAvailable = assets != null;
                assetsEmpty = assets != null && unchecked(() -> IOUtils.isDirectoryEmpty(assets));
            }
            if (uploadedName == null) {
                uploadedName = currentStudy.map(Study::getDirName).orElseGet(() ->
                        studyAssetsDirectoryService.previewName(null, uploadedStudy.getUuid(), uploadedStudy.getTitle()));
            }
            String newDirName = null;
            if (currentStudy.isEmpty() && uploadedDirExists) {
                newDirName = studyAssetsDirectoryService.previewName(
                        uploadedStudy.getDirName(), uploadedStudy.getUuid(), uploadedStudy.getTitle());
            }
            // Remember the pending upload and the study the user expects to update, if any.
            var response = Context.current().response();
            response.putSession(SESSION_TEMP_IMPORT_STUDY_DIR, tempUnzippedStudyDir.getParent().getFileName().toString());
            response.putSession(SESSION_IMPORT_EXPECTED_STUDY_ID, importTargetId(currentStudy));
            return new StudyImportPreview(
                    currentStudy.isPresent(),
                    currentStudy.map(Study::getUuid).orElse(uploadedStudy.getUuid()),
                    uploadedStudy.getTitle(),
                    uploadedName,
                    uploadedDirExists,
                    currentStudy.map(Study::getDirName).orElse(null),
                    assetsAvailable,
                    assetsEmpty,
                    newDirName);
        });
    }

    // A replacement study can have the same UUID but a different local database ID.
    private static String importTargetId(Optional<Study> study) {
        return study.map(installed -> installed.getId().toString()).orElse("new");
    }

    /**
     * Imports the prepared archive using the confirmed overwrite choices.
     *
     * @param keepProperties        keep existing properties when the study UUID matches
     * @param keepAssets            keep existing assets when the study UUID matches
     * @param keepCurrentAssetsName keep the installed folder name when replacing assets
     * @param renameAssets          choose another directory name if the imported name belongs to another study
     */
    public Study importStudyConfirmed(boolean keepProperties, boolean keepAssets,
                                      boolean keepCurrentAssetsName, boolean renameAssets) {
        return studyArchiveImportStorage.use(getPendingImportDirectory(), tempUnzippedStudyDir -> transactions.withTransaction(em -> {
            Study uploadedStudy = deserializeStudy(tempUnzippedStudyDir);
            Optional<Study> currentStudy = studyDao.findByUuid(uploadedStudy.getUuid());

            String expectedId = Context.current().response().getSession(SESSION_IMPORT_EXPECTED_STUDY_ID)
                    .orElseThrow(() -> new ConflictException("The import preview has expired. Please import the archive again."));
            if (!expectedId.equals(importTargetId(currentStudy))) {
                throw new ConflictException("The study has changed since the import preview. Please import the archive again.");
            }

            if (currentStudy.isPresent()) {
                Study installed = currentStudy.get();
                var lock = unchecked(() -> studyImportExportFileOperations.lock(installed.getId()));
                try {
                    overwriteExistingStudy(keepProperties, keepAssets, keepCurrentAssetsName,
                            tempUnzippedStudyDir, uploadedStudy, installed);
                    return installed;
                } finally {
                    // Hold the lock through the outer API transaction and any filesystem rollback.
                    transactions.afterCompletion("Release study import lock", lock::close, lock::close);
                }
            }

            return importNewStudy(tempUnzippedStudyDir, uploadedStudy, renameAssets);
        }));
    }

    /**
     * Imports the confirmed archive and returns its API data.
     *
     * @param keepProperties        keep existing properties when the study UUID matches
     * @param keepAssets            keep existing assets when the study UUID matches
     * @param keepCurrentAssetsName keep the installed folder name when replacing assets
     * @param renameAssets          choose another directory name if the imported name belongs to another study
     */
    public JsonNode importStudyConfirmedForApi(boolean keepProperties, boolean keepAssets,
                                               boolean keepCurrentAssetsName, boolean renameAssets) {
        return transactions.withTransaction(em -> {
            Study study = importStudyConfirmed(keepProperties, keepAssets, keepCurrentAssetsName, renameAssets);
            return domainJsonMapper.studyAsJsonForApi(study, false, false);
        });
    }

    public void cleanupAfterStudyImport() {
        Path tempUnzippedStudyDir = getPendingImportDirectory();
        try {
            studyArchiveImportStorage.remove(tempUnzippedStudyDir);
        } catch (Exception e) {
            LOGGER.error("cleanupAfterStudyImport: deleting temp directory failed", e);
        }
        clearImportSession();
    }

    private void clearImportSession() {
        Context.current().response().removeSession(SESSION_TEMP_IMPORT_STUDY_DIR);
        Context.current().response().removeSession(SESSION_IMPORT_EXPECTED_STUDY_ID);
    }

    private void overwriteExistingStudy(boolean keepProperties, boolean keepAssets, boolean keepCurrentAssetsName,
                                        Path tempUnzippedStudyDir, Study uploadedStudy, Study currentStudy) {
        User signedinUser = Context.current().args().get(SIGNEDIN_USER);
        authorizationService.canUserAccessStudy(currentStudy, signedinUser, true);

        if (!keepAssets) {
            replaceAssetsWithArchiveAssets(
                    tempUnzippedStudyDir, currentStudy, uploadedStudy.getDirName(), keepCurrentAssetsName);
        }
        if (!keepProperties) {
            replacePropertiesWithArchiveProperties(currentStudy, uploadedStudy);
        }
    }

    private void replaceAssetsWithArchiveAssets(Path archiveDir, Study currentStudy, String uploadedDirName,
                                                boolean keepCurrentAssetsName) {
        // A missing folder carries no asset update. An explicit empty folder replaces all files.
        Path assets = archiveAssets(archiveDir);
        if (assets == null) return;

        String installedName = currentStudy.getDirName();
        String dirName = keepCurrentAssetsName || uploadedDirName == null
                ? installedName
                : uploadedDirName;
        try {
            if (installedName.equals(dirName)) {
                studyImportExportFileOperations.replaceAssets(assets, dirName);
            } else {
                studyImportExportFileOperations.replaceAssetsUnderNewName(assets, installedName, dirName);
                // The folder follows the assets even when the caller keeps the other properties.
                currentStudy.setDirName(dirName);
            }
        } catch (IOException e) {
            throw new JatosException("Could not replace the study assets.", e, IO_ERROR);
        }
        RequestScopeMessaging.success("Assets \"" + dirName + "\" of study \"" + currentStudy.getTitle() + "\" (ID " + currentStudy.getId()
                + ") were overwritten. <a href=\"" + Common.getJatosUrlBasePath() + "jatos/" + currentStudy.getId() + "\">Go to this study.</a>");
    }

    private void replacePropertiesWithArchiveProperties(Study currentStudy, Study uploadedStudy) {
        studyService.updateStudyWithoutDirName(currentStudy, uploadedStudy);
        studyImportService.updateStudysComponents(currentStudy, uploadedStudy);
        RequestScopeMessaging.success("Properties of study \"" + currentStudy.getTitle() + "\" (ID " + currentStudy.getId() + ") were overwritten. "
                + "<a href=\"" + Common.getJatosUrlBasePath() + "jatos/" + currentStudy.getId() + "\">Go to this study.</a>");
    }

    private Study importNewStudy(Path tempUnzippedStudyDir, Study importedStudy, boolean renameAssets) {
        Path assets = archiveAssets(tempUnzippedStudyDir);
        if (assets == null) {
            RequestScopeMessaging.warning("There is no directory in the ZIP file - new study assets created.");
        }
        Study newStudy = studyImportService.createNewStudy(importedStudy, assets, renameAssets);
        RequestScopeMessaging.success("Newly imported study \"" + importedStudy.getTitle() + "\" (ID " + importedStudy.getId() + ") with study assets \"" + importedStudy.getDirName()
                + "\". <a href=\"" + Common.getJatosUrlBasePath() + "jatos/" + importedStudy.getId() + "\">Go to this study.</a>");
        return newStudy;
    }

    /**
     * Creates a temporary ZIP archive containing the study's .jas file and assets.
     */
    public Path createStudyExportZipFile(long studyId) {
        Study study = studyDao.findByIdWithComponentsAndBatches(studyId);

        Path studyAsJsonFile = null;
        Path zipFile = null;
        try {
            String studyFileName = ioUtils.generateFileName(study.getTitle());
            studyAsJsonFile = Files.createTempFile(studyFileName, ".jas");
            domainJsonMapper.studyAsJsonForIO(study, studyAsJsonFile);
            Path studyAssetsDir = Path.of(Common.getStudyAssetsRootPath(), study.getDirName());

            List<Path> filesToZip = new ArrayList<>();
            filesToZip.add(studyAssetsDir);
            filesToZip.add(studyAsJsonFile);

            zipFile = Files.createTempFile("jatos_study_", "." + Common.getStudyArchiveSuffix());
            ZipUtil.zipFiles(filesToZip, zipFile);
            return zipFile;
        } catch (Exception e) {
            Path finalZipFile = zipFile;
            if (zipFile != null) unchecked(() -> Files.deleteIfExists(finalZipFile));
            throw new JatosException(e.getMessage(), e, ErrorCode.IMPORT_EXPORT_ERROR);
        } finally {
            Path finalStudyAsJsonFile = studyAsJsonFile;
            if (studyAsJsonFile != null) unchecked(() -> Files.deleteIfExists(finalStudyAsJsonFile));
        }
    }

    private Path archiveAssets(Path directory) {
        Path[] directories = unchecked(() -> ioUtils.findDirectories(directory));
        if (directories.length > 1)
            throw new JatosException("The ZIP file contains more than one directory.", IO_ERROR);
        return directories.length == 0 ? null : directories[0];
    }

    /**
     * Returns the pending import directory and removes its reference from the session.
     */
    private Path getPendingImportDirectory() {
        return studyArchiveImportStorage.resolve(
                Context.current().response().getSession(SESSION_TEMP_IMPORT_STUDY_DIR).orElse(null));
    }

    /**
     * Cancels the session's pending upload; an absent or expired upload is harmless.
     */
    public void cancelStudyImport() {
        studyArchiveImportStorage.remove(getPendingImportDirectory());
        clearImportSession();
    }

    /**
     * Apply the same entry and expanded size limits to uploaded and catalog study archives.
     */
    public static Path extractStudyArchive(Path file, Path destDir) {
        return ZipUtil.unzip(file, destDir, Common.getStudyArchiveMaxSize(), Common.getStudyArchiveMaxEntries());
    }

    public static boolean exceedsPropertiesSizeLimit(Path studyFile) {
        return unchecked(() -> Files.size(studyFile)) > Common.getStudyArchiveMaxPropertiesSize();
    }

    private void unzipUploadedFile(Path file, Path destDir) {
        try {
            extractStudyArchive(file, destDir);
        } catch (Exception e) {
            throw new ImportExportException("Unpacking ZIP archive failed");
        }
    }

    private Study deserializeStudy(Path tempDir) {
        Path[] studyFileList = unchecked(() -> ioUtils.findFiles(tempDir, "", "jas"));
        if (studyFileList.length != 1) {
            throw new ValidationException("File is not a valid JATOS study");
        }
        Path studyFile = studyFileList[0];
        if (exceedsPropertiesSizeLimit(studyFile))
            throw new ImportExportException("The .jas study properties file exceeds the server's size limit.");
        return studyImportService.deserializeStudyProperties(studyFile);
    }

}
