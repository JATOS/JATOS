package http.common;

import com.google.common.base.Strings;
import general.common.Common;
import http.common.Http.Context;
import org.jsoup.Jsoup;
import org.jsoup.safety.Safelist;
import play.api.mvc.RequestHeader;
import play.mvc.Http;

import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Utility methods for HTTP requests and responses.
 */
public class HttpUtils {

    /**
     * Builds the configured local HTTP base URL, including its port and trailing-slash base path.
     */
    public static String getJatosHttpBaseUrl() {
        return "http://" + formatUrlHost(Common.getJatosHttpAddress()) + ":" + Common.getJatosHttpPort()
                + Common.getJatosUrlBasePath();
    }

    /**
     * Builds a connectable loopback HTTP base URL for local clients, mapping wildcard bind addresses to loopback.
     */
    public static String getJatosLoopbackBaseUrl() {
        String address = Common.getJatosHttpAddress();
        if (address.startsWith("[") && address.endsWith("]")) {
            address = address.substring(1, address.length() - 1);
        }
        if ("0.0.0.0".equals(address)) {
            address = "127.0.0.1";
        } else if (address.contains(":") && address.replace(":", "").matches("0*")) {
            address = "::1";
        }
        return "http://" + formatUrlHost(address) + ":" + Common.getJatosHttpPort()
                + Common.getJatosUrlBasePath();
    }

    /**
     * Formats a host address for use in an HTTP URL, including IPv6 brackets and scope IDs.
     */
    public static String formatUrlHost(String address) {
        if (address.startsWith("[") && address.endsWith("]")) {
            address = address.substring(1, address.length() - 1);
        }
        if (address.contains(":")) {
            return "[" + address.replace("%", "%25") + "]";
        }
        return address;
    }

    public static boolean isHtmlRequest(Http.RequestHeader request) {
        return request.headers().get("Accept")
                .map(accept -> Arrays.stream(accept.split(","))
                        .map(String::trim)
                        .map(part -> part.split(";", 2)[0].trim().toLowerCase(Locale.ROOT))
                        .anyMatch("text/html"::equals))
                .orElse(false);
    }

    public static boolean isHtmlRequest() {
        return isHtmlRequest(Context.current().requestHeader());
    }

    public static boolean isHtmlRequest(RequestHeader requestHeader) {
        return isHtmlRequest(requestHeader.asJava());
    }

    public static boolean isGuiUrl(String url) {
        if (url == null) return false;
        String path = URI.create(url).getPath();
        String base = Common.getJatosUrlBasePath().replaceAll("/$", "");
        return Pattern.matches(Pattern.quote(base) + "/jatos(?:$|/(?!api(?:/|$)).*)", path);
    }

    public static boolean isSigninUrl(String url) {
        if (!isGuiUrl(url)) return false;
        String path = URI.create(url).getPath();
        return path.matches(".*/jatos/signin/?");
    }

    /**
     * Checks for researcher or participant API routes after JATOS' configured base URL path.
     */
    public static boolean isApiRequest(Http.RequestHeader request) {
        String base = Common.getJatosUrlBasePath().replaceAll("/$", "");
        return request.path().startsWith(base + "/jatos/api/")
                || request.path().startsWith(base + "/publix/api/");
    }

    public static boolean isApiRequest() {
        return isApiRequest(Context.current().requestHeader());
    }

    /**
     * Checks if the request has a session cookie
     */
    public static boolean isSessionCookieRequest() {
        Http.RequestHeader request = Context.current().requestHeader();
        return request.cookie("PLAY_SESSION").isPresent() && !Strings.isNullOrEmpty(request.cookie("PLAY_SESSION").get().value());
    }

    /**
     * Checks if the HTTP request has an "Authorization: Bearer" header. This does not check any authentication.
     */
    public static boolean hasBearerToken() {
        if (isGuiUrl(Context.current().requestHeader().path())) return false;
        Optional<String> authHeader = Context.current().requestHeader().header("Authorization");
        return authHeader.isPresent() && authHeader.get().startsWith("Bearer ");
    }

    public static String getLocalIpAddress() {
        try {
            return InetAddress.getLocalHost().getHostAddress();
        } catch (UnknownHostException e) {
            return "Problem getting local IP";
        }
    }

