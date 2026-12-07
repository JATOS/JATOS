package services.gui.importexport;

import exceptions.common.FieldValidationException;
import exceptions.common.JatosException;
import json.common.DefaultJson;
import models.common.Study;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import play.libs.Json;

import java.nio.file.Files;

import static org.junit.Assert.*;

public class StudyDeserializerTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();
    private final DefaultJson mapper = new DefaultJson();
    private final StudyDeserializer deserializer = new StudyDeserializer(mapper);

    private Study read(String data) throws Exception {
        var file = temporaryFolder.newFile().toPath();
        Files.writeString(file, "{\"version\":3,\"data\":" + data + "}");
        return deserializer.deserialize(file);
    }

    @Test
    public void distinguishesMissingAndEmptyConfiguration() throws Exception {
        assertFalse(read("{}").hasConfiguration());
        Study study = read("{\"config\":{}}");
        assertTrue(study.hasConfiguration());
        assertTrue(study.getConfiguration().isEmpty());
    }

    @Test
    public void rejectsLocalAndInvalidConfiguration() {
        for (String config : new String[]{"null", "[]", "{\"unknown\":true}",
                "{\"connections\":{\"git\":{\"url\":\"https://example.org/repo.git\"}}}",
                "{\"connections\":{\"git\":{\"anonymous\":true}}}",
                "{\"connections\":{\"git\":{\"credentials\":{\"origin\":\"https://example.org\",\"username\":\"git\",\"secret\":\"token\"}}}}"}) {
            Throwable error = assertThrows(JatosException.class, () -> read("{\"config\":" + config + "}"));
            while (error.getCause() != null) error = error.getCause();
            assertTrue(error instanceof FieldValidationException);
        }
    }

    @Test
    public void exportedConfigurationRoundTripsWithoutLocalSettings() throws Exception {
        Study study = new Study();
        study.setConfiguration(Json.parse("""
                {"connections":{"localFolder":{"path":"/private/studies"},
                  "git":{"anonymous":true,"credentials":{"encryptedSecret":"private-ciphertext"}}}}
                """));
        var exported = mapper.asJsonForIO(study);
        assertEquals(Json.newObject(), exported.get("config"));
        assertFalse(exported.toString().contains("private"));
        Study imported = read(exported.toString());
        assertTrue(imported.hasConfiguration());
        assertTrue(imported.getConfiguration().isEmpty());
        assertTrue(study.getConfiguration().has("connections"));
        assertFalse(mapper.asJsonForApi(study).has("config"));
        assertFalse(mapper.asJsonForPublix(study).contains("\"config\""));
    }
}
