package controllers.gui.api;

import configuration.common.UserGitCredentialsAccessor;

import com.fasterxml.jackson.databind.node.ObjectNode;
import models.common.Study;
import models.common.User;
import org.junit.Test;
import play.libs.Json;
import services.gui.importexport.GitCredentialsService;
import testutils.JatosTest;

import static org.assertj.core.api.Assertions.assertThat;
import static play.test.Helpers.OK;

public class UserApiTest extends JatosTest {

    private ObjectNode credentialUpdate(String secret) {
        var body = Json.newObject();
        body.putObject("git").putObject("credentials").put("origin", "https://github.com")
                .put("username", "git-user").put("secret", secret);
        return body;
    }

    @Test
    public void settingsValidationReturnsErrorsForIndividualFields() {
        String path = "/jatos/api/v1/users/" + admin.getId();
        var profile = api(path).patch(Json.newObject().put("name", "").put("email", "<b>invalid</b>"));
        assertThat(profile.getStatus()).isEqualTo(400);
        var fields = profile.asJson().path("error").path("fields");
        assertThat(fields.path("name").isArray()).isTrue();
        assertThat(fields.path("email").isArray()).isTrue();
        assertThat(profile.asJson().path("error").path("code").asText()).isEqualTo("VALIDATION_ERROR");

        var invalidOrigin = credentialUpdate("private-token");
        ((ObjectNode) invalidOrigin.path("git").path("credentials")).put("origin", "http://github.com");
        var origin = api(path).patch(invalidOrigin);
        assertThat(origin.getStatus()).isEqualTo(400);
        assertThat(origin.asJson().path("error").path("fields").path("git.credentials.origin").isArray()).isTrue();
        assertThat(origin.getBody()).doesNotContain("private-token");

        var invalidUsername = credentialUpdate("private-token");
        ((ObjectNode) invalidUsername.path("git").path("credentials")).put("username", "");
        var username = api(path).patch(invalidUsername);
        assertThat(username.getStatus()).isEqualTo(400);
        assertThat(username.asJson().path("error").path("fields").path("git.credentials.username").isArray()).isTrue();
        var secret = api(path).patch(credentialUpdate(""));
        assertThat(secret.getStatus()).isEqualTo(400);
        assertThat(secret.asJson().path("error").path("fields").path("git.credentials.secret").isArray()).isTrue();
        assertThat(api(path).get().asJson().path("data").path("git").path("credentials").hasNonNull("origin")).isFalse();
    }

    @Test
    public void gitCredentialsChangesAreLimitedToTheAuthenticatedUser() {
        User user = createUser("git-credentials-owner");
        String path = "/jatos/api/v1/users/" + user.getId();
        String token = createApiToken(user);
        assertThat(api(path).token(token).patch(credentialUpdate("personal-token")).getStatus()).isEqualTo(OK);
        assertThat(api(path).get().asJson().path("data").has("git")).isFalse();
        assertThat(api(path).patch(credentialUpdate("admin-token")).getStatus()).isEqualTo(403);
        var removal = Json.newObject();
        removal.putObject("git").putNull("credentials");
        assertThat(api(path).patch(removal).getStatus()).isEqualTo(403);
        assertThat(api(path).token(token).get().asJson().path("data").path("git").path("credentials").hasNonNull("origin")).isTrue();
        assertThat(api(path).token(token).patch(removal).getStatus()).isEqualTo(OK);
    }

