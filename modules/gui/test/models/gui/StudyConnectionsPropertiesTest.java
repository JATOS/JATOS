package models.gui;

import exceptions.common.FieldValidationException;
import org.junit.Test;
import play.libs.Json;

import static org.junit.Assert.*;

public class StudyConnectionsPropertiesTest {

    private final json.common.StrictJson strictJson = new json.common.StrictJson(new json.common.DefaultJson().mapper());

    private StudyConnectionsProperties read(com.fasterxml.jackson.databind.JsonNode json) {
        var props = strictJson.readFromJson(json, StudyConnectionsProperties.class);
        var errors = props.validate();
        if (errors != null && !errors.isEmpty()) {
            var fields = new java.util.LinkedHashMap<String, java.util.List<String>>();
            errors.forEach(error -> fields.put(error.key(), error.messages()));
            throw new FieldValidationException("Invalid settings.", fields);
        }
        return props;
    }

    @Test
    public void bindingLeavesDtoValidationToCaller() {
        var props = strictJson.readFromJson(Json.parse("{\"git\":{\"url\":null}}"), StudyConnectionsProperties.class);
        assertNotNull(props.validate());
        assertEquals("git.url", props.validate().getFirst().key());
    }


    @Test
    public void omissionNullAndEmptyObjectsRemainDistinct() {
        var omitted = read(Json.parse("{}"));
        assertFalse(omitted.isGitPresent());
        var disconnected = read(Json.parse("{\"git\":null}"));
        assertTrue(disconnected.isGitPresent());
        assertNull(disconnected.getGit());
        var empty = read(Json.parse("{\"git\":{}}"));
        assertNotNull(empty.getGit());
        assertTrue(!(empty.getGit().isUrlPresent() || empty.getGit().isRefPresent() || empty.getGit().isAnonymousPresent() || empty.getGit().isCredentialsPresent()));
        var cleared = read(Json.parse("""
                {"git":{"ref":null,"credentials":null},"localFolder":null}
                """));
        assertTrue(cleared.getGit().isRefPresent());
        assertNull(cleared.getGit().getRef());
        assertTrue(cleared.getGit().credentialSettings().get("credentials").isNull());
        assertTrue(cleared.isLocalFolderPresent());
        assertNull(cleared.getLocalFolder());
    }

    @Test
    public void partialCredentialFieldsAreNotFilledWithNulls() {
        var props = read(Json.parse("""
                {"git":{"credentials":{"secret":"token"}}}
                """));
        assertEquals(Json.parse("{\"credentials\":{\"secret\":\"token\"}}"), props.getGit().credentialSettings());
        assertFalse(props.toString().contains("token"));
        assertFalse(Json.toJson(props).path("git").path("credentials").has("secret"));
    }

    @Test
    public void rejectsUnknownFieldsAndCoercionsWithApiFieldPaths() {
        for (String json : new String[]{"{\"git\":{\"url\":123}}", "{\"git\":{\"url\":null}}",
                "{\"git\":{\"urlPresent\":true}}", "{\"git\":{\"credentials\":{\"secretPresent\":true}}}",
                "{\"git\":{\"anonymous\":\"false\"}}", "{\"git\":{\"anonymous\":null}}",
                "{\"git\":{\"credentials\":{\"origin\":null}}}", "{\"git\":{\"credentials\":{\"secret\":null}}}",
                "{\"localFolder\":{\"path\":true}}", "{\"config\":null}"}) {
            var error = assertThrows(FieldValidationException.class,
                    () -> read(Json.parse(json)));
            assertFalse(error.getFieldErrors().isEmpty());
        }
    }

    @Test
    public void responseKeepsExistingJsonShapeAndExplicitNulls() {
        var props = new StudyConnectionsProperties.Response(
                new StudyConnectionsProperties.GitResponse("https://example.org/repo.git", null, false,
                        new StudyConnectionsProperties.CredentialsResponse("git-user")),
                null, true, Json.newObject(), "study");
        assertEquals(Json.parse("""
                {"git":{"url":"https://example.org/repo.git","ref":null,"anonymous":false,
                  "credentials":{"username":"git-user"}},"localFolder":null,"localFolderAllowed":true,
                  "effectiveConfig":{},"credentialSource":"study"}
                """), Json.toJson(props));
    }
}
