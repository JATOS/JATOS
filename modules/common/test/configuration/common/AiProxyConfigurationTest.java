package configuration.common;

import com.fasterxml.jackson.databind.node.ObjectNode;
import models.common.Study;
import models.common.User;
import org.junit.Test;
import play.libs.Json;

import static org.junit.Assert.*;

public class AiProxyConfigurationTest {

    @Test
    public void disabledOverridesNeedNoOtherPropertiesAndStopInheritance() {
        var owner = new User("owner", "Owner", "owner@example.org");
        var study = new Study();
        study.setOwner(owner);
        var service = new AiProxyConfigurationService(null);
        var resolver = new AiProxyConfigurationResolver(null);
        for (AiProvider provider : AiProvider.values()) {
            var disabled = Json.newObject().put("allowed", false);
            var request = Json.newObject().set(provider.key(), disabled);
            owner.setConfiguration(service.update(owner.getConfiguration(), request, null, owner));
            assertEquals(disabled, AiProxyConfigurationResolver.select(study, owner, provider));
            assertFalse(resolver.resolve(study, provider).allowed());
            study.setConfiguration(service.update(study.getConfiguration(), request, study, owner));
            assertEquals(disabled, AiProxyConfigurationAccessor.of(study.getConfiguration(), provider).get());
            assertFalse(resolver.resolve(study, provider).allowed());
            var enabled = Json.newObject().set(provider.key(), Json.newObject().put("allowed", true));
            assertThrows(exceptions.common.FieldValidationException.class,
                    () -> service.update(owner.getConfiguration(), enabled, null, owner));
        }
    }

    @SuppressWarnings("ResultOfMethodCallIgnored")
    @Test
    public void statusSeparatesLocalAndInheritedPropertiesWithoutExposingSecrets() {
        var owner = new User("owner", "Owner", "owner@example.org");
        var study = new Study();
        study.setOwner(owner);
        var service = new AiProxyConfigurationService(null);
        try (var common = org.mockito.Mockito.mockStatic(general.common.Common.class)) {
            common.when(general.common.Common::getOpenAiProxyApiKey).thenReturn("global-key");
            common.when(general.common.Common::getOpenAiProxyAllowedPaths).thenReturn(java.util.List.of("/custom/"));
            common.when(general.common.Common::getOpenAiProxyCallLimit).thenReturn(27);
            common.when(general.common.Common::getOpenAiProxyTimeout).thenReturn(java.time.Duration.ofSeconds(43));
            var status = service.status(study, owner, AiProvider.OPENAI);
            assertFalse(status.path("configured").asBoolean());
            assertEquals("global", status.path("inheritedSource").asText());
            assertEquals("/custom/", status.path("inheritedProperties").path("allowedPaths").path(0).asText());
            assertEquals(27, status.path("inheritedProperties").path("callLimit").asInt());
            assertEquals(43, status.path("inheritedProperties").path("timeoutSeconds").asInt());
            assertFalse(status.toString().contains("global-key"));
            var properties = Json.newObject().put("allowed", false).<ObjectNode>set("allowedPaths", Json.newArray().add("/owner/"))
                    .put("callLimit", 9).put("timeoutSeconds", 12).put("encryptedSecret", "owner-cipher");
            var ownerConfig = owner.getConfiguration();
            AiProxyConfigurationAccessor.of(ownerConfig, AiProvider.OPENAI).set(properties);
            owner.setConfiguration(ownerConfig);
            status = service.status(study, owner, AiProvider.OPENAI);
            assertEquals("owner", status.path("inheritedSource").asText());
            assertFalse(status.path("inheritedProperties").path("allowed").asBoolean());
            assertEquals(9, status.path("inheritedProperties").path("callLimit").asInt());
            assertFalse(status.toString().contains("owner-cipher"));
            assertFalse(status.path("inheritedProperties").has("encryptedSecret"));
            assertEquals("global", service.status(null, owner, AiProvider.OPENAI).path("inheritedSource").asText());
        }
    }

