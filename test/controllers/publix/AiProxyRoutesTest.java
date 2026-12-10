package controllers.publix;

import org.junit.Test;
import play.mvc.Http;
import testutils.JatosTest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static play.test.Helpers.route;

public class AiProxyRoutesTest extends JatosTest {

    @Test
    public void extractedRoutesStillReachBothProxies() {
        for (String provider : new String[]{"openai", "anthropic"}) {
            for (String method : new String[]{"GET", "POST", "DELETE"}) {
                for (String suffix : new String[]{"", "/messages"}) {
                    String url = "/publix/api/v1/studyResults/missing-run/" + provider + suffix;
                    var result = route(application, new Http.RequestBuilder().method(method).uri(url));
                    assertNotNull(method + " " + url, result);
                    // The proxy rejects a missing study run; a routing failure would return 404.
                    assertEquals(method + " " + url, 403, result.status());
                }
            }
        }
    }
}
