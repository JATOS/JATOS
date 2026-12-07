package services.gui;

import configuration.common.GitCredentials;
import configuration.common.StudyConnectionsAccessor;
import configuration.common.UserGitCredentialsAccessor;
import exceptions.common.BadRequestException;
import exceptions.common.FieldValidationException;
import exceptions.common.ForbiddenException;
import general.common.Common;
import http.common.Http.Context;
import models.common.Study;
import models.common.User;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import play.libs.Json;
import services.gui.importexport.GitCredentialsService;
import testutils.JatosTest;
import utils.common.GitCredentialsEncryption;

import static auth.gui.AuthAction.SIGNEDIN_USER;
import static org.junit.Assert.*;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;

public class GitCredentialsServiceIntegrationTest extends JatosTest {

    private GitCredentialsService service;
    private GitCredentialsEncryption crypto;

    @Before
    public void credentialsSetup() {
        service = application.injector().instanceOf(GitCredentialsService.class);
        crypto = application.injector().instanceOf(GitCredentialsEncryption.class);
        Context.current().args().put(SIGNEDIN_USER, admin);
    }

    private long study() {
        return jpaApi.withTransaction(em -> {
            Study study = new Study();
            study.setTitle("Credentials");
            study.setOwner(em.find(User.class, admin.getUsername()));
            StudyConnectionsAccessor source = new StudyConnectionsAccessor(study.getConfiguration());
            source.setGitUrl("https://example.org/study.git");
            study.setConfiguration(source.getConfiguration());
            em.persist(study);
            em.flush();
            return study.getId();
        });
    }

    @Test
    public void copiedCiphertextCannotBeUsedByAnotherStudyOrUser() {
        long original = study();
        long target = study();
        service.saveGitCredentialsForConnection(original, "git-user", "https://example.org", "private-token");
        service.saveGitCredentialsForUser("git-user", "https://example.org", "owner-token");
        var resolver = application.injector().instanceOf(services.gui.importexport.GitCredentialsResolver.class);
        jpaApi.withTransaction(em -> {
            Study source = em.find(Study.class, original);
            Study destination = em.find(Study.class, target);
            destination.setConfiguration(source.getConfiguration());
            // Same origin and username cannot bypass encryption's study ownership binding.
            assertThrows(exceptions.common.BadRequestException.class, () -> resolver.forExistingStudy(destination));
            User other = new User("other", "Other", "other@example.org");
            other.setConfiguration(em.find(User.class, admin.getUsername()).getConfiguration());
            Study userTarget = new Study();
            userTarget.setOwner(other);
            var config = destination.getConfiguration();
            new StudyConnectionsAccessor(config).setGitCredentials(null);
            userTarget.setConfiguration(config);
            assertThrows(exceptions.common.BadRequestException.class, () -> resolver.forExistingStudy(userTarget));
        });
    }

    private String userSecret() {
        return jpaApi.withTransaction(em -> {
            GitCredentials c = new UserGitCredentialsAccessor(em.find(User.class, admin.getUsername()).getConfiguration()).get();
            return crypto.decrypt(c.encryptedSecret(), GitCredentialsService.encryptionContext("user:" + admin.getUsername(), c));
        });
    }

    @Test
    public void userCredentialsCreatePreserveReplaceRemoveAndDoNotLeak() {
        assertNull(service.getUserGitCredentialsConfigStatus().origin());
        service.saveGitCredentialsForUser("git-user", "HTTPS://EXAMPLE.org:443/", "token-one");
        assertEquals("https://example.org", service.getUserGitCredentialsConfigStatus().origin());
        assertEquals("token-one", userSecret());
        assertThrows(FieldValidationException.class, () -> service.saveGitCredentialsForUser("renamed-user", "https://example.org", ""));
        assertEquals("token-one", userSecret());
        assertThrows(FieldValidationException.class, () -> service.saveGitCredentialsForUser("git-user", "https://other.org", ""));
        assertEquals("token-one", userSecret());
        service.saveGitCredentialsForUser("git-user", "https://other.org:8443", "token-two");
        assertEquals("token-two", userSecret());
        jpaApi.withTransaction(em -> {
            User user = em.find(User.class, admin.getUsername());
            GitCredentials c = new UserGitCredentialsAccessor(user.getConfiguration()).get();
            assertTrue(c.encryptedSecret().startsWith("v1:"));
            assertFalse(c.encryptedSecret().contains("token-two"));
            assertFalse(Json.toJson(user).has("gitCredentials"));
            assertFalse(Json.toJson(c).has("encryptedSecret"));
            assertEquals("git-user", service.getUserGitCredentialsConfigStatus().username());
            assertFalse(Json.toJson(service.getUserGitCredentialsConfigStatus()).toString().contains("token-two"));
        });
        service.removeGitCredentialsFromUser();
        assertNull(service.getUserGitCredentialsConfigStatus().origin());
        jpaApi.withTransaction(em -> {
            assertFalse(em.find(User.class, admin.getUsername()).getConfiguration().path("git").has("credentials"));
        });
    }

