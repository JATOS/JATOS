package configuration.common;

import general.common.Common;
import models.common.Study;
import models.common.User;
import org.junit.Test;
import play.libs.Json;
import utils.common.AiCredentialsEncryption;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class AnthropicConfigurationTest {

    @SuppressWarnings("ResultOfMethodCallIgnored")
    @Test
    public void providersInheritIndependentlyAndClearingPreservesOtherProvider() {
        try (var common = mockStatic(Common.class)) {
            common.when(Common::getAnthropicProxyApiKey).thenReturn("global-key");
            var owner = new User("owner", "Owner", "owner@example.org");
            var study = new Study();
            study.setOwner(owner);
            study.setConfiguration(Json.parse("{\"ai\":{\"openai\":{\"proxy\":{\"allowed\":false,\"timeoutSeconds\":30,\"callLimit\":1}}}}"));
            var crypto = mock(AiCredentialsEncryption.class);
            var resolver = new AiProxyConfigurationResolver(crypto);
            assertEquals("global-key", resolver.resolve(study, AiProvider.ANTHROPIC).secret());
            owner.setConfiguration(Json.parse("{\"ai\":{\"anthropic\":{\"proxy\":{\"allowed\":true,\"encryptedSecret\":\"cipher\",\"timeoutSeconds\":40,\"callLimit\":7,\"apiVersion\":\"2026-10-21\"}}}}"));
            when(crypto.decrypt("cipher", "anthropic:user:owner")).thenReturn("owner-key");
            assertEquals("owner-key", resolver.resolve(study, AiProvider.ANTHROPIC).secret());
            assertEquals(7, resolver.resolve(study, AiProvider.ANTHROPIC).callLimit());
            assertEquals(1, resolver.resolve(study, AiProvider.OPENAI).callLimit());
            var service = new AiProxyConfigurationService(crypto);
            var input = Json.parse("{\"allowed\":false,\"allowedPaths\":[\"/v1/messages\"],\"timeoutSeconds\":30,\"callLimit\":2,\"apiVersion\":\"2026-10-21\"}");
            study.setConfiguration(service.update(study.getConfiguration(), Json.newObject().set(AiProvider.ANTHROPIC.key(), input), study, owner));
            assertFalse(resolver.resolve(study, AiProvider.ANTHROPIC).allowed());
            study.setConfiguration(service.update(study.getConfiguration(), Json.newObject().set(AiProvider.ANTHROPIC.key(), null), study, owner));
            assertEquals("owner-key", resolver.resolve(study, AiProvider.ANTHROPIC).secret());
            assertEquals(1, resolver.resolve(study, AiProvider.OPENAI).callLimit());
            assertFalse(ConfigurationService.publicView(owner.getConfiguration()).at("/ai/anthropic/proxy").has("encryptedSecret"));
        }
    }

    @Test
    public void rejectsPartialBlocksAndUnsupportedProviders() {
        assertThrows(RuntimeException.class, () -> AiProvider.fromKey("unknown"));
        var owner = new User("owner", "Owner", "owner@example.org");
        var service = new AiProxyConfigurationService(null);
        assertThrows(RuntimeException.class, () -> service.update(Json.newObject(), Json.newObject().set(AiProvider.ANTHROPIC.key(), Json.parse("{\"allowed\":true}")), null, owner));
        var input = Json.parse("{\"allowed\":true,\"allowedPaths\":[\"/v1/messages\"],\"timeoutSeconds\":30,\"callLimit\":2,\"apiVersion\":\"2026-10-21\"}");
        var config = Json.newObject();
        config.withObject("/ai/openai/proxy").put("encryptedSecret", "other-provider-key");
        assertThrows(RuntimeException.class, () -> service.update(config, Json.newObject().set(AiProvider.ANTHROPIC.key(), input), null, owner));
        ((com.fasterxml.jackson.databind.node.ObjectNode) input).put("apiVersion", "not-a-date");
        assertThrows(RuntimeException.class, () -> AiProxyConfigurationService.validate(input, AiProvider.ANTHROPIC));
    }
}