    public static String urlEncode(String str) {
        return URLEncoder.encode(str, StandardCharsets.UTF_8);
    }

    public static String urlDecode(String str) {
        if (str == null) return null;
        return URLDecoder.decode(str, StandardCharsets.UTF_8);
    }

    /**
     * Gets the value of to the given parameter in request's query string and trims whitespace.
     */
    public static String getQueryParameter(String parameter) {
        return Context.current().requestHeader().queryString(parameter).map(String::trim).orElse(null);
    }

    /**
     * Returns the whole query string of the given Request including '?'. Checks for HTML tags to prevent XSS attacks.
     */
    public static String getQueryString() {
        return Context.current().requestHeader().queryString().entrySet().stream()
                .map(e -> {
                    String queryParam = e.getKey() + "=" + e.getValue()[0];
                    if (!Jsoup.isValid(queryParam, Safelist.none())) {
                        throw new IllegalArgumentException("No HTML allowed");
                    }
                    return queryParam;
                })
                .collect(Collectors.joining("&", "?", ""));
    }

    /**
     * Validates an HTTP(S) server origin and removes surrounding whitespace and a trailing slash. Rejects credentials,
     * API paths, queries and fragments without exposing the supplied value in errors.
     */
    public static String normalizeHttpOrigin(String value) {
        try {
            URI uri = parseHttpUrl(value);
            if (!(uri.getRawPath().isEmpty() || uri.getRawPath().equals("/"))) {
                throw new IllegalArgumentException();
            }
            String origin = uri.toString();
            return origin.endsWith("/") ? origin.substring(0, origin.length() - 1) : origin;
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Expected an HTTP(S) server address with an optional port, "
                    + "without credentials, API path, query or fragment.");
        }
    }

    /**
     * Validates and normalizes an HTTPS Git credential origin without network access. Applies Git-specific
     * restrictions, including rejecting paths other than a trailing slash.
     */
    public static String normalizeGitOrigin(String origin) {
        return parseGitOrigin(origin, false);
    }

    /**
     * Extracts a normalized HTTPS origin from a Git repository URL. Rejects embedded credentials, queries and
     * fragments.
     */
    public static String getGitOriginFromRepositoryUrl(String url) {
        return parseGitOrigin(url, true);
    }

    private static String parseGitOrigin(String value, boolean repository) {
        try {
            URI uri = parseHttpUrl(value);
            String host = uri.getHost();
            int port = uri.getPort();
            String path = uri.getRawPath();
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || (!repository && path != null && !path.isEmpty() && !path.equals("/"))) {
                throw new IllegalArgumentException();
            }
            String normalized = "https://" + host.toLowerCase(Locale.ROOT)
                    + (port == -1 || port == 443 ? "" : ":" + port);
            if (normalized.length() > 512) throw new IllegalArgumentException();
            return normalized;
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(repository
                    ? "Use an HTTPS Git URL without embedded credentials, a query, or a fragment."
                    : "Use an HTTPS origin containing only a hostname and optional port, e.g. https://git.example.org:8443.");
        }
    }

    /**
     * Checks a URL against the exact schemes supplied by the caller. Paths and queries are allowed.
     */
    public static boolean isValidUrl(String value, String... schemes) {
        try {
            return Arrays.asList(schemes).contains(parseUrl(value).getScheme());
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * HTTP origins and Git URLs also reject queries and accept either case for the scheme.
     */
    private static URI parseHttpUrl(String value) {
        URI uri = parseUrl(value == null ? null : value.trim());
        if (uri.getRawQuery() != null
                || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme())))
            throw new IllegalArgumentException();
        return uri;
    }

    /**
     * Requires a host and a valid optional port. Rejects embedded credentials and fragments. Callers must check the
     * scheme and any destination restrictions before connecting.
     */
    public static URI parseUrl(String value) {
        if (value == null) throw new IllegalArgumentException("Missing URL");
        URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException e) {
            // The parser's message may include credentials or query parameters.
            throw new IllegalArgumentException("Invalid URL");
        }
        if (uri.getHost() == null
                || uri.getRawUserInfo() != null
                || uri.getRawFragment() != null
                || uri.getPort() == 0
                || uri.getPort() > 65535
                || uri.getRawAuthority().endsWith(":"))
            throw new IllegalArgumentException("Invalid URL");
        return uri;
    }

}