    @Test
    public void sourceCredentialsRequireMatchingOriginAndSurviveRollback() {
        long id = study();
        assertThrows(BadRequestException.class, () -> service.saveGitCredentialsForConnection(id, "git-user", "https://other.org", "token"));
        assertNull(service.getConnectionGitCredentialsConfigStatus(id).origin());
        service.saveGitCredentialsForConnection(id, "git-user", "https://example.org", "original");
        assertThrows(IllegalStateException.class, () -> jpaApi.withTransaction((jakarta.persistence.EntityManager em) -> {
            service.saveGitCredentialsForConnection(id, "git-user", "https://example.org", "replacement");
            throw new IllegalStateException("rollback");
        }));
        jpaApi.withTransaction(em -> {
            GitCredentials c = new StudyConnectionsAccessor(em.find(Study.class, id).getConfiguration()).getGitCredentials();
            assertEquals("original", crypto.decrypt(c.encryptedSecret(), GitCredentialsService.encryptionContext("study:" + id, c)));
        });
        service.removeGitCredentialsFromConnection(id);
        assertNull(service.getConnectionGitCredentialsConfigStatus(id).origin());
    }

    @Test
    public void permissionsUseCurrentMembershipAndRolesNotStaleActor() {
        long id = study();
        User member = new User("credentials-member", "Member", "member@example.org");
        member.setAuthMethod(User.AuthMethod.DB);
        jpaApi.withTransaction(em -> {
            em.persist(member);
            em.find(Study.class, id).addUser(member);
        });
        Context.current().args().put(SIGNEDIN_USER, member);
        assertThrows(ForbiddenException.class, () -> service.saveGitCredentialsForConnection(id, "user", "https://example.org", "token"));
        assertThrows(ForbiddenException.class, () -> service.removeGitCredentialsFromConnection(id));
        assertThrows(ForbiddenException.class, () -> service.getConnectionGitCredentialsConfigStatus(id));
        service.saveGitCredentialsForUser("own-git-user", "https://example.org", "own-token");
        assertNotNull(service.getUserGitCredentialsConfigStatus().origin());
        jpaApi.withTransaction(em -> {em.find(User.class, member.getUsername()).updateRoles(User.Role.SUPERUSER);});
        try (MockedStatic<Common> common = mockStatic(Common.class, CALLS_REAL_METHODS)) {
            common.when(Common::isUserRoleAllowSuperuser).thenReturn(true);
            service.saveGitCredentialsForConnection(id, "user", "https://example.org", "token");
            common.when(Common::isUserRoleAllowSuperuser).thenReturn(false);
            assertThrows(ForbiddenException.class, () -> service.removeGitCredentialsFromConnection(id));
        }
    }

    @Test
    public void invalidInputUnreadableCredentialsAndRepeatedSaves() {
        assertThrows(FieldValidationException.class, () -> service.saveGitCredentialsForUser("user", "https://example.org", ""));
        assertThrows(FieldValidationException.class, () -> service.saveGitCredentialsForUser("invalid:user", "https://example.org", "token"));
        assertThrows(FieldValidationException.class, () -> service.saveGitCredentialsForUser("user", "http://example.org", "token"));
        jpaApi.withTransaction((jakarta.persistence.EntityManager em) -> {
            service.saveGitCredentialsForUser("user", "https://example.org", "first");
            service.saveGitCredentialsForUser("user", "https://example.org", "second");
            service.saveGitCredentialsForUser("user", "https://example.org", "");
        });
        assertEquals("second", userSecret());
        jpaApi.withTransaction(em -> {
            User user = em.find(User.class, admin.getUsername());
            var credentials = new UserGitCredentialsAccessor(user.getConfiguration()).get();
            credentials = new GitCredentials(credentials.username(), credentials.origin(), "unreadable");
            {
                var config = user.getConfiguration();
                new UserGitCredentialsAccessor(config).set(credentials);
                user.setConfiguration(config);
            }
        });
        assertThrows(FieldValidationException.class, () -> service.saveGitCredentialsForUser("changed", "https://example.org", ""));
        service.saveGitCredentialsForUser("changed", "https://example.org", "replacement");
        assertEquals("replacement", userSecret());
    }

