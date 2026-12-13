package configuration.common;

import java.time.Duration;
import java.util.List;

/**
 * Shared structure for the resolved configuration of one AI provider. Not all fields are used by every provider and
 * then left null.
 */
public record AiProxyConfiguration(boolean allowed,
                                   String secret,
                                   List<String> allowedPaths,
                                   int callLimit,
                                   Duration timeout,
                                   String apiVersion,
                                   String workspaceId,
                                   String organizationId,
                                   String projectId) {

    public AiProxyConfiguration(boolean allowed, String secret, List<String> allowedPaths, int callLimit, Duration timeout,
                                String apiVersion, String workspaceId) {
        this(allowed, secret, allowedPaths, callLimit, timeout, apiVersion, workspaceId, null, null);
    }

    public AiProxyConfiguration(boolean allowed, String secret, List<String> allowedPaths, int callLimit, Duration timeout) {
        this(allowed, secret, allowedPaths, callLimit, timeout, null, null);
    }

    @Override
    public String toString() {
        return "AiProxyConfiguration[redacted]";
    }
}
