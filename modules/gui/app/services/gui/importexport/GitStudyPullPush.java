package services.gui.importexport;

import com.fasterxml.jackson.databind.JsonNode;
import configuration.common.StudyConnectionsAccessor;
import daos.common.UserDao;
import exceptions.common.BadRequestException;
import exceptions.common.ImportExportException;
import general.common.JpaTransactions;
import general.common.StudyLogger;
import http.common.Http.Context;
import json.common.DomainJsonMapper;
import models.common.Study;
import models.common.User;
import models.gui.StudyConnectionsImportExportProperties;
import services.gui.StudyAssetsDirectoryService;
import services.gui.importexport.GitCredentialsResolver.ResolvedCredentials;
import services.gui.importexport.GitStudyRepositoryIO.FetchedStudy;
import services.gui.importexport.GitStudyRepositoryIO.PushResult;
import services.gui.importexport.StudyConnectionsImportExport.GitPreview;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static auth.gui.AuthAction.SIGNEDIN_USER;
import static exceptions.common.JatosException.unchecked;

/**
 * Creates studies from Git and pulls or pushes selected study content.
 */
@Singleton
public class GitStudyPullPush {

    private final JpaTransactions transactions;
    private final GitCredentialsResolver gitCredentialsResolver;
    private final GitStudyRepositoryIO gitStudyRepositoryIO;
    private final StudyImportService studyImportService;
    private final StudyConnectionsService studyConnectionsService;
    private final DomainJsonMapper domainJsonMapper;
    private final StudyLogger studyLogger;
    private final UserDao userDao;
    private final StudyImportExportFileOperations studyImportExportFileOperations;
    private final StudyAssetsDirectoryService studyAssetsDirectoryService;

    @Inject
    public GitStudyPullPush(JpaTransactions transactions,
                            GitCredentialsResolver gitCredentialsResolver,
                            GitStudyRepositoryIO gitStudyRepositoryIO,
                            StudyImportService studyImportService,
                            StudyConnectionsService studyConnectionsService,
                            DomainJsonMapper domainJsonMapper,
                            StudyLogger studyLogger,
                            UserDao userDao,
                            StudyImportExportFileOperations studyImportExportFileOperations,
                            StudyAssetsDirectoryService studyAssetsDirectoryService) {
        this.transactions = transactions;
        this.gitCredentialsResolver = gitCredentialsResolver;
        this.gitStudyRepositoryIO = gitStudyRepositoryIO;
        this.studyImportService = studyImportService;
        this.studyConnectionsService = studyConnectionsService;
        this.domainJsonMapper = domainJsonMapper;
        this.studyLogger = studyLogger;
        this.userDao = userDao;
        this.studyImportExportFileOperations = studyImportExportFileOperations;
        this.studyAssetsDirectoryService = studyAssetsDirectoryService;
    }

    /**
     * Fetches the Git source and checks which study content is available. Temporary files are removed before
     * returning.
     */
    public GitPreview previewPull(Study study) throws IOException {
        var connection = gitConnection(study);
        try (var credentials = gitCredentialsResolver.forExistingStudy(study);
             var fetchedStudy = gitStudyRepositoryIO.stage(connection.getGitUrl(), connection.getGitRef(), credentials)) {
            studyImportService.readStudyFromSource(study, fetchedStudy.content());
            return new GitPreview(
                    connection.getGitUrl(),
                    connection.getGitRef(),
                    fetchedStudy.commitId(),
                    credentials.source(),
                    fetchedStudy.content().getProperties().isPresent(),
                    fetchedStudy.content().getAssets().isPresent());
        }
    }

    /**
     * Pulls selected study content from Git and returns the commit ID. Checks the UUID and available content on every
     * pull.
     */
    public String pullFromGit(Study study, StudyConnectionsImportExportProperties props) throws IOException {
        var connection = gitConnection(study);
        try (var credentials = gitCredentialsResolver.forExistingStudy(study);
             var fetchedStudy = gitStudyRepositoryIO.stage(connection.getGitUrl(), connection.getGitRef(), credentials)) {
            studyImportService.importPropertiesFromStagedSource(study, fetchedStudy.content(), props);
            if (props.isAssets())
                studyImportExportFileOperations.replaceAssets(fetchedStudy.content().getAssets().orElseThrow(), study.getDirName());
            return fetchedStudy.commitId();
        }
    }

