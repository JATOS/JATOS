package controllers.publix.api;

import com.fasterxml.jackson.databind.JsonNode;
import configuration.common.AiProvider;
import configuration.common.AiProxyConfiguration;
import daos.common.StudyResultDao;
import exceptions.common.BadRequestException;
import exceptions.common.ForbiddenException;
import general.common.Common;
import org.junit.Before;
import org.junit.Test;
import play.libs.Json;
import play.libs.ws.WSClient;
import play.libs.ws.WSRequest;
import play.libs.ws.WSResponse;
import play.mvc.Http;
import play.mvc.Result;
import services.common.StudyResultUsageService;
import services.publix.AiProxyService;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class OpenAiCompatibleProxyTest {

    private final WSClient ws = mock(WSClient.class);
    private final WSRequest upstream = mock(WSRequest.class, RETURNS_SELF);
    private final StudyResultDao results = mock(StudyResultDao.class);
    private final StudyResultUsageService usage = mock(StudyResultUsageService.class);
    private final AiProxyService service = spy(new AiProxyService(results, null, null, usage));
    private final OpenAiCompatibleProxy proxy = new OpenAiCompatibleProxy(ws, service);

    private void configure(boolean allowed, String base) {
        doReturn(new AiProxyConfiguration(allowed, "", java.util.List.of(base), 2, Duration.ofSeconds(30)))
                .when(service).resolveConfiguration("run", AiProvider.OPENAI_COMPATIBLE);
    }

    private Http.Request request(JsonNode body) {
        return new Http.RequestBuilder().method("POST").bodyJson(body)
                .uri("/?serverUrl=http://other&key=untrusted")
                .header("Authorization", "Bearer untrusted").header("Host", "other").build();
    }

    private Result call(Http.Request request, String path) {
        return proxy.proxy(request, path, "run").toCompletableFuture().join();
    }

    @Before
    public void setup() {
        when(results.isStudyRunning("run")).thenReturn(true);
        when(usage.checkAndIncrement("run", "ai.openaiCompatible.proxy.calls", 1, 2)).thenReturn(true);
        configure(true, "/v1/*");
        when(ws.url(anyString())).thenReturn(upstream);
        var response = mock(WSResponse.class);
        when(response.getStatus()).thenReturn(200);
        when(response.getContentType()).thenReturn("application/json");
        when(response.asByteArray()).thenReturn("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        when(upstream.execute(anyString())).thenReturn(CompletableFuture.completedFuture(response));
    }

    @Test
    public void forwardsSupportedRequestsToGlobalServerWithoutAuthenticationOrStreaming() {
        try (var common = mockStatic(Common.class)) {
            common.when(Common::getOpenAiCompatibleProxyServerUrl).thenReturn("http://localhost:11434");
            for (String path : new String[]{"chat/completions", "completions", "embeddings"}) {
                clearInvocations(ws, upstream, usage);
                var body = Json.newObject().put("model", "local-model").put("stream", true);
                assertEquals(200, call(request(body), "v1/" + path).status());
                verify(ws).url("http://localhost:11434/v1/" + path);
                var forwarded = org.mockito.ArgumentCaptor.forClass(JsonNode.class);
                verify(upstream).setBody(forwarded.capture());
                assertEquals("local-model", forwarded.getValue().path("model").asText());
                if (!path.equals("embeddings")) assertFalse(forwarded.getValue().path("stream").asBoolean());
                assertTrue(body.path("stream").asBoolean()); // The original request is not modified.
                verify(upstream).setFollowRedirects(false);
                verify(upstream).setRequestTimeout(Duration.ofSeconds(30));
                verify(upstream).addHeader("Content-Type", "application/json");
                verify(upstream, never()).addHeader(eq("Authorization"), anyString());
                verify(upstream, never()).addHeader(eq("Host"), anyString());
                verify(upstream, never()).addQueryParameter(anyString(), anyString());
                verify(usage).checkAndIncrement("run", "ai.openaiCompatible.proxy.calls", 1, 2);
            }
            configure(true, "/v1/chat/completions");
            var body = Json.newObject().put("model", "local-model");
            assertEquals(200, call(request(body), "v1/chat/completions").status());
            verify(upstream).setBody(body.deepCopy().put("stream", false));
        }
    }

    @Test
    public void usesOnlyTheConfiguredOptionalApiKey() {
        try (var common = mockStatic(Common.class)) {
            common.when(Common::getOpenAiCompatibleProxyServerUrl).thenReturn("http://localhost:1234");
            doReturn(new AiProxyConfiguration(true, "configured-key", java.util.List.of("/v1/*"), 2, Duration.ofSeconds(30)))
                    .when(service).resolveConfiguration("run", AiProvider.OPENAI_COMPATIBLE);
            assertEquals(200, call(request(Json.newObject()), "v1/chat/completions").status());
            verify(upstream).addHeader("Authorization", "Bearer configured-key");
            verify(upstream, never()).addHeader("Authorization", "Bearer untrusted");
        }
    }

    @Test
    public void tokenCountingDoesNotAddGenerationOptions() {
        try (var common = mockStatic(Common.class)) {
            common.when(Common::getOpenAiCompatibleProxyServerUrl).thenReturn("http://localhost:1234");
            configure(true, "/*");
            for (String path : new String[]{"v1/responses/input_tokens", "tokenize"}) {
                clearInvocations(upstream, usage);
                var body = Json.newObject().put("model", "local-model").put("input", "Hello");
                assertEquals(200, call(request(body), path).status());
                verify(upstream).setBody(body);
                verify(usage).checkAndIncrement("run", "ai.openaiCompatible.proxy.calls", 1, 2);
            }
        }
    }

    @Test
    public void rejectsManagementEndpointsEvenWhenConfiguredAsTheBasePath() {
        try (var common = mockStatic(Common.class)) {
            common.when(Common::getOpenAiCompatibleProxyServerUrl).thenReturn("http://localhost:11434");
            var request = request(Json.newObject());
            for (String path : new String[]{"models", "files", "fine_tuning/jobs", "responses", "pull", "delete", "", "chat/completions/extra"}) {
                configure(true, "/*");
                assertEquals(403, call(request, "v1/" + path).status());
                configure(true, "/v1/" + path);
                assertEquals(403, call(request, "v1/" + path).status());
            }
            configure(true, "/*");
            assertEquals(403, call(request, "api/chat").status());
            configure(true, "/v1/*");
            for (String method : new String[]{"GET", "DELETE", "PUT", "PATCH"})
                assertEquals(405, call(new Http.RequestBuilder().method(method).build(), "v1/chat/completions").status());
            verifyNoInteractions(ws, usage);
        }
    }

    @Test
    public void rejectsTraversalAndUrlDelimitersWithoutUsingQuota() {
        for (String path : new String[]{"../v1/pull", "chat/../pull", "%2e%2e/pull", "//host", "chat?x=1", "chat#x", "chat\\pull"})
            assertEquals(400, call(request(Json.newObject()), path).status());
        verifyNoInteractions(ws, usage, results);
    }

    @Test
    public void requiresAServerAddressAndRejectsBadBodiesBeforeQuota() {
        try (var common = mockStatic(Common.class)) {
            var request = request(Json.newObject());
            assertThrows(ForbiddenException.class, () -> call(request, "v1/chat/completions"));
            common.when(Common::getOpenAiCompatibleProxyServerUrl).thenReturn("");
            assertThrows(ForbiddenException.class, () -> call(request, "v1/chat/completions"));
            common.when(Common::getOpenAiCompatibleProxyServerUrl).thenReturn("   ");
            assertThrows(ForbiddenException.class, () -> call(request, "v1/chat/completions"));
            common.when(Common::getOpenAiCompatibleProxyServerUrl).thenReturn("https://openaiCompatible.internal:11434");
            assertEquals(415, call(new Http.RequestBuilder().method("POST").bodyText("text").build(), "v1/chat/completions").status());
            for (String body : new String[]{"null", "[]", "true", "42"})
                assertThrows(BadRequestException.class, () -> call(request(Json.parse(body)), "v1/chat/completions"));
            assertThrows(BadRequestException.class, () -> call(new Http.RequestBuilder().method("POST").build(), "v1/chat/completions"));
            verifyNoInteractions(ws, usage);
        }
    }

    @Test
    public void preservesStudyAccessAndQuotaChecks() {
        try (var common = mockStatic(Common.class)) {
            common.when(Common::getOpenAiCompatibleProxyServerUrl).thenReturn("http://localhost:11434");
            var request = request(Json.newObject());
            when(results.isStudyRunning("run")).thenReturn(false);
            assertEquals(403, call(request, "v1/chat/completions").status());
            when(results.isStudyRunning("run")).thenReturn(true);
            configure(false, "/v1/*");
            assertEquals(403, call(request, "v1/chat/completions").status());
            configure(true, "/v1/*");
            when(usage.checkAndIncrement("run", "ai.openaiCompatible.proxy.calls", 1, 2)).thenReturn(false);
            assertEquals(429, call(request, "v1/chat/completions").status());
            verifyNoInteractions(ws);
        }
    }

    @Test
    public void passesUpstreamErrorsAndHidesConnectionDetails() {
        try (var common = mockStatic(Common.class)) {
            common.when(Common::getOpenAiCompatibleProxyServerUrl).thenReturn("http://localhost:11434");
            var response = mock(WSResponse.class);
            when(response.getStatus()).thenReturn(404);
            when(response.getContentType()).thenReturn("application/json");
            when(response.asByteArray()).thenReturn("{\"error\":\"model not found\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            when(upstream.execute("POST")).thenReturn(CompletableFuture.completedFuture(response));
            var result = call(request(Json.newObject()), "v1/chat/completions");
            assertEquals(404, result.status());
            assertTrue(play.test.Helpers.contentAsString(result).contains("model not found"));
            when(upstream.execute("POST")).thenReturn(CompletableFuture.failedFuture(new RuntimeException("private host details")));
            result = call(request(Json.newObject()), "v1/chat/completions");
            assertEquals(500, result.status());
            assertFalse(play.test.Helpers.contentAsString(result).contains("private host details"));
        }
    }
}
