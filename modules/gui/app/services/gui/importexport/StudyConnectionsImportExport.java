package services.gui.importexport;

import configuration.common.StudyConnectionsAccessor;
import daos.common.StudyDao;
import daos.common.UserDao;
import exceptions.common.BadRequestException;
import exceptions.common.ImportExportException;
import exceptions.common.NotFoundException;
import general.common.JpaTransactions;
import general.common.StudyLogger;
import http.common.Http.Context;
import models.common.Study;
import models.common.User;
import models.gui.StudyConnectionsImportExportProperties;
import services.gui.AuthorizationService;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.io.IOException;

import static auth.gui.AuthAction.SIGNEDIN_USER;

/**
 * Imports and exports content through the configured study connection without changing connection settings or
 * credentials.
 */
@Singleton
public class StudyConnectionsImportExport {

    private final JpaTransactions transactions;
    private final StudyDao studyDao;
    private final UserDao userDao;
    private final AuthorizationService authorizationService;
    private final StudyImportExportFileOperations studyImportExportFileOperations;
    private final StudyLogger studyLogger;
    private final LocalFolderStudyImportExport localFolderStudyImportExport;
    private final GitStudyPullPush gitStudyPullPush;

    @Inject
    public StudyConnectionsImportExport(JpaTransactions transactions,
                                        StudyDao studyDao,
                                        UserDao userDao,
                                        AuthorizationService authorizationService,
                                        StudyImportExportFileOperations studyImportExportFileOperations,
                                        StudyLogger studyLogger,
                                        LocalFolderStudyImportExport localFolderStudyImportExport,
                                        GitStudyPullPush gitStudyPullPush) {
        this.transactions = transactions;
        this.studyDao = studyDao;
        this.userDao = userDao;
        this.authorizationService = authorizationService;
        this.studyImportExportFileOperations = studyImportExportFileOperations;
        this.studyLogger = studyLogger;
        this.localFolderStudyImportExport = localFolderStudyImportExport;
        this.gitStudyPullPush = gitStudyPullPush;
    }

    public record LocalFolderPreview(String localFolderPath,
                                     boolean propertiesAvailable,
                                     boolean assetsAvailable) {}

    public record GitPreview(
            String gitUrl, // Configured repository URL
            String gitRef, // For pull: configured branch, tag or commit SHA, or empty for default branch. For push: resolved branch.
            String commitId, // Full current commit ID; null when pushing to an empty repository.
            String credentialSource, // Where the selected credentials come from: study, owner, global, or anonymous.
            boolean propertiesAvailable,
            boolean assetsAvailable) {}

    // Used for local folder import/export and git pull (but not push)
    public record ImportExportResult(
            long studyId,
            boolean propertiesUpdated,
            boolean assetsUpdated,
            String message) {} // Human-readable success message for the GUI or API client.

    public record GitPushResult(
            long studyId,
            String commitId, // Resulting commit ID: the new commit, or the existing commit if nothing changed.
            boolean changed, // Whether selected content differed and a new commit was pushed.
            String message) {} // Human-readable success or “nothing changed” message.

    /**
     * Checks which properties and assets can be imported from the local folder.
     */
    public LocalFolderPreview previewImportFromFolder(long studyId) {
        Study study = studyDao.findByIdAndLock(studyId);
        if (study == null) throw new NotFoundException("Study doesn't exist.");
        String localFolderPath = getLocalFolder(study);
        try {
            var preview = localFolderStudyImportExport.previewImport(study, localFolderPath);
            return new LocalFolderPreview(
                    localFolderPath,
                    preview.propertiesAvailable(),
                    preview.assetsAvailable());
        } catch (IOException e) {
            throw new ImportExportException("Could not read the study connection: " + e.getMessage());
        }
    }

    /**
     * Imports selected content from the local folder.
     */
    @SuppressWarnings("try")
    public ImportExportResult importFromFolder(long studyId, StudyConnectionsImportExportProperties props) {
        try (var ignored = studyImportExportFileOperations.lock(studyId)) {
            return transactions.withNewTransaction(em -> {
                Study study = getAuthorizedStudy(studyId);
                String folder = getLocalFolder(study);

                try {
                    localFolderStudyImportExport.importFromLocalFolder(study, folder, props);
                    User signedinUser = Context.current().args().get(SIGNEDIN_USER);

                    String scope = props.isProperties() ? (props.isAssets() ? "properties and assets" : "properties") : "assets";
                    String studyUuid = study.getUuid();
                    String userName = signedinUser.getName();
                    transactions.afterCommit("Log study import/export",
                            () -> studyLogger.log(studyUuid, userName, "Imported " + scope + " from local folder: " + folder));
                    return new ImportExportResult(study.getId(), props.isProperties(), props.isAssets(),
                            "Imported " + scope + " from local folder.");
                } catch (IOException e) {
                    throw new ImportExportException("Could not complete the study import/export operation: " + e.getMessage());
                }
            });
        } catch (IOException e) {
            throw new ImportExportException("Could not access the study import/export lock.");
        }
    }

    /**
     * Checks which study content can be exported to the local folder.
     */
    public LocalFolderPreview previewExportToFolder(long studyId) {
        Study study = studyDao.findByIdAndLock(studyId);
        if (study == null) throw new NotFoundException("Study doesn't exist.");
        String localFolderPath = getLocalFolder(study);
        try {
            var preview = localFolderStudyImportExport.previewExport(study, localFolderPath);
            return new LocalFolderPreview(
                    preview.folder().toString(),
                    true,
                    preview.assetsAvailable());
        } catch (IOException e) {
            throw new ImportExportException("Could not preview local-folder export: " + e.getMessage());
        }
    }

