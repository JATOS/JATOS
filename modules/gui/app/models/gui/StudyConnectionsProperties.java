package models.gui;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.node.ObjectNode;
import http.common.HttpUtils;
import json.common.StrictStringDeserializer;
import play.data.validation.Constraints;
import play.data.validation.Constraints.Validatable;
import play.data.validation.ValidationError;
import play.libs.Json;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY;
import static configuration.common.GitCredentials.SECRET;

/**
 * Study connection properties. Uses "Present" fields to indicate if a property was present in the JSON. If it wasn't
 * present it the field is not changed in the database.
 */
@Constraints.Validate
public class StudyConnectionsProperties implements Validatable<List<ValidationError>> {

    private Git git;

    /**
     * Reports whether git was explicitly supplied, including null.
     */
    @JsonIgnore
    private boolean gitPresent;

    private LocalFolder localFolder;

    /**
     * Reports whether localFolder was explicitly supplied, including null.
     */
    @JsonIgnore
    private boolean localFolderPresent;

    public Git getGit() {
        return git;
    }

    public void setGit(Git value) {
        git = value;
        gitPresent = true;
    }

    public boolean isGitPresent() {
        return gitPresent;
    }

    public LocalFolder getLocalFolder() {
        return localFolder;
    }

    public void setLocalFolder(LocalFolder value) {
        localFolder = value;
        localFolderPresent = true;
    }

    public boolean isLocalFolderPresent() {
        return localFolderPresent;
    }

    @Override
    public List<ValidationError> validate() {
        List<ValidationError> errors = new ArrayList<>();
        if (git != null) errors.addAll(git.validate());
        if (localFolder != null) errors.addAll(localFolder.validate());
        return errors.isEmpty() ? null : errors;
    }

    /**
     * Specifies the Git repository, optional branch or tag, and authentication settings for a study.
     */
    public static class Git {

        @JsonDeserialize(using = StrictStringDeserializer.class)
        private String url;

        /**
         * Reports whether url was explicitly supplied, including null.
         */
        @JsonIgnore
        private boolean urlPresent;

        @JsonDeserialize(using = StrictStringDeserializer.class)
        private String ref;

        /**
         * Reports whether ref was explicitly supplied, including null.
         */
        @JsonIgnore
        private boolean refPresent;

        private Boolean anonymous;

        /**
         * Reports whether anonymous was explicitly supplied, including null.
         */
        @JsonIgnore
        private boolean anonymousPresent;

        private Credentials credentials;

        /**
         * Reports whether credentials was explicitly supplied, including null.
         */
        @JsonIgnore
        private boolean credentialsPresent;

        public String getUrl() {
            return url;
        }

        public void setUrl(String value) {
            url = value;
            urlPresent = true;
        }

        public boolean isUrlPresent() {
            return urlPresent;
        }

        public String getRef() {
            return ref;
        }

        public void setRef(String value) {
            ref = value;
            refPresent = true;
        }

        public boolean isRefPresent() {
            return refPresent;
        }

        public Boolean getAnonymous() {
            return anonymous;
        }

        public void setAnonymous(Boolean value) {
            anonymous = value;
            anonymousPresent = true;
        }

        public boolean isAnonymousPresent() {
            return anonymousPresent;
        }

        public Credentials getCredentials() {
            return credentials;
        }

        public void setCredentials(Credentials value) {
            credentials = value;
            credentialsPresent = true;
        }

        public boolean isCredentialsPresent() {
            return credentialsPresent;
        }

        public List<ValidationError> validate() {
            List<ValidationError> errors = new ArrayList<>();
            if (urlPresent && url == null) errors.add(new ValidationError("git.url", "Expected a repository URL."));
            if (url != null) {
                try {
                    if (url.trim().length() > 2048)
                        throw new IllegalArgumentException("Use an HTTPS Git URL of at most 2048 characters.");
                    HttpUtils.getGitOriginFromRepositoryUrl(url);
                } catch (IllegalArgumentException e) {
                    errors.add(new ValidationError("git.url", e.getMessage()));
                }
            }
            if (!validGitRef(ref)) errors.add(new ValidationError("git.ref",
                    "Use a branch or tag name, or leave empty for the default branch. Commit IDs are not supported."));
            if (anonymousPresent && anonymous == null)
                errors.add(new ValidationError("git.anonymous", "Expected boolean."));
            if (credentials != null) errors.addAll(credentials.validate());
            return errors;
        }

        /**
         * Accepts branch/tag names or an omitted default ref, excluding raw commit IDs and revision expressions.
         */
        private static boolean validGitRef(String value) {
            if (value == null || value.isBlank()) return true;
            String ref = value.trim();
            if (ref.length() > 255 || ref.equals("@") || ref.startsWith("-") || ref.startsWith("/")
                    || ref.endsWith("/") || ref.endsWith(".") || ref.contains("..") || ref.contains("@{")
                    || ref.contains("//") || ref.matches("(?i)[0-9a-f]{40}|[0-9a-f]{64}")
                    || ref.chars().anyMatch(c -> c <= 32 || c == 127 || "~^:?*[\\".indexOf(c) >= 0)) return false;
            for (String part : ref.split("/")) {
                if (part.startsWith(".") || part.endsWith(".lock")) return false;
            }
            return true;
        }