    @Test
    public void ownSettingsSupportGitCredentialUpdatesWithoutExposingSecrets() {
        String path = "/jatos/api/v1/users/" + admin.getId();
        var saved = api(path).patch(credentialUpdate("first-token").put("name", "New name"));
        assertThat(saved.getStatus()).isEqualTo(OK);
        assertThat(saved.asJson().path("data").path("name").asText()).isEqualTo("New name");
        assertThat(saved.asJson().path("data").path("git").path("credentials").hasNonNull("origin")).isTrue();
        assertThat(saved.asJson().path("data").path("git").path("credentials").size()).isEqualTo(2);
        assertThat(saved.asJson().path("data").path("git").path("credentials").has("configured")).isFalse();
        assertThat(saved.getBody()).doesNotContain("first-token", "encryptedSecret");
        assertThat(api(path).patch(Json.newObject().put("email", "test@example.org")).getStatus()).isEqualTo(OK);
        assertThat(api(path).get().asJson().path("data").path("git").path("credentials").hasNonNull("origin")).isTrue();

        var replacement = credentialUpdate("replacement-token");
        assertThat(api(path).patch(replacement).getStatus()).isEqualTo(OK);
        var preserve = credentialUpdate("");
        assertThat(api(path).patch(preserve).getStatus()).isEqualTo(OK);
        var loaded = api(path).get();
        assertThat(loaded.asJson().path("data").path("git").path("credentials").path("username").asText()).isEqualTo("git-user");
        assertThat(loaded.getBody()).doesNotContain("replacement-token", "encryptedSecret");
        var removal = Json.newObject();
        removal.putObject("git").putNull("credentials");
        assertThat(api(path).patch(removal).getStatus()).isEqualTo(OK);
        assertThat(api(path).get().asJson().path("data").path("git").path("credentials").hasNonNull("origin")).isFalse();
    }

    @Test
    public void invalidSettingsLeaveBothProfileAndCredentialsUnchanged() {
        String path = "/jatos/api/v1/users/" + admin.getId();
        assertThat(api(path).patch(credentialUpdate("original-token")).getStatus()).isEqualTo(OK);
        String originalName = api(path).get().asJson().path("data").path("name").asText();
        var invalidCredentials = credentialUpdate("").put("name", "Should not be saved");
        ((ObjectNode) invalidCredentials.path("git").path("credentials")).put("username", "changed");
        assertThat(api(path).patch(invalidCredentials).getStatus()).isEqualTo(400);
        assertThat(api(path).get().asJson().path("data").path("name").asText()).isEqualTo(originalName);
        assertThat(api(path).patch(credentialUpdate("replacement-token").put("name", "")).getStatus()).isEqualTo(400);
        var conflicting = credentialUpdate("replacement-token");
        ((ObjectNode) conflicting.path("git").path("credentials")).put("removeCredentials", true);
        assertThat(api(path).patch(conflicting).getStatus()).isEqualTo(400);
        var crypto = application.injector().instanceOf(utils.common.GitCredentialsEncryption.class);
        jpaApi.withTransaction(em -> {
            var credentials = new UserGitCredentialsAccessor(em.find(User.class, admin.getUsername()).getConfiguration()).get();
            assertThat(crypto.decrypt(credentials.encryptedSecret(), GitCredentialsService.encryptionContext("user:" + admin.getUsername(), credentials)))
                    .isEqualTo("original-token");
        });
    }

    @Test
    public void externalAccountsCanUpdateCredentialsButNotTheirProfile() {
        User user = createUser("external-git-owner");
        jpaApi.withTransaction(em -> {em.find(User.class, user.getUsername()).setAuthMethod(User.AuthMethod.OIDC);});
        String token = createApiToken(user);
        String path = "/jatos/api/v1/users/" + user.getId();
        assertThat(api(path).token(token).patch(credentialUpdate("token")).getStatus()).isEqualTo(OK);
        assertThat(api(path).token(token).patch(Json.newObject().put("name", "Changed")).getStatus()).isEqualTo(403);
    }

    @Test
    public void settingsRequireAuthenticationAndValidInput() {
        String path = "/jatos/api/v1/users/" + admin.getId();
        assertThat(api(path).noAuth().get().getStatus()).isEqualTo(401);
        assertThat(api(path).noAuth().patch(credentialUpdate("token")).getStatus()).isEqualTo(401);
        assertThat(api(path).patch(Json.newArray()).getStatus()).isEqualTo(400);
        assertThat(api(path).patch(Json.newObject().putNull("gitCredentials")).getStatus()).isEqualTo(400);
        var legacy = Json.newObject();
        legacy.putObject("gitCredentials").put("origin", "https://github.com").put("username", "git-user").put("secret", "token");
        assertThat(api(path).patch(legacy).getStatus()).isEqualTo(400);
        var mixed = credentialUpdate("token");
        mixed.set("gitCredentials", legacy.get("gitCredentials"));
        assertThat(api(path).patch(mixed).getStatus()).isEqualTo(400);
    }

