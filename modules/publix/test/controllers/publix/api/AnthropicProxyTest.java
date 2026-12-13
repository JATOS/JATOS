package controllers.publix.api;

import configuration.common.AiProvider;
import configuration.common.AiProxyConfiguration;
import daos.common.StudyResultDao;
import exceptions.common.InternalServerErrorException;
import org.junit.Before;
import org.junit.Test;
import play.libs.Json;
import play.libs.ws.WSClient;
import play.libs.ws.WSRequest;
import play.libs.ws.WSResponse;
import play.mvc.Http;
import services.common.StudyResultUsageService;
import services.publix.AiProxyService;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class AnthropicProxyTest {

    private final WSClient ws = mock(WSClient.class);
    private final WSRequest upstream = mock(WSRequest.class, RETURNS_SELF);
    private final StudyResultDao results = mock(StudyResultDao.class);
    private final StudyResultUsageService usage = mock(StudyResultUsageService.class);
    private final AiProxyService configuration = spy(new AiProxyService(results, null, null, usage));
    private final AnthropicProxy proxy = new AnthropicProxy(ws, configuration);

    @Before
    public void setup() {
        when(results.isStudyRunning("run")).thenReturn(true);
        when(usage.checkAndIncrement("run", AiProvider.ANTHROPIC.metric("calls"), 1, 2)).thenReturn(true);
        doReturn(
                new AiProxyConfiguration(true, "server-key", java.util.List.of("/v1/messages", "/v1/messages/count_tokens"), 2,
                        Duration.ofSeconds(30), "2026-10-21", "workspace")).when(configuration).resolveConfiguration("run", AiProvider.ANTHROPIC);
        when(ws.url(anyString())).thenReturn(upstream);
        var response = mock(WSResponse.class);
        when(response.getStatus()).thenReturn(201);
        when(response.getContentType()).thenReturn("application/json");
        when(response.asByteArray()).thenReturn("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        when(upstream.execute(anyString())).thenReturn(CompletableFuture.completedFuture(response));
    }

    @Test
    public void upstreamFailuresReturnServerErrorAfterOneQuotaIncrement() {
        when(upstream.execute(anyString())).thenReturn(
                CompletableFuture.failedFuture(new IllegalStateException("private upstream details")));
        var request = new Http.RequestBuilder().method("POST").build();
        var result = proxy.proxy(request, "v1/messages", "run").toCompletableFuture().join();
        assertEquals(500, result.status());
        assertFalse(play.test.Helpers.contentAsString(result).contains("private upstream details"));
        verify(usage).checkAndIncrement("run", AiProvider.ANTHROPIC.metric("calls"), 1, 2);
    }

    @Test
    public void rejectsNonJsonBodiesBeforeUsingQuotaOrSendingRequests() {
        for (String contentType : new String[]{"text/plain", "application/octet-stream",
                "application/x-www-form-urlencoded", "multipart/form-data; boundary=test"}) {
            var request = new Http.RequestBuilder().method("POST").bodyText("not JSON")
                    .header("Content-Type", contentType).build();
            assertEquals(415, proxy.proxy(request, "v1/messages", "run").toCompletableFuture().join().status());
        }
        verifyNoInteractions(usage, ws);
    }

    @Test
    public void forwardsJsonWithJsonContentType() {
        var body = play.libs.Json.parse("{\"model\":\"test\"}");
        var request = new Http.RequestBuilder().method("POST").bodyJson(body)
                .header("Content-Type", "application/json; charset=utf-8").build();
        proxy.proxy(request, "v1/messages", "run").toCompletableFuture().join();
        verify(upstream).addHeader("Content-Type", "application/json");
        verify(upstream).setBody(body);
    }

    @Test
    public void bodylessRequestsHaveNoContentType() {
        var request = new Http.RequestBuilder().method("POST").build();
        proxy.proxy(request, "v1/messages", "run").toCompletableFuture().join();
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
    public void forwardsNativeRequestWithServerHeadersAndIndependentQuota() {
        var body = Json.parse("{\"model\":\"test-model\",\"max_tokens\":10,\"messages\":[]}");
        var request = new Http.RequestBuilder().method("POST").bodyJson(body)
                .header("x-api-key", "untrusted-key").header("anthropic-version", "untrusted-version").build();
        assertEquals(201, proxy.proxy(request, "v1/messages/count_tokens", "run").toCompletableFuture().join().status());
        verify(ws).url("https://api.anthropic.com/v1/messages/count_tokens");
        verify(upstream).addHeader("x-api-key", "server-key");
        verify(upstream).addHeader("anthropic-version", "2026-10-21");
        verify(upstream).addHeader("anthropic-workspace-id", "workspace");
        verify(upstream).setFollowRedirects(false);
        verify(upstream).setBody(body);
        verify(usage).checkAndIncrement("run", AiProvider.ANTHROPIC.metric("calls"), 1, 2);
    }

    @Test
    public void rejectsFinishedRunsExhaustedQuotasAndTraversalBeforeSending() {
        var request = new Http.RequestBuilder().method("POST").build();
        assertEquals(400, proxy.proxy(request, "../models", "run").toCompletableFuture().join().status());
        when(results.isStudyRunning("run")).thenReturn(false);
        assertEquals(403, proxy.proxy(request, "v1/messages", "run").toCompletableFuture().join().status());
        when(results.isStudyRunning("run")).thenReturn(true);
        when(usage.checkAndIncrement("run", AiProvider.ANTHROPIC.metric("calls"), 1, 2)).thenReturn(false);
        assertEquals(429, proxy.proxy(request, "v1/messages", "run").toCompletableFuture().join().status());
        verifyNoInteractions(ws);
    }

    @Test
    public void disabledConfigurationAndDecryptionFailureNeverSendRequest() {
        var request = new Http.RequestBuilder().method("POST").build();
        doReturn(
                new AiProxyConfiguration(false, "", java.util.List.of("/v1/messages", "/v1/messages/count_tokens"), 2, Duration.ofSeconds(30))).when(configuration).resolveConfiguration("run", AiProvider.ANTHROPIC);
        assertEquals(403, proxy.proxy(request, "v1/messages", "run").toCompletableFuture().join().status());
        doThrow(new InternalServerErrorException("Configuration unavailable")).when(configuration).resolveConfiguration("run", AiProvider.ANTHROPIC);
        assertThrows(InternalServerErrorException.class, () -> proxy.proxy(request, "v1/messages", "run"));
        verifyNoInteractions(ws);
    }
}
