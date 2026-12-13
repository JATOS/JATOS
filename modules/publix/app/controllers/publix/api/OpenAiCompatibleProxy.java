package controllers.publix.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import configuration.common.AiProxyConfiguration;
import exceptions.common.BadRequestException;
import exceptions.common.ForbiddenException;
import general.common.Common;
import play.libs.ws.WSClient;
import play.libs.ws.WSRequest;
import play.mvc.Controller;
import play.mvc.Http;
import play.mvc.Result;
import services.publix.AiProxyService;

import javax.inject.Inject;
import java.util.concurrent.CompletionStage;

import static configuration.common.AiProvider.OPENAI_COMPATIBLE;
import static general.common.ApiEnvelope.ErrorCode.AI_PROXY_ERROR;

/**
 * Forwards supported requests to the administrator's OpenAI-compatible server, with optional authentication and no
 * streaming.
 */
public class OpenAiCompatibleProxy extends Controller {

    private final WSClient ws;
    private final AiProxyService aiProxyService;

    @Inject
    public OpenAiCompatibleProxy(WSClient ws, AiProxyService aiProxyService) {
        this.ws = ws;
        this.aiProxyService = aiProxyService;
    }

    public CompletionStage<Result> proxy(Http.Request request, String path, String studyResultUuid) {
        return aiProxyService.proxy(request, path, studyResultUuid, OPENAI_COMPATIBLE,
                config -> createRequest(path, config),
                body -> prepareBody(path, body));
    }

    private WSRequest createRequest(String path, AiProxyConfiguration config) {
        // Never forward participant authentication, destination headers, or query parameters.
        WSRequest request = ws.url(Common.getOpenAiCompatibleProxyServerUrl() + AiProxyService.endpointPath(path))
                .setFollowRedirects(false);
        if (config.secret() != null && !config.secret().isBlank())
            request.addHeader("Authorization", "Bearer " + config.secret());
        return request;
    }

    /**
     * Require a configured destination and prepare a non-streaming JSON response.
     */
    private JsonNode prepareBody(String path, JsonNode body) {
        // The global address is already validated and normalized by Common at startup.
        String serverUrl = Common.getOpenAiCompatibleProxyServerUrl();
        if (serverUrl == null || serverUrl.isBlank())
            throw new ForbiddenException("OpenAI-compatible server address is not configured", AI_PROXY_ERROR);
        if (body == null || !body.isObject())
            throw new BadRequestException("OpenAI-compatible requests require a JSON object", AI_PROXY_ERROR);
        ObjectNode prepared = body.deepCopy();
        // Return one JSON response, even if the participant requests streaming.
        if (AiProxyService.endpointPath(path).equals("/v1/chat/completions")
                || AiProxyService.endpointPath(path).equals("/v1/completions"))
            prepared.put("stream", false);
        return prepared;
    }
}
