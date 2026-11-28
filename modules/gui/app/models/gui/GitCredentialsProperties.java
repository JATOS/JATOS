package models.gui;

import com.fasterxml.jackson.annotation.JsonProperty;

import static com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY;

/**
 * User credentials settings. Stored secrets are never returned to the client.
 */
public class GitCredentialsProperties {

    /**
     * HTTPS origin to which these credentials may be sent.
     */
    private String origin;

    /**
     * Git authentication username.
     */
    private String username;

    /**
     * New password/token; empty or omitted preserves the existing secret.
     */
    @JsonProperty(access = WRITE_ONLY)
    private String secret;

    /**
     * Explicitly remove the stored credentials when saving settings.
     */
    @JsonProperty(access = WRITE_ONLY)
    private boolean removeCredentials;

    public String getOrigin() {
        return origin;
    }

    public void setOrigin(String origin) {
        this.origin = origin;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getSecret() {
        return secret;
    }

    public void setSecret(String secret) {
        this.secret = secret;
    }

    public boolean isRemoveCredentials() {
        return removeCredentials;
    }

    public void setRemoveCredentials(boolean removeCredentials) {
        this.removeCredentials = removeCredentials;
    }
}
