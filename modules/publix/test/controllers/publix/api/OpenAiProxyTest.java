package controllers.publix.api;

import configuration.common.AiProvider;
import configuration.common.AiProxyConfiguration;
import daos.common.StudyResultDao;
import org.junit.Before;
import org.junit.Test;
import play.libs.ws.WSClient;
import play.libs.ws.WSRequest;
import play.libs.ws.WSResponse;
import play.mvc.Http;
import services.common.StudyResultUsageService;
import services.publix.AiProxyService;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.mockito.Mockito.*;

public class OpenAiProxyTest {

    private final WSClient ws = mock(WSClient.class);
    private final WSRequest upstream = mock(WSRequest.class, RETURNS_SELF);
    private final StudyResultDao results = mock(StudyResultDao.class);
    private final StudyResultUsageService usage = mock(StudyResultUsageService.class);
    private final AiProxyService configuration = spy(new AiProxyService(results, null, null, usage));
    private final OpenAiProxy proxy = new OpenAiProxy(ws, configuration);

    @Before
    public void setup() {
        when(results.isStudyRunning("run")).thenReturn(true);
        when(usage.checkAndIncrement("run", AiProvider.OPENAI.metric("calls"), 1, 2)).thenReturn(true);
        when(ws.url(anyString())).thenReturn(upstream);
        var response = mock(WSResponse.class);
        when(response.getStatus()).thenReturn(200);
        when(response.getContentType()).thenReturn("application/json");
        when(response.asByteArray()).thenReturn(new byte[0]);
        when(upstream.execute(anyString())).thenReturn(CompletableFuture.completedFuture(response));
    }

    @Test
    public void upstreamFailuresReturnServerErrorAfterOneQuotaIncrement() {
        properties(null, null);
        when(upstream.execute(anyString())).thenReturn(
                CompletableFuture.failedFuture(new IllegalStateException("private upstream details")));
        var request = new Http.RequestBuilder().method("POST").build();
        var result = proxy.proxy(request, "v1/responses", "run").toCompletableFuture().join();
        assertEquals(500, result.status());
        assertFalse(play.test.Helpers.contentAsString(result).contains("private upstream details"));
        verify(usage).checkAndIncrement("run", AiProvider.OPENAI.metric("calls"), 1, 2);
    }

    @Test
    public void rejectsNonJsonBodiesBeforeUsingQuotaOrSendingRequests() {
        properties(null, null);
        for (String contentType : new String[]{"text/plain", "application/octet-stream",
                "application/x-www-form-urlencoded", "multipart/form-data; boundary=test"}) {
            var request = new Http.RequestBuilder().method("POST").bodyText("not JSON")
                    .header("Content-Type", contentType).build();
            assertEquals(415, proxy.proxy(request, "v1/responses", "run").toCompletableFuture().join().status());
        }
        verifyNoInteractions(usage, ws);
    }

    @Test
    public void forwardsJsonWithJsonContentType() {
        properties(null, null);
        var body = play.libs.Json.parse("{\"model\":\"test\"}");
        var request = new Http.RequestBuilder().method("POST").bodyJson(body)
                .header("Content-Type", "application/json; charset=utf-8").build();
        proxy.proxy(request, "v1/responses", "run").toCompletableFuture().join();
        verify(upstream).addHeader("Content-Type", "application/json");
        verify(upstream).setBody(body);
    }

    @Test
    public void bodylessRequestsHaveNoContentType() {
        properties(null, null);
        var request = new Http.RequestBuilder().method("POST").build();
        proxy.proxy(request, "v1/responses", "run").toCompletableFuture().join();
        verify(upstream, never()).addHeader(eq("Content-Type"), anyString());
        verify(upstream, never()).setBody(any(com.fasterxml.jackson.databind.JsonNode.class));
    }

    @Test
    public void rejectsInvalidPathsBeforeUsingQuotaOrSendingRequests() {
        var request = new Http.RequestBuilder().method("POST").build();
        for (String path : new String[]{"../models", "%2e%2e/models", "messages?key=value",
                "messages#fragment", "//models", "messages/../models", "messages\\models"}) {
            assertEquals(400, proxy.proxy(request, path, "run").toCompletableFuture().join().status());
        }
        verifyNoInteractions(usage, ws, results);
    }

    @Test
    public void usesConfiguredHeadersInsteadOfParticipantHeaders() {
        properties("org-configured", "proj-configured");
        var request = new Http.RequestBuilder().method("POST")
                .header("OpenAI-Organization", "org-untrusted").header("OpenAI-Project", "proj-untrusted").build();
        assertEquals(200, proxy.proxy(request, "v1/responses", "run").toCompletableFuture().join().status());
        verify(upstream).addHeader("Authorization", "Bearer server-key");
        verify(upstream).addHeader("OpenAI-Organization", "org-configured");
        verify(upstream).addHeader("OpenAI-Project", "proj-configured");
        verify(upstream, never()).addHeader("OpenAI-Organization", "org-untrusted");
        verify(upstream, never()).addHeader("OpenAI-Project", "proj-untrusted");
    }

    @Test
    public void omitsAbsentOrBlankHeaders() {
        properties(null, "  ");
        proxy.proxy(new Http.RequestBuilder().method("POST").build(), "v1/responses", "run").toCompletableFuture().join();
        verify(upstream, never()).addHeader(eq("OpenAI-Organization"), any());
        verify(upstream, never()).addHeader(eq("OpenAI-Project"), any());
    }

    @Test
    public void rejectsDisallowedPathsBeforeQuotaAndForwardsFullAllowedPaths() {
        doReturn(new AiProxyConfiguration(true, "server-key",
                java.util.List.of("/v1/responses", "/v1/chat/*"), 2, Duration.ofSeconds(30)))
                .when(configuration).resolveConfiguration("run", AiProvider.OPENAI);
        var request = new Http.RequestBuilder().method("POST").build();
        for (String path : new String[]{"responses", "v1/models", "v1/chat", "v1/chatty/completions", "v2/responses"})
            assertEquals(403, proxy.proxy(request, path, "run").toCompletableFuture().join().status());
        verifyNoInteractions(ws, usage);
        assertEquals(200, proxy.proxy(request, "v1/responses", "run").toCompletableFuture().join().status());
        verify(ws).url("https://api.openai.com/v1/responses");
        assertEquals(200, proxy.proxy(request, "v1/chat/completions", "run").toCompletableFuture().join().status());
        verify(ws).url("https://api.openai.com/v1/chat/completions");
    }

    private void properties(String organization, String project) {
        doReturn(
                new AiProxyConfiguration(true, "server-key", java.util.List.of("/v1/responses"), 2,
                        Duration.ofSeconds(30), null, null, organization, project)).when(configuration).resolveConfiguration("run", AiProvider.OPENAI);
    }
}
