package configuration.common;

import com.fasterxml.jackson.databind.JsonNode;
import general.common.Common;
import models.common.Study;
import models.common.User;
import utils.common.AiCredentialsEncryption;

import javax.inject.Inject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * The resolver selects the entire configuration from study, owner, or global scope, decrypts its API key, and returns a
 * AiProxyConfiguration instance.
 */
public class AiProxyConfigurationResolver {

    private final AiCredentialsEncryption encryption;

    @Inject
    public AiProxyConfigurationResolver(AiCredentialsEncryption encryption) {
        this.encryption = encryption;
    }

    /**
     * Select the first existing provider configuration: study, then owner.
     */
    public static JsonNode select(Study study, User user, AiProvider provider) {
        JsonNode node = study == null ? null : AiProxyConfigurationAccessor.of(study.getConfiguration(), provider).get();
        if (node != null && !node.isMissingNode()) return node;
        return AiProxyConfigurationAccessor.of(user.getConfiguration(), provider).get();
    }

    /**
     * Resolves runtime properties and decrypts only the selected, enabled provider key.
     */
    public AiProxyConfiguration resolve(Study study, AiProvider provider) {
        User owner = study.getOwner();
        JsonNode node = select(study, owner, provider);
        if (node.isMissingNode()) return globalConfiguration(provider);
        boolean studyScoped = !AiProxyConfigurationAccessor.of(study.getConfiguration(), provider).get().isMissingNode();
        boolean allowed = node.path("allowed").asBoolean();
        String key = "";
        if (allowed && node.has(AiProvider.ENCRYPTED_SECRET)) {
            String encryptedKey = node.path(AiProvider.ENCRYPTED_SECRET).asText();
            String context = AiProxyConfigurationService.encryptionContext(studyScoped ? study : null, owner, provider);
            key = encryption.decrypt(encryptedKey, context);
        }
        List<String> allowedPaths = new ArrayList<>();
        for (JsonNode path : node.path("allowedPaths")) allowedPaths.add(path.asText());
        return new AiProxyConfiguration(
                allowed,
                key,
                allowedPaths,
                node.path("callLimit").asInt(),
                Duration.ofSeconds(node.path("timeoutSeconds").asInt()),
                node.path("apiVersion").asText(null),
                node.path("workspaceId").asText(null),
                node.path("organizationId").asText(null),
                node.path("projectId").asText(null));
    }

    /**
     * Reads the server configuration used when neither study nor owner has a provider override.
     */
    public static AiProxyConfiguration globalConfiguration(AiProvider provider) {
        return switch (provider) {
            case OPENAI_COMPATIBLE -> new AiProxyConfiguration(
                    Common.isOpenAiCompatibleProxyAllowed(),
                    Common.getOpenAiCompatibleProxyApiKey(),
                    Common.getOpenAiCompatibleProxyAllowedPaths(),
                    Common.getOpenAiCompatibleProxyCallLimit(),
                    Common.getOpenAiCompatibleProxyTimeout());
            case GEMINI -> new AiProxyConfiguration(
                    Common.isGeminiProxyAllowed(),
                    Common.getGeminiProxyApiKey(),
                    Common.getGeminiProxyAllowedPaths(),
                    Common.getGeminiProxyCallLimit(),
                    Common.getGeminiProxyTimeout());
            case MISTRAL -> new AiProxyConfiguration(
                    Common.isMistralProxyAllowed(),
                    Common.getMistralProxyApiKey(),
                    Common.getMistralProxyAllowedPaths(),
                    Common.getMistralProxyCallLimit(),
                    Common.getMistralProxyTimeout());
            case ANTHROPIC -> new AiProxyConfiguration(
                    Common.isAnthropicProxyAllowed(),
                    Common.getAnthropicProxyApiKey(),
                    Common.getAnthropicProxyAllowedPaths(),
                    Common.getAnthropicProxyCallLimit(),
                    Common.getAnthropicProxyTimeout(),
                    Common.getAnthropicProxyApiVersion(),
                    Common.getAnthropicProxyWorkspaceId());
            case OPENAI -> new AiProxyConfiguration(
                    Common.isOpenAiProxyAllowed(),
                    Common.getOpenAiProxyApiKey(),
                    Common.getOpenAiProxyAllowedPaths(),
                    Common.getOpenAiProxyCallLimit(),
                    Common.getOpenAiProxyTimeout(),
                    null,
                    null,
                    Common.getOpenAiProxyOrganizationId(),
                    Common.getOpenAiProxyProjectId());
        };
    }

}
