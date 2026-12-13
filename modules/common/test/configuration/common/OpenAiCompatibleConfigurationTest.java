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

public class OpenAiCompatibleConfigurationTest {

    @SuppressWarnings("ResultOfMethodCallIgnored")
    @Test
    public void inheritsWholeBlocksWithoutCredentialsAndNeedsAnAdministratorDestination() {
        var owner = new User("owner", "Owner", "owner@example.org");
        var study = new Study();
        study.setOwner(owner);
        var encryption = mock(AiCredentialsEncryption.class);
        var service = new AiProxyConfigurationService(encryption);
        var resolver = new AiProxyConfigurationResolver(encryption);
        try (var common = mockStatic(Common.class)) {
            common.when(Common::getOpenAiCompatibleProxyAllowedPaths).thenReturn(java.util.List.of("/v1/"));
            common.when(Common::getOpenAiCompatibleProxyCallLimit).thenReturn(10);
            common.when(Common::getOpenAiCompatibleProxyTimeout).thenReturn(java.time.Duration.ofSeconds(180));
            assertEquals("none", service.status(study, owner, AiProvider.OPENAI_COMPATIBLE).path("source").asText());
            common.when(Common::getOpenAiCompatibleProxyServerUrl).thenReturn("http://localhost:11434");
            assertEquals("global", service.status(study, owner, AiProvider.OPENAI_COMPATIBLE).path("source").asText());
            assertEquals(10, resolver.resolve(study, AiProvider.OPENAI_COMPATIBLE).callLimit());

            var properties = Json.newObject().put("allowed", true).<ObjectNode>set("allowedPaths", Json.newArray().add("/v1/chat/completions"))
                    .put("callLimit", 3).put("timeoutSeconds", 30);
            var input = Json.newObject().set("openaiCompatible", properties);
            owner.setConfiguration(service.update(owner.getConfiguration(), input, null, owner));
            assertEquals("owner", service.status(study, owner, AiProvider.OPENAI_COMPATIBLE).path("source").asText());
            assertEquals("user", service.status(null, owner, AiProvider.OPENAI_COMPATIBLE).path("source").asText());
            assertFalse(service.status(null, owner, AiProvider.OPENAI_COMPATIBLE).path("hasSecret").asBoolean());
            var resolved = resolver.resolve(study, AiProvider.OPENAI_COMPATIBLE);
            assertTrue(resolved.allowed());
            assertEquals("", resolved.secret());
            assertEquals(3, resolved.callLimit());
            assertEquals(java.util.List.of("/v1/chat/completions"), resolved.allowedPaths());
            properties.put("allowed", false).put("callLimit", 1);
            study.setConfiguration(service.update(study.getConfiguration(), input, study, owner));
            assertEquals("study", service.status(study, owner, AiProvider.OPENAI_COMPATIBLE).path("source").asText());
            assertFalse(resolver.resolve(study, AiProvider.OPENAI_COMPATIBLE).allowed());
            assertEquals(1, resolver.resolve(study, AiProvider.OPENAI_COMPATIBLE).callLimit());
            study.setConfiguration(service.update(study.getConfiguration(), Json.newObject().putNull("openaiCompatible"), study, owner));
            assertTrue(resolver.resolve(study, AiProvider.OPENAI_COMPATIBLE).allowed());
            common.when(Common::getOpenAiCompatibleProxyServerUrl).thenReturn("");
            assertEquals("none", service.status(study, owner, AiProvider.OPENAI_COMPATIBLE).path("source").asText());
            verifyNoInteractions(encryption);
        }
    }

    @SuppressWarnings("ResultOfMethodCallIgnored")
    @Test
    public void optionalKeysAreEncryptedAndNeverInheritedIntoLocalOverrides() {
        var owner = new User("owner", "Owner", "owner@example.org");
        var study = new Study();
        study.setOwner(owner);
        var encryption = mock(AiCredentialsEncryption.class);
        var service = new AiProxyConfigurationService(encryption);
        var resolver = new AiProxyConfigurationResolver(encryption);
        var provider = AiProvider.OPENAI_COMPATIBLE;
        String context = AiProxyConfigurationService.encryptionContext(null, owner, provider);
        when(encryption.encrypt("local-key", context)).thenReturn("cipher");
        when(encryption.decrypt("cipher", context)).thenReturn("local-key");
        try (var common = mockStatic(Common.class)) {
            common.when(Common::getOpenAiCompatibleProxyApiKey).thenReturn("global-key");
            assertEquals("global-key", resolver.resolve(study, provider).secret());
            var properties = Json.newObject().put("allowed", true).<ObjectNode>set("allowedPaths", Json.newArray().add("/v1/"))
                    .put("callLimit", 3).put("timeoutSeconds", 30);
            var input = Json.newObject().set(provider.key(), properties);
            owner.setConfiguration(service.update(owner.getConfiguration(), input, null, owner));
            assertEquals("", resolver.resolve(study, provider).secret());
            properties.put("secret", "local-key");
            owner.setConfiguration(service.update(owner.getConfiguration(), input, null, owner));
            assertEquals("local-key", resolver.resolve(study, provider).secret());
            properties.remove("secret");
            owner.setConfiguration(service.update(owner.getConfiguration(), input, null, owner));
            assertEquals("local-key", resolver.resolve(study, provider).secret());
            study.setConfiguration(service.update(study.getConfiguration(), input, study, owner));
            assertEquals("", resolver.resolve(study, provider).secret());
            assertFalse(service.status(null, owner, provider).toString().contains("cipher"));
            assertFalse(service.status(null, owner, provider).toString().contains("local-key"));
        }
    }

    @Test
    public void rejectsScopedDestinationsAndEncryptedSecrets() {
        var owner = new User("owner", "Owner", "owner@example.org");
        var service = new AiProxyConfigurationService(null);
        for (String field : new String[]{"serverUrl", "encryptedSecret"}) {
            var properties = Json.newObject().put("allowed", true).<ObjectNode>set("allowedPaths", Json.newArray().add("/v1/"))
                    .put("callLimit", 3).put("timeoutSeconds", 30).put(field, "not-allowed");
            var input = Json.newObject().set("openaiCompatible", properties);
            for (Study study : new Study[]{null, new Study()}) {
                var error = assertThrows(FieldValidationException.class,
                        () -> service.update(Json.newObject(), input, study, owner));
                assertTrue(error.getFieldErrors().containsKey("config.ai.openaiCompatible.proxy." + field));
            }
        }
    }
}
