package services.gui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import configuration.common.StudyConnectionsAccessor;
import exceptions.common.BadRequestException;
import exceptions.common.FieldValidationException;
import exceptions.common.ForbiddenException;
import general.common.Common;
import general.common.StudyLogger;
import http.common.Http.Context;
import models.common.Study;
import models.common.User;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import play.libs.Json;
import services.gui.importexport.GitCredentialsService;
import services.gui.importexport.StudyConnectionsService;
import testutils.JatosTest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static auth.gui.AuthAction.SIGNEDIN_USER;
import static org.junit.Assert.*;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;

public class StudyConnectionsServiceIntegrationTest extends JatosTest {

    private StudyConnectionsService service;
    private long id;

    private ObjectNode patch(JsonNode settings) {
        return jpaApi.withTransaction(em -> {return service.patch(id, settings);});
    }

    private ObjectNode get(long studyId) {
        return jpaApi.withTransaction(em -> {return service.get(studyId);});
    }

    private ObjectNode git() {
        var settings = Json.newObject();
        settings.putObject("git").put("url", "https://example.org/study.git").put("ref", "main");
        return settings;
    }

    private ObjectNode withCredentials() {
        var settings = git();
        settings.withObject("/git/credentials").put("username", "git-user").put("secret", "private-token");
        return settings;
    }

    private void readSourceThroughController() {
        jpaApi.withTransaction(em -> {
            application.injector().instanceOf(controllers.gui.api.StudyApi.class).getStudyConnections(String.valueOf(id));
        });
    }