    @Test
    public void deletionReturnsOwnershipReassignments() {
        Study study = importAndGetExampleStudy();
        User owner = createUser("departing-owner");
        String studyPath = "/jatos/api/v1/studies/" + study.getId();
        assertThat(api(studyPath + "/members/" + owner.getId()).put(Json.newObject()).getStatus()).isEqualTo(OK);
        assertThat(api(studyPath + "/owner/" + owner.getId()).put(Json.newObject()).getStatus()).isEqualTo(OK);

        var response = api("/jatos/api/v1/users/" + owner.getId()).delete();
        assertThat(response.getStatus()).isEqualTo(OK);
        assertThat(response.asJson().path("message").asText()).isEqualTo("User deleted successfully");
        var changes = response.asJson().path("data").path("ownershipReassignments");
        assertThat(changes.isArray()).isTrue();
        assertThat(changes.size()).isEqualTo(1);
        assertThat(changes.get(0).path("studyId").asLong()).isEqualTo(study.getId());
        assertThat(changes.get(0).path("studyTitle").asText()).isEqualTo(study.getTitle());
        assertThat(changes.get(0).path("newOwnerUsername").asText()).isEqualTo(admin.getUsername());
    }

    @Test
    public void deletionWithoutReassignmentReturnsEmptyArray() {
        User user = createUser("no-studies");
        var response = api("/jatos/api/v1/users/" + user.getId()).delete();
        assertThat(response.getStatus()).isEqualTo(OK);
        var changes = response.asJson().path("data").path("ownershipReassignments");
        assertThat(changes.isArray()).isTrue();
        assertThat(changes.size()).isZero();
    }

    @Test
    public void gitPatchesPreserveOmittedFieldsAndRejectUnknownSettings() {
        String path = "/jatos/api/v1/users/" + admin.getId();
        assertThat(api(path).patch(credentialUpdate("first-token")).getStatus()).isEqualTo(OK);
        assertThat(api(path).patch(Json.parse("{\"git\":{}}")).getStatus()).isEqualTo(OK);
        assertThat(api(path).patch(Json.parse("{\"git\":{\"credentials\":{\"secret\":\"replacement\"}}}")).getStatus()).isEqualTo(OK);
        var data = api(path).get().asJson().path("data");
        assertThat(data.path("git").path("credentials").path("username").asText()).isEqualTo("git-user");
        assertThat(data.path("git").path("credentials").path("origin").asText()).isEqualTo("https://github.com");
        assertThat(data.has("config")).isFalse();
        assertThat(data.toString()).doesNotContain("replacement", "encryptedSecret");
        assertThat(data.path("effectiveConfig").has("anonymous")).isFalse();
        for (String invalid : java.util.List.of(
                "{\"git\":{\"anonymous\":true}}", "{\"git\":{\"timeout\":30}}",
                "{\"git\":{\"unknown\":null}}", "{\"git\":[]}", "{\"config\":{}}",
                "{\"git\":{\"credentials\":{\"username\":\"changed\"}}}",
                "{\"git\":{\"credentials\":{\"origin\":\"https://other.example\"}}}",
                "{\"git\":{\"credentials\":{\"encryptedSecret\":\"cipher\"}}}")) {
            assertThat(api(path).patch(Json.parse(invalid)).getStatus()).isEqualTo(400);
        }
        assertThat(api(path).patch(Json.parse("{\"git\":null}")).getStatus()).isEqualTo(OK);
        assertThat(api(path).get().asJson().path("data").path("git").isNull()).isTrue();
    }
}
