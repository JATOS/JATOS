package configuration.common;

import com.fasterxml.jackson.annotation.JsonIgnoreType;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Objects;

/**
 * Typed accessor for Study.configuration connections.git and connections.localFolder settings.
 */
@JsonIgnoreType
public class StudyConnectionsAccessor {

    private final ObjectNode configuration;

    public StudyConnectionsAccessor(ObjectNode configuration) {
        this.configuration = Objects.requireNonNull(configuration);
    }

    public ObjectNode getConfiguration() { return configuration; }

    public GitCredentials getGitCredentials() {
        return GitCredentials.from(configuration.path("connections").path("git").path("credentials"));
    }

    public void setGitCredentials(GitCredentials credentials) {
        var git = configuration.withObject("/connections/git");
        if (credentials == null) git.remove("credentials");
        else git.set("credentials", credentials.asJson());
    }

    public String getGitUrl() {
        return configuration.path("connections").path("git").path("url").asText(null);
    }

    public void setGitUrl(String value) {
        setConnectionProperty("git", "url", value);
    }

    public String getGitRef() {
        return configuration.path("connections").path("git").path("ref").asText(null);
    }

    public void setGitRef(String value) {
        setConnectionProperty("git", "ref", value);
    }

    public String getLocalFolderPath() {
        return configuration.path("connections").path("localFolder").path("path").asText(null);
    }

    public void setLocalFolderPath(String value) {
        setConnectionProperty("localFolder", "path", value);
    }

    public boolean isAnonymous() {
        return configuration.path("connections").path("git").path("anonymous").asBoolean(false);
    }

    public void setAnonymous(boolean value) {
        configuration.withObject("/connections/git").put("anonymous", value);
    }

    /**
     * Removes the complete Git connection, including credentials and anonymous access.
     */
    public void disconnectGit() {
        var connections = configuration.path("connections");
        if (connections.isObject()) {
            ((ObjectNode) connections).remove("git");
            if (connections.isEmpty()) configuration.remove("connections");
        }
    }

    /**
     * Updates one connection property without changing the other connection or credentials.
     */
    private void setConnectionProperty(String connection, String key, String value) {
        var config = configuration;
        var connections = config.withObject("/connections");
        var settings = connections.withObject("/" + connection);
        if (value == null || value.isBlank()) settings.remove(key);
        else settings.put(key, value);
        if (settings.isEmpty()) connections.remove(connection);
        if (connections.isEmpty()) config.remove("connections");
    }

}
