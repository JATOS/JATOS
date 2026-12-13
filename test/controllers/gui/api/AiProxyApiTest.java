package controllers.gui.api;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.Test;
import play.libs.Json;
import testutils.JatosTest;

import static org.assertj.core.api.Assertions.assertThat;

public class AiProxyApiTest extends JatosTest {

    @Test
    public void globalDefaultsExposeOnlyTheIntendedSupportedPaths() {
        var defaults = java.util.Map.of(
                "openai", java.util.List.of("/v1/responses", "/v1/chat/completions", "/v1/embeddings", "/v1/audio/speech", "/v1/images/generations", "/v1/responses/input_tokens"),
                "anthropic", java.util.List.of("/v1/messages", "/v1/messages/count_tokens"),
                "gemini", java.util.List.of("/v1/models/*:generateContent", "/v1/models/*:embedContent", "/v1/models/*:countTokens"),
                "mistral", java.util.List.of("/v1/chat/completions", "/v1/embeddings", "/v1/responses/input_tokens"),
                "openaiCompatible", java.util.List.of("/v1/chat/completions", "/v1/completions", "/v1/embeddings", "/v1/responses/input_tokens", "/tokenize"));
        var response = api("/jatos/api/v1/users/" + admin.getId() + "/ai/properties").get();
        assertThat(response.getStatus()).isEqualTo(200);
        for (var entry : defaults.entrySet()) {
            var paths = response.asJson().path("data").path(entry.getKey()).path("inheritedProperties").path("allowedPaths");
            assertThat(paths).isEqualTo(Json.toJson(entry.getValue()));
        }
    }

    @Test
    public void userRoutesPatchReadRemoveAndRejectOtherUsers() {
        String base = "/jatos/api/v1/users/" + admin.getId() + "/ai/properties";
        for (String provider : new String[]{"openai", "anthropic", "gemini", "mistral", "openaiCompatible"}) {
            var properties = Json.newObject().put("allowed", false).<ObjectNode>set("allowedPaths", Json.newArray().add("/v1/messages"))
                    .put("callLimit", 10).put("timeoutSeconds", 180);
            if (provider.equals("anthropic")) properties.put("apiVersion", "2026-10-21");
            assertThat(api(base).patch(Json.newObject().set(provider, properties)).getStatus()).isEqualTo(200);
            assertThat(api(base).get().asJson().path("data").path(provider).path("configured").asBoolean()).isTrue();
            assertThat(api(base).patch(Json.newObject().putNull(provider)).getStatus()).isEqualTo(200);
            assertThat(api(base).get().asJson().path("data").path(provider).path("configured").asBoolean()).isFalse();
        }
        var other = createUser("ai-other");
        String otherPath = "/jatos/api/v1/users/" + other.getId() + "/ai/properties";
        assertThat(api(otherPath).get().getStatus()).isEqualTo(403);
        assertThat(api(otherPath).patch(Json.newObject()).getStatus()).isEqualTo(403);
        assertThat(api(base).patch(Json.newObject().putNull("unknown")).getStatus()).isEqualTo(400);
    }

    @Test
    public void studyRoutesPatchReadAndRemove() throws Exception {
        var study = importAndGetExampleStudy();
        var other = createUser("ai-non-owner");
        for (String provider : new String[]{"openai", "anthropic", "gemini", "mistral", "openaiCompatible"}) {
            String path = "/jatos/api/v1/studies/" + study.getId() + "/ai/properties";
            var properties = Json.newObject().put("allowed", false).<ObjectNode>set("allowedPaths", Json.newArray().add("/v1/"))
                    .put("callLimit", 10).put("timeoutSeconds", 180);
            if (provider.equals("anthropic")) properties.put("apiVersion", "2026-10-21");
            assertThat(api(path).patch(Json.newObject().set(provider, properties)).getStatus()).isEqualTo(200);
            assertThat(api(path).get().asJson().path("data").path(provider).path("configured").asBoolean()).isTrue();
            assertThat(api(path).patch(Json.newObject().putNull(provider)).getStatus()).isEqualTo(200);
            assertThat(api(path).get().asJson().path("data").path(provider).path("configured").asBoolean()).isFalse();
            assertThat(api(path).token(createApiToken(other)).patch(Json.newObject().set(provider, properties)).getStatus()).isEqualTo(403);
        }
    }