    /**
     * Fetches the destination branch and checks its study identity before pushing.
     */
    public GitPreview previewPush(Study study) throws IOException {
        var connection = gitConnection(study);
        try (var credentials = gitCredentialsResolver.forExistingStudy(study);
             var destination = gitStudyRepositoryIO.preparePush(connection.getGitUrl(), connection.getGitRef(), credentials)) {
            studyImportService.readStudyFromSource(study, destination.fetchedStudy().content());
            return new GitPreview(
                    connection.getGitUrl(),
                    destination.branch(),
                    destination.fetchedStudy().commitId(),
                    credentials.source(),
                    true,
                    Files.isDirectory(studyAssetsDirectoryService.resolve(study.getDirName(), false)));
        }
    }

    /**
     * Exports selected study content and pushes a commit to the configured branch.
     */
    public PushResult pushToGit(Study study, StudyConnectionsImportExportProperties props) throws IOException {
        var connection = gitConnection(study);
        try (var credentials = gitCredentialsResolver.forExistingStudy(study);
             var destination = gitStudyRepositoryIO.preparePush(connection.getGitUrl(), connection.getGitRef(), credentials)) {
            var content = destination.fetchedStudy().content();
            studyImportService.readStudyFromSource(study, content);
            Path staged = Files.createDirectory(content.getDirectory().resolve("export"));
            String filename = content.getProperties().map(path -> path.getFileName().toString()).orElse("study.jas");
            if (props.isProperties()) {
                domainJsonMapper.studyAsJsonForIO(study, staged.resolve(filename));
            }
            if (props.isAssets()) {
                Path assets = studyAssetsDirectoryService.resolve(study.getDirName());
                LocalFolderStudySourceIO.copySourceDirectory(assets, assets, staged.resolve("assets"));
            }
            return gitStudyRepositoryIO.push(destination, connection.getGitUrl(), credentials, staged,
                    props.isProperties(), props.isAssets(), Context.current().args().get(SIGNEDIN_USER));
        }
    }

    private StudyConnectionsAccessor gitConnection(Study study) {
        var connection = new StudyConnectionsAccessor(study.getConfiguration());
        if (connection.getGitUrl() == null)
            throw new BadRequestException("This study has no configured Git connection.");
        return connection;
    }

    public record CreationResult(JsonNode study, String message) {}

    /**
     * Creates a study from Git and saves its connection settings. An existing study UUID causes an error.
     */
    public CreationResult createStudyFromGit(JsonNode gitSettings) {
        User signedinUser = Context.current().args().get(SIGNEDIN_USER);
        try (ResolvedCredentials credentials = resolveCredentials(gitSettings, signedinUser);
             FetchedStudy fetchedStudy = gitStudyRepositoryIO.stage(
                     gitSettings.path("url").asText().trim(),
                     gitSettings.path("ref").asText(null),
                     credentials)) {

            Study preparedStudy = studyImportService.prepareStudyFromStagedSource(fetchedStudy.content());
            String scope = fetchedStudy.content().getProperties().isPresent()
                    ? (fetchedStudy.content().getAssets().isPresent() ? "properties and assets" : "properties only")
                    : "assets only";
            try {
                JsonNode result = createStudyInTransaction(gitSettings, fetchedStudy, preparedStudy, signedinUser, scope);
                return new CreationResult(result, "Study created from Git: imported " + scope + ".");
            } catch (RuntimeException e) {
                throw studyImportService.translateStudyCreationConflict(e, preparedStudy.getUuid());
            }
        } catch (IOException e) {
            throw new ImportExportException("Could not read or clean up the Git study connection.");
        }
    }

    /**
     * Creates the study and its connection settings in a transaction.
     */
    private JsonNode createStudyInTransaction(JsonNode gitSettings, FetchedStudy fetchedStudy,
                                              Study preparedStudy, User signedinUser, String scope) {
        return transactions.withTransaction(em -> {
            Study study = studyImportService.createStudyFromStagedSource(fetchedStudy.content(), preparedStudy);
            studyConnectionsService.patch(study.getId(), play.libs.Json.newObject().set("git", gitSettings));

            String uuid = study.getUuid();
            String userName = signedinUser.getName();
            String message = "Created study from Git: imported " + scope + " from " + gitSettings.path("url").asText().trim()
                    + " at commit " + fetchedStudy.commitId();
            transactions.afterCommit("Log Git study creation", () -> studyLogger.log(uuid, userName, message));

            JsonNode json = domainJsonMapper.studyAsJsonForApi(study, false, false);
            unchecked(fetchedStudy::close);
            return json;
        });
    }

    private ResolvedCredentials resolveCredentials(JsonNode gitSettings, User user) {
        return transactions.withTransaction(em -> {
            User managedUser = userDao.findByUsername(user.getUsername());
            return gitCredentialsResolver.forStudyCreation(gitSettings, managedUser);
        });
    }
}