        /**
         * Only supplied settings are merged with the saved credentials by the service.
         */
        public ObjectNode credentialSettings() {
            var json = Json.newObject();
            if (anonymousPresent) json.put("anonymous", anonymous);
            if (credentialsPresent) {
                if (credentials == null) json.putNull("credentials");
                else {
                    var values = json.putObject("credentials");
                    if (credentials.isUsernamePresent()) values.put("username", credentials.getUsername());
                    if (credentials.isSecretPresent()) values.put(SECRET, credentials.getSecret());
                }
            }
            return json;
        }
    }

    /**
     * Supplies a Git username and a write-only password or access token.
     */
    public static class Credentials {

        @JsonDeserialize(using = StrictStringDeserializer.class)
        private String username;

        /**
         * Reports whether username was explicitly supplied, including null.
         */
        @JsonIgnore
        private boolean usernamePresent;

        @JsonDeserialize(using = StrictStringDeserializer.class)
        @JsonProperty(access = WRITE_ONLY)
        private String secret;

        /**
         * Reports whether secret was explicitly supplied, including null.
         */
        @JsonIgnore
        private boolean secretPresent;

        public String getUsername() {
            return username;
        }

        public void setUsername(String value) {
            username = value;
            usernamePresent = true;
        }

        public boolean isUsernamePresent() {
            return usernamePresent;
        }

        public String getSecret() {
            return secret;
        }

        public void setSecret(String value) {
            secret = value;
            secretPresent = true;
        }

        public boolean isSecretPresent() {
            return secretPresent;
        }

        public List<ValidationError> validate() {
            List<ValidationError> errors = new ArrayList<>();
            if (usernamePresent && username == null)
                errors.add(new ValidationError("git.credentials.username", "Expected string."));
            else if (username != null && (username.isEmpty() || username.length() > 255))
                errors.add(new ValidationError("git.credentials.username", "Invalid text length."));
            if (secretPresent && secret == null)
                errors.add(new ValidationError("git.credentials.secret", "Expected string."));
            else if (secret != null && secret.length() > 16384)
                errors.add(new ValidationError("git.credentials.secret", "Invalid text length."));
            return errors;
        }
    }

    /**
     * Specifies the study folder on the computer running JATOS.
     */
    public static class LocalFolder {

        @JsonDeserialize(using = StrictStringDeserializer.class)
        private String path;

        /**
         * Reports whether path was explicitly supplied, including null.
         */
        @JsonIgnore
        private boolean pathPresent;

        public String getPath() {
            return path;
        }

        public void setPath(String value) {
            path = value;
            pathPresent = true;
        }

        public boolean isPathPresent() {
            return pathPresent;
        }

        public List<ValidationError> validate() {
            List<ValidationError> errors = new ArrayList<>();
            if (pathPresent && path == null)
                errors.add(new ValidationError("localFolder.path", "Expected an absolute folder path."));
            if (path != null && !validFolderPath(path)) errors.add(new ValidationError("localFolder.path",
                    "Use an absolute folder path on the JATOS host, up to 4096 characters."));
            return errors;
        }

        /**
         * Checks absolute folder-path syntax without accessing the filesystem.
         */
        private static boolean validFolderPath(String path) {
            try {
                return path != null && !path.isBlank() && path.length() <= 4096 && Path.of(path).isAbsolute();
            } catch (IllegalArgumentException e) {
                return false;
            }
        }
    }

    /**
     * Combines saved study connections with the effective configuration and credential source.
     */
    public static class Response {
        public GitResponse git;
        public LocalFolderResponse localFolder;
        public boolean localFolderAllowed;
        public ObjectNode effectiveConfig;
        public String credentialSource;

        /**
         * Creates the API response from saved settings and resolved configuration.
         */
        public Response(GitResponse git, LocalFolderResponse localFolder, boolean localFolderAllowed, ObjectNode effectiveConfig, String credentialSource) {
            this.git = git;
            this.localFolder = localFolder;
            this.localFolderAllowed = localFolderAllowed;
            this.effectiveConfig = effectiveConfig;
            this.credentialSource = credentialSource;
        }
    }

    /**
     * Describes the saved repository, selected branch or tag, and authentication settings.
     */
    public static class GitResponse {
        public String url;
        public String ref;
        public boolean anonymous;
        public CredentialsResponse credentials;

        /**
         * Creates the Git response with credential metadata only.
         */
        public GitResponse(String url, String ref, boolean anonymous, CredentialsResponse credentials) {
            this.url = url;
            this.ref = ref;
            this.anonymous = anonymous;
            this.credentials = credentials;
        }
    }

    /**
     * Returns only the saved Git username, keeping the password or token private.
     */
    public static class CredentialsResponse {
        public String username;

        /**
         * Exposes the saved username without any secret material.
         */
        public CredentialsResponse(String username) {
            this.username = username;
        }
    }

    /**
     * Returns the saved path of the study's local folder.
     */
    public static class LocalFolderResponse {
        public String path;

        /**
         * Creates the local-folder response from its saved path.
         */
        public LocalFolderResponse(String path) {
            this.path = path;
        }
    }

}
