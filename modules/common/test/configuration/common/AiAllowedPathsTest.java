package configuration.common;

import exceptions.common.FieldValidationException;
import org.junit.Test;
import play.libs.Json;

import java.util.List;

import static org.junit.Assert.*;

public class AiAllowedPathsTest {

    @Test
    public void supportedPathsIncludeTokenCountingButNotManagement() {
        assertTrue(AiProvider.OPENAI.isSupportedEndpointPath("/v1/responses/input_tokens"));
        assertTrue(AiProvider.ANTHROPIC.isSupportedEndpointPath("/v1/messages/count_tokens"));
        assertTrue(AiProvider.MISTRAL.isSupportedEndpointPath("/v1/responses/input_tokens"));
        assertTrue(AiProvider.OPENAI_COMPATIBLE.isSupportedEndpointPath("/tokenize"));
        assertTrue(AiProvider.OPENAI_COMPATIBLE.isSupportedEndpointPath("/v1/responses/input_tokens"));
        for (String version : List.of("v1", "v1beta")) {
            for (String action : List.of("generateContent", "embedContent", "countTokens"))
                assertTrue(AiProvider.GEMINI.isSupportedEndpointPath("/" + version + "/models/gemini-2.5-flash:" + action));
            assertFalse(AiProvider.GEMINI.isSupportedEndpointPath("/" + version + "/models/model:batchGenerateContent"));
        }
        for (AiProvider provider : AiProvider.values()) {
            for (String path : List.of("/v1/files", "/v1/models", "/v1/messages/batches", "/api/delete", "/props"))
                assertFalse(provider.isSupportedEndpointPath(path));
        }
    }

    @Test
    public void matchesExactPathsAndDirectoryPrefixesForEveryProvider() {
        for (AiProvider provider : AiProvider.values()) {
            var paths = List.of("/v1/responses", "/v1/foo/*");
            assertTrue(provider.isAllowedEndpointPath("/v1/responses", paths));
            assertTrue(provider.isAllowedEndpointPath("/v1/foo/", paths));
            assertTrue(provider.isAllowedEndpointPath("/v1/foo/bar/baz", paths));
            for (String path : List.of("/v1/responses/extra", "/v1/foo", "/v1/foobar", "/v2/foo/bar"))
                assertFalse(provider.isAllowedEndpointPath(path, paths));
            assertTrue(provider.isAllowedEndpointPath("/v1/responses", List.of("/v1/*")));
            assertTrue(provider.isAllowedEndpointPath("/v2/anything", List.of("/*")));
            assertFalse(provider.isAllowedEndpointPath("/v1/responses", List.of()));
            assertFalse(provider.isAllowedEndpointPath("/v1/responses", null));
            for (String pattern : List.of("*", "/v1/**", "/v1/model?", "/v1/model[ab]", "v1/foo", "https://host/v1/*",
                    "/v1/../*", "/v1//foo", "/v1/foo?x=1", "/v1/%2e%2e/*")) {
                assertFalse(pattern, provider.isValidAllowedPath(pattern));
                assertFalse(provider.isAllowedEndpointPath("/v1/responses", List.of(pattern)));
            }
        }
    }

    @Test
    public void segmentWildcardsMatchModelActionsWithoutAllowingOtherActionsOrNestedPaths() {
        var provider = AiProvider.GEMINI;
        var paths = List.of("/v1/models/*:generateContent", "/v1/models/*:embedContent");
        for (String model : List.of("gemini-2.5-flash", "embedding-model")) {
            assertTrue(provider.isAllowedEndpointPath("/v1/models/" + model + ":generateContent", paths));
            assertTrue(provider.isAllowedEndpointPath("/v1/models/" + model + ":embedContent", paths));
        }
        for (String path : List.of("/v1/models", "/v1/models/model:countTokens", "/v1/models/model:streamGenerateContent",
                "/v1/models/nested/model:generateContent", "/v1/models/model:generateContent/extra", "/v1beta/models/model:generateContent"))
            assertFalse(path, provider.isAllowedEndpointPath(path, paths));
        assertTrue(provider.isAllowedEndpointPath("/v1/models/model:generateContent", List.of("/v1/models/m*l:generate*")));
        assertTrue(provider.isAllowedEndpointPath("/v1/models/gemini-2.5:generateContent", List.of("/v1/models/gemini-2.5:*")));
        assertFalse(provider.isAllowedEndpointPath("/v1/models/gemini-2x5:generateContent", List.of("/v1/models/gemini-2.5:*")));
    }

    @Test
    public void combinesSegmentWildcardsWithRecursiveTrailingWildcards() {
        for (AiProvider provider : AiProvider.values()) {
            assertTrue(provider.isAllowedEndpointPath("/v1/foo", List.of("/v1/f*oo"))); // A star may match nothing.
            assertTrue(provider.isAllowedEndpointPath("/v1/foo/bar", List.of("/v1/*/bar")));
            assertFalse(provider.isAllowedEndpointPath("/v1/foo/nested/bar", List.of("/v1/*/bar")));
            assertTrue(provider.isAllowedEndpointPath("/v1/foo/files/a/b", List.of("/v1/*/files/*")));
            assertFalse(provider.isAllowedEndpointPath("/v1/foo/nested/files/a", List.of("/v1/*/files/*")));
            assertFalse(provider.isAllowedEndpointPath("/v1/foo/files", List.of("/v1/*/files/*")));
            for (String path : List.of("/v1/../secret", "/v1//foo", "/v1/%2e%2e/foo", "/v1/foo?x=1"))
                assertFalse(provider.isAllowedEndpointPath(path, List.of("/*")));
        }
    }

    @Test
    public void validatesListsAndReportsErrorsOnTheModalField() {
        for (AiProvider provider : AiProvider.values()) {
            var config = Json.newObject();
            var properties = Json.newObject().put("allowed", false);
            AiProxyConfigurationAccessor.of(config, provider).set(properties);
            for (var invalid : List.of(Json.parse("[]"), Json.parse("[12]"), Json.parse("[null]"),
                    Json.parse("[\"\"]"), Json.parse("[\"/v1/**/foo\"]"), Json.parse("\"/v1/*\""))) {
                properties.set("allowedPaths", invalid);
                AiProxyConfigurationAccessor.of(config, provider).set(properties);
                var error = assertThrows(FieldValidationException.class, () -> ConfigurationService.validate(config, "user"));
                assertTrue(error.getFieldErrors().containsKey("config.ai." + provider.key() + ".proxy.allowedPaths"));
            }
            properties.set("allowedPaths", Json.newArray().add("/v1/responses").add("/v1/foo/*").add("/v1/*/foo").add("/*"));
            AiProxyConfigurationAccessor.of(config, provider).set(properties);
            ConfigurationService.validate(config, "user");
        }
    }
}