    @Test
    public void requiresGitSourceAndTrustsAuthenticationForActiveStatus() {
        Context.current().args().put(SIGNEDIN_USER, admin);
        long id = study();
        jpaApi.withTransaction(em -> {
            {
                var config = em.find(Study.class, id).getConfiguration();
                new StudyConnectionsAccessor(config).setGitUrl(null);
                em.find(Study.class, id).setConfiguration(config);
            }
        });
        assertThrows(BadRequestException.class, () -> service.saveGitCredentialsForConnection(id, "user", "https://example.org", "token"));
        jpaApi.withTransaction(em -> {
            em.find(User.class, admin.getUsername()).setActive(false);
        });
        service.saveGitCredentialsForUser("user", "https://example.org", "token");
        assertEquals("token", userSecret());
    }

    @Test
    public void repeatedSourceUpdatesAndCredentialRemovalsJoinOuterTransaction() {
        long id = study();
        service.saveGitCredentialsForUser("user", "https://example.org", "user-token");
        jpaApi.withTransaction(em -> {
            service.saveGitCredentialsForConnection(id, "user", "https://example.org", "first");
            service.saveGitCredentialsForConnection(id, "user", "https://example.org", "second");
            service.saveGitCredentialsForConnection(id, "renamed", "https://example.org", "second");
        });
        assertThrows(IllegalStateException.class, () -> jpaApi.withTransaction((jakarta.persistence.EntityManager em) -> {
            service.removeGitCredentialsFromUser();
            service.removeGitCredentialsFromConnection(id);
            em.flush();
            throw new IllegalStateException("rollback removals");
        }));
        assertEquals("user-token", userSecret());
        jpaApi.withTransaction(em -> {
            GitCredentials credentials = new StudyConnectionsAccessor(em.find(Study.class, id).getConfiguration()).getGitCredentials();
            assertEquals("renamed", credentials.username());
            assertEquals("second", crypto.decrypt(credentials.encryptedSecret(),
                    GitCredentialsService.encryptionContext("study:" + id, credentials)));
            assertTrue(em.find(User.class, admin.getUsername()).getConfiguration().path("git").has("credentials"));
            assertTrue(em.find(Study.class, id).getConfiguration().path("connections").path("git").has("credentials"));
        });
    }

    @Test
    public void configurationReplacementEncryptsPreservesResetsAndRollsBack() {
        var config = Json.parse("{\"git\":{\"credentials\":{\"origin\":\"https://example.org\",\"username\":\"git\",\"secret\":\"private-token\"}}}");
        service.updateUserConfiguration(config);
        assertEquals("private-token", userSecret());
        var publicConfig = jpaApi.withTransaction(em -> {
            var stored = em.find(User.class, admin.getUsername()).getConfiguration();
            assertFalse(stored.toString().contains("private-token"));
            return configuration.common.ConfigurationService.publicView(stored);
        });
        assertFalse(publicConfig.toString().contains("encryptedSecret"));
        service.updateUserConfiguration(publicConfig);
        assertEquals("private-token", userSecret());
        ((com.fasterxml.jackson.databind.node.ObjectNode) publicConfig.path("git").path("credentials")).put("username", "changed");
        assertThrows(FieldValidationException.class, () -> service.updateUserConfiguration(publicConfig));
        assertEquals("private-token", userSecret());
        assertThrows(IllegalStateException.class, () -> jpaApi.withTransaction((jakarta.persistence.EntityManager em) -> {
            service.updateUserConfiguration(Json.newObject());
            throw new IllegalStateException("rollback");
        }));
        assertEquals("private-token", userSecret());
        service.updateUserConfiguration(Json.newObject());
        assertNull(service.getUserGitCredentialsConfigStatus().origin());
    }

