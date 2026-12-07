package models.common;

import configuration.common.GitCredentials;
import configuration.common.StudyConnectionsAccessor;
import configuration.common.UserGitCredentialsAccessor;
import general.common.JpaTransactions;
import jakarta.persistence.EntityManager;
import org.junit.Test;
import play.libs.Json;
import testutils.JatosTest;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class StudyConnectionsPersistenceTest extends JatosTest {

    @Test
    public void callbacksFollowJoinedAndIndependentTransactionOutcomes() {
        var api = jpaApi;
        assertSame(application.injector().instanceOf(JpaTransactions.class),
                application.injector().instanceOf(JpaTransactions.class));
        List<String> events = new ArrayList<>();
        assertThrows(IllegalStateException.class, () -> api.withTransaction((EntityManager em) -> {
            api.withTransaction((EntityManager joined) -> {
                assertSame(em, joined);
                api.afterCompletion("outer", () -> events.add("outer commit"), () -> events.add("outer rollback"));
            });
            api.withNewTransaction((EntityManager inner) -> {
                assertNotSame(em, inner);
                api.afterCommit("inner", () -> events.add("inner commit"));
            });
            assertEquals(List.of("inner commit"), events);
            throw new IllegalStateException("rollback outer");
        }));
        assertEquals(List.of("inner commit", "outer rollback"), events);
    }

    @Test
    public void sourceAndCredentialsRoundTripClearAndCascade() {
        Long id = jpaApi.withTransaction(em -> {
            Study study = new Study();
            study.setTitle("Source test");
            study.setOwner(em.find(User.class, admin.getUsername()));
            StudyConnectionsAccessor source = new StudyConnectionsAccessor(study.getConfiguration());
            source.setGitUrl("https://example.org/repo.git");
            study.setConfiguration(source.getConfiguration());

            GitCredentials credentials = new GitCredentials("git-user", "https://example.org:8443", "encrypted-test-payload");
            source.setGitCredentials(credentials);
            study.setConfiguration(source.getConfiguration());
            em.persist(study);
            em.flush();
            assertFalse(Json.toJson(study).has("studyConnections"));
            assertFalse(Json.toJson(credentials).has("encryptedSecret"));
            return study.getId();
        });
        jpaApi.withTransaction(em -> {
            StudyConnectionsAccessor source = new StudyConnectionsAccessor(em.find(Study.class, id).getConfiguration());
            assertEquals("git-user", source.getGitCredentials().username());
            assertEquals("https://example.org:8443", source.getGitCredentials().origin());
            source.setGitCredentials(null);
            em.find(Study.class, id).setConfiguration(source.getConfiguration());
            source.setGitUrl(null);
            em.find(Study.class, id).setConfiguration(source.getConfiguration());
        });
        jpaApi.withTransaction(em -> {
            assertNull(new StudyConnectionsAccessor(em.find(Study.class, id).getConfiguration()).getGitUrl());
            assertFalse(em.find(Study.class, id).getConfiguration().path("connections").path("git").has("credentials"));
            em.remove(em.find(Study.class, id));
        });
        jpaApi.withTransaction(em -> {assertNull(em.find(Study.class, id));});
    }

    @Test
    public void userCredentialsRoundTripAndRemove() {
        jpaApi.withTransaction(em -> {
            User user = em.find(User.class, admin.getUsername());
            GitCredentials credentials = new GitCredentials("user", "https://example.org:8443", "encrypted-test-payload");
            {
                var config = user.getConfiguration();
                new UserGitCredentialsAccessor(config).set(credentials);
                user.setConfiguration(config);
            }
        });
        jpaApi.withTransaction(em -> {
            User user = em.find(User.class, admin.getUsername());
            assertNotNull(new UserGitCredentialsAccessor(user.getConfiguration()).get());
            assertFalse(Json.toJson(user).has("gitCredentials"));
            {
                var config = user.getConfiguration();
                new UserGitCredentialsAccessor(config).set(null);
                user.setConfiguration(config);
            }
        });
        jpaApi.withTransaction(em -> {
            assertNull(new UserGitCredentialsAccessor(em.find(User.class, admin.getUsername()).getConfiguration()).get());
        });
    }
}
