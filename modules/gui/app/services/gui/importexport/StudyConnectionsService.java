package services.gui.importexport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import configuration.common.ConfigurationService;
import configuration.common.StudyConnectionsAccessor;
import daos.common.StudyDao;
import exceptions.common.BadRequestException;
import exceptions.common.FieldValidationException;
import exceptions.common.NotFoundException;
import general.common.Common;
import general.common.JpaTransactions;
import general.common.StudyLogger;
import http.common.Http.Context;
import http.common.HttpUtils;
import json.common.StrictJson;
import models.common.Study;
import models.gui.StudyConnectionsProperties;
import models.gui.StudyConnectionsProperties.CredentialsResponse;
import models.gui.StudyConnectionsProperties.GitResponse;
import models.gui.StudyConnectionsProperties.LocalFolderResponse;
import models.gui.StudyConnectionsProperties.Response;
import play.data.validation.ValidationError;
import play.libs.Json;
import utils.common.IOUtils;
import utils.common.StringUtils;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;

import static auth.gui.AuthAction.SIGNEDIN_USER;
import static configuration.common.GitCredentials.SECRET;
import static general.common.ApiEnvelope.ErrorCode.CONFIG_ERROR;
import static general.common.ApiEnvelope.ErrorCode.INVALID_REQUEST;

/**
 * Handles reading, validating, and saving a study’s connection configuration. Saving does not fetch or import
 * connection content.
 */
@Singleton
public class StudyConnectionsService {

    private final JpaTransactions transactions;
    private final StudyDao studyDao;
    private final GitCredentialsService gitCredentialsService;
    private final StudyLogger studyLogger;
    private final IOUtils ioUtils;
    private final StrictJson strictJson;
    private final GitCredentialsResolver gitCredentialsResolver;

    @Inject
    public StudyConnectionsService(JpaTransactions transactions,
                                   StudyDao studyDao,
                                   GitCredentialsService gitCredentialsService,
                                   StudyLogger studyLogger,
                                   IOUtils ioUtils,
                                   GitCredentialsResolver gitCredentialsResolver,
                                   StrictJson strictJson) {
        this.transactions = transactions;
        this.studyDao = studyDao;
        this.gitCredentialsService = gitCredentialsService;
        this.studyLogger = studyLogger;
        this.ioUtils = ioUtils;
        this.strictJson = strictJson;
        this.gitCredentialsResolver = gitCredentialsResolver;
    }

    /**
     * Returns grouped connection settings directly from the stored study, without secrets.
     */
    public ObjectNode get(long studyId) {
        Study study = studyDao.findByIdAndLock(studyId);
        if (study == null) throw new NotFoundException("Study doesn't exist.");
        return connectionView(study);
    }

    /**
     * Requires exactly one complete connection for creation, using the same fields as updates.
     */
    public void validateCreation(JsonNode connection) {
        if (!connection.isObject())
            throw new BadRequestException("'connection' must be a JSON object.", INVALID_REQUEST);
        GitCredentialsService.checkPatchFields(connection, "connection", "git", "localFolder");
        if (connection.has("git") == connection.has("localFolder"))
            throw new BadRequestException("Specify exactly one connection: git or localFolder.");
        if (connection.has("git")) validateGitForCreation(connection.get("git"));
        else {
            var folder = connection.get("localFolder");
            GitCredentialsService.checkPatchFields(folder, "localFolder", "path");
            if (!folder.path("path").isTextual())
                throw new FieldValidationException("localFolder.path", "Provide a folder path.");
            validateFolderPath(folder.get("path").asText());
        }
    }

    /**
     * Validates grouped Git creation settings; credential origins are derived rather than accepted from clients.
     */
    static void validateGitForCreation(JsonNode git) {
        GitCredentialsService.checkPatchFields(git, "git", "url", "ref", "anonymous", "credentials");
        if (!git.path("url").isTextual()) throw new FieldValidationException("git.url", "Provide a repository URL.");
        if (git.has("ref") && !git.get("ref").isNull() && !git.get("ref").isTextual())
            throw new FieldValidationException("git.ref", "Expected a ref or null.");
        validateGitLocation(git.get("url").asText(), git.path("ref").asText(null));
        var settings = ((ObjectNode) git).deepCopy();
        settings.remove(List.of("url", "ref"));
        if (settings.has("credentials")) {
            var credentials = settings.get("credentials");
            if (credentials.isNull()) settings.remove("credentials");
            else {
                GitCredentialsService.checkPatchFields(credentials, "git.credentials", "username", SECRET);
                ((ObjectNode) credentials).put("origin", HttpUtils.getGitOriginFromRepositoryUrl(git.get("url").asText()));
            }
        }
        var config = Json.newObject();
        config.putObject("connections").set("git", settings);
        try {ConfigurationService.validate(config, "study");} catch (
                FieldValidationException e) {
            var fields = new LinkedHashMap<String, List<String>>();
            e.getFieldErrors().forEach((key, messages) -> fields.put(key.replaceFirst("^config\\.connections\\.", ""), messages));
            throw new FieldValidationException(e.getMessage(), fields);
        }
    }

