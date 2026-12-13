package configuration.common;

import com.fasterxml.jackson.databind.node.ObjectNode;
import exceptions.common.FieldValidationException;
import general.common.Common;
import models.common.Study;
import models.common.User;
import org.junit.Test;
import play.libs.Json;
import utils.common.AiCredentialsEncryption;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class GeminiAndMistralConfigurationTest {

    @SuppressWarnings("ResultOfMethodCallIgnored")
    @Test
    public void providersHaveIndependentOverridesAndRedactedKeys() {
        try (var common = mockStatic(Common.class)) {
            common.when(Common::getGeminiProxyApiKey).thenReturn("gemini-global");
            common.when(Common::getMistralProxyApiKey).thenReturn("mistral-global");
            var owner = new User("owner", "Owner", "owner@example.org");
            var study = new Study();
            study.setOwner(owner);
            var encryption = mock(AiCredentialsEncryption.class);
            var service = new AiProxyConfigurationService(encryption);
            var resolver = new AiProxyConfigurationResolver(encryption);
            for (var provider : new AiProvider[]{AiProvider.GEMINI, AiProvider.MISTRAL}) {
                assertEquals(provider.key() + "-global", resolver.resolve(study, provider).secret());
                String context = provider.key() + ":user:owner";
                when(encryption.encrypt("own-key", context)).thenReturn("encrypted-" + provider.key());
                when(encryption.decrypt("encrypted-" + provider.key(), context)).thenReturn("own-key");
                var input = Json.newObject().put("allowed", true).put("secret", "own-key")
                        .<ObjectNode>set("allowedPaths", Json.newArray().add("/v1/")).put("callLimit", 3).put("timeoutSeconds", 30);
                owner.setConfiguration(service.update(owner.getConfiguration(), Json.newObject().set(provider.key(), input), null, owner));
                assertEquals("own-key", resolver.resolve(study, provider).secret());
                assertEquals(3, resolver.resolve(study, provider).callLimit());
                assertFalse(ConfigurationService.publicView(owner.getConfiguration())
                        .at("/ai/" + provider.key() + "/proxy").has("encryptedSecret"));
                input.remove("secret");
                input.put("allowed", false).put("callLimit", 1);
                study.setConfiguration(service.update(study.getConfiguration(), Json.newObject().set(provider.key(), input), study, owner));
                assertFalse(resolver.resolve(study, provider).allowed());
                assertEquals("", resolver.resolve(study, provider).secret());
                study.setConfiguration(service.update(study.getConfiguration(), Json.newObject().set(provider.key(), null), study, owner));
                assertEquals("own-key", resolver.resolve(study, provider).secret());
                input.put("allowed", true);
                assertThrows(FieldValidationException.class, () -> service.update(Json.newObject(), Json.newObject().set(provider.key(), input), study, owner));
            }
            assertEquals("owner", service.status(study, owner, AiProvider.GEMINI).path("source").asText());
            assertEquals("own-key", resolver.resolve(study, AiProvider.MISTRAL).secret());
        }
    }

    @Test
    public void geminiPathsAllowModelVersionsAndActionsButNotTraversal() {
        String path = "/v1/models/gemini-2.5-flash:generateContent";
        var input = Json.newObject().<ObjectNode>set("allowedPaths", Json.newArray().add(path));
        AiProxyConfigurationService.validate(input, AiProvider.GEMINI);
        assertTrue(AiProvider.GEMINI.isValidEndpointPath(path));
        assertFalse(AiProvider.MISTRAL.isValidEndpointPath(path));
        for (String invalid : new String[]{"/v1/../models", "/v1/./models", "/v1/%2e%2e",
                "/v1//models", "/v1/models?key=x", "/v1/models#x"}) {
            input.set("allowedPaths", Json.newArray().add(invalid));
            assertThrows(FieldValidationException.class, () -> AiProxyConfigurationService.validate(input, AiProvider.GEMINI));
        }
    }
}
