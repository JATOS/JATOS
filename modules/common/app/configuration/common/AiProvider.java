package configuration.common;

import com.fasterxml.jackson.databind.JsonNode;
import exceptions.common.BadRequestException;
import exceptions.common.FieldValidationException;
import models.common.Study;
import models.common.User;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;

/**
 * Explicitly supported providers and their provider-specific properties.
 */
public enum AiProvider {

    OPENAI("openai", "OpenAI"),
    ANTHROPIC("anthropic", "Anthropic");

    public static final String SECRET = "secret";
    public static final String ENCRYPTED_SECRET = "encryptedSecret";

    private final String key;
    private final String displayName;

    AiProvider(String key, String displayName) {
        this.key = key;
        this.displayName = displayName;
    }

    /**
     * Usage metric name for this provider.
     */
    public String metric(String name) {
        return "ai." + key + ".proxy." + name;
    }

    public String displayName() {
        return displayName;
    }

    public String key() {
        return key;
    }

    /**
     * Context means a string identifying which provider and which study or user a credential belongs to. It is used
     * during encryption and decryption to bind the encrypted API key to that owner and provider. Decryption succeeds
     * only when the same context is supplied. Keep the context stable: existing encrypted credentials must remain
     * readable.
     */
    public String encryptionContext(Study study, User user) {
        return key + ":" + (study != null ? "study:" + study.getId() : "user:" + user.getUsername());
    }

    /**
     * Additional checks that cannot be expressed by the bundled configuration schema.
     */
    public void validate(JsonNode input) {
        String path = input.path("urlBasePath").asText();
        if (!path.matches("/[A-Za-z0-9_/-]*") || path.contains("//"))
            throw new FieldValidationException("config.ai." + key + ".proxy.urlBasePath",
                    "Use an absolute API path without query parameters or traversal.");
        if (this == ANTHROPIC) {
            try {
                LocalDate.parse(input.path("apiVersion").asText());
            } catch (DateTimeParseException e) {
                throw new FieldValidationException("config.ai.anthropic.proxy.apiVersion", "Use an API version in YYYY-MM-DD format.");
            }
        }
    }

    /**
     * Route parameters must name an explicitly supported provider.
     */
    public static AiProvider fromKey(String key) {
        for (AiProvider provider : values()) if (provider.key.equals(key)) return provider;
        throw new BadRequestException("Unsupported AI provider.");
    }
}