    @Test
    public void updatesAndResolutionKeepExistingEncryptionContexts() {
        var owner = new User("owner", "Owner", "owner@example.org");
        var study = new Study();
        study.setId(42L);
        study.setOwner(owner);
        var encryption = org.mockito.Mockito.mock(utils.common.AiCredentialsEncryption.class);
        var service = new AiProxyConfigurationService(encryption);
        var resolver = new AiProxyConfigurationResolver(encryption);
        for (AiProvider provider : AiProvider.values()) {
            var input = Json.newObject().put("allowed", true).put("secret", "test-key")
                    .<ObjectNode>set("allowedPaths", Json.newArray().add("/v1/")).put("callLimit", 10).put("timeoutSeconds", 30);
            if (provider == AiProvider.ANTHROPIC) input.put("apiVersion", "2026-10-21");
            String userContext = provider.key() + ":user:owner";
            String studyContext = provider.key() + ":study:42";
            org.mockito.Mockito.when(encryption.encrypt("test-key", userContext)).thenReturn("user-cipher");
            org.mockito.Mockito.when(encryption.encrypt("test-key", studyContext)).thenReturn("study-cipher");
            org.mockito.Mockito.when(encryption.decrypt("user-cipher", userContext)).thenReturn("user-key");
            org.mockito.Mockito.when(encryption.decrypt("study-cipher", studyContext)).thenReturn("study-key");
            owner.setConfiguration(service.update(owner.getConfiguration(), Json.newObject().set(provider.key(), input), null, owner));
            assertEquals("user-key", resolver.resolve(study, provider).secret());
            study.setConfiguration(service.update(study.getConfiguration(), Json.newObject().set(provider.key(), input), study, owner));
            assertEquals("study-key", resolver.resolve(study, provider).secret());
        }
    }

