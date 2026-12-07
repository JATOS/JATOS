package configuration.common;

import com.fasterxml.jackson.databind.JsonNode;
import exceptions.common.FieldValidationException;
import json.common.DefaultJson;
import models.common.Study;
import models.common.User;
import org.junit.Test;
import play.libs.Json;

import static org.junit.Assert.*;

public class ConfigurationServiceTest {

    private static JsonNode scopeConfig(JsonNode value, String scope) {
        return scope.equals("study") && value.isObject() ? Json.newObject().set("connections", value) : value;
    }

    @Test
    public void schemasRejectUnknownKeysTypesNullAndGlobalOnlySettings() {
        for (String scope : new String[]{"user", "study"}) {
            ConfigurationService.validate(scopeConfig(Json.parse("{\"git\":{}}"), scope), scope);
            for (String invalid : new String[]{"null", "[]", "{\"unknown\":1}", "{\"git\":null}",
                    "{\"git\":{\"timeout\":30}}", "{\"git\":{\"identity\":{\"name\":\"Lab\"}}}", "{\"git\":{\"timeout\":1.5}}", "{\"git\":{\"timeout\":\"30\"}}",
                    "{\"git\":{\"anonymous\":\"false\"}}", "{\"git\":{\"credentials\":{\"origin\":\"https://example.org\",\"username\":\"git\",\"encryptedSecret\":\"injected\"}}}"})
                assertThrows(FieldValidationException.class, () -> ConfigurationService.validate(scopeConfig(Json.parse(invalid), scope), scope));
        }
    }

    @Test
    public void connectionLocationsAreStudyOnlyAndNeverPortable() {
        var config = Json.parse("{\"connections\":{\"git\":{\"url\":\"https://example.org/repo.git\",\"ref\":\"main\"},\"localFolder\":{\"path\":\"/private/studies\"}}}");
        ConfigurationService.validate(config, "study");
        assertThrows(FieldValidationException.class, () -> ConfigurationService.validate(config, "user"));
        Study study = new Study();
        study.setConfiguration(config);
        assertEquals("main", new StudyConnectionsAccessor(study.getConfiguration()).getGitRef());
        assertFalse(ConfigurationService.forExport(study.getConfiguration()).has("connections"));
        assertFalse(new DefaultJson().asJsonForIO(study).toString().contains("/private/studies"));
        assertThrows(RuntimeException.class, () -> ConfigurationService.validateImport(config));
    }

    @Test
    public void importSetterValidatesBeforeChangingConfiguration() {
        Study study = new Study();
        var original = Json.parse("{\"connections\":{\"git\":{\"anonymous\":true}}}");
        study.setConfiguration(original);
        assertThrows(FieldValidationException.class, () -> study.setConfigFromImport(original));
        assertEquals(original, study.getConfiguration());
        study.setConfigFromImport(Json.newObject());
        assertTrue(study.getConfiguration().isEmpty());
        assertThrows(RuntimeException.class, () -> new DefaultJson().jsonNodeAsObj(
                Json.newObject().set("config", original), Study.class));
    }

    @Test
    public void anonymousAccessIsStudyOnlyAndDefaultsToFalse() {
        User owner = new User("owner", "Owner", "owner@example.org");
        Study study = new Study();
        var anonymous = Json.parse("{\"connections\":{\"git\":{\"anonymous\":true}}}");
        ConfigurationService.validate(anonymous, "study");
        assertThrows(FieldValidationException.class, () -> ConfigurationService.validate(anonymous, "user"));
        assertThrows(FieldValidationException.class, () -> ConfigurationService.validate(
                Json.parse("{\"git\":{\"anonymous\":false}}"), "user"));
        owner.setConfiguration(Json.parse("{\"git\":{\"anonymous\":true}}")); // Ignore unsupported user settings.
        assertFalse(ConfigurationService.effective(null, owner).has("anonymous"));
        assertFalse(ConfigurationService.effective(study, owner).path("anonymous").path("value").asBoolean());
        study.setConfiguration(anonymous);
        assertTrue(ConfigurationService.effective(study, owner).path("anonymous").path("value").asBoolean());
        assertEquals("study", ConfigurationService.effective(study, owner).path("anonymous").path("source").asText());
    }

    @Test
    public void exportsOnlyPortableOverridesAndRejectsCredentialImports() {
        Study study = new Study();
        study.setConfiguration(Json.parse("{\"connections\":{\"git\":{\"timeout\":15,\"anonymous\":true,\"credentials\":{\"encryptedSecret\":\"cipher\"}}}}"));
        DefaultJson mapper = new DefaultJson();
        var exportJson = mapper.asJsonForIO(study);
        assertEquals(Json.newObject(), exportJson.get("config"));
        assertFalse(exportJson.has("configForExport"));
        String exported = exportJson.toString();
        assertFalse(exported.contains("cipher"));
        assertFalse(exported.contains("anonymous"));
        assertFalse(exported.contains("timeout"));
        assertFalse(mapper.asJsonForPublix(study).contains("timeout"));
        assertThrows(RuntimeException.class, () -> ConfigurationService.validateImport(Json.parse("{\"connections\":{\"git\":{\"anonymous\":true}}}")));
        assertThrows(FieldValidationException.class, () -> ConfigurationService.validateImport(Json.parse("{\"connections\":{\"git\":{\"timeout\":15}}}")));
        ConfigurationService.validateImport(Json.newObject());
        assertTrue(study.getConfiguration().has("connections"));
    }
}
