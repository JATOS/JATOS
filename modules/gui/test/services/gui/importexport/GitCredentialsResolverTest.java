package services.gui.importexport;

import com.fasterxml.jackson.databind.node.ObjectNode;
import configuration.common.GitCredentials;
import configuration.common.StudyConnectionsAccessor;
import configuration.common.UserGitCredentialsAccessor;
import exceptions.common.BadRequestException;
import general.common.Common;
import models.common.Study;
import models.common.User;
import org.eclipse.jgit.transport.CredentialItem;
import org.eclipse.jgit.transport.URIish;
import org.junit.Test;
import utils.common.GitCredentialsEncryption;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class GitCredentialsResolverTest {

    private final GitCredentialsEncryption encryption = mock(GitCredentialsEncryption.class);
    private final GitCredentialsResolver resolver = new GitCredentialsResolver(encryption);

    @Test
    public void reportsSavedCredentialSourceWithoutDecryptingCredentials() {
        User owner = new User("owner", "Owner", "owner@example.org");
        {
            var config = owner.getConfiguration();
            new UserGitCredentialsAccessor(config).set(new GitCredentials("git-user", "https://example.org", "cipher"));
            owner.setConfiguration(config);
        }
        try (var common = mockStatic(Common.class)) {
            assertEquals("owner", sourceForUrl("https://EXAMPLE.org:443/repo.git", owner));
            verifyNoInteractions(encryption);
            common.when(Common::getStudyConnectionsGitCredentialsOrigin).thenReturn("https://global.example.org");
            common.when(Common::getStudyConnectionsGitCredentialsUsername).thenReturn("global-user");
            common.when(Common::getStudyConnectionsGitCredentialsSecret).thenReturn("global-secret");
            assertEquals("global", sourceForUrl("https://global.example.org/repo.git", owner));
            assertEquals("anonymous", sourceForUrl("https://other.example.org/repo.git", owner));
            common.when(Common::getStudyConnectionsGitCredentialsUsername).thenReturn("invalid:user");
            assertEquals("invalid_global", sourceForUrl("https://global.example.org/repo.git", owner));
            assertEquals("owner", sourceForUrl("https://example.org/repo.git", owner));
            assertEquals("invalid_url", sourceForUrl("https://user:secret@example.org/repo.git", owner));
            assertEquals("none", sourceForUrl(null, owner));
            assertEquals("invalid_url", sourceForUrl("http://example.org/repo.git", owner));
            verifyNoInteractions(encryption);
        }
    }

    private String sourceForUrl(String url, User owner) {
        Study study = new Study();
        study.setOwner(owner);
        {
            var config = study.getConfiguration();
            new StudyConnectionsAccessor(config).setGitUrl(url);
            study.setConfiguration(config);
        }
        return resolver.credentialSource(study);
    }

    @Test
    public void savedStudyCredentialsAndAnonymousOverrideFallback() {
        Study study = new Study();
        study.setOwner(new User("owner", "Owner", "owner@example.org"));
        var connection = new StudyConnectionsAccessor(study.getConfiguration());
        connection.setGitUrl("https://example.org/repo.git");
        study.setConfiguration(connection.getConfiguration());
        connection.setGitCredentials(new GitCredentials("git-user", "https://example.org", "cipher"));
        study.setConfiguration(connection.getConfiguration());
        assertEquals("study", resolver.credentialSource(study));
        connection.setGitUrl("https://other.example.org/repo.git");
        study.setConfiguration(connection.getConfiguration());
        assertEquals("invalid_credentials", resolver.credentialSource(study));
        connection.setAnonymous(true);
        study.setConfiguration(connection.getConfiguration());
        assertEquals("anonymous", resolver.credentialSource(study));
        verifyNoInteractions(encryption);
    }

    private ObjectNode props() {
        return play.libs.Json.newObject().put("url", "https://example.org/repo.git");
    }

    @SuppressWarnings("ResultOfMethodCallIgnored")
    @Test
    public void selectsStudyThenMatchingOwnerThenGlobalThenAnonymous() throws Exception {
        User owner = new User("owner", "Owner", "owner@example.org");
        Study study = new Study();
        study.setId(42L);
        study.setOwner(owner);
        StudyConnectionsAccessor source = new StudyConnectionsAccessor(study.getConfiguration());
        source.setGitUrl(props().path("url").asText());
        study.setConfiguration(source.getConfiguration());
        GitCredentials own = new GitCredentials("owner-git", "https://example.org", "owner-cipher");
        {
            var config = owner.getConfiguration();
            new UserGitCredentialsAccessor(config).set(own);
            owner.setConfiguration(config);
        }
        GitCredentials specific = new GitCredentials("study-git", "https://example.org", "study-cipher");
        source.setGitCredentials(specific);
        study.setConfiguration(source.getConfiguration());
        when(encryption.decrypt(eq("owner-cipher"), anyString())).thenReturn("owner-token");
        when(encryption.decrypt(eq("study-cipher"), anyString())).thenReturn("study-token");
        try (var common = mockStatic(Common.class)) {
            common.when(Common::getStudyConnectionsGitCredentialsOrigin).thenReturn("https://example.org");
            common.when(Common::getStudyConnectionsGitCredentialsUsername).thenReturn("global-git");
            common.when(Common::getStudyConnectionsGitCredentialsSecret).thenReturn("global-token");
            assertCredential(study, "study", "study-git", "study-token");
            source.setGitCredentials(null);
            study.setConfiguration(source.getConfiguration());
            assertCredential(study, "owner", "owner-git", "owner-token");
            own = new GitCredentials(own.username(), "https://other.example.org", own.encryptedSecret());
            {
                var config = owner.getConfiguration();
                new UserGitCredentialsAccessor(config).set(own);
                owner.setConfiguration(config);
            }
            assertCredential(study, "global", "global-git", "global-token");
            common.when(Common::getStudyConnectionsGitCredentialsOrigin).thenReturn("https://other.example.org");
            try (var access = resolver.forExistingStudy(study)) {assertEquals("anonymous", access.source());}
        }
    }

    @SuppressWarnings("ResultOfMethodCallIgnored")
    @Test
    public void validatesGlobalCredentialsOnlyWhenNeededAndNormalizesOrigin() {
        User owner = new User("owner", "Owner", "owner@example.org");
        try (var common = mockStatic(Common.class)) {
            common.when(Common::getStudyConnectionsGitCredentialsOrigin).thenReturn("https://EXAMPLE.org:443");
            common.when(Common::getStudyConnectionsGitCredentialsUsername).thenReturn("user");
            common.when(Common::getStudyConnectionsGitCredentialsSecret).thenReturn("token");
            try (var access = resolver.forStudyCreation(props(), owner)) {assertEquals("global", access.source());}
            common.when(Common::getStudyConnectionsGitCredentialsUsername).thenReturn("invalid:user");
            assertThrows(BadRequestException.class, () -> resolver.forStudyCreation(props(), owner));
            common.when(Common::getStudyConnectionsGitCredentialsOrigin).thenReturn("http://example.org");
            assertThrows(BadRequestException.class, () -> resolver.forStudyCreation(props(), owner));

            var props = props();
            props = (ObjectNode) play.libs.Json.parse("{\"anonymous\":true,\"url\":\"https://example.org/repo.git\"}");
            try (var access = resolver.forStudyCreation(props, owner)) {assertEquals("anonymous", access.source());}
            props = (ObjectNode) play.libs.Json.parse("{\"credentials\":{\"username\":\"study-user\",\"secret\":\"study-token\"},\"url\":\"https://example.org/repo.git\"}");
            try (var access = resolver.forStudyCreation(props, owner)) {assertEquals("study", access.source());}
            GitCredentials credentials = new GitCredentials("owner-user", "https://example.org", "cipher");
            {
                var config = owner.getConfiguration();
                new UserGitCredentialsAccessor(config).set(credentials);
                owner.setConfiguration(config);
            }
            when(encryption.decrypt(eq("cipher"), anyString())).thenReturn("owner-token");
            try (var access = resolver.forStudyCreation(props(), owner)) {assertEquals("owner", access.source());}
        }
    }

    private void assertCredential(Study study, String expectedSource, String username, String token) throws Exception {
        try (var access = resolver.forExistingStudy(study)) {
            assertEquals(expectedSource, access.source());
            var name = new CredentialItem.Username();
            var password = new CredentialItem.Password();
            assertTrue(access.get(new URIish("https://example.org/repo.git"), name, password));
            assertEquals(username, name.getValue());
            assertEquals(token, new String(password.getValue()));
            password.clear();
        }
    }

    @Test
    public void explicitAnonymousBypassesStoredCredentialsAndOriginBindingIncludesPort() throws Exception {
        User owner = new User("owner", "Owner", "owner@example.org");
        var props = props();
        props = (ObjectNode) play.libs.Json.parse("{\"credentials\":{\"username\":\"user\",\"secret\":\"token\"},\"url\":\"https://example.org/repo.git\"}");
        try (var access = resolver.forStudyCreation(props, owner)) {
            assertEquals("study", access.source());
            for (String url : new String[]{"https://other.example.org/repo", "https://example.org:8443/repo", "http://example.org/repo"})
                assertFalse(access.get(new URIish(url), new CredentialItem.Username(), new CredentialItem.Password()));
            assertTrue(access.get(new URIish("https://EXAMPLE.org:443/repo"), new CredentialItem.Username(), new CredentialItem.Password()));
        }
        props = (ObjectNode) play.libs.Json.parse("{\"anonymous\":true,\"url\":\"https://example.org/repo.git\"}");
        try (var access = resolver.forStudyCreation(props, owner)) {
            assertEquals("anonymous", access.source());
            assertFalse(access.get(new URIish(props.path("url").asText()), new CredentialItem.Password()));
        }
        verifyNoInteractions(encryption);
    }

    @Test
    public void decryptionFailureDoesNotFallBack() {
        User owner = new User("owner", "Owner", "owner@example.org");
        GitCredentials credentials = new GitCredentials("user", "https://example.org", "broken");
        {
            var config = owner.getConfiguration();
            new UserGitCredentialsAccessor(config).set(credentials);
            owner.setConfiguration(config);
        }
        when(encryption.decrypt(anyString(), anyString())).thenThrow(new IllegalStateException("secret details"));
        BadRequestException error = assertThrows(BadRequestException.class, () -> resolver.forStudyCreation(props(), owner));
        assertTrue(error.getMessage().contains("again"));
        assertFalse(error.getMessage().contains("secret details"));
    }

    @Test
    public void usesGlobalOperationalSettingsAndIgnoresOwnerAnonymous() {
        User owner = new User("owner", "Owner", "owner@example.org");
        owner.setConfiguration(play.libs.Json.parse("{\"git\":{\"timeout\":30,\"anonymous\":true,\"identity\":{\"name\":\"Owner lab\"}}}"));
        Study study = new Study();
        study.setOwner(owner);
        StudyConnectionsAccessor connection = new StudyConnectionsAccessor(study.getConfiguration());
        connection.setGitUrl("https://example.org/study.git");
        study.setConfiguration(connection.getConfiguration());
        study.setConfiguration(play.libs.Json.parse("{\"connections\":{\"git\":{\"timeout\":10,\"identity\":{\"email\":\"lab@example.org\"}}}}"));
        connection = new StudyConnectionsAccessor(study.getConfiguration());
        connection.setGitUrl("https://example.org/study.git");
        study.setConfiguration(connection.getConfiguration());
        try (var common = mockStatic(Common.class)) {
            common.when(Common::getStudyConnectionsGitTimeout).thenReturn(java.time.Duration.ofSeconds(120));
            common.when(Common::getStudyConnectionsGitIdentityName).thenReturn("Global lab");
            common.when(Common::getStudyConnectionsGitIdentityEmail).thenReturn("global@example.org");
            common.when(Common::isStudyConnectionsGitIdentityUseUserDetails).thenReturn(true);
            try (var access = resolver.forExistingStudy(study)) {
                assertEquals("anonymous", access.source());
                assertEquals(120, access.timeout());
                assertEquals("Global lab", access.identityName());
                assertEquals("global@example.org", access.identityEmail());
                assertTrue(access.useUserDetails());
                study.setConfiguration(play.libs.Json.newObject());
                connection = new StudyConnectionsAccessor(study.getConfiguration());
                connection.setGitUrl("https://example.org/study.git");
                study.setConfiguration(connection.getConfiguration());
                assertEquals(120, access.timeout());
            }
        }
        try (var common = mockStatic(Common.class)) {
            common.when(Common::getStudyConnectionsGitCredentialsOrigin).thenReturn("https://example.org");
            common.when(Common::getStudyConnectionsGitCredentialsUsername).thenReturn("global");
            common.when(Common::getStudyConnectionsGitCredentialsSecret).thenReturn("token");
            study.setConfiguration(play.libs.Json.parse("{\"connections\":{\"git\":{\"anonymous\":false}}}"));
            connection = new StudyConnectionsAccessor(study.getConfiguration());
            connection.setGitUrl("https://example.org/study.git");
            study.setConfiguration(connection.getConfiguration());
            try (var access = resolver.forExistingStudy(study)) {assertEquals("global", access.source());}
        }
    }

    @Test
    public void anonymousIsStudyOnlyForExistingAndNewStudies() {
        User owner = new User("owner", "Owner", "owner@example.org");
        owner.setConfiguration(play.libs.Json.parse("{\"git\":{\"anonymous\":true}}"));
        Study study = new Study();
        study.setOwner(owner);
        {
            var config = study.getConfiguration();
            new StudyConnectionsAccessor(config).setGitUrl("https://example.org/study.git");
            study.setConfiguration(config);
        }
        try (var common = mockStatic(Common.class)) {
            common.when(Common::getStudyConnectionsGitCredentialsOrigin).thenReturn("https://example.org");
            common.when(Common::getStudyConnectionsGitCredentialsUsername).thenReturn("global");
            common.when(Common::getStudyConnectionsGitCredentialsSecret).thenReturn("token");
            try (var access = resolver.forExistingStudy(study)) {assertEquals("global", access.source());}
            var props = props();
            try (var access = resolver.forStudyCreation(props, owner)) {assertEquals("global", access.source());}
            props = props();
            try (var access = resolver.forStudyCreation(props, owner)) {assertEquals("global", access.source());}
            props = (ObjectNode) play.libs.Json.parse("{\"anonymous\":true,\"url\":\"https://example.org/repo.git\"}");
            try (var access = resolver.forStudyCreation(props, owner)) {assertEquals("anonymous", access.source());}
            {
                var config = study.getConfiguration();
                new StudyConnectionsAccessor(config).setAnonymous(true);
                study.setConfiguration(config);
            }
            try (var access = resolver.forExistingStudy(study)) {assertEquals("anonymous", access.source());}
            {
                var config = study.getConfiguration();
                new StudyConnectionsAccessor(config).setAnonymous(false);
                study.setConfiguration(config);
            }
            try (var access = resolver.forExistingStudy(study)) {assertEquals("global", access.source());}
        }
    }

    @Test
    public void creationValidationDoesNotMutateSubmittedSettings() {
        var git = props();
        git.putObject("credentials").put("username", "git").put("secret", "submitted-secret");
        var before = git.deepCopy();
        try (var access = resolver.forStudyCreation(git, new User("owner", "Owner", "owner@example.org"))) {
            assertEquals("study", access.source());
            assertEquals(before, git);
            assertFalse(git.path("credentials").has("origin"));
        }
    }
}
