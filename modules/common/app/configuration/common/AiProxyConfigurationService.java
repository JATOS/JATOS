package configuration.common;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import exceptions.common.FieldValidationException;
import models.common.Study;
import models.common.User;
import play.libs.Json;
import utils.common.AiCredentialsEncryption;

import javax.inject.Inject;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;

/**
 * Prepares AI provider properties for storage and display, including validation and API key encryption.
 */
public class AiProxyConfigurationService {

    private final AiCredentialsEncryption encryption;

    @Inject
    public AiProxyConfigurationService(AiCredentialsEncryption encryption) {
        this.encryption = encryption;
    }

    /**
     * Returns the supported provider named in a request containing exactly one provider.
     */
    private AiProvider selectProvider(JsonNode input) {
        if (input == null || !input.isObject() || input.size() != 1)
            throw new FieldValidationException("config.ai", "Specify exactly one AI provider");
        return AiProvider.fromKey(input.fieldNames().next());
    }

    /**
     * Returns the status of every supported provider at the requested study or user scope.
     */
    public ObjectNode status(Study study, User user) {
        ObjectNode result = Json.newObject();
        for (AiProvider provider : AiProvider.values())
            result.set(provider.key(), status(study, user, provider));
        return result;
    }

    // @formatter:off
    /**
     * Accepts exactly one provider keyed by name and returns a copy with its properties replaced and API key encrypted.
     * Pass a study for study configuration, or null for user configuration; the encryption context is derived here.
     * - The provider value is null (e.g. {"openai": null}): remove this provider’s configuration from the current
     * study or user. This restores inheritance.
     * - The configuration is supplied, but secret is missing or "": keep the API key already saved for this provider at
     * this same scope. This lets users change limits without re-entering their key.
     * - The configuration has allowed: true: it must contain a newly supplied key or retain one already saved at this
     * scope. It cannot borrow a key from the owner or global configuration.
     */
    // @formatter:on
    public ObjectNode update(ObjectNode config, JsonNode input, Study study, User user) {
        AiProvider provider = selectProvider(input);
        JsonNode properties = input.get(provider.key());
        ObjectNode result = config.deepCopy();
        var accessor = AiProxyConfigurationAccessor.of(result, provider);
        if (properties.isNull()) {
            accessor.remove();
            return result;
        }

        ObjectNode wrapper = Json.newObject();
        AiProxyConfigurationAccessor.of(wrapper, provider).set(properties);
        String scope = study == null ? "user" : "study";
        ConfigurationService.validate(wrapper, scope);
        validate(properties, provider);
        ObjectNode stored = properties.deepCopy();
        String secret = stored.path(AiProvider.SECRET).asText("");
        stored.remove(AiProvider.SECRET);
        if (!secret.isEmpty()) {
            stored.put(AiProvider.ENCRYPTED_SECRET, encryption.encrypt(secret, encryptionContext(study, user, provider)));
        } else if (AiProxyConfigurationAccessor.of(config, provider).get().has(AiProvider.ENCRYPTED_SECRET)) {
            stored.set(AiProvider.ENCRYPTED_SECRET, AiProxyConfigurationAccessor.of(config, provider).get().path(AiProvider.ENCRYPTED_SECRET));
        }
        if (stored.path("allowed").asBoolean() && !stored.has(AiProvider.ENCRYPTED_SECRET))
            throw new FieldValidationException("config.ai." + provider.key() + ".proxy." + AiProvider.SECRET,
                    "API key missing");
        accessor.set(stored);
        return result;
    }

    /**
     * Context means a string identifying which provider and which study or user a credential belongs to. It is used
     * during encryption and decryption to bind the encrypted API key to that owner and provider. Decryption succeeds
     * only when the same context is supplied. Keep the context stable: existing encrypted credentials must remain
     * readable.
     */
    public static String encryptionContext(Study study, User user, AiProvider provider) {
        return provider.key() + ":" + (study != null ? "study:" + study.getId() : "user:" + user.getUsername());
    }

    /**
     * Additional checks that cannot be expressed by the bundled configuration schema.
     */
    static void validate(JsonNode input, AiProvider provider) {
        String path = input.path("urlBasePath").asText();
        if (!path.startsWith("/") || !provider.isValidEndpointPath(path))
            throw new FieldValidationException("config.ai." + provider.key() + ".proxy.urlBasePath",
                    "Use an absolute API path without query parameters or traversal.");
        if (provider == AiProvider.ANTHROPIC) {
            try {
                LocalDate.parse(input.path("apiVersion").asText());
            } catch (DateTimeParseException e) {
                throw new FieldValidationException("config.ai.anthropic.proxy.apiVersion", "Use an API version in YYYY-MM-DD format.");
            }
        }
    }

    /**
     * Returns this scope's properties without secrets, plus key presence and the selected configuration source. The
     * caller selects the scope: pass a study for its local properties, or null for the user's local properties. When a
     * study is provided, user must be its owner so inherited properties can be identified.
     */
    public ObjectNode status(Study study, User user, AiProvider provider) {
        ObjectNode config = study == null ? user.getConfiguration() : study.getConfiguration();
        ObjectNode result = Json.newObject();
        JsonNode localProperties = AiProxyConfigurationAccessor.of(config, provider).get();
        result.put("configured", !localProperties.isMissingNode());
        result.put("hasSecret", localProperties.has(AiProvider.ENCRYPTED_SECRET));
        result.set("properties", AiProxyConfigurationAccessor.of(ConfigurationService.publicView(config), provider).get());
        result.put("source", source(study, user, provider));
        return result;
    }

    /**
     * Returns the first configured scope (study, owner/user, global), or "none" if that scope has no API key. Checks
     * key presence without decrypting it; an existing block always stops inheritance.
     */
    private String source(Study study, User user, AiProvider provider) {
        if (study != null) {
            JsonNode properties = AiProxyConfigurationAccessor.of(study.getConfiguration(), provider).get();
            if (!properties.isMissingNode())
                return properties.path(AiProvider.ENCRYPTED_SECRET).asText("").isBlank() ? "none" : "study";
        }
        JsonNode properties = AiProxyConfigurationAccessor.of(user.getConfiguration(), provider).get();
        if (!properties.isMissingNode())
            return properties.path(AiProvider.ENCRYPTED_SECRET).asText("").isBlank()
                    ? "none"
                    : study == null ? "user" : "owner";
        String secret = AiProxyConfigurationResolver.globalConfiguration(provider).secret();
        return secret == null || secret.isBlank() ? "none" : "global";
    }

}
