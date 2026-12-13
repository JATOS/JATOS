package services.publix;

import com.fasterxml.jackson.databind.JsonNode;
import configuration.common.AiProvider;
import configuration.common.AiProxyConfiguration;
import configuration.common.AiProxyConfigurationResolver;
import daos.common.StudyResultDao;
import exceptions.common.InternalServerErrorException;
import general.common.ApiEnvelope;
import general.common.JpaTransactions;
import jakarta.persistence.PersistenceException;
import play.libs.ws.WSRequest;
import play.mvc.Http;
import play.mvc.Result;
import services.common.StudyResultUsageService;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.util.NoSuchElementException;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

import static general.common.ApiEnvelope.ErrorCode.AI_PROXY_ERROR;
import static java.util.concurrent.CompletableFuture.completedFuture;
import static play.mvc.Http.Status.UNSUPPORTED_MEDIA_TYPE;
import static play.mvc.Results.*;

/**
 * Handles shared validation, configuration, quota and forwarding for AI proxy requests.
 */
@Singleton
public class AiProxyService {

    private final StudyResultUsageService usage;
    private final StudyResultDao studyResultDao;
    private final JpaTransactions transactions;
    private final AiProxyConfigurationResolver configurationResolver;

    @Inject
    public AiProxyService(StudyResultDao studyResultDao, JpaTransactions transactions,
                          AiProxyConfigurationResolver configurationResolver, StudyResultUsageService usage) {
        this.usage = usage;
        this.studyResultDao = studyResultDao;
        this.transactions = transactions;
        this.configurationResolver = configurationResolver;
    }

    /**
     * Checks access and quota before creating the provider-specific request, then forwards JSON and buffers the
     * response.
     */
    public CompletionStage<Result> proxy(Http.Request request, String path, String studyResultUuid,
                                         AiProvider provider, Function<AiProxyConfiguration, WSRequest> createRequest) {
        return proxy(request, path, studyResultUuid, provider, createRequest, body -> body);
    }

    /**
     * Applies provider-specific validation and body preparation before consuming quota.
     */
    public CompletionStage<Result> proxy(Http.Request request, String path, String studyResultUuid,
                                         AiProvider provider, Function<AiProxyConfiguration, WSRequest> createRequest,
                                         Function<JsonNode, JsonNode> prepareBody) {
        if (!request.method().equals("POST"))
            return completedFuture(status(Http.Status.METHOD_NOT_ALLOWED,
                    ApiEnvelope.wrap("AI proxies only support POST requests", AI_PROXY_ERROR).asJsonNode())
                    .withHeader("Allow", "POST"));
        if (path.isEmpty() || !provider.isValidEndpointPath(path))
            return completedFuture(
                    badRequest(ApiEnvelope.wrap("Invalid " + provider.displayName() + " endpoint path", AI_PROXY_ERROR).asJsonNode()));
        if (!studyResultDao.isStudyRunning(studyResultUuid)) {
            return completedFuture(
                    forbidden(ApiEnvelope.wrap("Study not running", AI_PROXY_ERROR).asJsonNode()));
        }
        AiProxyConfiguration config = resolveConfiguration(studyResultUuid, provider);
        if (!config.allowed()) {
            return completedFuture(
                    forbidden(ApiEnvelope.wrap(provider.displayName() + " API is not allowed", AI_PROXY_ERROR).asJsonNode()));
        }
        if (!provider.isSupportedEndpointPath(endpointPath(path)))
            return completedFuture(forbidden(ApiEnvelope.wrap("Only supported endpoints are allowed", AI_PROXY_ERROR).asJsonNode()));
        if (!provider.isAllowedEndpointPath(endpointPath(path), config.allowedPaths()))
            return completedFuture(forbidden(ApiEnvelope.wrap("API endpoint path is not allowed", AI_PROXY_ERROR).asJsonNode()));
        JsonNode body = request.body().asJson();
        if (request.hasBody() && body == null)
            return completedFuture(status(UNSUPPORTED_MEDIA_TYPE,
                    ApiEnvelope.wrap("AI proxies only support JSON request bodies", AI_PROXY_ERROR).asJsonNode()));

        body = prepareBody.apply(body);
        if (!usage.checkAndIncrement(studyResultUuid, provider.metric("calls"), 1, config.callLimit())) {
            return completedFuture(
                    tooManyRequests(ApiEnvelope.wrap(provider.displayName() + " API call limit reached", AI_PROXY_ERROR).asJsonNode()));
        }

        WSRequest wsRequest = createRequest.apply(config).setRequestTimeout(config.timeout());
        if (body != null) {
            wsRequest.addHeader("Content-Type", "application/json");
            wsRequest.setBody(body);
        }
        return wsRequest.execute(request.method())
                .thenApply(response -> status(response.getStatus(), response.asByteArray()).as(response.getContentType()))
                .exceptionally(error -> internalServerError(
                        ApiEnvelope.wrap(provider.displayName() + " proxy request failed", AI_PROXY_ERROR).asJsonNode()));
    }

    /**
     * Converts a complete participant API path to an absolute path.
     */
    public static String endpointPath(String path) {
        return path.startsWith("/") ? path : "/" + path;
    }

    /**
     * Keeps lazy study/owner access and key resolution within read-only database access.
     */
    public AiProxyConfiguration resolveConfiguration(String studyResultUuid, AiProvider provider) {
        try {
            return transactions.forReadOnly(em -> {
                var result = studyResultDao.findByUuid(studyResultUuid).orElseThrow();
                return configurationResolver.resolve(result.getStudy(), provider);
            });
        } catch (IllegalStateException | PersistenceException | NoSuchElementException e) {
            throw new InternalServerErrorException("AI proxy configuration unavailable", AI_PROXY_ERROR);
        }
    }
}