    /**
     * Exports selected content to the local folder.
     */
    @SuppressWarnings("try")
    public ImportExportResult exportToFolder(long studyId, StudyConnectionsImportExportProperties props) {
        try (var ignored = studyImportExportFileOperations.lock(studyId)) {
            return transactions.withNewTransaction(em -> {
                Study study = getAuthorizedStudy(studyId);
                String folder = getLocalFolder(study);
                User user = Context.current().args().get(SIGNEDIN_USER);
                try {
                    localFolderStudyImportExport.exportToLocalFolder(study, folder, props);
                } catch (IOException e) {
                    throw new ImportExportException("Could not export study to local folder: " + e.getMessage());
                }
                String scope = props.isProperties() ? (props.isAssets() ? "properties and assets" : "properties") : "assets";
                String studyUuid = study.getUuid();
                String userName = user.getName();
                String message = "Exported " + scope + " to local folder.";
                transactions.afterCommit("Log local-folder export", () -> studyLogger.log(studyUuid, userName, "Exported " + scope + " to local folder: " + folder));
                return new ImportExportResult(studyId, props.isProperties(), props.isAssets(), message);
            });
        } catch (IOException e) {
            throw new ImportExportException("Could not access the study import/export lock.");
        }
    }

    /**
     * Checks which properties and assets can be pulled from Git.
     */
    public GitPreview previewGitPull(long studyId) {
        Study study = studyDao.findByIdAndLock(studyId);
        if (study == null) throw new NotFoundException("Study doesn't exist.");
        try {
            return gitStudyPullPush.previewPull(study);
        } catch (IOException e) {
            throw new ImportExportException("Could not read or clean up the Git study connection.");
        }
    }

    /**
     * Pulls selected content from Git into the study.
     */
    @SuppressWarnings("try")
    public ImportExportResult pullFromGit(long studyId, StudyConnectionsImportExportProperties props) {
        try (var ignored = studyImportExportFileOperations.lock(studyId)) {
            return transactions.withNewTransaction(em -> {
                Study study = getAuthorizedStudy(studyId);
                try {
                    String commit = gitStudyPullPush.pullFromGit(study, props);
                    String scope = props.isProperties() ? (props.isAssets() ? "properties and assets" : "properties") : "assets";
                    String uuid = study.getUuid();
                    User user = Context.current().args().get(SIGNEDIN_USER);
                    String userName = user.getName();
                    String message = "Pulled " + scope + " from Git at commit " + commit + ".";
                    String url = new StudyConnectionsAccessor(study.getConfiguration()).getGitUrl();
                    transactions.afterCommit("Log Git pull",
                            () -> studyLogger.log(uuid, userName, message + " Repository: " + url));
                    return new ImportExportResult(studyId, props.isProperties(), props.isAssets(), message);
                } catch (IOException e) {
                    throw new ImportExportException("Could not pull or clean up the Git study connection.");
                }
            });
        } catch (IOException e) {
            throw new ImportExportException("Could not access the study import/export lock.");
        }
    }

    /**
     * Checks the configured Git branch before exporting study content.
     */
    public GitPreview previewGitPush(long studyId) {
        Study study = studyDao.findByIdAndLock(studyId);
        if (study == null) throw new NotFoundException("Study doesn't exist.");
        try {
            return gitStudyPullPush.previewPush(study);
        } catch (IOException e) {
            throw new ImportExportException("Could not preview or clean up the Git destination.");
        }
    }

    /**
     * Pushes selected content under the same study lock and member permissions as other import/export.
     */
    @SuppressWarnings("try")
    public GitPushResult pushToGit(long studyId, StudyConnectionsImportExportProperties props) {
        try (var ignored = studyImportExportFileOperations.lock(studyId)) {
            return transactions.withNewTransaction(em -> {
                Study study = getAuthorizedStudy(studyId);
                try {
                    // Flush before the remote operation: a successful Git push cannot be rolled back by the database.
                    em.flush();
                    var result = gitStudyPullPush.pushToGit(study, props);
                    String scope = props.isProperties() ? (props.isAssets() ? "properties and assets" : "properties") : "assets";
                    String message = result.changed()
                            ? "Pushed " + scope + " to Git at commit " + result.commitId() + "."
                            : "Nothing changed. Git is already up to date at commit " + result.commitId() + ".";
                    String uuid = study.getUuid();
                    User user = Context.current().args().get(SIGNEDIN_USER);
                    String userName = user.getName();
                    String url = new StudyConnectionsAccessor(study.getConfiguration()).getGitUrl();
                    transactions.afterCommit("Log Git push",
                            () -> studyLogger.log(uuid, userName, message + " Repository: " + url));
                    return new GitPushResult(studyId, result.commitId(), result.changed(), message);
                } catch (IOException e) {
                    throw new ImportExportException("Could not push or clean up the Git destination. Check the remote branch before retrying.");
                }
            });
        } catch (IOException e) {
            throw new ImportExportException("Could not access the study import/export lock.");
        }
    }

    private Study getAuthorizedStudy(long id) {
        User actor = Context.current().args().get(SIGNEDIN_USER);
        // Use the same lock order as connection configuration and read current membership under the study lock.
        User user = userDao.findByUsernameAndLock(actor.getUsername());
        if (user == null) throw new NotFoundException("User doesn't exist.");
        Study study = studyDao.findByIdAndLock(id);
        if (study == null) throw new NotFoundException("Study doesn't exist.");
        authorizationService.canUserAccessStudy(study, user, true);
        return study;
    }

    private String getLocalFolder(Study study) {
        StudyConnectionsAccessor connection = new StudyConnectionsAccessor(study.getConfiguration());
        if (connection.getLocalFolderPath() == null)
            throw new BadRequestException("This study has no configured local-folder connection.");
        return connection.getLocalFolderPath();
    }


}
