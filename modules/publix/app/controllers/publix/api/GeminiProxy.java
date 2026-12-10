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

import static configuration.common.AiProvider.GEMINI;

/**
 * Forwards native Gemini JSON requests with server-held credentials.
 */
public class GeminiProxy extends Controller {

    private final WSClient ws;
    private final AiProxyService aiProxyService;

    @Inject
    public GeminiProxy(WSClient ws, AiProxyService aiProxyService) {
        this.ws = ws;
        this.aiProxyService = aiProxyService;
    }

    public CompletionStage<Result> proxy(Http.Request request, String path, String studyResultUuid) {
        return aiProxyService.proxy(request, path, studyResultUuid, GEMINI,
                config -> createRequest(request, path, config));
    }

    private WSRequest createRequest(Http.Request request, String path, Configuration config) {
        String endpoint = AiProxyService.endpointPath(config.urlBasePath(), path);
        WSRequest upstream = ws.url("https://generativelanguage.googleapis.com" + endpoint)
                .setFollowRedirects(false)
                .addHeader("x-goog-api-key", config.secret());
        request.queryString().forEach((name, values) -> {
            // Participant query parameters must not replace the server-held credential.
            if (name.equalsIgnoreCase("key") || name.equalsIgnoreCase("$key") || name.equalsIgnoreCase("access_token")
                    || name.equalsIgnoreCase("oauth_token") || name.equalsIgnoreCase("x-goog-api-key")) return;
            for (String value : values) upstream.addQueryParameter(name, value);
        });
        return upstream;
    }
}
