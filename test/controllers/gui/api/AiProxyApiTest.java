package controllers.gui.api;

import org.junit.Test;
import play.libs.Json;
import testutils.JatosTest;

import static org.assertj.core.api.Assertions.assertThat;

public class AiProxyApiTest extends JatosTest {

    @Test
    public void userRoutesPatchReadRemoveAndRejectOtherUsers() {
        String base = "/jatos/api/v1/users/" + admin.getId() + "/ai/";
        for (String provider : new String[]{"openai", "anthropic"}) {
            var properties = Json.newObject().put("allowed", false).put("urlBasePath", "/v1/messages")
                    .put("callLimit", 10).put("timeoutSeconds", 180);
            if (provider.equals("anthropic")) properties.put("apiVersion", "2026-10-21");
            assertThat(api(base + provider + "/properties").patch(properties).getStatus()).isEqualTo(200);
            assertThat(api(base + provider + "/properties").get().asJson().path("data").path("configured").asBoolean()).isTrue();
            assertThat(api(base + provider + "/properties").patch(Json.parse("null")).getStatus()).isEqualTo(200);
            assertThat(api(base + provider + "/properties").get().asJson().path("data").path("configured").asBoolean()).isFalse();
        }
        var other = createUser("ai-other");
        String otherPath = "/jatos/api/v1/users/" + other.getId() + "/ai/openai/properties";
        assertThat(api(otherPath).get().getStatus()).isEqualTo(403);
        assertThat(api(otherPath).patch(Json.parse("null")).getStatus()).isEqualTo(403);
        assertThat(api(base + "unknown/properties").get().getStatus()).isEqualTo(400);
    }

    @Test
    public void studyRoutesPatchReadAndRemove() throws Exception {
        var study = importAndGetExampleStudy();
        String path = "/jatos/api/v1/studies/" + study.getId() + "/ai/openai/properties";
        var properties = Json.newObject().put("allowed", false).put("urlBasePath", "/v1/responses")
                .put("callLimit", 10).put("timeoutSeconds", 180);
        assertThat(api(path).patch(properties).getStatus()).isEqualTo(200);
        assertThat(api(path).get().asJson().path("data").path("configured").asBoolean()).isTrue();
        assertThat(api(path).patch(Json.parse("null")).getStatus()).isEqualTo(200);
        assertThat(api(path).get().asJson().path("data").path("configured").asBoolean()).isFalse();
        var other = createUser("ai-non-owner");
        assertThat(api(path).token(createApiToken(other)).patch(properties).getStatus()).isEqualTo(403);
    }
}
