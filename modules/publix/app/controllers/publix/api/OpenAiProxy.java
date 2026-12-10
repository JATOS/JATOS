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

import static configuration.common.AiProvider.OPENAI;

public class OpenAiProxy extends Controller {

    private final WSClient ws;
    private final AiProxyService aiProxyService;

    @Inject
    public OpenAiProxy(WSClient ws, AiProxyService aiProxyService) {
        this.ws = ws;
        this.aiProxyService = aiProxyService;
    }

    public CompletionStage<Result> proxy(Http.Request request, String path, String studyResultUuid) {
        return aiProxyService.proxy(request, path, studyResultUuid, OPENAI,
                config -> createRequest(path, config));
    }

    /**
     * Builds the OpenAI endpoint and server-controlled headers.
     */
    private WSRequest createRequest(String path, Configuration config) {
        // Ensure we have a path without leading /
        String formattedPath = path.startsWith("/") ? path.substring(1) : path;

        WSRequest wsRequest = ws.url("https://api.openai.com" + config.urlBasePath() + formattedPath)
                .addHeader("Authorization", "Bearer " + config.secret());

        if (config.organizationId() != null && !config.organizationId().isBlank())
            wsRequest.addHeader("OpenAI-Organization", config.organizationId());
        if (config.projectId() != null && !config.projectId().isBlank())
            wsRequest.addHeader("OpenAI-Project", config.projectId());
        return wsRequest;
    }
}