    private void saveSourceThroughController() {
        jpaApi.withTransaction(em -> {
            var request = play.test.Helpers.fakeRequest().bodyRaw(
                    Json.newObject().set("git", Json.newObject().put("url", git().path("git").path("url").asText(null))).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)).build();
            application.injector().instanceOf(controllers.gui.api.StudyApi.class)
                    .saveStudyConnections(request, String.valueOf(id));
        });
    }

    @Before
    public void setupSource() {
        service = application.injector().instanceOf(StudyConnectionsService.class);
        Context.current().args().put(SIGNEDIN_USER, admin);
        id = jpaApi.withTransaction(em -> {
            Study study = new Study();
            study.setTitle("Source settings");
            study.setOwner(em.find(User.class, admin.getUsername()));
            em.persist(study);
            em.flush();
            return study.getId();
        });
    }

    @Test
    public void sourceEndpointsAcceptStudyUuidsAndHandleMissingStudies() {
        String uuid = jpaApi.withTransaction(em -> {return em.find(Study.class, id).getUuid();});
        String uuidUrl = "/jatos/api/v1/studies/" + uuid + "/connections";
        String idUrl = "/jatos/api/v1/studies/" + id + "/connections";
        assertEquals(200, api(uuidUrl).get().getStatus());
        var settings = Json.parse("{\"git\":{\"url\":\"https://example.org/study.git\"}}");
        assertEquals(200, api(uuidUrl).patch(settings).getStatus());
        assertEquals(api(idUrl).get().asJson().path("data"), api(uuidUrl).get().asJson().path("data"));
        String otherToken = createApiToken(createUser("source-outsider"));
        assertEquals(403, api(uuidUrl).token(otherToken).get().getStatus());
        assertEquals(403, api(uuidUrl).token(otherToken).patch(settings).getStatus());
        for (String missing : List.of("9223372036854775807", java.util.UUID.randomUUID().toString())) {
            String url = "/jatos/api/v1/studies/" + missing + "/connections";
            assertEquals(404, api(url).get().getStatus());
            assertEquals(404, api(url).patch(settings).getStatus());
        }
    }

    @Test
    public void apiReturnsFieldErrorsForSourceAndCredentialValidation() {
        String url = "/jatos/api/v1/studies/" + id + "/connections";
        var invalid = api(url).patch(Json.parse("""
                {"git":{"url":"ssh://example.org/study.git","ref":"invalid..ref"}}
                """));
        assertEquals(400, invalid.getStatus());
        var fields = invalid.asJson().path("error").path("fields");
        assertTrue(fields.path("git.url").isArray());
        assertTrue(fields.path("git.ref").isArray());
        assertEquals(200, api(url).patch(Json.parse("""
                {"git":{"url":"https://example.org/study.git","credentials":{"username":"git-user","secret":"private-token"}}}
                """)).getStatus());
        var changedUsername = api(url).patch(Json.parse("{\"git\":{\"credentials\":{\"username\":\"changed-user\"}}}"));
        assertEquals(400, changedUsername.getStatus());
        assertTrue(changedUsername.asJson().path("error").path("fields").path("git.credentials.secret").isArray());
        assertFalse(changedUsername.getBody().contains("private-token"));
        var changedOrigin = api(url).patch(Json.parse("{\"git\":{\"url\":\"https://other.org/study.git\"}}"));
        assertEquals(400, changedOrigin.getStatus());
        assertEquals("https://example.org/study.git", get(id).path("git").path("url").asText(null));
    }

    @Test
    public void apiReadsAndPatchesGroupedConnections() {
        String url = "/jatos/api/v1/studies/" + id + "/connections";
        assertTrue(api(url).get().asJson().path("data").path("git").isNull());
        var write = api(url).patch(Json.parse("{\"git\":{\"url\":\"https://example.org/study.git\",\"anonymous\":true}}"));
        assertEquals(write.getBody(), 200, write.getStatus());
        assertTrue(write.asJson().path("data").path("git").path("anonymous").asBoolean());
        assertFalse(write.asJson().path("data").has("config"));
        assertFalse(write.asJson().path("data").has("type"));
        assertEquals(200, api(url).patch(Json.newObject()).getStatus());
        assertEquals(200, api(url).patch(Json.parse("{\"git\":{\"ref\":\"main\"}}")).getStatus());
        assertEquals("main", get(id).path("git").path("ref").asText(null));
        assertTrue(get(id).path("git").path("anonymous").asBoolean());
        assertEquals(200, api(url).patch(Json.parse("{\"git\":{\"ref\":null,\"anonymous\":false}}")).getStatus());
        assertNull(get(id).path("git").path("ref").asText(null));
        assertFalse(get(id).path("git").path("anonymous").asBoolean());
    }

    @Test
    public void apiRejectsUnknownFieldsAndInvalidJsonTypes() {
        String url = "/jatos/api/v1/studies/" + id + "/connections";
        for (String body : List.of(
                "{\"type\":\"GIT\"}", "{\"config\":{}}", "{\"git\":[]}",
                "{\"git\":{\"url\":null}}", "{\"git\":{\"url\":true}}",
                "{\"git\":{\"ref\":42}}", "{\"git\":{\"timeout\":null}}",
                "{\"git\":{\"url\":\"https://example.org/repo\",\"credentials\":{\"origin\":\"https://example.org\"}}}",
                "{\"localFolder\":false}", "{\"localFolder\":{\"path\":null}}",
                "{\"localFolder\":{\"path\":\"relative\"}}", "{\"localFolder\":{\"unknown\":null}}")) {
            assertEquals(body, 400, api(url).patch(Json.parse(body)).getStatus());
        }
        assertEquals(404, api(url).put(Json.newObject()).getStatus());
    }

    @Test
    public void groupedPatchesPreserveSecretsAndConnectionsAndRollBackTogether() throws Exception {
        String url = "/jatos/api/v1/studies/" + id + "/connections";
        Path folder = Files.createTempDirectory("grouped-connections-");
        try {
            var initial = Json.parse("""
                    {"git":{"url":"https://example.org/study.git","ref":"main","credentials":{"username":"git-user","secret":"first-secret"}}}
                    """);
            ((com.fasterxml.jackson.databind.node.ObjectNode) initial).putObject("localFolder").put("path", folder.toString());
            assertEquals(200, api(url).patch(initial).getStatus());
            String encrypted = jpaApi.withTransaction(em -> {
                return new StudyConnectionsAccessor(em.find(Study.class, id).getConfiguration()).getGitCredentials().encryptedSecret();
            });
            assertEquals(200, api(url).patch(Json.parse("{\"git\":{\"anonymous\":true,\"credentials\":{\"secret\":\"\"}}}")).getStatus());
            assertEquals(200, api(url).patch(Json.parse("{\"localFolder\":{}}")).getStatus());
            assertEquals(encrypted, jpaApi.withTransaction(em -> {
                return new StudyConnectionsAccessor(em.find(Study.class, id).getConfiguration()).getGitCredentials().encryptedSecret();
            }));
            assertEquals("main", get(id).path("git").path("ref").asText(null));
            assertEquals(folder.toRealPath().toString(), get(id).path("localFolder").path("path").asText(null));
            var response = api(url).get();
            assertFalse(response.getBody().contains("first-secret"));
            assertFalse(response.getBody().contains("encryptedSecret"));
            assertFalse(response.asJson().path("data").path("git").path("credentials").has("origin"));
            var invalid = Json.parse("{\"git\":{\"ref\":\"changed\",\"credentials\":{\"secret\":\"new-secret\"}},\"localFolder\":{\"path\":\"relative\"}}");
            assertEquals(400, api(url).patch(invalid).getStatus());
            assertEquals("main", get(id).path("git").path("ref").asText(null));
            assertEquals(encrypted, jpaApi.withTransaction(em -> {
                return new StudyConnectionsAccessor(em.find(Study.class, id).getConfiguration()).getGitCredentials().encryptedSecret();
            }));
            assertEquals(200, api(url).patch(Json.parse("{\"git\":{\"url\":\"https://other.example/repo\",\"credentials\":{\"secret\":\"replacement\"}}}")).getStatus());
            jpaApi.withTransaction(em -> {
                var credentials = new StudyConnectionsAccessor(em.find(Study.class, id).getConfiguration()).getGitCredentials();
                assertEquals("https://other.example", credentials.origin());
                assertEquals("replacement", application.injector().instanceOf(utils.common.GitCredentialsEncryption.class)
                        .decrypt(credentials.encryptedSecret(), GitCredentialsService.encryptionContext("study:" + id, credentials)));
            });
            assertEquals(200, api(url).patch(Json.parse("{\"git\":{\"credentials\":null}}")).getStatus());
            assertFalse(get(id).path("git").path("credentials").isObject());
            assertEquals(200, api(url).patch(Json.parse("{\"git\":null}")).getStatus());
            assertNull(get(id).path("git").path("url").asText(null));
            assertEquals(folder.toRealPath().toString(), get(id).path("localFolder").path("path").asText(null));
            assertEquals(200, api(url).patch(Json.parse("{\"localFolder\":null}")).getStatus());
            assertNull(get(id).path("localFolder").path("path").asText(null));
        } finally {Files.deleteIfExists(folder);}
    }

    @SuppressWarnings("ResultOfMethodCallIgnored")
    @Test
    public void membersCannotReadOrChangeSourceButEnabledSuperusersCan() {
        User member = new User("source-member", "Member", "member@example.org");
        member.setAuthMethod(User.AuthMethod.DB);
        jpaApi.withTransaction(em -> {
            em.persist(member);
            em.find(Study.class, id).addUser(member);
        });
        Context.current().args().put(SIGNEDIN_USER, member);
        assertThrows(ForbiddenException.class, this::readSourceThroughController);
        assertThrows(ForbiddenException.class, this::saveSourceThroughController);
        User superuser = jpaApi.withTransaction(em -> {
            User updated = em.find(User.class, member.getUsername());
            updated.updateRoles(User.Role.SUPERUSER);
            return updated;
        });
        // A new authenticated request receives the user's current roles.
        Context.current().args().put(SIGNEDIN_USER, superuser);
        try (MockedStatic<Common> common = mockStatic(Common.class, CALLS_REAL_METHODS)) {
            common.when(Common::isUserRoleAllowSuperuser).thenReturn(true);
            readSourceThroughController();
            saveSourceThroughController();
            assertEquals(git().path("git").path("url").asText(null), get(id).path("git").path("url").asText(null));
            common.when(Common::isUserRoleAllowSuperuser).thenReturn(false);
            assertThrows(ForbiddenException.class, this::saveSourceThroughController);
        }
    }

    @SuppressWarnings("ResultOfMethodCallIgnored")
    @Test
    public void foldersFollowServerAndAllowedRootsPolicy() throws Exception {
        Path root = Files.createTempDirectory("source-allowed");
        Path outside = Files.createTempDirectory("source-outside");
        Path link = root.resolve("escape");
        try (MockedStatic<Common> common = mockStatic(Common.class, CALLS_REAL_METHODS)) {
            common.when(Common::isServer).thenReturn(false);
            common.when(Common::getStudyConnectionsLocalFolderAllowedRoots).thenReturn(List.of(root.toString()));
            patch(withCredentials());
            var folder = Json.newObject();
            folder.putObject("localFolder").put("path", root.toString());
            assertEquals(root.toRealPath().toString(), patch(folder).path("localFolder").path("path").asText());
            assertTrue(get(id).path("git").path("credentials").isObject());
            folder.withObject("/localFolder").put("path", outside.toString());
            assertThrows(FieldValidationException.class, () -> patch(folder));
            Files.createSymbolicLink(link, outside);
            folder.withObject("/localFolder").put("path", link.toString());
            assertThrows(FieldValidationException.class, () -> patch(folder));
            folder.withObject("/localFolder").put("path", root.resolve("missing").toString());
            assertThrows(FieldValidationException.class, () -> patch(folder));
            common.when(Common::isServer).thenReturn(true);
            folder.withObject("/localFolder").put("path", root.toString());
            assertTrue(patch(folder).path("localFolderAllowed").asBoolean());
            common.when(Common::getStudyConnectionsLocalFolderAllowedRoots).thenReturn(List.of());
            assertThrows(BadRequestException.class, () -> patch(folder));
            assertFalse(get(id).path("localFolderAllowed").asBoolean());
            assertEquals(root.toRealPath().toString(), patch(git()).path("localFolder").path("path").asText());
            assertTrue(patch(Json.newObject().putNull("localFolder")).path("localFolder").isNull());
            common.when(Common::isServer).thenReturn(false);
            folder.withObject("/localFolder").put("path", outside.toString());
            assertEquals(outside.toRealPath().toString(), patch(folder).path("localFolder").path("path").asText());
        } finally {
            Files.deleteIfExists(link);
            Files.deleteIfExists(root);
            Files.deleteIfExists(outside);
        }
    }

    @Test
    public void locationValidationIsSharedByCreationAndUpdates() {
        for (String ref : List.of("../bad", "x.lock", "a b", "HEAD~1", "0".repeat(40))) {
            var settings = git();
            settings.withObject("/git").put("ref", ref);
            assertThrows(FieldValidationException.class, () -> patch(settings));
            assertThrows(FieldValidationException.class, () -> service.validateCreation(settings));
        }
        for (String ref : List.of("2026", "deadbeef", "a".repeat(39), "a".repeat(40), "a".repeat(41), "a".repeat(64))) {
            var settings = git();
            settings.withObject("/git").put("ref", ref);
            service.validateCreation(settings);
            assertEquals(ref, patch(settings).at("/git/ref").asText());
        }
        service.validateCreation(git());
        var url = git();
        url.withObject("/git").put("url", "http://example.org");
        assertThrows(FieldValidationException.class, () -> service.validateCreation(url));
        assertThrows(FieldValidationException.class, () -> patch(url));
    }

    @Test
    public void usernameReplacementRequiresSecretAndDirectResponsesContainOnlyMetadata() {
        patch(withCredentials());
        var changed = Json.parse("{\"git\":{\"credentials\":{\"username\":\"new-user\"}}}");
        assertThrows(FieldValidationException.class, () -> patch(changed));
        ((ObjectNode) changed.path("git").path("credentials")).put("secret", "replacement");
        var response = patch(changed);
        assertEquals("new-user", response.path("git").path("credentials").path("username").asText());
        assertFalse(response.toString().contains("replacement"));
        assertFalse(response.toString().contains("encryptedSecret"));
        assertFalse(response.has("config"));
        assertTrue(response.has("effectiveConfig"));
        assertFalse(response.has("credentialsConfigured"));
        jpaApi.withTransaction(em -> {
            var credentials = new StudyConnectionsAccessor(em.find(Study.class, id).getConfiguration()).getGitCredentials();
            assertEquals("replacement", application.injector().instanceOf(utils.common.GitCredentialsEncryption.class)
                    .decrypt(credentials.encryptedSecret(), GitCredentialsService.encryptionContext("study:" + id, credentials)));
        });
    }

    @Test
    public void logsOnlyCommittedChangesWithoutSecrets() throws Exception {
        patch(git());
        var logger = application.injector().instanceOf(StudyLogger.class);
        Path log = jpaApi.withTransaction(em -> {return Path.of(logger.getPath(em.find(Study.class, id).getUuid()));});
        String before = Files.readString(log, java.nio.charset.StandardCharsets.ISO_8859_1);
        assertTrue(before.contains("Changed study connection settings"));
        patch(git());
        assertEquals(before, Files.readString(log, java.nio.charset.StandardCharsets.ISO_8859_1));
        assertThrows(IllegalStateException.class, () -> jpaApi.withTransaction((jakarta.persistence.EntityManager em) -> {
            patch(Json.newObject().putNull("git"));
            throw new IllegalStateException("rollback");
        }));
        assertEquals(before, Files.readString(log, java.nio.charset.StandardCharsets.ISO_8859_1));
        assertEquals("https://example.org/study.git", get(id).path("git").path("url").asText());
        patch(withCredentials());
        String after = Files.readString(log, java.nio.charset.StandardCharsets.ISO_8859_1);
        assertFalse(after.contains("private-token"));
        assertFalse(after.contains("git-user"));
    }
}
