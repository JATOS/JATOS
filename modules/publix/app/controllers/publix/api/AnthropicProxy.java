package controllers.publix.api;

import configuration.common.AiProxyConfigurationResolver.Configuration;
import play.libs.ws.WSClient;
import play.libs.ws.WSRequest;
import play.mvc.Controller;
import play.mvc.Http;
import play.mvc.Result;
import services.publix.AiProxyService;

import javax.inject.Inject;
import java.util.concurrent.CompletionStage;

import static configuration.common.AiProvider.ANTHROPIC;

/**
 * Proxies native Anthropic JSON requests using server-held credentials. Responses are buffered.
 */
public class AnthropicProxy extends Controller {

    private final WSClient ws;
    private final AiProxyService aiProxyService;

    @Inject
    public AnthropicProxy(WSClient ws, AiProxyService aiProxyService) {
        this.ws = ws;
        this.aiProxyService = aiProxyService;
    }

    public CompletionStage<Result> proxy(Http.Request request, String path, String studyResultUuid) {
        return aiProxyService.proxy(request, path, studyResultUuid, ANTHROPIC,
                config -> createRequest(request, path, config));
    }

    /**
     * Builds the Anthropic endpoint and server-controlled headers.
     */
    private WSRequest createRequest(Http.Request request, String path, Configuration config) {
        // Ensure we have a path without leading /
        String formattedPath = path.startsWith("/") ? path.substring(1) : path;

        String basePath = config.urlBasePath();
        String endpoint = basePath + (formattedPath.isEmpty() || basePath.endsWith("/") ? "" : "/") + formattedPath;
        WSRequest wsRequest = ws.url("https://api.anthropic.com" + endpoint)
                .setFollowRedirects(false)
                .addHeader("x-api-key", config.secret())
                .addHeader("anthropic-version", config.apiVersion());

        if (config.workspaceId() != null && !config.workspaceId().isBlank())
            wsRequest.addHeader("anthropic-workspace-id", config.workspaceId());
        request.queryString().forEach((name, values) -> {
            for (String value : values) wsRequest.addQueryParameter(name, value);
        });
        return wsRequest;
    }
}
