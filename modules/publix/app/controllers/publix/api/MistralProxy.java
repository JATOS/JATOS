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

import static configuration.common.AiProvider.MISTRAL;

/**
 * Forwards native Mistral JSON requests with server-held credentials.
 */
public class MistralProxy extends Controller {

    private final WSClient ws;
    private final AiProxyService aiProxyService;

    @Inject
    public MistralProxy(WSClient ws, AiProxyService aiProxyService) {
        this.ws = ws;
        this.aiProxyService = aiProxyService;
    }

    public CompletionStage<Result> proxy(Http.Request request, String path, String studyResultUuid) {
        return aiProxyService.proxy(request, path, studyResultUuid, MISTRAL,
                config -> createRequest(request, path, config));
    }

    private WSRequest createRequest(Http.Request request, String path, Configuration config) {
        String endpoint = AiProxyService.endpointPath(config.urlBasePath(), path);
        WSRequest upstream = ws.url("https://api.mistral.ai" + endpoint)
                .setFollowRedirects(false)
                .addHeader("Authorization", "Bearer " + config.secret());
        request.queryString().forEach((name, values) -> {
            for (String value : values) upstream.addQueryParameter(name, value);
        });
        return upstream;
    }
}
