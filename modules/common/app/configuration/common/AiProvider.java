package configuration.common;

import exceptions.common.BadRequestException;

/**
 * Explicitly supported providers and their provider-specific properties.
 */
public enum AiProvider {

    OPENAI("openai", "OpenAI"),
    ANTHROPIC("anthropic", "Anthropic"),
    GEMINI("gemini", "Gemini"),
    MISTRAL("mistral", "Mistral");

    public static final String SECRET = "secret";
    public static final String ENCRYPTED_SECRET = "encryptedSecret";

    private final String key;
    private final String displayName;

    AiProvider(String key, String displayName) {
        this.key = key;
        this.displayName = displayName;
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
     * Resolves an explicitly supported provider name.
     */
    public static AiProvider fromKey(String key) {
        for (AiProvider provider : values()) if (provider.key.equals(key)) return provider;
        throw new BadRequestException("Unsupported AI provider.");
    }
}
