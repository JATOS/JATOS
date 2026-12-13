package controllers.publix.api;

import configuration.common.AiProvider;
import configuration.common.AiProxyConfiguration;
import daos.common.StudyResultDao;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import play.libs.Json;
import play.libs.ws.WSClient;
import play.libs.ws.WSRequest;
import play.libs.ws.WSResponse;
import play.mvc.Http;
import play.mvc.Result;
import services.common.StudyResultUsageService;
import services.publix.AiProxyService;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.mockito.Mockito.*;

@RunWith(Parameterized.class)
public class GeminiAndMistralProxyTest {

    @Parameterized.Parameters(name = "{0}")
    public static List<AiProvider> providers() {
        return List.of(AiProvider.GEMINI, AiProvider.MISTRAL);
    }

    private final AiProvider provider;
    private final WSClient ws = mock(WSClient.class);
    private final WSRequest upstream = mock(WSRequest.class, RETURNS_SELF);
    private final StudyResultDao results = mock(StudyResultDao.class);
    private final StudyResultUsageService usage = mock(StudyResultUsageService.class);
    private final AiProxyService service = spy(new AiProxyService(results, null, null, usage));
    private final GeminiProxy gemini = new GeminiProxy(ws, service);
    private final MistralProxy mistral = new MistralProxy(ws, service);

    public GeminiAndMistralProxyTest(AiProvider provider) {
        this.provider = provider;
    }

    private CompletionStage<Result> call(Http.Request request, String path) {
        return provider == AiProvider.GEMINI ? gemini.proxy(request, path, "run") : mistral.proxy(request, path, "run");
    }

    private String supportedPath() {
        return provider == AiProvider.GEMINI ? "v1/models/gemini-2.5-flash:generateContent" : "v1/chat/completions";
    }

    private void configure(boolean allowed, String base) {
        doReturn(new AiProxyConfiguration(allowed, "server-key", java.util.List.of(base), 2, Duration.ofSeconds(30)))
                .when(service).resolveConfiguration("run", provider);
    }

