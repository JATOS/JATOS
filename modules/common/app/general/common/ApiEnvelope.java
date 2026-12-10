package general.common;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import play.api.libs.json.JsValue;
import play.libs.Json;
import scala.Option;

import java.util.List;
import java.util.Map;

import static play.api.libs.json.Json.parse;

/**
 * Envelope/wrapper for API responses.
 *
 * This class standardizes the JSON shape returned by the API by always including the {@code apiVersion} and optionally
 * including either a successful payload ({@code message}/{@code data}) or an error description ({@code error}). It is
 * typically created via one of the static {@code wrap(...)} factory methods.
 *
 * Use {@link #asJsonNode()} to obtain a {@code JsonNode} representation of the envelope, or {@link #asJsValue()} to
 * obtain a Play {@code JsValue}.
 *
 * Note: An instance is intended to represent either a success response or an error response. If an {@link ErrorCode} is
 * present, the envelope is treated as an error regardless of any provided data.
 */
public class ApiEnvelope {

    public enum ErrorCode {
        VALIDATION_ERROR,
        INVALID_REQUEST,
        INVALID_JSON,
        INVALID_AUTH_METHOD,
        INVALID_API_TOKEN,
        NOT_FOUND,
        FILE_ALREADY_EXISTS,
        IMPORT_EXPORT_ERROR,
        AUTH_ERROR,
        NO_ACCESS,
        LDAP_ERROR,
        FORBIDDEN,
        CONFIG_ERROR,
        WRONG_CONTENT_TYPE,
        MISSING_FILE,
        IO_ERROR,
        STUDY_LOCKED,
        TOO_LARGE,
        CLIENT_ERROR,
        AI_PROXY_ERROR,
        UNSPECIFIED,
        UNEXPECTED_ERROR,
    }

    private final String apiVersion = Common.getJatosApiVersion();
    private String message;
    private JsonNode fieldErrors;
    private JsonNode data;
    private ErrorCode errorCode;

    public ApiEnvelope() {
    }

    public static ApiEnvelope wrap(Object obj) {
        ApiEnvelope env = new ApiEnvelope();
        env.data = Json.mapper().valueToTree(obj);
        return env;
    }

    public static ApiEnvelope wrap(JsonNode data) {
        ApiEnvelope env = new ApiEnvelope();
        env.data = data;
        return env;
    }

    public static ApiEnvelope wrap(String message) {
        ApiEnvelope env = new ApiEnvelope();
        env.message = message;
        return env;
    }

    public static ApiEnvelope wrap(String message, JsonNode data) {
        ApiEnvelope env = new ApiEnvelope();
        env.message = message;
        env.data = data;
        return env;
    }

    public static ApiEnvelope wrap(String message, ErrorCode errorCode) {
        ApiEnvelope env = new ApiEnvelope();
        env.message = message;
        env.errorCode = errorCode;
        return env;
    }

    public static ApiEnvelope wrap(String message, ErrorCode errorCode, Option<Map<String, List<String>>> fieldErrors) {
        ApiEnvelope env = new ApiEnvelope();
        env.message = message;
        env.errorCode = errorCode;
        if (fieldErrors.isDefined()) env.fieldErrors = Json.toJson(fieldErrors.get());
        return env;
    }

    public JsonNode asJsonNode() {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("apiVersion", apiVersion);
        if (errorCode == null) {
            if (message != null) node.put("message", message);
            if (data != null) node.set("data", data);
        } else {
            ObjectNode error = JsonNodeFactory.instance.objectNode();
            error.put("code", errorCode.name());
            if (message != null) error.put("message", message);
            if (fieldErrors != null) error.set("fields", fieldErrors);
            node.set("error", error);
        }
        return node;
    }

    public JsValue asJsValue() {
        return parse(asJsonNode().toString());
    }
}
