package services.gui.importexport;

import configuration.common.UserGitCredentialsAccessor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import daos.common.StudyDao;
import daos.common.UserDao;
import exceptions.common.BadRequestException;
import exceptions.common.FieldValidationException;
import exceptions.common.ForbiddenException;
import exceptions.common.NotFoundException;
import general.common.JpaTransactions;
import http.common.Http.Context;
import http.common.HttpUtils;
import configuration.common.GitCredentials;
import models.common.Study;
import configuration.common.StudyConnectionsAccessor;
import models.common.User;
import services.gui.AuthorizationService;
import configuration.common.ConfigurationService;
import utils.common.GitCredentialsEncryption;
import utils.common.IOUtils;

import java.util.Objects;
import javax.inject.Inject;
import javax.inject.Singleton;

import static auth.gui.AuthAction.SIGNEDIN_USER;
import static configuration.common.GitCredentials.ENCRYPTED_SECRET;
import static configuration.common.GitCredentials.SECRET;

/**
 * Stores and manages Git credentials. Users can manage their own credentials; study-connection credentials require the
 * study owner or an enabled superuser. Status responses contain metadata without secrets. Encrypted credentials are
 * embedded in the owning user or study configuration; configuration updates are validated here before storage.
 */
@Singleton
public class GitCredentialsService {

    /**
     * Stored credential metadata without secrets; a null origin means no credentials are configured.
     */
    public record GitCredentialsConfigStatus(String origin, String username) {}

    private final JpaTransactions transactions;
    private final UserDao userDao;
    private final StudyDao studyDao;
    private final AuthorizationService authorization;
    private final GitCredentialsEncryption encryption;
    private final IOUtils ioUtils;

    /**
     * Initializes persistence, authorization, encryption, and connection-path validation dependencies.
     */
    @Inject
    public GitCredentialsService(JpaTransactions transactions,
                                 UserDao userDao,
                                 StudyDao studyDao,
                                 AuthorizationService authorization,
                                 GitCredentialsEncryption encryption,
                                 IOUtils ioUtils) {
        this.transactions = transactions;
        this.userDao = userDao;
        this.studyDao = studyDao;
        this.authorization = authorization;
        this.encryption = encryption;
        this.ioUtils = ioUtils;
    }

    /**
     * Returns the signed-in user's credentials configuration status.
     */
    public GitCredentialsConfigStatus getUserGitCredentialsConfigStatus() {
        return transactions.withTransaction(em -> {
            return status(new UserGitCredentialsAccessor(currentUser().getConfiguration()).get());
        });
    }

    /**
     * Saves the signed-in user's Git credentials. A null or empty secret retains the stored secret only when the
     * username and normalized origin are unchanged.
     */
    public void saveGitCredentialsForUser(String username, String origin, String secret) {
        transactions.withTransaction(em -> {
            User user = currentUser();
            var config = user.getConfiguration();
            var accessor = new UserGitCredentialsAccessor(config);
            GitCredentials credentials = accessor.get();
            if (credentials == null) credentials = new GitCredentials(null, null, null);
            credentials = update(credentials, username, origin, secret, "user:" + user.getUsername());
            accessor.set(credentials);
            user.setConfiguration(config);
        });
    }

    /**
     * Removes only the signed-in user's Git credentials.
     */
    public void removeGitCredentialsFromUser() {
        transactions.withTransaction(em -> {
            User user = currentUser();
            var config = user.getConfiguration();
            new UserGitCredentialsAccessor(config).remove();
            user.setConfiguration(config);
        });
    }

    /**
     * Returns stored study credential metadata after checking ownership permissions, without resolving fallbacks.
     */
    public GitCredentialsConfigStatus getConnectionGitCredentialsConfigStatus(long studyId) {
        return transactions.withTransaction(em -> {
            Study study = lockStudyAndCheckOwnership(studyId);
            StudyConnectionsAccessor connection = new StudyConnectionsAccessor(study.getConfiguration());
            return status(connection.getGitCredentials());
        });
    }

