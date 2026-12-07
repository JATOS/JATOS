package configuration.common;

import models.common.User;
import org.junit.Test;
import play.libs.Json;

import static org.junit.Assert.*;

public class UserGitCredentialsAccessorTest {

    @Test
    public void modifiesOnlyTheSuppliedConfigurationUntilExplicitlySaved() {
        User user = new User("owner", "Owner", "owner@example.org");
        var config = Json.newObject();
        config.put("other", "keep");
        var accessor = new UserGitCredentialsAccessor(config);
        var first = new GitCredentials("git-user", "https://example.org", "first-cipher");
        accessor.set(first);
        assertEquals(first, accessor.get());
        assertNull(new UserGitCredentialsAccessor(user.getConfiguration()).get());
        user.setConfiguration(config);
        assertEquals(first, new UserGitCredentialsAccessor(user.getConfiguration()).get());
        accessor.remove();
        assertNull(accessor.get());
        assertEquals("keep", config.path("other").asText());
        assertNotNull(new UserGitCredentialsAccessor(user.getConfiguration()).get());
    }
}
