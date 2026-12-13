package configuration.common;

import exceptions.common.BadRequestException;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Explicitly supported providers and their provider-specific properties.
 */
public enum AiProvider {

    OPENAI("openai", "OpenAI",
            "/v1/responses", "/v1/chat/completions", "/v1/completions", "/v1/embeddings",
            "/v1/audio/speech", "/v1/images/generations", "/v1/responses/input_tokens"),
    ANTHROPIC("anthropic", "Anthropic",
            "/v1/messages", "/v1/messages/count_tokens"),
    GEMINI("gemini", "Gemini",
            "/v1/models/*:generateContent", "/v1/models/*:embedContent", "/v1/models/*:countTokens",
            "/v1beta/models/*:generateContent", "/v1beta/models/*:embedContent", "/v1beta/models/*:countTokens"),
    MISTRAL("mistral", "Mistral",
            "/v1/chat/completions", "/v1/embeddings", "/v1/responses/input_tokens"),
    OPENAI_COMPATIBLE("openaiCompatible", "OpenAI-compatible server",
            "/v1/chat/completions", "/v1/completions", "/v1/embeddings", "/v1/responses/input_tokens", "/tokenize");

    public static final String SECRET = "secret";
    public static final String ENCRYPTED_SECRET = "encryptedSecret";

    private final String key;
    private final String displayName;

    /**
     * List of supported path that can be further limited by configuration's allowedPath
     */
    private final List<String> supportedPaths;

    AiProvider(String key, String displayName, String... supportedPaths) {
        this.key = key;
        this.displayName = displayName;
        this.supportedPaths = List.of(supportedPaths);
    }

    /**
     * Usage metric name for this provider.
     */
    public String metric(String name) {
        return "ai." + key + ".proxy." + name;
    }

    public String displayName() {
        return displayName;
    }

    public String key() {
        return key;
    }

    /**
     * Used both when saving provider configuration and when validating incoming proxy requests. Gemini model names can
     * contain dots and end with an action such as :generateContent. Reject traversal segments, encoded characters and
     * URL delimiters for every provider.
     */
    public boolean isValidEndpointPath(String path) {
        String pattern = this == GEMINI ? "[A-Za-z0-9_./:-]*" : "[A-Za-z0-9_/-]*";
        if (!path.matches(pattern) || path.contains("//")) return false;
        for (String segment : path.split("/")) {
            if (segment.equals(".") || segment.equals("..")) return false;
        }
        return true;
    }

    /**
     * Accept absolute paths with single-star wildcards, but no URLs, regex syntax or traversal.
     */
    public boolean isValidAllowedPath(String pattern) {
        return pattern.startsWith("/") && !pattern.contains("**")
                && isValidEndpointPath(pattern.replace("*", "x"));
    }

    /**
     * Stars match within one segment; a final slash-star also matches nested paths below that prefix.
     */
    public boolean isAllowedEndpointPath(String path, List<String> allowedPaths) {
        if (allowedPaths == null || !path.startsWith("/") || !isValidEndpointPath(path)) return false;
        for (String pattern : allowedPaths) {
            if (!isValidAllowedPath(pattern)) continue;
            String[] literals = pattern.split("\\*", -1);
            StringBuilder regex = new StringBuilder(Pattern.quote(literals[0]));
            for (int i = 1; i < literals.length; i++) {
                // Only the last star in a trailing /* may cross a slash. Everything else is literal.
                boolean recursive = i == literals.length - 1 && pattern.endsWith("/*");
                regex.append(recursive ? ".*" : "[^/]*").append(Pattern.quote(literals[i]));
            }
            if (path.matches(regex.toString())) return true;
        }
        return false;
    }

    /**
     * Fixed list of supported endpoints; no configuration scope can broaden it.
     */
    public boolean isSupportedEndpointPath(String path) {
        return isAllowedEndpointPath(path, supportedPaths);
    }

    /**
     * Resolves an explicitly supported provider name.
     */
    public static AiProvider fromKey(String key) {
        for (AiProvider provider : values()) if (provider.key.equals(key)) return provider;
        throw new BadRequestException("Unsupported AI provider.");
    }
}
