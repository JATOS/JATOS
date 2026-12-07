package configuration.common;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import play.libs.Json;

/**
 * Immutable Git HTTPS credential data; ownership is supplied by the calling service. Never serialize these credentials.
 * Encryption binds the secret to its owner, username and origin, so credential changes create a replacement record.
 *
 * @param origin          HTTPS origin allowed to receive these credentials, without a repository path
 * @param encryptedSecret versioned encrypted payload including nonce and authentication tag; never plaintext
 */
@JsonIgnoreType
public record GitCredentials(String username,
                             String origin,
                             @JsonIgnore String encryptedSecret) {

    public ObjectNode asJson() {
        return Json.newObject()
                .put("origin", origin)
                .put("username", username)
                .put("encryptedSecret", encryptedSecret);
    }

    /**
     * Reads an immutable credential snapshot from JSON. Returns null if the node is missing; does not validate or
     * decrypt the credentials.
     */
    public static GitCredentials from(JsonNode node) {
        if (node.isMissingNode()) return null;
        return new GitCredentials(
                node.path("username").asText(),
                node.path("origin").asText(),
                node.path("encryptedSecret").asText());
    }

    /**
     * Prevents the generated record representation from exposing stored secrets.
     */
    @Override
    public String toString() {
        return "GitCredentials[redacted]";
    }
}
