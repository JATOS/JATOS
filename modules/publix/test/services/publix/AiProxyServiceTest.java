package services.publix;

import configuration.common.AiProvider;
import configuration.common.AiProxyConfiguration;
import configuration.common.AiProxyConfigurationResolver;
import daos.common.StudyResultDao;
import exceptions.common.InternalServerErrorException;
import general.common.JpaTransactions;
import jakarta.persistence.PersistenceException;
import models.common.StudyResult;
import org.junit.Test;
import play.libs.Json;
import play.libs.ws.WSRequest;
import play.libs.ws.WSResponse;
import play.mvc.Http;
import services.common.StudyResultUsageService;
import testutils.publix.JPAMocker;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static general.common.ApiEnvelope.ErrorCode.AI_PROXY_ERROR;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class AiProxyServiceTest {

    @Test
    public void fixedAllowlistBlocksManagementEvenWithAllPathsConfigured() {
        for (AiProvider provider : AiProvider.values()) {
            var results = mock(StudyResultDao.class);
            var usage = mock(StudyResultUsageService.class);
            var service = spy(new AiProxyService(results, null, null, usage));
            when(results.isStudyRunning("run")).thenReturn(true);
            doReturn(new AiProxyConfiguration(true, "key", List.of("/*"), 10, Duration.ofSeconds(30)))
                    .when(service).resolveConfiguration("run", provider);
            var upstream = mock(WSRequest.class);
            var request = new Http.RequestBuilder().method("POST").build();
            for (String path : List.of("v1/files", "v1/models", "v1/fine_tuning/jobs", "v1/responses/other/cancel",
                    "v1/messages/batches", "v1beta/cachedContents", "api/pull")) {
                assertEquals(403, service.proxy(request, path, "run", provider, config -> upstream)
                        .toCompletableFuture().join().status());
            }
            verifyNoInteractions(usage, upstream);
        }
    }

    @Test
    public void tokenCountingUsesQuotaAndCanBeRestrictedByConfiguration() {
        for (AiProvider provider : AiProvider.values()) {
            String path = switch (provider) {
                case ANTHROPIC -> "v1/messages/count_tokens";
                case GEMINI -> "v1/models/gemini-2.5-flash:countTokens";
                default -> "v1/responses/input_tokens";
            };
            var results = mock(StudyResultDao.class);
            var usage = mock(StudyResultUsageService.class);
            var service = spy(new AiProxyService(results, null, null, usage));
            when(results.isStudyRunning("run")).thenReturn(true);
            when(usage.checkAndIncrement("run", provider.metric("calls"), 1, 10)).thenReturn(true);
            doReturn(new AiProxyConfiguration(true, "key", List.of("/unrelated"), 10, Duration.ofSeconds(30)))
                    .when(service).resolveConfiguration("run", provider);
            var upstream = mock(WSRequest.class, RETURNS_SELF);
            var body = Json.newObject().put("model", "test");
            var request = new Http.RequestBuilder().method("POST").bodyJson(body).build();
            assertEquals(403, service.proxy(request, path, "run", provider, config -> upstream).toCompletableFuture().join().status());
            verifyNoInteractions(usage, upstream);
            doReturn(new AiProxyConfiguration(true, "key", List.of("/*"), 10, Duration.ofSeconds(30)))
                    .when(service).resolveConfiguration("run", provider);
            var response = mock(WSResponse.class);
            when(response.getStatus()).thenReturn(200);
            when(response.getContentType()).thenReturn("application/json");
            when(response.asByteArray()).thenReturn("{}".getBytes(StandardCharsets.UTF_8));
            when(upstream.execute("POST")).thenReturn(CompletableFuture.completedFuture(response));
            assertEquals(200, service.proxy(request, path, "run", provider, config -> upstream).toCompletableFuture().join().status());
            verify(usage).checkAndIncrement("run", provider.metric("calls"), 1, 10);
            verify(upstream).setBody(body);
        }
    }

    @Test
    public void rejectsOtherMethodsBeforeAccessOrQuotaChecks() {
        var results = mock(StudyResultDao.class);
        var usage = mock(StudyResultUsageService.class);
        var service = new AiProxyService(results, null, null, usage);
        var upstream = mock(WSRequest.class);
        for (AiProvider provider : AiProvider.values()) {
            for (String method : List.of("GET", "DELETE", "PUT", "PATCH", "HEAD", "OPTIONS")) {
                var result = service.proxy(new Http.RequestBuilder().method(method).build(), "v1/chat/completions",
                        "run", provider, config -> upstream).toCompletableFuture().join();
                assertEquals(405, result.status());
                assertEquals("POST", result.header("Allow").orElseThrow());
            }
        }
        verifyNoInteractions(results, usage, upstream);
    }

    @Test
    public void translatesConfigurationFailuresWithoutExposingTheirDetails() {
        var results = mock(StudyResultDao.class);
        var transactions = mock(JpaTransactions.class);
        var resolver = mock(AiProxyConfigurationResolver.class);
        JPAMocker.mockTransactions(null, transactions);
        var service = new AiProxyService(results, transactions, resolver, mock(StudyResultUsageService.class));
        var result = new StudyResult();
        when(results.findByUuid("run")).thenReturn(Optional.of(result));
        when(resolver.resolve(result.getStudy(), AiProvider.OPENAI))
                .thenThrow(new IllegalStateException("sensitive details"));

        var error = assertThrows(InternalServerErrorException.class,
                () -> service.resolveConfiguration("run", AiProvider.OPENAI));
        assertEquals(AI_PROXY_ERROR, error.getErrorCode());
        assertEquals(500, error.getHttpStatus());
        assertEquals("AI proxy configuration unavailable", error.getMessage());
        assertNull(error.getCause());

        when(results.findByUuid("run")).thenThrow(new PersistenceException("database details"));
        assertEquals(AI_PROXY_ERROR, assertThrows(InternalServerErrorException.class,
                () -> service.resolveConfiguration("run", AiProvider.OPENAI)).getErrorCode());

        doReturn(Optional.empty()).when(results).findByUuid("run");
        assertThrows(InternalServerErrorException.class,
                () -> service.resolveConfiguration("run", AiProvider.OPENAI));
    }
}
