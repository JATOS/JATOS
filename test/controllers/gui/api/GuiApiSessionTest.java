package controllers.gui.api;

import com.fasterxml.jackson.databind.JsonNode;
import exceptions.common.ForbiddenException;
import exceptions.common.NotFoundException;
import models.common.Study;
import models.common.User;
import org.junit.Test;
import play.libs.Json;
import play.mvc.Http;
import play.mvc.Result;
import testutils.JatosTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static play.test.Helpers.*;

/**
 * Checks the API contracts used by GUI callers with session authentication rather than bearer tokens.
 */
public class GuiApiSessionTest extends JatosTest {

    private Http.RequestBuilder request(User user, String method, String path) {
        String csrf = application.injector().instanceOf(play.filters.csrf.CSRF.TokenProvider.class).generateToken();
        return fakeRequest(method, "/jatos/api/v1" + path)
                .header("Cookie", "PLAY_SESSION=test-session")
                .cookie(Http.Cookie.builder("PLAY_SESSION", "test-session").build())
                .session("username", user.getUsername())
                .session("sessionVersion", String.valueOf(user.getSessionVersion()))
                .session("signinTime", String.valueOf(System.currentTimeMillis()))
                .session("lastActivityTime", String.valueOf(System.currentTimeMillis()))
                .session("csrfToken", csrf)
                .header("Csrf-Token", csrf);
    }

    private JsonNode ok(Http.RequestBuilder request) {
        Result result = route(application, request);
        assertThat(result.status()).as(contentAsString(result)).isEqualTo(OK);
        return Json.parse(contentAsString(result));
    }

    @Test
    public void titleOnlyStudyCreationWorksWithSessionAndCsrf() {
        User user = createUser("gui-study-creator");
        String path = "/studies?renameAssets=false";
        var body = Json.newObject().put("title", "New study ä 日本語");
        assertThat(route(application, request(user, POST, path)
                .header("Csrf-Token", "invalid").bodyJson(body)).status()).isEqualTo(FORBIDDEN);

        Result result = route(application, request(user, POST, path).bodyJson(body));
        assertThat(result.status()).as(contentAsString(result)).isEqualTo(CREATED);
        JsonNode data = Json.parse(contentAsString(result)).path("data");
        assertThat(data.path("id").asLong()).isPositive();
        assertThat(data.path("title").asText()).isEqualTo(body.path("title").asText());
        Study study = getStudy(data.path("id").asLong());
        assertThat(study.getOwner().getUsername()).isEqualTo(user.getUsername());
        assertThat(study.getBatchList()).hasSize(1);
        assertThat(study.getComponentList()).isEmpty();
        assertThat(study.getDirName()).isEqualTo(study.getUuid());
        assertThat(java.nio.file.Files.isDirectory(java.nio.file.Path.of(
                general.common.Common.getStudyAssetsRootPath(), study.getDirName()))).isTrue();
        assertThat(route(application, request(user, GET, "/studies/" + study.getId() + "/properties"))
                .status()).isEqualTo(OK);
    }

    @Test
    public void statusAndTokenManagementWorkWithSessions() {
        assertThat(ok(request(admin, GET, "/admin/status")).path("data").path("userCount").asInt())
                .isGreaterThanOrEqualTo(1);
        User user = createUser("gui-token-owner");
        createApiToken(user);
        String listPath = "/users/" + user.getId() + "/tokens";
        JsonNode tokens = ok(request(user, GET, listPath)).path("data");
        assertThat(tokens.size()).isEqualTo(1);
        String tokenPath = "/tokens/" + tokens.get(0).path("id").asLong();
        assertThat(route(application, request(user, "PATCH", tokenPath)
                .header("Csrf-Token", "invalid")
                .bodyJson(Json.newObject().put("active", false))).status()).isEqualTo(FORBIDDEN);
        assertThat(ok(request(user, GET, listPath)).path("data").get(0).path("active").asBoolean()).isTrue();
        assertThat(ok(request(user, "PATCH", tokenPath).bodyJson(Json.newObject().put("active", false)))
                .path("data").path("active").asBoolean()).isFalse();
        assertThat(ok(request(user, GET, listPath)).path("data").get(0).path("active").asBoolean()).isFalse();

        User other = createUser("gui-token-other");
        assertThatThrownBy(() -> route(application, request(other, GET, listPath)))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> route(application, request(other, DELETE, tokenPath)))
                .isInstanceOf(ForbiddenException.class);
        ok(request(user, DELETE, tokenPath));
        assertThat(ok(request(user, GET, listPath)).path("data").size()).isZero();
    }

    @Test
    public void descriptionLinkActivationAndComponentDeletionWorkWithSessions() {
        Study study = importAndGetExampleStudy();
        String propertiesPath = "/studies/" + study.getId() + "/properties";
        String description = "# Updated description\nUnicode: ä & **example**";
        JsonNode updated = ok(request(admin, "PATCH", propertiesPath)
                .bodyJson(Json.newObject().put("description", description))).path("data");
        assertThat(updated.path("description").asText()).isEqualTo(description);
        assertThat(updated.path("title").asText()).isEqualTo(study.getTitle());
        assertThat(ok(request(admin, GET, propertiesPath)).path("data").path("description").asText())
                .isEqualTo(description);

        JsonNode codes = ok(request(admin, POST, "/studies/" + study.getId() + "/studyCodes")
                .bodyJson(Json.newObject().put("type", "PersonalSingle").put("amount", 1))).path("data");
        String codePath = "/studyCodes/" + codes.get(0).asText();
        assertThat(ok(request(admin, "PATCH", codePath).bodyJson(Json.newObject().put("active", false)))
                .path("data").path("active").asBoolean()).isFalse();
        assertThat(ok(request(admin, GET, codePath)).path("data").path("active").asBoolean()).isFalse();

        String componentPath = "/components/" + study.getComponentList().get(0).getId();
        ok(request(admin, DELETE, componentPath));
        assertThatThrownBy(() -> route(application, request(admin, GET, componentPath)))
                .isInstanceOf(NotFoundException.class);
    }
}