    @Before
    public void setup() {
        when(results.isStudyRunning("run")).thenReturn(true);
        when(usage.checkAndIncrement("run", provider.metric("calls"), 1, 2)).thenReturn(true);
        configure(true, "/v1/*");
        when(ws.url(anyString())).thenReturn(upstream);
        var response = mock(WSResponse.class);
        when(response.getStatus()).thenReturn(201);
        when(response.getContentType()).thenReturn("application/json");
        when(response.asByteArray()).thenReturn("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        when(upstream.execute(anyString())).thenReturn(CompletableFuture.completedFuture(response));
    }

    @Test
    public void forwardsNativeJsonWithServerCredentialsAndIndependentQuota() {
        boolean google = provider == AiProvider.GEMINI;
        String suffix = google ? "models/gemini-2.5-flash:generateContent" : "chat/completions";
        var body = Json.parse(google
                ? "{\"contents\":[{\"parts\":[{\"text\":\"Hello\"}]}]}"
                : "{\"model\":\"mistral-small-latest\",\"messages\":[{\"role\":\"user\",\"content\":\"Hello\"}]}");
        var request = new Http.RequestBuilder().method("POST").bodyJson(body)
                .header("x-goog-api-key", "untrusted").header("Authorization", "Bearer untrusted").build();
        assertEquals(201, call(request, "v1/" + suffix).toCompletableFuture().join().status());
        verify(ws).url((google ? "https://generativelanguage.googleapis.com/v1/" : "https://api.mistral.ai/v1/") + suffix);
        verify(upstream).addHeader(google ? "x-goog-api-key" : "Authorization", google ? "server-key" : "Bearer server-key");
        verify(upstream).setFollowRedirects(false);
        verify(upstream).setRequestTimeout(Duration.ofSeconds(30));
        verify(upstream).setBody(body);
        verify(upstream).addHeader("Content-Type", "application/json");
        verify(usage).checkAndIncrement("run", provider.metric("calls"), 1, 2);
    }

    @Test
    public void modelActionPatternsAreCheckedBeforeQuota() {
        if (provider != AiProvider.GEMINI) return;
        configure(true, "/v1/models/*:generateContent");
        var request = new Http.RequestBuilder().method("POST").bodyJson(Json.newObject()).build();
        for (String path : new String[]{"v1/models/model:countTokens", "v1/models/nested/model:generateContent", "v1/models/model:embedContent"})
            assertEquals(403, call(request, path).toCompletableFuture().join().status());
        verifyNoInteractions(ws, usage);
        assertEquals(201, call(request, "v1/models/gemini-2.5-flash:generateContent").toCompletableFuture().join().status());
        verify(ws).url("https://generativelanguage.googleapis.com/v1/models/gemini-2.5-flash:generateContent");
        verify(usage).checkAndIncrement("run", provider.metric("calls"), 1, 2);
    }

    @Test
    public void rejectsTraversalAndUrlDelimitersBeforeAccessingConfiguration() {
        for (String path : new String[]{"../models", "models/../x", "models/./x", "%2e%2e/x",
                "models?key=other", "models#x", "//other", "models\\x"}) {
            assertEquals(400, call(new Http.RequestBuilder().method("POST").build(), path).toCompletableFuture().join().status());
        }
        verifyNoInteractions(ws, usage, results);
    }

    @Test
    public void rejectsUnsupportedBodiesWithoutUsingQuota() {
        var request = new Http.RequestBuilder().method("POST").bodyText("not JSON").build();
        assertEquals(415, call(request, supportedPath()).toCompletableFuture().join().status());
        verifyNoInteractions(ws, usage);
    }

    @Test
    public void rejectsFinishedDisabledAndExhaustedRuns() {
        var request = new Http.RequestBuilder().method("POST").build();
        when(results.isStudyRunning("run")).thenReturn(false);
        assertEquals(403, call(request, supportedPath()).toCompletableFuture().join().status());
        when(results.isStudyRunning("run")).thenReturn(true);
        configure(false, "/v1/*");
        assertEquals(403, call(request, supportedPath()).toCompletableFuture().join().status());
        configure(true, "/v1/*");
        when(usage.checkAndIncrement("run", provider.metric("calls"), 1, 2)).thenReturn(false);
        assertEquals(429, call(request, supportedPath()).toCompletableFuture().join().status());
        verifyNoInteractions(ws);
    }

    @Test
    public void forwardsFullPathsAndQueriesWithoutGoogleCredentialOverrides() {
        configure(true, "/v1/*");
        var request = new Http.RequestBuilder().method("POST")
                .uri("/?pageSize=2&key=untrusted&access_token=untrusted&%24key=untrusted").build();
        call(request, supportedPath()).toCompletableFuture().join();
        verify(ws).url((provider == AiProvider.GEMINI ? "https://generativelanguage.googleapis.com" : "https://api.mistral.ai") + "/" + supportedPath());
        verify(upstream).addQueryParameter("pageSize", "2");
        if (provider == AiProvider.GEMINI) {
            verify(upstream, never()).addQueryParameter(eq("key"), anyString());
            verify(upstream, never()).addQueryParameter(eq("$key"), anyString());
            verify(upstream, never()).addQueryParameter(eq("access_token"), anyString());
        }
        verify(upstream, never()).addHeader(eq("Content-Type"), anyString());
    }

    @Test
    public void keepsUpstreamFailureDetailsPrivate() {
        when(upstream.execute(anyString())).thenReturn(CompletableFuture.failedFuture(new RuntimeException("private")));
        var result = call(new Http.RequestBuilder().method("POST").build(), supportedPath()).toCompletableFuture().join();
        assertEquals(500, result.status());
        assertFalse(play.test.Helpers.contentAsString(result).contains("private"));
    }
}
