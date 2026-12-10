package configuration.common;

import models.common.Study;
import models.common.User;
import org.junit.Test;
import play.libs.Json;

import static org.junit.Assert.*;

public class AiProxyConfigurationTest {

    @Test
    public void modalValidationErrorsIdentifyTheirInputFields() {
        var service = new AiProxyConfigurationService(null);
        for (AiProvider provider : AiProvider.values()) {
            var valid = Json.newObject().put("allowed", false).put("urlBasePath", "/v1/messages")
                    .put("callLimit", 10).put("timeoutSeconds", 180);
            if (provider == AiProvider.ANTHROPIC) valid.put("apiVersion", "2026-10-21");
            var invalidValues = Json.newObject().put("allowed", "invalid")
                    .put("secret", "x".repeat(16385)).put("urlBasePath", "/../invalid")
                    .put("callLimit", -2).put("timeoutSeconds", 0);
            if (provider == AiProvider.ANTHROPIC) {
                invalidValues.put("apiVersion", "2026-99-99").put("workspaceId", " ");
            } else {
                invalidValues.put("organizationId", " ").put("projectId", "bad\r\nheader");
            }
            invalidValues.fields().forEachRemaining(field -> {
                var input = valid.deepCopy();
                input.set(field.getKey(), field.getValue());
                var error = assertThrows(exceptions.common.FieldValidationException.class,
                        () -> service.update(Json.newObject(), input, "study", "context", provider));
                assertEquals(java.util.Set.of("config.ai." + provider.key() + ".proxy." + field.getKey()),
                        error.getFieldErrors().keySet());
            });
            valid.put("allowed", true);
            for (String scope : java.util.List.of("study", "user")) {
                var error = assertThrows(exceptions.common.FieldValidationException.class,
                        () -> service.update(Json.newObject(), valid, scope, "context", provider));
                assertEquals(java.util.Set.of("config.ai." + provider.key() + ".proxy.secret"),
                        error.getFieldErrors().keySet());
            }
        }
    }


    @Test
    public void statusOnlyNamesSourcesWithKeysAndRespectsOverrides() {
        var user = new User("owner", "Owner", "owner@example.org");
        var study = new Study();
        var service = new AiProxyConfigurationService(null);
        try (var common = org.mockito.Mockito.mockStatic(general.common.Common.class)) {
            for (AiProvider provider : AiProvider.values()) {
                assertEquals("none", service.status(study, user, provider).path("source").asText());
                assertEquals("none", service.status(null, user, provider).path("source").asText());
            }
            common.when(general.common.Common::getOpenAiProxyApiKey).thenReturn("global-key");
            assertEquals("global", service.status(study, user, AiProvider.OPENAI).path("source").asText());
            var userConfig = Json.newObject();
            new AiProxyConfigurationAccessor(userConfig, AiProvider.OPENAI).set(Json.newObject().put("allowed", false));
            user.setConfiguration(userConfig);
            assertEquals("none", service.status(study, user, AiProvider.OPENAI).path("source").asText());
            userConfig.withObject("/ai/openai/proxy").put("encryptedSecret", "owner-cipher");
            user.setConfiguration(userConfig);
            assertEquals("owner", service.status(study, user, AiProvider.OPENAI).path("source").asText());
            assertEquals("user", service.status(null, user, AiProvider.OPENAI).path("source").asText());
            var studyConfig = Json.newObject();
            new AiProxyConfigurationAccessor(studyConfig, AiProvider.OPENAI).set(Json.newObject().put("allowed", false));
            study.setConfiguration(studyConfig);
            assertEquals("none", service.status(study, user, AiProvider.OPENAI).path("source").asText());
            studyConfig.withObject("/ai/openai/proxy").put("encryptedSecret", "study-cipher");
            study.setConfiguration(studyConfig);
            assertEquals("study", service.status(study, user, AiProvider.OPENAI).path("source").asText());
        }
    }

    @Test
    public void openAiRoutingIdsStayWithinSelectedScopeAndCanBeRemoved() {
        var owner = new User("owner", "Owner", "owner@example.org");
        var study = new Study();
        study.setOwner(owner);
        var resolver = new AiProxyConfigurationResolver(null);
        try (var common = org.mockito.Mockito.mockStatic(general.common.Common.class)) {
            common.when(general.common.Common::getOpenAiProxyOrganizationId).thenReturn("org-global");
            common.when(general.common.Common::getOpenAiProxyProjectId).thenReturn("proj-global");
            assertEquals("org-global", resolver.resolve(study, AiProvider.OPENAI).organizationId());
            assertEquals("proj-global", resolver.resolve(study, AiProvider.OPENAI).projectId());
            var settings = Json.newObject().put("allowed", false).put("urlBasePath", "/v1/responses")
                    .put("callLimit", 10).put("timeoutSeconds", 30).put("organizationId", "org-owner");
            var service = new AiProxyConfigurationService(null);
            owner.setConfiguration(service.update(owner.getConfiguration(), settings, "user", "context", AiProvider.OPENAI));
            assertEquals("org-owner", resolver.resolve(study, AiProvider.OPENAI).organizationId());
            assertNull(resolver.resolve(study, AiProvider.OPENAI).projectId());
            settings.remove("organizationId");
            study.setConfiguration(service.update(study.getConfiguration(), settings, "study", "context", AiProvider.OPENAI));
            assertNull(resolver.resolve(study, AiProvider.OPENAI).organizationId());
            owner.setConfiguration(service.update(owner.getConfiguration(), settings, "user", "context", AiProvider.OPENAI));
            assertFalse(owner.getConfiguration().at("/ai/openai/proxy").has("organizationId"));
            settings.put("projectId", "bad\r\nheader");
            assertThrows(RuntimeException.class, () -> service.update(Json.newObject(), settings, "user", "context", AiProvider.OPENAI));
        }
    }