    @Test
    public void updatesRequireOneProviderAndPreserveOtherProviders() throws Exception {
        var study = importAndGetExampleStudy();
        for (String path : new String[]{"/jatos/api/v1/users/" + admin.getId() + "/ai/properties",
                "/jatos/api/v1/studies/" + study.getId() + "/ai/properties"}) {
            var properties = Json.newObject().put("allowed", true).put("secret", "test-only-key")
                    .<ObjectNode>set("allowedPaths", Json.newArray().add("/v1/")).put("callLimit", 10).put("timeoutSeconds", 180);
            assertThat(api(path).patch(Json.newObject().set("openai", properties)).getStatus()).isEqualTo(200);
            var response = api(path).patch(Json.newObject().set("gemini", properties));
            assertThat(response.getStatus()).isEqualTo(200);
            var initial = response.asJson().path("data");
            assertThat(initial.size()).isEqualTo(5);
            assertThat(initial.path("openai").path("hasSecret").asBoolean()).isTrue();
            assertThat(initial.toString()).doesNotContain("test-only-key", "encryptedSecret");

            // Reject malformed requests without changing either provider.
            for (String invalid : new String[]{"null", "[]", "true", "{}",
                    "{\"openai\":null,\"gemini\":null}", "{\"unknown\":null}", "{\"mistral\":{\"allowed\":true}}"}) {
                assertThat(api(path).patch(Json.parse(invalid)).getStatus()).isEqualTo(400);
                assertThat(api(path).get().asJson().path("data")).isEqualTo(initial);
            }

            properties.remove("secret");
            properties.put("callLimit", 20);
            response = api(path).patch(Json.newObject().set("gemini", properties));
            assertThat(response.getStatus()).isEqualTo(200);
            var updated = response.asJson().path("data");
            assertThat(updated.path("openai")).isEqualTo(initial.path("openai"));
            assertThat(updated.path("gemini").path("hasSecret").asBoolean()).isTrue();
            assertThat(updated.path("gemini").path("properties").path("callLimit").asInt()).isEqualTo(20);
            assertThat(updated.path("anthropic")).isEqualTo(initial.path("anthropic"));
            var removed = api(path).patch(Json.newObject().putNull("openai"));
            assertThat(removed.getStatus()).isEqualTo(200);
            assertThat(removed.asJson().path("data").path("openai").path("configured").asBoolean()).isFalse();
            assertThat(removed.asJson().path("data").path("gemini")).isEqualTo(updated.path("gemini"));
            assertThat(api(path).patch(Json.newObject().putNull("gemini")).getStatus()).isEqualTo(200);
        }
    }

    @Test
    public void openaiCompatibleAcceptsKeylessConfigurationButRejectsScopedServerAddresses() throws Exception {
        var study = importAndGetExampleStudy();
        for (String path : new String[]{"/jatos/api/v1/users/" + admin.getId() + "/ai/properties",
                "/jatos/api/v1/studies/" + study.getId() + "/ai/properties"}) {
            var properties = Json.newObject().put("allowed", true).<ObjectNode>set("allowedPaths", Json.newArray().add("/v1/"))
                    .put("callLimit", 10).put("timeoutSeconds", 180);
            var input = Json.newObject().set("openaiCompatible", properties);
            var response = api(path).patch(input);
            assertThat(response.getStatus()).isEqualTo(200);
            var status = response.asJson().path("data").path("openaiCompatible");
            assertThat(status.path("configured").asBoolean()).isTrue();
            assertThat(status.path("hasSecret").asBoolean()).isFalse();
            properties.put("serverUrl", "http://participant-chosen-server");
            assertThat(api(path).patch(input).getStatus()).isEqualTo(400);
            assertThat(api(path).get().asJson().path("data").path("openaiCompatible")).isEqualTo(status);
            assertThat(api(path).patch(Json.newObject().putNull("openaiCompatible")).getStatus()).isEqualTo(200);
        }
    }

}
