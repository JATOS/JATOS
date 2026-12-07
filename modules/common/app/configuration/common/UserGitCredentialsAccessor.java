package configuration.common;

import com.fasterxml.jackson.annotation.JsonIgnoreType;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Objects;

/**
 * Typed accessor for user's Git credentials in the supplied configuration JSON.
 */
@JsonIgnoreType
public class UserGitCredentialsAccessor {

    private final ObjectNode configuration;

    public UserGitCredentialsAccessor(ObjectNode configuration) {
        this.configuration = Objects.requireNonNull(configuration);
    }

    /**
     * Returns the current credentials as an immutable snapshot, or null if none are stored.
     */
    public GitCredentials get() {
        return GitCredentials.from(configuration.path("git").path("credentials"));
    }

    /**
     * Replaces credentials in the supplied JSON; null removes them.
     */
    public void set(GitCredentials value) {
        var config = configuration;
        var git = config.withObject("/git");
        if (value == null) git.remove("credentials");
        else git.set("credentials", value.asJson());
    }

    /**
     * Removes credentials while preserving other configuration settings.
     */
    public void remove() {
        set(null);
    }
}