    /**
     * Saves study credentials after checking ownership permissions and matching their origin to the Git URL. A null or
     * empty secret retains the stored secret only for an unchanged username and normalized origin.
     */
    public void saveGitCredentialsForConnection(long studyId, String username, String origin, String secret) {
        transactions.withTransaction(em -> {
            Study study = lockStudyAndCheckOwnership(studyId);
            StudyConnectionsAccessor connection = new StudyConnectionsAccessor(study.getConfiguration());
            if (connection.getGitUrl() == null) {
                throw new BadRequestException("Configure a Git connection before saving its credentials.");
            }
            String normalized = origin(origin);
            try {
                if (!normalized.equals(HttpUtils.getGitOriginFromRepositoryUrl(connection.getGitUrl()))) {
                    throw new BadRequestException("The credentials origin must match the Git repository origin.");
                }
            } catch (IllegalArgumentException e) {throw new BadRequestException(e.getMessage());}
            GitCredentials credentials = connection.getGitCredentials();
            if (credentials == null) credentials = new GitCredentials(null, null, null);
            credentials = update(credentials, username, normalized, secret, "study:" + studyId);
            connection.setGitCredentials(credentials);
            study.setConfiguration(connection.getConfiguration());
        });
    }

    /**
     * Removes stored study credentials after checking ownership permissions, leaving connection settings intact.
     */
    public void removeGitCredentialsFromConnection(long studyId) {
        transactions.withTransaction(em -> {
            Study study = lockStudyAndCheckOwnership(studyId);
            var config = study.getConfiguration();
            new StudyConnectionsAccessor(config).setGitCredentials(null);
            study.setConfiguration(config);
        });
    }

    /**
     * Replaces the signed-in user's configuration after validation and credential encryption.
     */
    public void updateUserConfiguration(JsonNode value) {
        transactions.withTransaction(em -> {
            User user = currentUser();
            user.setConfiguration(prepareConfiguration(value, user.getConfiguration(), "user", "user:" + user.getUsername()));
        });
    }

    /**
     * Applies a partial Git update to the signed-in user; null clears their Git settings.
     */
    public void patchUserGit(JsonNode patch) {
        transactions.withTransaction(em -> {
            User user = currentUser();
            user.setConfiguration(prepareGitPatch(patch, user.getConfiguration(), "user",
                    "user:" + user.getUsername(), null));
        });
    }

    /**
     * Merges supplied Git fields, validates them, and encrypts secrets while preserving unrelated configuration. Study
     * credential origins come from the repository URL; omitted or empty secrets retain unchanged credentials.
     */
    public ObjectNode prepareGitPatch(JsonNode patch, ObjectNode stored, String scope, String owner, String studyOrigin) {
        var result = stored.deepCopy();
        // The API uses the same Git fields for both scopes; only their storage location differs.
        String gitPointer = gitPointer(scope);
        if (patch.isNull()) {
            if (scope.equals("study")) new StudyConnectionsAccessor(result).disconnectGit();
            else result.remove("git");
            return result;
        }
        checkPatchFields(patch, "git", scope.equals("study")
                ? new String[]{"anonymous", "credentials"} : new String[]{"credentials"});
        var input = play.libs.Json.newObject();
        var git = input.withObject(gitPointer);
        var previous = ConfigurationService.publicView(stored).at(gitPointer);
        if (previous.isObject()) git.setAll((ObjectNode) previous);
        if (patch.has("anonymous")) git.set("anonymous", patch.get("anonymous"));
        if (patch.has("credentials")) {
            var credentials = patch.get("credentials");
            if (credentials.isNull()) git.remove("credentials");
            else {
                checkPatchFields(credentials, "git.credentials", scope.equals("study")
                        ? new String[]{"username", SECRET} : new String[]{"origin", "username", SECRET});
                var merged = git.withObject("/credentials");
                credentials.fields().forEachRemaining(field -> merged.set(field.getKey(), field.getValue()));
            }
        }
        if (scope.equals("study") && git.path("credentials").isObject())
            ((ObjectNode) git.get("credentials")).put("origin", studyOrigin);
        try {
            var prepared = prepareConfiguration(input, stored, scope, owner);
            result.withObject(gitPointer).removeAll().setAll((ObjectNode) prepared.at(gitPointer));
            return result;
        } catch (FieldValidationException e) {
            var fields = new java.util.LinkedHashMap<String, java.util.List<String>>();
            e.getFieldErrors().forEach((key, messages) -> fields.put(key.replaceFirst("^config\\.(connections\\.)?", ""), messages));
            throw new FieldValidationException(e.getMessage(), fields);
        }
    }

