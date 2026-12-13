package controllers.publix;

import org.junit.Test;
import play.mvc.Http;
import testutils.JatosTest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static play.test.Helpers.route;

public class AiProxyRoutesTest extends JatosTest {

    @Test
    public void fullPathRoutesReachAllProxies() {
        for (String provider : new String[]{"openai", "anthropic", "gemini", "mistral"}) {
            for (String method : new String[]{"POST"}) {
                String endpoint = provider.equals("gemini") ? "/v1/models/gemini-2.5-flash:generateContent" : "/v1/messages";
                for (String suffix : new String[]{endpoint}) {
                    String url = "/publix/api/v1/studyResults/missing-run/" + provider + suffix;
                    var result = route(application, new Http.RequestBuilder().method(method).uri(url));
                    assertNotNull(method + " " + url, result);
                    // The proxy rejects a missing study run; a routing failure would return 404.
                    assertEquals(method + " " + url, 403, result.status());
                }
            }
        }
    }
    @Test
    public void providersRequireAnEndpointPath() {
        var router = application.injector().instanceOf(apiPublix.Routes.class);
        for (String provider : new String[]{"openai", "anthropic", "gemini", "mistral", "openaiCompatible"}) {
            var request = new Http.RequestBuilder().method("POST")
                    .uri("/publix/api/v1/studyResults/run/" + provider).build();
            assertFalse(router.routes().isDefinedAt(request.asScala()));
        }
    }

    @Test
    public void allProvidersOnlyRoutePostRequests() {
        var router = application.injector().instanceOf(apiPublix.Routes.class);
        for (String provider : new String[]{"openai", "anthropic", "gemini", "mistral", "openaiCompatible"}) {
            String base = "/publix/api/v1/studyResults/missing-run/" + provider;
            for (String method : new String[]{"GET", "DELETE", "PUT", "PATCH", "HEAD", "OPTIONS"}) {
                // The root router also has a generic study-assets GET fallback; inspect the API router itself.
                assertFalse(router.routes().isDefinedAt(new Http.RequestBuilder().method(method)
                        .uri(base + "/v1/chat/completions").build().asScala()));
            }
        }
    }

}
