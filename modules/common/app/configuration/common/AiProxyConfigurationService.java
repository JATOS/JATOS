package configuration.common;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import exceptions.common.FieldValidationException;
import models.common.Study;
import models.common.User;
import play.libs.Json;
import utils.common.AiCredentialsEncryption;

import javax.inject.Inject;

/**
 * Prepares AI provider properties for storage and display, including validation and API key encryption.
 */
public class AiProxyConfigurationService {

    private final AiCredentialsEncryption encryption;

    @Inject
    public AiProxyConfigurationService(AiCredentialsEncryption encryption) {
        this.encryption = encryption;
    }

    // @formatter:off
    /**
     * Returns a copy of the configuration with this provider's properties replaced and its API key encrypted.
     * - The whole input is null: remove this provider’s configuration from the current study or user. This restores
     * inheritance.
     * - The configuration is supplied, but secret is missing or "": keep the API key already saved for this provider at
     * this same scope. This lets users change limits without re-entering their key.
     * - The configuration has allowed: true: it must contain a newly supplied key or retain one already saved at this
     * scope. It cannot borrow a key from the owner or global configuration.
     */
    // @formatter:on
    public ObjectNode update(ObjectNode config, JsonNode input, String scope, String context, AiProvider provider) {
        ObjectNode result = config.deepCopy();
        var accessor = new AiProxyConfigurationAccessor(result, provider);
        if (input == null || input.isNull()) {
            accessor.remove();
            return result;
        }

        ObjectNode wrapper = Json.newObject();
        new AiProxyConfigurationAccessor(wrapper, provider).set(input);
        ConfigurationService.validate(wrapper, scope);
        provider.validate(input);
        ObjectNode stored = input.deepCopy();
        String secret = stored.path(AiProvider.SECRET).asText("");
        stored.remove(AiProvider.SECRET);
        if (!secret.isEmpty()) {
            stored.put(AiProvider.ENCRYPTED_SECRET, encryption.encrypt(secret, context));
        } else if (new AiProxyConfigurationAccessor(config, provider).get().has(AiProvider.ENCRYPTED_SECRET)) {
            stored.set(AiProvider.ENCRYPTED_SECRET, new AiProxyConfigurationAccessor(config, provider).get().path(AiProvider.ENCRYPTED_SECRET));
        }
        if (stored.path("allowed").asBoolean() && !stored.has(AiProvider.ENCRYPTED_SECRET))
            throw new FieldValidationException("config.ai." + provider.key() + ".proxy." + AiProvider.SECRET,
                    "API key missing");
        accessor.set(stored);
        return result;
    }

    /**
     * Returns this scope's properties without secrets, plus key presence and the selected configuration source.
     * The caller selects the scope: pass a study for its local properties, or null for the user's local properties.
     * When a study is provided, user must be its owner so inherited properties can be identified.
     */
    public ObjectNode status(Study study, User user, AiProvider provider) {
        ObjectNode config = study == null ? user.getConfiguration() : study.getConfiguration();
        ObjectNode result = Json.newObject();
        JsonNode localProperties = new AiProxyConfigurationAccessor(config, provider).get();
        result.put("configured", !localProperties.isMissingNode());
        result.put("hasSecret", localProperties.has(AiProvider.ENCRYPTED_SECRET));
        result.set("properties", new AiProxyConfigurationAccessor(ConfigurationService.publicView(config), provider).get());
        result.put("source", source(study, user, provider));
        return result;
    }

    /**
     * Returns the first configured scope (study, owner/user, global), or "none" if that scope has no API key. Checks
     * key presence without decrypting it; an existing block always stops inheritance.
     */
    private String source(Study study, User user, AiProvider provider) {
        if (study != null) {
            JsonNode properties = new AiProxyConfigurationAccessor(study.getConfiguration(), provider).get();
            if (!properties.isMissingNode())
                return properties.path(AiProvider.ENCRYPTED_SECRET).asText("").isBlank() ? "none" : "study";
        }
        JsonNode properties = new AiProxyConfigurationAccessor(user.getConfiguration(), provider).get();
        if (!properties.isMissingNode())
            return properties.path(AiProvider.ENCRYPTED_SECRET).asText("").isBlank()
                    ? "none"
                    : study == null ? "user" : "owner";
        String secret = AiProxyConfigurationResolver.globalConfiguration(provider).secret();
        return secret == null || secret.isBlank() ? "none" : "global";
    }

}