    /**
     * Requires an object containing only the supported fields, including when a supplied value is null.
     */
    static void checkPatchFields(JsonNode patch, String path, String... allowed) {
        if (!patch.isObject()) throw new FieldValidationException(path, "Expected an object.");
        var names = java.util.Set.of(allowed);
        patch.fieldNames().forEachRemaining(name -> {
            if (!names.contains(name))
                throw new FieldValidationException(path.isEmpty() ? name : path + "." + name, "Unknown setting.");
        });
    }

    /**
     * Replaces study configuration after checking ownership permissions, credentials, and connection locations.
     */
    public void updateStudyConfiguration(long studyId, JsonNode value) {
        transactions.withTransaction(em -> {
            Study study = lockStudyAndCheckOwnership(studyId);
            var config = prepareConfiguration(value, study.getConfiguration(), "study", "study:" + studyId);
            validateConnections(config, study.getConfiguration());
            study.setConfiguration(config);
        });
    }

    /**
     * Validates and normalizes Git locations, checks credential origins, and verifies changed local folder paths.
     */
    private void validateConnections(ObjectNode config, ObjectNode stored) {
        var connections = config.path("connections");
        var git = connections.path("git");
        var folder = connections.path("localFolder");
        if (git.has("ref") && !git.has("url"))
            throw new FieldValidationException("config.connections.git.ref", "Configure a Git URL before selecting a ref.");
        if (git.has("url")) {
            String url = git.path("url").asText();
            String ref = git.path("ref").asText(null);
            try {StudyConnectionsService.validateGitLocation(url, ref);} catch (FieldValidationException e) {
                var fields = new java.util.LinkedHashMap<String, java.util.List<String>>();
                e.getFieldErrors().forEach((key, messages) -> fields.put(
                        key.equals("git.url") ? "config.connections.git.url" : "config.connections.git.ref", messages));
                throw new FieldValidationException(e.getMessage(), fields);
            }
            var credentials = git.path("credentials");
            if (!credentials.isMissingNode() && !credentials.path("origin").asText()
                    .equals(HttpUtils.getGitOriginFromRepositoryUrl(url)))
                throw new FieldValidationException("config.connections.git.url", "Remove or replace credentials when changing the repository origin.");
            ((ObjectNode) git).put("url", url.trim());
            if (ref != null) ((ObjectNode) git).put("ref", ref.trim());
        }
        if (folder.has("path")
                && !folder.get("path").equals(stored.path("connections").path("localFolder").path("path"))) {
            String path = folder.path("path").asText();
            if (general.common.Common.isServer() && general.common.Common.getStudyConnectionsLocalFolderAllowedRoots().isEmpty())
                throw new FieldValidationException("config.connections.localFolder.path", "Local-folder connections are disabled on this server.");
            try {
                var resolved = ioUtils.resolveReadableDirectoryWithinRoots(path, general.common.Common.getStudyConnectionsLocalFolderAllowedRoots());
                if (!java.nio.file.Path.of(path).isAbsolute() || resolved.isEmpty())
                    throw new IllegalArgumentException();
                ((ObjectNode) folder).put("path", resolved.get().toString());
            } catch (java.io.IOException | IllegalArgumentException e) {
                throw new FieldValidationException("config.connections.localFolder.path", "Use a readable absolute folder inside the configured allowed roots.");
            }
        }
    }

    /**
     * Returns a validated copy for storage, replacing plaintext secrets with encrypted values. An omitted or empty
     * secret retains the stored secret only for an unchanged username and normalized origin; omitted fields are
     * removed.
     */
    public ObjectNode prepareConfiguration(JsonNode value, ObjectNode stored, String scope, String owner) {
        ConfigurationService.validate(value, scope);
        var result = (ObjectNode) value.deepCopy();
        String credentialsPointer = gitPointer(scope) + "/credentials";
        String fieldPath = "config" + credentialsPointer.replace('/', '.');
        if (result.at(credentialsPointer).isObject()) {
            var next = (ObjectNode) result.at(credentialsPointer);
            String normalized;
            try {normalized = HttpUtils.normalizeGitOrigin(next.path("origin").asText());} catch (
                    IllegalArgumentException e) {
                throw new FieldValidationException(fieldPath + ".origin", e.getMessage());
            }
            String username = next.path("username").asText();
            if (username.indexOf(':') >= 0)
                throw new FieldValidationException(fieldPath + ".username", "Git usernames cannot contain colons.");
            next.put("origin", normalized);
            String secret = next.path(SECRET).asText("");
            var previous = stored.at(credentialsPointer);
            if (secret.isEmpty()) {
                if (!normalized.equals(previous.path("origin").asText()) || !username.equals(previous.path("username").asText())
                        || !previous.hasNonNull(ENCRYPTED_SECRET))
                    throw new FieldValidationException(fieldPath + ".secret", "Provide a secret for new or changed credentials.");
                next.set(ENCRYPTED_SECRET, previous.get(ENCRYPTED_SECRET));
            } else next.put(ENCRYPTED_SECRET, encryption.encrypt(secret, owner + "\0" + normalized + "\0" + username));
            next.remove(SECRET);
        }
        return result;
    }

