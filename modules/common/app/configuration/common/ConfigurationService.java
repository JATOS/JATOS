package configuration.common;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import exceptions.common.FieldValidationException;
import general.common.Common;
import models.common.Study;
import play.libs.Json;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Handles configuration stored as JSON in database entities such as User and Study. Bundled YAML schemas define the
 * allowed properties for each scope and are used to validate configuration. Also resolves inherited properties and
 * prepares configuration for API responses and exports.
 *
 * The YAML schemas use a subset of the JSON Schema standard: {@code type} defines the value type, {@code properties}
 * defines object fields, {@code required} lists mandatory fields, {@code minLength}/{@code maxLength} constrain string
 * lengths, and {@code $ref} references another bundled schema. Numeric bounds use {@code minimum}/{@code maximum}.
 * Arrays use {@code items} and {@code minItems}.
 *
 * Custom behavior: unknown fields are always rejected, regardless of {@code additionalProperties}; strings other than
 * secrets must be nonblank and contain no control characters; integers must fit in a Java {@code int}; string lengths
 * count UTF-16 code units via {@code String.length()}. References support only bundled schema filenames. This is not a
 * complete JSON Schema validator; other keywords, including metadata, are ignored.
 */
public final class ConfigurationService {

    private static final List<String> SCHEMA_NAMES = List.of("study", "user", "git-credentials", "openai", "anthropic",
            "gemini", "mistral", "openaiCompatible");
    private static final Map<String, JsonNode> SCHEMAS = loadSchemas();
    private static final List<String> SUPPORTED_SCOPES = List.of("study", "user");
    private static final String SCHEMA_DIR = "db-config-schemas";
    private static final String SCHEMA_SUFFIX = ".schema.yaml";

    /**
     * Prevents instantiation of this utility class.
     */
    private ConfigurationService() {
    }

    /**
     * Loads the scope schemas and their shared Git credentials schema from the classpath once during class
     * initialization.
     */
    private static Map<String, JsonNode> loadSchemas() {
        var mapper = new YAMLMapper();
        var schemas = new HashMap<String, JsonNode>();
        for (String name : SCHEMA_NAMES) {
            String filename = name + SCHEMA_SUFFIX;
            try (var input = ConfigurationService.class.getResourceAsStream("/" + SCHEMA_DIR + "/" + filename)) {
                if (input == null) throw new IllegalStateException("Configuration schema is missing: " + filename);
                JsonNode schema = mapper.readTree(input);
                if (schema == null || !schema.isObject())
                    throw new IllegalStateException("Configuration schema must be an object: " + filename);
                schemas.put(name, schema);
            } catch (IOException e) {
                throw new IllegalStateException("Cannot read configuration schema: " + filename, e);
            }
        }
        return Map.copyOf(schemas);
    }

    /**
     * Parses stored configuration, returning an empty object when no document exists.
     */
    public static ObjectNode parse(String text) {
        if (text == null) return Json.newObject();
        JsonNode node = Json.parse(text);
        if (!node.isObject()) throw new IllegalStateException("Stored configuration must be an object.");
        return (ObjectNode) node;
    }

    /**
     * Validates overrides against the bundled schema for the user or study scope.
     */
    public static void validate(JsonNode config, String scope) {
        if (!SUPPORTED_SCOPES.contains(scope))
            throw new IllegalArgumentException("Unknown configuration scope");
        validateNode(config, SCHEMAS.get(scope), "config");
        for (AiProvider provider : AiProvider.values()) {
            JsonNode properties = config.path("ai").path(provider.key()).path("proxy");
            if (!properties.isMissingNode()) AiProxyConfigurationService.validate(properties, provider);
        }
    }