    /**
     * Validates the complete location after merging supplied fields with stored settings.
     */
    static void validateGitLocation(String url, String ref) {
        var git = new StudyConnectionsProperties.Git();
        git.setUrl(url);
        git.setRef(ref);
        checkValidationErrors(git.validate());
    }

    /**
     * Applies DTO syntax validation before creation or filesystem access.
     */
    private static void validateFolderPath(String path) {
        var folder = new StudyConnectionsProperties.LocalFolder();
        folder.setPath(path);
        checkValidationErrors(folder.validate());
    }

    /**
     * Converts property validation errors to the API's field error representation.
     */
    private static void checkValidationErrors(List<ValidationError> errors) {
        if (errors.isEmpty()) return;
        var fields = new LinkedHashMap<String, List<String>>();
        errors.forEach(error -> fields.put(error.key(), error.messages()));
        throw new FieldValidationException("Invalid connection settings.", fields);
    }

    /**
     * Applies a partial connection update atomically. Omission preserves fields; null disconnects a connection.
     */
    public ObjectNode patch(long studyId, JsonNode patch) {
        Study study = gitCredentialsService.lockStudyAndCheckOwnership(studyId);
        var props = strictJson.readFromJson(patch, StudyConnectionsProperties.class);
        var errors = props.validate();
        if (errors != null && !errors.isEmpty()) {
            var fields = new LinkedHashMap<String, List<String>>();
            errors.forEach(error -> fields.put(error.key(), error.messages()));
            throw new FieldValidationException("Invalid settings.", fields);
        }
        var storedConfig = study.getConfiguration();
        var updatedConfig = storedConfig.deepCopy();
        var studyConnections = new StudyConnectionsAccessor(updatedConfig);

        if (props.isGitPresent()) {
            var git = props.getGit();
            if (git == null) studyConnections.disconnectGit();
            else {
                if (git.isUrlPresent()) studyConnections.setGitUrl(git.getUrl().trim());
                if (git.isRefPresent()) {
                    studyConnections.setGitRef(StringUtils.trimIfNotNull(git.getRef()));
                }
                if ((git.isUrlPresent() || git.isRefPresent() || git.isAnonymousPresent() || git.isCredentialsPresent())) {
                    validateGitLocation(studyConnections.getGitUrl(), studyConnections.getGitRef());
                    var prepared = gitCredentialsService.prepareGitPatch(
                            git.credentialSettings(),
                            updatedConfig,
                            "study",
                            "study:" + studyId,
                            HttpUtils.getGitOriginFromRepositoryUrl(studyConnections.getGitUrl()));
                    updatedConfig.removeAll().setAll(prepared);
                }
            }
        }
        if (props.isLocalFolderPresent()) {
            var folder = props.getLocalFolder();
            if (folder == null) studyConnections.setLocalFolderPath(null);
            else if (folder.isPathPresent()) studyConnections.setLocalFolderPath(validateFolder(folder.getPath()));
        }

        if (!storedConfig.equals(updatedConfig)) {
            study.setConfiguration(updatedConfig);
            String uuid = study.getUuid();
            String userName = Context.current().args().get(SIGNEDIN_USER).getName();
            transactions.afterCommit("Log study connection configuration change",
                    () -> studyLogger.log(uuid, userName, "Changed study connection settings"));
        }
        return connectionView(study);
    }

    /**
     * Maps the study's connection settings and credential status to the API response.
     */
    private ObjectNode connectionView(Study study) {
        var connection = new StudyConnectionsAccessor(study.getConfiguration());
        var credentials = connection.getGitCredentials();
        var git = connection.getGitUrl() == null ? null : new GitResponse(
                connection.getGitUrl(),
                connection.getGitRef(),
                connection.isAnonymous(),
                credentials == null ? null : new CredentialsResponse(credentials.username()));
        var folder = connection.getLocalFolderPath() == null ? null
                : new LocalFolderResponse(connection.getLocalFolderPath());
        var props = new Response(
                git,
                folder,
                localFolderAllowed(),
                ConfigurationService.effective(study),
                gitCredentialsResolver.credentialSource(study));
        return (ObjectNode) Json.toJson(props);
    }

    /**
     * Reports whether this installation permits local-folder connections.
     */
    private boolean localFolderAllowed() {
        return !Common.isServer() || !Common.getStudyConnectionsLocalFolderAllowedRoots().isEmpty();
    }

    /**
     * Validates and resolves a readable folder within the installation's allowed roots.
     */
    private String validateFolder(String value) {
        validateFolderPath(value);
        if (!localFolderAllowed()) throw new BadRequestException(
                "Local-folder sources require configured allowed roots in server mode.", CONFIG_ERROR);
        try {
            var path = ioUtils.resolveReadableDirectoryWithinRoots(value, Common.getStudyConnectionsLocalFolderAllowedRoots());
            if (path.isPresent()) return path.get().toString();
        } catch (IOException | IllegalArgumentException e) {
            throw new FieldValidationException("localFolder.path",
                    "The connection folder or its allowed root is unavailable or unreadable.");
        }
        throw new FieldValidationException("localFolder.path",
                "The connection folder must be inside one of the configured allowed roots");
    }
}
