package exceptions.common;

import java.io.Serial;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Validation failure with field names and messages, never submitted values.
 */
public class FieldValidationException extends ValidationException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final LinkedHashMap<String, List<String>> fieldErrors = new LinkedHashMap<>();

    public FieldValidationException(String field, String message) {
        this(message, Map.of(field, List.of(message)));
    }

    public FieldValidationException(String message, Map<String, List<String>> fieldErrors) {
        super(message);
        fieldErrors.forEach((field, messages) -> this.fieldErrors.put(field, List.copyOf(messages)));
    }

    public Map<String, List<String>> getFieldErrors() {
        return fieldErrors;
    }
}