    /**
     * User credentials are reusable defaults; study Git settings belong to a specific connection.
     */
    private static String gitPointer(String scope) {
        return scope.equals("study") ? "/connections/git" : "/git";
    }

    /**
     * Loads and locks the signed-in user, rejecting missing accounts. Called before locking a study to follow the
     * deletion lock order.
     */
    private User currentUser() {
        User signedinUser = Context.current().args().get(SIGNEDIN_USER);
        User user = userDao.findByUsernameAndLock(signedinUser.getUsername());
        if (user == null) throw new ForbiddenException("This user account no longer exists.");
        return user;
    }

    /**
     * Locks the current user and study, then requires study ownership or enabled superuser privileges.
     */
    Study lockStudyAndCheckOwnership(long studyId) {
        User currentUser = currentUser();
        Study study = studyDao.findByIdAndLock(studyId);
        if (study == null) throw new NotFoundException("Study doesn't exist.");
        authorization.checkLockedStudyOwner(study, currentUser, false);
        return study;
    }

    /**
     * Extracts origin and username without secrets, returning null fields when credentials are absent.
     */
    private GitCredentialsConfigStatus status(GitCredentials credentials) {
        return new GitCredentialsConfigStatus(
                credentials == null ? null : credentials.origin(),
                credentials == null ? null : credentials.username());
    }

    /**
     * Validates an update and returns credentials with the new encrypted secret, or the unchanged record if retained.
     */
    private GitCredentials update(GitCredentials credentials, String username, String origin, String secret, String owner) {
        String normalized = validateUpdate(credentials, username, origin, secret);
        // Validation guarantees that keeping the secret also keeps its username and origin.
        if (secret == null || secret.isEmpty()) return credentials;
        var updated = new GitCredentials(username, normalized, null);
        return new GitCredentials(username, normalized, encryption.encrypt(secret, encryptionContext(owner, updated)));
    }

    /**
     * Validates a credentials update and returns the normalized origin.
     */
    private String validateUpdate(GitCredentials credentials, String username, String origin, String secret) {
        String normalized = origin(origin);
        if (username == null || username.isBlank() || username.length() > 255
                || username.indexOf(':') >= 0 || username.chars().anyMatch(Character::isISOControl)) {
            throw new FieldValidationException("username", "Use a Git username of at most 255 characters without colons or control characters.");
        }
        if (secret != null && secret.length() > 16384)
            throw new FieldValidationException(SECRET, "The Git password or token is too long.");
        if (secret == null || secret.isEmpty()) {
            if (credentials.encryptedSecret() == null)
                throw new FieldValidationException(SECRET, "Provide a Git password or token.");
            if (!Objects.equals(username, credentials.username())) {
                throw new FieldValidationException(SECRET, "Provide a new Git password or token when changing the username.");
            }
            if (!Objects.equals(normalized, credentials.origin())) {
                throw new FieldValidationException(SECRET, "Provide a new Git password or token when changing the origin.");
            }
        }
        return normalized;
    }

    /**
     * Returns the owner, origin, and username used to bind an encrypted secret to its credentials.
     */
    public static String encryptionContext(String owner, GitCredentials credentials) {
        return owner + "\0" + credentials.origin() + "\0" + credentials.username();
    }

    /**
     * Normalizes a Git origin, reporting invalid values as an origin field validation error.
     */
    private String origin(String value) {
        try {return HttpUtils.normalizeGitOrigin(value);} catch (IllegalArgumentException e) {
            throw new FieldValidationException("origin", e.getMessage());
        }
    }
}
