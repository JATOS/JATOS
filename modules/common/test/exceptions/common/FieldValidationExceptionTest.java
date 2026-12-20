package exceptions.common;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.Assert.assertEquals;

public class FieldValidationExceptionTest {

    @Test
    public void preservesMessagesAndFieldOrderWhenSerializingCollectionViews() throws Exception {
        var fields = new LinkedHashMap<String, List<String>>();
        var messages = new ArrayList<>(List.of("Required", "Invalid"));
        fields.put("title", messages.subList(0, 1));
        fields.put("description", messages.subList(1, 2));
        var error = new FieldValidationException("Invalid study", fields);

        var bytes = new ByteArrayOutputStream();
        try (var output = new ObjectOutputStream(bytes)) {
            output.writeObject(error);
        }
        try (var input = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            var restored = (FieldValidationException) input.readObject();
            assertEquals(fields, restored.getFieldErrors());
            assertEquals(List.of("title", "description"), List.copyOf(restored.getFieldErrors().keySet()));
        }
    }
}
