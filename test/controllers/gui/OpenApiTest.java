package controllers.gui;

import general.common.Common;
import org.junit.Test;
import play.mvc.Http;
import testutils.JatosTest;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static play.test.Helpers.*;

public class OpenApiTest extends JatosTest {

    @Test
    public void servesBothSpecificationsAndResearcherAlias() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        try (var common = mockStatic(Common.class, CALLS_REAL_METHODS)) {
            common.when(Common::getBasepath).thenReturn(root.toString());
            for (String endpoint : new String[]{"/openapi.yaml", "/jatos-api.yaml", "/publix-openapi.yaml"}) {
                var response = route(application, new Http.RequestBuilder().method("GET").uri(endpoint));
                assertNotNull(endpoint, response);
                assertEquals(endpoint, 200, response.status());
                assertEquals("text/yaml", response.contentType().orElse(""));
                String file = endpoint.equals("/publix-openapi.yaml") ? "publix-api.yaml" : "jatos-api.yaml";
                assertEquals(Files.readString(root.resolve(file)), contentAsString(response));
            }
        }
    }
}
