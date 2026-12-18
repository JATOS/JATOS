package services.gui.catalog;

import com.google.common.net.InetAddresses;
import general.common.Common;
import play.inject.ApplicationLifecycle;
import play.shaded.ahc.io.netty.handler.codec.http.HttpHeaders;
import play.shaded.ahc.org.asynchttpclient.*;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;

import static services.gui.catalog.CatalogException.Reason.*;

@Singleton
public class CatalogDownload {

    private static final Predicate<InetAddress> IPV6_UNIQUE_LOCAL = cidr("fc00::/7");
    private static final Predicate<InetAddress> IPV6_GLOBAL_UNICAST = cidr("2000::/3");

    // Special-purpose ranges not covered by the built-in InetAddress checks.
    private static final List<Predicate<InetAddress>> BLOCKED_RANGES = List.of(
            cidr("0.0.0.0/8"),       // This network
            cidr("100.64.0.0/10"),   // Shared address space (carrier-grade NAT)
            cidr("192.0.0.0/24"),    // IETF protocol assignments
            cidr("192.0.2.0/24"),    // Documentation
            cidr("192.88.99.0/24"),  // Deprecated 6to4 relay
            cidr("198.18.0.0/15"),   // Benchmarking
            cidr("198.51.100.0/24"), // Documentation
            cidr("203.0.113.0/24"),  // Documentation
            cidr("240.0.0.0/4"),     // Reserved
            cidr("2001::/23"),       // IETF protocol assignments
            cidr("2001:db8::/32"),   // Documentation
            cidr("2002::/16"),       // 6to4
            cidr("3fff::/20")        // Documentation
    );

    private final AsyncHttpClient httpClient;

    @Inject
    public CatalogDownload(ApplicationLifecycle lifecycle) {
        // Keep catalog requests isolated from Play WS cookies, proxies and pooled connections.
        httpClient = new DefaultAsyncHttpClient(
                new DefaultAsyncHttpClientConfig.Builder()
                        .setCookieStore(null)
                        .setKeepAlive(false)
                        .setFollowRedirect(false) // handle redirects manually for SSRF protection
                        .setMaxRequestRetry(0)
                        .setUseProxySelector(false)
                        .setUseProxyProperties(false)
                        .setCompressionEnforced(false)
                        .setKeepEncodingHeader(true)
                        .setConnectTimeout(10_000)
                        .setIoThreadsCount(2)
                        .build());
        lifecycle.addStopHook(() -> {
            httpClient.close();
            return CompletableFuture.completedFuture(null);
        });
    }

    /**
     * Streams up to {@code limit} bytes into the caller's output stream. Revalidates each redirect destination and uses
     * one deadline for the entire download, including up to five redirects. Blocking DNS lookups can overrun it.
     */
    public void download(String url, OutputStream output, long limit) throws IOException {
        URI uri = https(url);
        long deadline = System.nanoTime() + Common.getStudyCatalogDownloadTimeout().toNanos();
        for (int redirects = 0; redirects <= 5; redirects++) {
            // Pin the socket address, keeping the original hostname for TLS and the Host header.
            InetAddress address = resolve(uri.getHost());
            int remaining = (int) TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (remaining <= 0) throw new CatalogException(TIMEOUT);
            var request = httpClient.prepareGet(uri.toASCIIString()).setAddress(address)
                    .setHeader("Accept-Encoding", "identity")
                    .setRequestTimeout(remaining).setReadTimeout(remaining)
                    .execute(new DownloadHandler(output, limit));
            try {
                String location = request.get(remaining, TimeUnit.MILLISECONDS);
                if (location == null) return;
                uri = https(uri.resolve(location).toString());
            } catch (TimeoutException e) {
                request.cancel(true);
                throw new CatalogException(TIMEOUT, e);
            } catch (InterruptedException e) {
                request.cancel(true);
                Thread.currentThread().interrupt();
                throw new IOException("Catalog download interrupted", e);
            } catch (ExecutionException e) {
                if (e.getCause() instanceof CatalogException failure) throw failure;
                if (e.getCause() instanceof TimeoutException || e.getCause() instanceof java.net.SocketTimeoutException)
                    throw new CatalogException(TIMEOUT, e);
                throw new IOException("Catalog download failed", e.getCause());
            }
        }
        throw new IOException("Too many redirects");
    }

