package services.gui.importexport;

import com.google.common.base.Strings;
import daos.common.StudyDao;
import exceptions.common.BadRequestException;
import exceptions.common.FieldValidationException;
import general.common.Common;
import general.common.JpaTransactions;
import general.common.StudyLogger;
import http.common.Http.Context;
import http.common.HttpUtils;
import models.common.Study;
import models.common.StudyConnections;
import models.gui.StudyConnectionsProperties;
import models.gui.StudyConnectionsProperties.Type;
import utils.common.IOUtils;
import utils.common.StringUtils;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.io.IOException;
import java.util.Objects;

import static auth.gui.AuthAction.SIGNEDIN_USER;
import static general.common.ApiEnvelope.ErrorCode.CONFIG_ERROR;

/**
 * Handles reading, validating, and saving a study’s connection configuration. Saving does not fetch or import connection
 * content.
 */
@Singleton
public class StudyConnectionsService {

    private final JpaTransactions transactions;
    private final StudyDao studies;
    private final GitCredentialsService credentials;
    private final StudyLogger logger;
    private final IOUtils ioUtils;

    @Inject
    public StudyConnectionsService(JpaTransactions transactions,
                              StudyDao studies,
                              GitCredentialsService credentials,
                              StudyLogger logger,
                              IOUtils ioUtils) {
        this.transactions = transactions;
        this.studies = studies;
        this.credentials = credentials;
        this.logger = logger;
        this.ioUtils = ioUtils;
    }

    public StudyConnectionsProperties get(long studyId) {
        Study study = studies.findByIdWithConnectionsAndLock(studyId);
        StudyConnections connection = study.getStudyConnections();
        // Reading an unconfigured study must not create a persisted connection.
        if (connection == null) connection = new StudyConnections(study);
        return bindToProperties(connection);
    }

    /**
     * Validates and saves connection settings and credentials for an owner or enabled superuser.
     */
    public StudyConnectionsProperties save(long studyId, StudyConnectionsProperties props) {
        Study study = studies.findByIdWithConnectionsAndLock(studyId);

        var errors = props.validate();
        if (errors != null)
            throw new FieldValidationException(errors.getFirst().key(), errors.getFirst().message());

        StudyConnections connection = study.getStudyConnections();
        if (connection == null) connection = new StudyConnections(study);

        StudyConnectionsProperties propsBefore = bindToProperties(connection);
        boolean credentialsReplaced = false;
        String message = "Changed study connection: " + props.getType();

        if (props.isDisconnect()) {
            disconnect(studyId, connection, props.getType());
            message += " (disconnected)";
        } else {
            credentialsReplaced = updateConnection(study, connection, props);
        }
        if (connection.getGitUrl() == null && connection.getLocalFolderPath() == null) study.setStudyConnections(null);

        StudyConnectionsProperties propsAfter = bindToProperties(connection);

        if (!isEqualStudyConnectionsProperties(propsBefore, propsAfter) || credentialsReplaced) {
            String logMessage = message;
            String studyUuid = study.getUuid();
            String userName = Context.current().args().get(SIGNEDIN_USER).getName();
            transactions.afterCommit("Log study connection configuration change",
                    () -> logger.log(studyUuid, userName, logMessage));
        }
        return propsAfter;
    }

    /**
     * Clears only the selected connection, including its study-specific Git credentials.
     */
    private void disconnect(long studyId, StudyConnections connection, Type type) {
        if (type == Type.GIT) {
            connection.setGitUrl(null);
            connection.setGitRef(null);
            connection.setAnonymous(false);
            if (connection.getGitCredentials() != null) credentials.removeGitCredentialsFromConnection(studyId);
        } else {
            connection.setLocalFolderPath(null);
        }
    }