    /**
     * Evaluates the deliberately small JSON Schema vocabulary used by the bundled configuration schemas.
     */
    private static void validateNode(JsonNode value, JsonNode schema, String path) {
        // Validate referenced schemas
        if (schema.has("$ref")) {
            String reference = schema.path("$ref").asText();
            for (String name : SCHEMA_NAMES) {
                if (reference.equals(name + SCHEMA_SUFFIX)) {
                    validateNode(value, SCHEMAS.get(name), path);
                    return;
                }
            }
            throw new IllegalStateException("Unsupported configuration schema reference");
        }

        String type = schema.path("type").asText();
        boolean valid = value != null && switch (type) {
            case "object" -> value.isObject();
            case "array" -> value.isArray();
            case "string" -> value.isTextual();
            case "integer" -> value.isIntegralNumber() && value.canConvertToInt();
            case "boolean" -> value.isBoolean();
            default -> throw new IllegalStateException("Unsupported configuration schema type");
        };
        if (!valid) fail(path, "Expected " + type + ".");

        if (value.isObject()) {
            value.fields().forEachRemaining(field -> {
                JsonNode child = schema.path("properties").get(field.getKey());
                if (child == null) fail(path + "." + field.getKey(), "Unknown configuration setting.");
                validateNode(field.getValue(), child, path + "." + field.getKey());
            });
            for (JsonNode required : schema.path("required"))
                if (!value.has(required.asText())) fail(path + "." + required.asText(), "Required setting.");
        }

        if (value.isArray()) {
            if (value.size() < schema.path("minItems").asInt(0)) fail(path, "Specify at least one path.");
            // Report item errors on the list field so the modal can display them below its input.
            for (JsonNode item : value) validateNode(item, schema.path("items"), path);
        }

        if (value.isTextual()) {
            int length = value.textValue().length();
            if (length < schema.path("minLength").asInt(0) || length > schema.path("maxLength").asInt(Integer.MAX_VALUE))
                fail(path, "Invalid text length.");
            if (!path.endsWith(".secret") && (value.textValue().isBlank() || value.textValue().chars().anyMatch(Character::isISOControl)))
                fail(path, "Use nonblank text without control characters.");
        }

        if (value.isIntegralNumber() && (value.longValue() < schema.path("minimum").asLong(Long.MIN_VALUE)
                || value.longValue() > schema.path("maximum").asLong(Long.MAX_VALUE)))
            fail(path, "Value is outside the allowed range.");
    }

    /**
     * Reports a validation error for the specified configuration field.
     */
    private static void fail(String path, String message) {
        throw new FieldValidationException(path, message);
    }

    /**
     * Copies configuration for API responses, removing plaintext and encrypted secrets.
     */
    public static ObjectNode publicView(ObjectNode stored) {
        ObjectNode result = stored.deepCopy();
        // User credentials and study connection credentials have different storage paths.
        for (String pointer : List.of("/git/credentials", "/connections/git/credentials")) {
            if (result.at(pointer).isObject())
                ((ObjectNode) result.at(pointer)).remove(List.of(GitCredentials.SECRET, GitCredentials.ENCRYPTED_SECRET));
        }
        for (AiProvider provider : AiProvider.values()) {
            JsonNode properties = AiProxyConfigurationAccessor.of(result, provider).get();
            if (properties instanceof ObjectNode object)
                object.remove(List.of(AiProvider.SECRET, AiProvider.ENCRYPTED_SECRET));
        }
        return result;
    }

    /**
     * Copies exportable overrides, excluding installation-local credentials and anonymous access.
     */
    public static ObjectNode forExport(ObjectNode stored) {
        ObjectNode result = stored.deepCopy();
        // Connection locations, credentials, and access mode belong to this installation.
        result.remove(List.of("connections", "ai"));
        return result;
    }

    /**
     * Validates archive configuration, rejecting installation-local properties.
     */
    public static void validateImport(JsonNode value) {
        validate(value, "study");
        if (value.has("connections") || value.has("ai"))
            throw new FieldValidationException("config",
                    "Study archives cannot contain connection locations, credentials, access mode or AI proxy properties.");
    }

    public record Value(JsonNode value, String source) {}

    /**
     * Returns effective nonsecret Git properties (the values JATOS will actually use after resolving inheritance) and
     * their sources for display.
     */
    public static ObjectNode effective(Study study) {
        ObjectNode result = Json.newObject();
        result.set("timeout", Json.toJson(new Value(Json.toJson(Common.getStudyConnectionsGitTimeout() == null ? 120 : Common.getStudyConnectionsGitTimeout().getSeconds()), "global")));
        result.set("name", Json.toJson(new Value(Json.toJson(Common.getStudyConnectionsGitIdentityName()), "global")));
        result.set("email", Json.toJson(new Value(Json.toJson(Common.getStudyConnectionsGitIdentityEmail()), "global")));
        result.set("useUserDetails", Json.toJson(new Value(Json.toJson(Common.isStudyConnectionsGitIdentityUseUserDetails()), "global")));
        if (study != null)
            result.set("anonymous", Json.toJson(new Value(Json.toJson(new StudyConnectionsAccessor(study.getConfiguration()).isAnonymous()), "study")));
        return result;
    }
}