    @Test
    public void globalFallbackAndOwnerOverrideUseWholeConfiguration() {
        User user = new User("owner", "Owner", "owner@example.org");
        Study study = new Study();
        study.setOwner(user);
        var encryption = org.mockito.Mockito.mock(utils.common.AiCredentialsEncryption.class);
        var service = new AiProxyConfigurationResolver(encryption);
        try (var common = org.mockito.Mockito.mockStatic(general.common.Common.class)) {
            common.when(general.common.Common::isOpenAiProxyAllowed).thenReturn(false);
            common.when(general.common.Common::getOpenAiProxyApiKey).thenReturn("global-key");
            common.when(general.common.Common::getOpenAiProxyCallLimit).thenReturn(10);
            assertEquals("global-key", service.resolve(study, AiProvider.OPENAI).secret());
            assertFalse(service.resolve(study, AiProvider.OPENAI).allowed());
            user.setConfiguration(Json.parse("{\"ai\":{\"openai\":{\"proxy\":{\"allowed\":true,\"encryptedSecret\":\"cipher\",\"urlBasePath\":\"/v1/\",\"callLimit\":99,\"timeoutSeconds\":90}}}}"));
            org.mockito.Mockito.when(encryption.decrypt("cipher", "openai:user:owner")).thenReturn("owner-key");
            assertTrue(service.resolve(study, AiProvider.OPENAI).allowed());
            assertEquals("owner-key", service.resolve(study, AiProvider.OPENAI).secret());
            assertEquals(99, service.resolve(study, AiProvider.OPENAI).callLimit());
            org.mockito.Mockito.when(encryption.decrypt("cipher", "openai:user:owner")).thenThrow(new IllegalStateException());
            assertThrows(IllegalStateException.class, () -> service.resolve(study, AiProvider.OPENAI));
        }
    }

    @Test
    public void overridesRequireOwnKeyAndRetainOnlyLocalSecrets() {
        var service = new AiProxyConfigurationService(null);
        var input = Json.parse("{\"allowed\":true,\"urlBasePath\":\"/v1/responses\",\"callLimit\":20,\"timeoutSeconds\":90}");
        var config = Json.newObject();
        assertThrows(RuntimeException.class, () -> service.update(config, input, "user", "context", AiProvider.OPENAI));
        config.withObject("/ai/openai/proxy").put("encryptedSecret", "existing");
        var updated = service.update(config, input, "user", "context", AiProvider.OPENAI);
        assertEquals("existing", updated.at("/ai/openai/proxy/encryptedSecret").asText());
        assertEquals(20, updated.at("/ai/openai/proxy/callLimit").asInt());
        assertTrue(service.update(updated, Json.parse("null"), "user", "context", AiProvider.OPENAI).at("/ai/openai/proxy").isMissingNode());
    }

    @Test
    public void accessorPreservesOtherConfigurationAndCopiesInput() {
        var config = Json.newObject();
        config.withObject("/ai/other/proxy").put("allowed", true);
        config.withObject("/ai/openai/otherFeature").put("enabled", true);
        var accessor = new AiProxyConfigurationAccessor(config, AiProvider.OPENAI);
        var input = Json.newObject().put("allowed", false);
        accessor.set(input);
        input.put("allowed", true);
        assertFalse(accessor.get().path("allowed").asBoolean());
        accessor.remove();
        assertTrue(accessor.get().isMissingNode());
        assertTrue(config.at("/ai/other/proxy/allowed").asBoolean());
        assertTrue(config.at("/ai/openai/otherFeature/enabled").asBoolean());
    }

    @Test
    public void selectionNeverMergesScopes() {
        User user = new User("owner", "Owner", "owner@example.org");
        user.setConfiguration(Json.parse("{\"ai\":{\"openai\":{\"proxy\":{\"callLimit\":10,\"encryptedSecret\":\"owner-key\"}}}}"));
        Study study = new Study();
        assertEquals(10, AiProxyConfigurationResolver.select(study, user, AiProvider.OPENAI).path("callLimit").asInt());
        study.setConfiguration(Json.parse("{\"ai\":{\"openai\":{\"proxy\":{\"allowed\":false}}}}"));
        assertFalse(AiProxyConfigurationResolver.select(study, user, AiProvider.OPENAI).has("encryptedSecret"));
        assertFalse(AiProxyConfigurationResolver.select(study, user, AiProvider.OPENAI).has("callLimit"));
    }

    @Test
    public void completeSettingsRequiredAndSecretsNotPortable() {
        var config = Json.newObject();
        config.withObject("/ai/openai/proxy").put("callLimit", 20);
        assertThrows(RuntimeException.class, () -> ConfigurationService.validate(config, "study"));
        config.withObject("/ai/openai/proxy").put("allowed", false).put("urlBasePath", "/v1/responses").put("timeoutSeconds", 90);
        ConfigurationService.validate(config, "study");
        ConfigurationService.validate(config, "user");
        config.withObject("/ai/openai/proxy").put("secret", "plain").put("encryptedSecret", "ciphertext");
        assertFalse(ConfigurationService.publicView(config).at("/ai/openai/proxy").has("secret"));
        assertFalse(ConfigurationService.publicView(config).at("/ai/openai/proxy").has("encryptedSecret"));
        assertFalse(ConfigurationService.forExport(config).has("ai"));
        assertThrows(RuntimeException.class, () -> ConfigurationService.validateImport(config));
    }
}