    /**
     * Validates and updates only the selected connection. Returns whether a Git secret was supplied for replacement.
     */
    private boolean updateConnection(Study study, StudyConnections connection, StudyConnectionsProperties props) {
        if (props.getType() == Type.LOCAL_FOLDER) {
            connection.setLocalFolderPath(validateFolder(props.getLocalFolderPath()));
            study.setStudyConnections(connection);
            return false;
        }

        boolean replaceCredentials = !Strings.isNullOrEmpty(props.getSecret());
        boolean updateUsername = connection.getGitCredentials() != null
                && !Strings.isNullOrEmpty(props.getUsername())
                && !Objects.equals(props.getUsername(), connection.getGitCredentials().getUsername());
        String gitOrigin = HttpUtils.getGitOriginFromRepositoryUrl(props.getGitUrl());
        // Do not reuse credentials for a different Git origin, e.g., when changing from GitHub to GitLab.
        if (!props.isRemoveCredentials() && !replaceCredentials
                && connection.getGitCredentials() != null
                && !Objects.equals(connection.getGitCredentials().getOrigin(), gitOrigin)) {
            throw new FieldValidationException("gitUrl",
                    "Remove or replace the saved credentials when changing the repository origin.");
        }

        connection.setGitUrl(props.getGitUrl().trim());
        connection.setGitRef(StringUtils.trimIfNotNull(props.getGitRef()));
        connection.setAnonymous(props.isAnonymous());
        // Attach the connection; Hibernate saves it through Study's cascade mapping.
        study.setStudyConnections(connection);

        if (props.isRemoveCredentials()) {
            if (connection.getGitCredentials() != null) credentials.removeGitCredentialsFromConnection(study.getId());
        } else if (replaceCredentials || updateUsername) {
            // Credential authorization can refresh the study; persist its new connection before that refresh.
            transactions.em("default").flush();
            credentials.saveGitCredentialsForConnection(study.getId(), props.getUsername(), gitOrigin, props.getSecret());
        }
        return replaceCredentials;
    }

    private StudyConnectionsProperties bindToProperties(StudyConnections connection) {
        StudyConnectionsProperties props = new StudyConnectionsProperties();
        props.setGitUrl(connection.getGitUrl());
        props.setGitRef(connection.getGitRef());
        props.setLocalFolderPath(connection.getLocalFolderPath());
        props.setAnonymous(connection.isAnonymous());
        props.setCredentialsConfigured(connection.getGitCredentials() != null);
        props.setUsername(connection.getGitCredentials() == null ? null : connection.getGitCredentials().getUsername());
        props.setLocalFolderAllowed(localFolderAllowed());
        return props;
    }

    /**
     * Compares connection settings, including the username, but excluding secrets and installation flags.
     */
    private boolean isEqualStudyConnectionsProperties(StudyConnectionsProperties before, StudyConnectionsProperties after) {
        return Objects.equals(before.getGitUrl(), after.getGitUrl())
                && Objects.equals(before.getGitRef(), after.getGitRef())
                && Objects.equals(before.getUsername(), after.getUsername())
                && Objects.equals(before.getLocalFolderPath(), after.getLocalFolderPath())
                && before.isAnonymous() == after.isAnonymous()
                && before.isCredentialsConfigured() == after.isCredentialsConfigured();
    }

    private boolean localFolderAllowed() {
        return !Common.isServer() || !Common.getStudyConnectionsLocalFolderAllowedRoots().isEmpty();
    }

    private String validateFolder(String value) {
        if (!localFolderAllowed()) throw new BadRequestException(
                "Local-folder sources require configured allowed roots in server mode.", CONFIG_ERROR);
        try {
            var path = ioUtils.resolveReadableDirectoryWithinRoots(value, Common.getStudyConnectionsLocalFolderAllowedRoots());
            if (path.isPresent()) return path.get().toString();
        } catch (IOException | IllegalArgumentException e) {
            throw new FieldValidationException("localFolderPath",
                    "The connection folder or its allowed root is unavailable or unreadable.");
        }
        throw new FieldValidationException("localFolderPath",
                "The connection folder must be inside one of the configured allowed roots");
    }
}
