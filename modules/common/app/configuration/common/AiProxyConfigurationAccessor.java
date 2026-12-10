package configuration.common;

import com.fasterxml.jackson.annotation.JsonIgnoreType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Objects;

/**
 * Reads and writes one provider's proxy block without resolving inheritance or handling encryption.
 */
@JsonIgnoreType
public class AiProxyConfigurationAccessor {

    private final ObjectNode configuration;
    private final AiProvider provider;

    private AiProxyConfigurationAccessor(ObjectNode configuration, AiProvider provider) {
        this.configuration = Objects.requireNonNull(configuration);
        this.provider = Objects.requireNonNull(provider);
    }

    /**
     * Returns an accessor backed by the supplied configuration object.
     */
    public static AiProxyConfigurationAccessor of(ObjectNode configuration, AiProvider provider) {
        return new AiProxyConfigurationAccessor(configuration, provider);
    }

    public JsonNode get() {
        return configuration.path("ai").path(provider.key()).path("proxy");
    }

    /**
     * Replaces only this provider's proxy block; other configuration is untouched.
     */
    public void set(JsonNode value) {
        if (value == null || value.isNull()) remove();
        else configuration.withObject("/ai/" + provider.key()).set("proxy", value.deepCopy());
    }

    public void remove() {
        if (configuration.path("ai").path(provider.key()) instanceof ObjectNode providerConfig)
            providerConfig.remove("proxy");
    }
}
