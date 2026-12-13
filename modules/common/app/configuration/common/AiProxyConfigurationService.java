package configuration.common;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import exceptions.common.FieldValidationException;
import general.common.Common;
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
     * - For providers requiring credentials, allowed: true must have a new key or retain one saved at this scope.
     * It cannot borrow a key from the owner or global configuration.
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
        ObjectNode stored = properties.deepCopy();
        String secret = stored.path(AiProvider.SECRET).asText("");
        stored.remove(AiProvider.SECRET);
        if (!secret.isEmpty()) {
            stored.put(AiProvider.ENCRYPTED_SECRET,
                    encryption.encrypt(secret, encryptionContext(study, user, provider)));
        } else if (AiProxyConfigurationAccessor.of(config, provider).get().has(AiProvider.ENCRYPTED_SECRET)) {
            stored.set(AiProvider.ENCRYPTED_SECRET,
                    AiProxyConfigurationAccessor.of(config, provider).get().path(AiProvider.ENCRYPTED_SECRET));
        }
        boolean apiKeyMissing = stored.path("allowed").asBoolean() && !stored.has(AiProvider.ENCRYPTED_SECRET);
        if (provider != AiProvider.OPENAI_COMPATIBLE && apiKeyMissing)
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
        // Disabled overrides need only allowed:false; supplied properties are still validated.
        if (input.path("allowed").asBoolean()) {
            for (String property : new String[]{"allowedPaths", "callLimit", "timeoutSeconds"}) {
                if (!input.has(property))
                    throw new FieldValidationException("config.ai." + provider.key() + ".proxy." + property, "Required setting.");
            }
            if (provider == AiProvider.ANTHROPIC && !input.has("apiVersion"))
                throw new FieldValidationException("config.ai.anthropic.proxy.apiVersion", "Required setting.");
        }
        for (JsonNode path : input.path("allowedPaths")) {
            if (!provider.isValidAllowedPath(path.asText()))
                throw new FieldValidationException("config.ai." + provider.key() + ".proxy.allowedPaths",
                        "Use absolute API paths with single * wildcards. URLs, **, regex syntax and traversal are not allowed.");
        }
        if (provider == AiProvider.ANTHROPIC && input.has("apiVersion")) {
            try {
                LocalDate.parse(input.path("apiVersion").asText());
            } catch (DateTimeParseException e) {
                throw new FieldValidationException("config.ai.anthropic.proxy.apiVersion", "Use an API version in YYYY-MM-DD format.");
            }
        }
    }

    /**
     * Returns this scope's properties without secrets, plus key presence, the selected source, and non-secret inherited
     * properties. The caller selects the scope: pass a study for its local properties, or null for the user's local
     * properties. When a study is provided, user must be its owner so inherited properties can be identified.
     */
    public ObjectNode status(Study study, User user, AiProvider provider) {
        ObjectNode config = study == null ? user.getConfiguration() : study.getConfiguration();
        ObjectNode result = Json.newObject();
        JsonNode localProperties = AiProxyConfigurationAccessor.of(config, provider).get();
        result.put("configured", !localProperties.isMissingNode());
        result.put("hasSecret", localProperties.has(AiProvider.ENCRYPTED_SECRET));
        result.set("properties", AiProxyConfigurationAccessor.of(ConfigurationService.publicView(config), provider).get());
        result.put("source", source(study, user, provider));
        JsonNode ownerProperties = AiProxyConfigurationAccessor.of(ConfigurationService.publicView(user.getConfiguration()), provider).get();
        boolean inheritsOwner = study != null && !ownerProperties.isMissingNode();
        result.put("inheritedSource", inheritsOwner ? "owner" : "global");
        result.set("inheritedProperties", inheritsOwner ? ownerProperties : globalProperties(provider));
        return result;
    }

    /**
     * Returns only public server properties; never serialize the runtime configuration containing its key.
     */
    private ObjectNode globalProperties(AiProvider provider) {
        var config = AiProxyConfigurationResolver.globalConfiguration(provider);
        ObjectNode properties = Json.newObject();
        properties.put("allowed", config.allowed());
        properties.set("allowedPaths", Json.toJson(config.allowedPaths()));
        properties.put("callLimit", config.callLimit());
        if (config.timeout() != null) properties.put("timeoutSeconds", config.timeout().toSeconds());
        if (provider == AiProvider.ANTHROPIC) {
            properties.put("apiVersion", config.apiVersion());
            properties.put("workspaceId", config.workspaceId());
        }
        if (provider == AiProvider.OPENAI) {
            properties.put("organizationId", config.organizationId());
            properties.put("projectId", config.projectId());
        }
        return properties;
    }

    // @formatter:off
    /**
     * Returns the selected scope, or "none" if its key is missing. The OpenAI-compatible server needs a global server
     * address instead of a key. An existing block always stops inheritance.
     * - study: the study's own configuration.
     * - user: the user's own configuration when viewing user-level properties.
     * - owner: the study owner's user configuration inherited by the study.
     * - global: the server configuration used as fallback.
     * - none: the selected configuration lacks a key, or the OpenAI-compatible server address is missing.
     */
    // @formatter:on
    private String source(Study study, User user, AiProvider provider) {
        // The OpenAI-compatible server cannot be used until an administrator configures its destination.
        if (provider == AiProvider.OPENAI_COMPATIBLE && (Common.getOpenAiCompatibleProxyServerUrl() == null
                || Common.getOpenAiCompatibleProxyServerUrl().isBlank())) return "none";
        if (study != null) {
            JsonNode properties = AiProxyConfigurationAccessor.of(study.getConfiguration(), provider).get();
            if (!properties.isMissingNode())
                return provider != AiProvider.OPENAI_COMPATIBLE
                        && properties.path(AiProvider.ENCRYPTED_SECRET).asText("").isBlank() ? "none" : "study";
        }
        JsonNode properties = AiProxyConfigurationAccessor.of(user.getConfiguration(), provider).get();
        if (!properties.isMissingNode())
            return provider != AiProvider.OPENAI_COMPATIBLE
                    && properties.path(AiProvider.ENCRYPTED_SECRET).asText("").isBlank()
                    ? "none"
                    : study == null ? "user" : "owner";
        if (provider == AiProvider.OPENAI_COMPATIBLE) return "global";
        String secret = AiProxyConfigurationResolver.globalConfiguration(provider).secret();
        return secret == null || secret.isBlank() ? "none" : "global";
    }

}