    @Test
    public void studyConfigurationBindsSecretToStudyAndRejectsCrossOwnerUse() {
        long id = study();
        service.updateStudyConfiguration(id, Json.parse("{\"connections\":{\"git\":{\"credentials\":{\"origin\":\"https://example.org\",\"username\":\"git\",\"secret\":\"study-token\"}}}}"));
        jpaApi.withTransaction(em -> {
            Study stored = em.find(Study.class, id);
            var credentials = new StudyConnectionsAccessor(stored.getConfiguration()).getGitCredentials();
            assertEquals("study-token", crypto.decrypt(credentials.encryptedSecret(), GitCredentialsService.encryptionContext("study:" + id, credentials)));
            assertFalse(configuration.common.ConfigurationService.forExport(stored.getConfiguration()).toString().contains("credentials"));
            assertFalse(configuration.common.ConfigurationService.forExport(stored.getConfiguration()).has("git"));
        });
        User other = createUser("other-config-user");
        Context.current().args().put(SIGNEDIN_USER, other);
        assertThrows(ForbiddenException.class, () -> service.updateStudyConfiguration(id, Json.newObject()));
    }

    @Test
    public void fullConfigurationValidatesLocationsAndRollsBackAtomically() {
        long id = study();
        var config = Json.parse("{\"connections\":{\"git\":{\"anonymous\":true,\"url\":\"https://example.org/repo.git\",\"ref\":\"main\"}}}");
        service.updateStudyConfiguration(id, config);
        for (String invalid : new String[]{
                "{\"connections\":{\"git\":{\"url\":\"http://example.org/repo.git\"}}}",
                "{\"connections\":{\"git\":{\"ref\":\"main\"}}}",
                "{\"connections\":{\"git\":{\"url\":\"https://example.org/repo.git\",\"ref\":\"bad..ref\"}}}",
                "{\"connections\":{\"localFolder\":{\"path\":\"relative/folder\"}}}"}) {
            assertThrows(FieldValidationException.class, () -> service.updateStudyConfiguration(id, Json.parse(invalid)));
        }
        assertThrows(IllegalStateException.class, () -> jpaApi.withTransaction((jakarta.persistence.EntityManager em) -> {
            service.updateStudyConfiguration(id, Json.newObject());
            throw new IllegalStateException("rollback");
        }));
        jpaApi.withTransaction(em -> {
            var stored = em.find(Study.class, id);
            assertEquals(config, stored.getConfiguration());
            var imported = new Study();
            imported.setTitle("Imported");
            imported.setConfiguration(Json.newObject());
            application.injector().instanceOf(StudyService.class).updateStudyWithoutDirName(stored, imported);
            assertEquals(config, stored.getConfiguration());
        });
    }

    @Test
    public void emptyAndOlderArchivesPreserveLocalCredentialsAndAnonymousAccess() {
        long id = study();
        service.updateStudyConfiguration(id, Json.parse("{\"connections\":{\"git\":{\"anonymous\":true,\"credentials\":{\"origin\":\"https://example.org\",\"username\":\"git\",\"secret\":\"study-token\"}}}}"));
        var studyService = application.injector().instanceOf(services.gui.StudyService.class);
        jpaApi.withTransaction(em -> {
            Study stored = em.find(Study.class, id);
            Study imported = new Study();
            imported.setTitle("Imported configuration");
            imported.setConfiguration(Json.newObject());
            studyService.updateStudyWithoutDirName(stored, imported);
            assertTrue(stored.getConfiguration().path("connections").path("git").path("anonymous").asBoolean());
            assertTrue(new StudyConnectionsAccessor(stored.getConfiguration()).isAnonymous());
            var credentials = new StudyConnectionsAccessor(stored.getConfiguration()).getGitCredentials();
            assertEquals("study-token", crypto.decrypt(credentials.encryptedSecret(), GitCredentialsService.encryptionContext("study:" + id, credentials)));
            Study older = new Study();
            older.setTitle("Older archive");
            studyService.updateStudyWithoutDirName(stored, older);
            assertTrue(stored.getConfiguration().path("connections").path("git").path("anonymous").asBoolean());
        });
    }
}