    @Test
    public void modalValidationErrorsIdentifyTheirInputFields() {
        var owner = new User("owner", "Owner", "owner@example.org");
        var service = new AiProxyConfigurationService(null);
        for (AiProvider provider : AiProvider.values()) {
            var valid = Json.newObject().put("allowed", false).<ObjectNode>set("allowedPaths", Json.newArray().add("/v1/messages"))
                    .put("callLimit", 10).put("timeoutSeconds", 180);
            if (provider == AiProvider.ANTHROPIC) valid.put("apiVersion", "2026-10-21");
            var invalidValues = Json.newObject().put("allowed", "invalid")
                    .put("secret", "x".repeat(16385)).<ObjectNode>set("allowedPaths", Json.newArray().add("/../invalid"))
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
                        () -> service.update(Json.newObject(), Json.newObject().set(provider.key(), input), new Study(), owner));
                assertEquals(java.util.Set.of("config.ai." + provider.key() + ".proxy." + field.getKey()),
                        error.getFieldErrors().keySet());
            });
            if (provider == AiProvider.OPENAI_COMPATIBLE) continue;
            valid.put("allowed", true);
            for (String scope : java.util.List.of("study", "user")) {
                var error = assertThrows(exceptions.common.FieldValidationException.class,
                        () -> service.update(Json.newObject(), Json.newObject().set(provider.key(), valid), scope.equals("study") ? new Study() : null, owner));
                assertEquals(java.util.Set.of("config.ai." + provider.key() + ".proxy.secret"),
                        error.getFieldErrors().keySet());
            }
        }
    }


    @SuppressWarnings("ResultOfMethodCallIgnored")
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
            AiProxyConfigurationAccessor.of(userConfig, AiProvider.OPENAI).set(Json.newObject().put("allowed", false));
            user.setConfiguration(userConfig);
            assertEquals("none", service.status(study, user, AiProvider.OPENAI).path("source").asText());
            userConfig.withObject("/ai/openai/proxy").put("encryptedSecret", "owner-cipher");
            user.setConfiguration(userConfig);
            assertEquals("owner", service.status(study, user, AiProvider.OPENAI).path("source").asText());
            assertEquals("user", service.status(null, user, AiProvider.OPENAI).path("source").asText());
            var studyConfig = Json.newObject();
            AiProxyConfigurationAccessor.of(studyConfig, AiProvider.OPENAI).set(Json.newObject().put("allowed", false));
            study.setConfiguration(studyConfig);
            assertEquals("none", service.status(study, user, AiProvider.OPENAI).path("source").asText());
            studyConfig.withObject("/ai/openai/proxy").put("encryptedSecret", "study-cipher");
            study.setConfiguration(studyConfig);
            assertEquals("study", service.status(study, user, AiProvider.OPENAI).path("source").asText());
        }
    }

    @SuppressWarnings("ResultOfMethodCallIgnored")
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
            var settings = Json.newObject().put("allowed", false).<ObjectNode>set("allowedPaths", Json.newArray().add("/v1/responses"))
                    .put("callLimit", 10).put("timeoutSeconds", 30).put("organizationId", "org-owner");
            var service = new AiProxyConfigurationService(null);
            owner.setConfiguration(service.update(owner.getConfiguration(), Json.newObject().set(AiProvider.OPENAI.key(), settings), null, owner));
            assertEquals("org-owner", resolver.resolve(study, AiProvider.OPENAI).organizationId());
            assertNull(resolver.resolve(study, AiProvider.OPENAI).projectId());
            settings.remove("organizationId");
            study.setConfiguration(service.update(study.getConfiguration(), Json.newObject().set(AiProvider.OPENAI.key(), settings), study, owner));
            assertNull(resolver.resolve(study, AiProvider.OPENAI).organizationId());
            owner.setConfiguration(service.update(owner.getConfiguration(), Json.newObject().set(AiProvider.OPENAI.key(), settings), null, owner));
            assertFalse(owner.getConfiguration().at("/ai/openai/proxy").has("organizationId"));
            settings.put("projectId", "bad\r\nheader");
            assertThrows(RuntimeException.class, () -> service.update(Json.newObject(), Json.newObject().set(AiProvider.OPENAI.key(), settings), null, owner));
        }
    }

    @SuppressWarnings("ResultOfMethodCallIgnored")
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
            user.setConfiguration(Json.parse("{\"ai\":{\"openai\":{\"proxy\":{\"allowed\":true,\"encryptedSecret\":\"cipher\",\"allowedPaths\":[\"/v1/\"],\"callLimit\":99,\"timeoutSeconds\":90}}}}"));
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
        var owner = new User("owner", "Owner", "owner@example.org");
        var service = new AiProxyConfigurationService(null);
        var input = Json.parse("{\"allowed\":true,\"allowedPaths\":[\"/v1/responses\"],\"callLimit\":20,\"timeoutSeconds\":90}");
        var config = Json.newObject();
        assertThrows(RuntimeException.class, () -> service.update(config, Json.newObject().set(AiProvider.OPENAI.key(), input), null, owner));
        config.withObject("/ai/openai/proxy").put("encryptedSecret", "existing");
        var updated = service.update(config, Json.newObject().set(AiProvider.OPENAI.key(), input), null, owner);
        assertEquals("existing", updated.at("/ai/openai/proxy/encryptedSecret").asText());
        assertEquals(20, updated.at("/ai/openai/proxy/callLimit").asInt());
        assertTrue(service.update(updated, Json.newObject().set(AiProvider.OPENAI.key(), Json.parse("null")), null, owner).at("/ai/openai/proxy").isMissingNode());
    }

    @Test
    public void accessorPreservesOtherConfigurationAndCopiesInput() {
        var config = Json.newObject();
        config.withObject("/ai/other/proxy").put("allowed", true);
        config.withObject("/ai/openai/otherFeature").put("enabled", true);
        var accessor = AiProxyConfigurationAccessor.of(config, AiProvider.OPENAI);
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
        config.withObject("/ai/openai/proxy").put("allowed", false).<ObjectNode>set("allowedPaths", Json.newArray().add("/v1/responses")).put("timeoutSeconds", 90);
        ConfigurationService.validate(config, "study");
        ConfigurationService.validate(config, "user");
        config.withObject("/ai/openai/proxy").put("secret", "plain").put("encryptedSecret", "ciphertext");
        assertFalse(ConfigurationService.publicView(config).at("/ai/openai/proxy").has("secret"));
        assertFalse(ConfigurationService.publicView(config).at("/ai/openai/proxy").has("encryptedSecret"));
        assertFalse(ConfigurationService.forExport(config).has("ai"));
        assertThrows(RuntimeException.class, () -> ConfigurationService.validateImport(config));
    }
}
