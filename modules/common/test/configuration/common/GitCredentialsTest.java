package configuration.common;

import models.common.User;
import org.junit.Test;
import play.libs.Json;

import static org.junit.Assert.*;

public class GitCredentialsTest {

    @Test
    public void readsStoredCredentialsWithoutExposingCiphertext() {
        User user = new User("owner", "Owner", "owner@example.org");
        var json = Json.newObject().put("username", "git-user").put("origin", "https://example.org")
                .put("encryptedSecret", "private-ciphertext");
        var credentials = GitCredentials.from(json);
        assertEquals("git-user", credentials.username());
        assertEquals("https://example.org", credentials.origin());
        assertEquals(json, credentials.asJson());
        assertFalse(credentials.toString().contains("private-ciphertext"));
        assertFalse(Json.toJson(credentials).toString().contains("private-ciphertext"));
        assertNull(GitCredentials.from(Json.newObject().path("credentials")));
    }
}
