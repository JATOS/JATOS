package configuration.common;

import com.fasterxml.jackson.databind.JsonNode;
import general.common.Common;
import models.common.Study;
import models.common.User;
import utils.common.AiCredentialsEncryption;

import javax.inject.Inject;
import java.time.Duration;

/**
 * The resolver selects the entire configuration from study, owner, or global scope, decrypts its API key, and returns a
 * Configuration instance.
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
    public Configuration resolve(Study study, AiProvider provider) {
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
        return new Configuration(
                allowed,
                key,
                node.path("urlBasePath").asText(),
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
    public static Configuration globalConfiguration(AiProvider provider) {
        return switch (provider) {
            case GEMINI -> new Configuration(
                    Common.isGeminiProxyAllowed(),
                    Common.getGeminiProxyApiKey(),
                    Common.getGeminiProxyUrlBasePath(),
                    Common.getGeminiProxyCallLimit(),
                    Common.getGeminiProxyTimeout());
            case MISTRAL -> new Configuration(
                    Common.isMistralProxyAllowed(),
                    Common.getMistralProxyApiKey(),
                    Common.getMistralProxyUrlBasePath(),
                    Common.getMistralProxyCallLimit(),
                    Common.getMistralProxyTimeout());
            case ANTHROPIC -> new Configuration(
                    Common.isAnthropicProxyAllowed(),
                    Common.getAnthropicProxyApiKey(),
                    Common.getAnthropicProxyUrlBasePath(),
                    Common.getAnthropicProxyCallLimit(),
                    Common.getAnthropicProxyTimeout(),
                    Common.getAnthropicProxyApiVersion(),
                    Common.getAnthropicProxyWorkspaceId());
            case OPENAI -> new Configuration(
                    Common.isOpenAiProxyAllowed(),
                    Common.getOpenAiProxyApiKey(),
                    Common.getOpenAiProxyUrlBasePath(),
                    Common.getOpenAiProxyCallLimit(),
                    Common.getOpenAiProxyTimeout(),
                    null,
                    null,
                    Common.getOpenAiProxyOrganizationId(),
                    Common.getOpenAiProxyProjectId());
        };
    }

    /**
     * Shared structure for the resolved configuration of one AI provider. Fields belonging to another provider are
     * unused, normally null.
     */
    public record Configuration(boolean allowed,
                                String secret,
                                String urlBasePath,
                                int callLimit,
                                Duration timeout,
                                String apiVersion,
                                String workspaceId,
                                String organizationId,
                                String projectId) {

        public Configuration(boolean allowed, String secret, String urlBasePath, int callLimit, Duration timeout,
                             String apiVersion, String workspaceId) {
            this(allowed, secret, urlBasePath, callLimit, timeout, apiVersion, workspaceId, null, null);
        }

        public Configuration(boolean allowed, String secret, String urlBasePath, int callLimit, Duration timeout) {
            this(allowed, secret, urlBasePath, callLimit, timeout, null, null);
        }

        @Override
        public String toString() {
            return "AiProxyConfiguration[redacted]";
        }
    }
}