    /**
     * Requires an absolute HTTPS URL with a host and rejects embedded credentials, fragments and IPv6 zone identifiers.
     * Destination address checks happen in {@link #resolve(String)}.
     */
    static URI https(String url) {
        URI uri = URI.create(url);
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null
                || uri.getFragment() != null || uri.getHost().contains("%"))
            throw new IllegalArgumentException("Invalid catalog URL");
        return uri;
    }

    /**
     * Rejects the host if any resolved address is disallowed. Returns the first address so the client can connect
     * without a second DNS lookup that could yield a different destination.
     */
    InetAddress resolve(String host) throws UnknownHostException {
        InetAddress[] addresses = InetAddress.getAllByName(host);
        boolean trusted = Common.getStudyCatalogAllowedPrivateHosts().contains(host);
        for (InetAddress address : addresses) {
            if (!allowed(address, trusted))
                throw new UnknownHostException("Catalog destination is not permitted");
        }
        return addresses[0];
    }

    /**
     * Checks whether a catalog request may reach this address. Explicitly trusted hosts may use private IPv4 or unique
     * local IPv6 addresses. Loopback and link-local addresses remain blocked.
     */
    static boolean allowed(InetAddress address, boolean trusted) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isMulticastAddress()) return false;
        if (address instanceof Inet6Address) {
            if (IPV6_UNIQUE_LOCAL.test(address)) return trusted;
            if (!IPV6_GLOBAL_UNICAST.test(address)) return false;
        } else if (address.isSiteLocalAddress()) {
            return trusted;
        }
        return BLOCKED_RANGES.stream().noneMatch(range -> range.test(address));
    }

    /**
     * Compare network prefixes by discarding the host bits of addresses in the same IP family.
     */
    private static Predicate<InetAddress> cidr(String range) {
        String[] parts = range.split("/");
        InetAddress network = InetAddresses.forString(parts[0]);
        int hostBits = network.getAddress().length * Byte.SIZE - Integer.parseInt(parts[1]);
        var prefix = InetAddresses.toBigInteger(network).shiftRight(hostBits);
        return address -> address.getClass() == network.getClass()
                && InetAddresses.toBigInteger(address).shiftRight(hostBits).equals(prefix);
    }

    /**
     * Stream directly to the destination. Stop at redirect headers before reading any redirect body.
     */
    static final class DownloadHandler implements AsyncHandler<String> {
        private final OutputStream output;
        private long remaining;
        private boolean redirect;
        private String location;

        DownloadHandler(OutputStream output, long limit) {
            this.output = output;
            remaining = limit;
        }

        @Override
        public State onStatusReceived(HttpResponseStatus status) throws IOException {
            int code = status.getStatusCode();
            redirect = Set.of(301, 302, 303, 307, 308).contains(code);
            if (!redirect && code != 200) throw new IOException("Invalid catalog response");
            return State.CONTINUE;
        }

        @Override
        public State onHeadersReceived(HttpHeaders headers) throws IOException {
            if (redirect) {
                location = headers.get("Location");
                if (location == null || location.isBlank()) throw new IOException("Missing redirect location");
                return State.ABORT;
            }
            String encoding = headers.get("Content-Encoding");
            if (encoding != null && !"identity".equalsIgnoreCase(encoding))
                throw new IOException("Unexpected catalog content encoding");
            String length = headers.get("Content-Length");
            if (length != null && Long.parseLong(length) > remaining)
                throw new CatalogException(TOO_LARGE);
            return State.CONTINUE;
        }

        @Override
        public State onBodyPartReceived(HttpResponseBodyPart part) throws IOException {
            remaining -= part.length();
            if (remaining < 0) throw new CatalogException(TOO_LARGE);
            output.write(part.getBodyPartBytes());
            return State.CONTINUE;
        }

        @Override
        public String onCompleted() {
            return location;
        }

        @Override
        public void onThrowable(Throwable t) {
            // The caller handles the exception through the request future.
        }
    }
}
