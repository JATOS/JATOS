package general.common;

import com.typesafe.config.Config;
import com.typesafe.config.ConfigException;
import com.typesafe.config.ConfigFactory;
import org.junit.After;
import org.junit.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * Exercise the same configuration reads as startup, without opening databases or network connections.
 */
public class CommonConfigurationTest {

    private final Config defaults = ConfigFactory.load("testing.conf");

    @After
    public void restoreDefaults() {
        new Common(defaults);
    }

    private void configure(Map<String, ?> settings) {
        new Common(ConfigFactory.parseMap(settings).withFallback(defaults));
    }

    private void rejects(String path, Object value) {
        var error = assertThrows(ConfigException.BadValue.class, () -> configure(Map.of(path, value)));
        assertTrue(error.getMessage(), error.getMessage().contains(path));
        assertFalse(error.getMessage().contains("private-value"));
    }

    @Test
    public void catalogFeedDefaultsToOfficialFeed() {
        configure(Map.of());
        assertEquals("https://jatos.github.io/study-catalog/studies.json", Common.getStudyCatalogFeedUrl());
    }

    @Test
    public void catalogWebsiteIsIndependentOfFeed() {
        String website = "jatos.studyCatalog.websiteUrl";
        String feed = "jatos.studyCatalog.feedUrl";
        String privateFeed = "https://example.org/studies.json";
        String privateWebsite = "https://example.org/catalog";
        configure(Map.of(feed, privateFeed));
        assertEquals("https://www.jatos.org/Study-Catalog", Common.getStudyCatalogWebsiteUrl());
        configure(Map.of(feed, privateFeed, website, privateWebsite));
        assertEquals(privateWebsite, Common.getStudyCatalogWebsiteUrl());
        configure(Map.of(website, ""));
        assertEquals("", Common.getStudyCatalogWebsiteUrl());
        configure(Map.of("jatos.studyCatalog.enabled", false, website, privateWebsite));
        assertEquals("", Common.getStudyCatalogWebsiteUrl());
        rejects(website, "http://example.org/catalog");
        rejects(website, "https://private-value@example.org/catalog");
    }

    @Test
    public void catalogSubmissionFormIsIndependentOfFeed() {
        String feed = "jatos.studyCatalog.feedUrl";
        String form = "jatos.studyCatalog.publishUrl";
        String privateFeed = "https://example.org/studies.json";
        String privateForm = "https://example.org/issues/new?template=submit-study.yml";
        configure(Map.of(feed, privateFeed));
        assertEquals("https://github.com/JATOS/study-catalog/issues/new?template=submit-study.yml",
                Common.getStudyCatalogPublishUrl());
        configure(Map.of(feed, privateFeed, form, privateForm));
        assertEquals(privateForm, Common.getStudyCatalogPublishUrl());
        configure(Map.of(form, ""));
        assertEquals("", Common.getStudyCatalogPublishUrl());
        configure(Map.of("jatos.studyCatalog.enabled", false, form, privateForm));
        assertEquals("", Common.getStudyCatalogPublishUrl());
        rejects(form, "http://example.org/issues/new");
        rejects(form, "https://private-value@example.org/issues/new");
    }

    @Test
    public void checksNumericBoundsAndRuntimePrecision() {
        rejects("jatos.studyArchive.maxEntries", 0);
        rejects("jatos.studyArchive.maxEntries", 1.5);
        rejects("jatos.user.password.strength", -0.5);
        rejects("jatos.studyArchive.maxSize", "0 B");
        rejects("jatos.maxResultsDbQuerySize", -1);
        rejects("jatos.threadPool.size", 0);
        rejects("jatos.user.password.strength", -1);
        rejects("jatos.user.password.strength", 4);
        rejects("play.server.http.port", 65536);
        rejects("play.http.context", "/missing-trailing-slash");
        rejects("jatos.studyConnections.git.timeout", "999ms");
        rejects("jatos.userSession.timeout", "0");
        rejects("jatos.userSession.timeout", "99999999999999999999999999");
        rejects("jatos.studyCatalog.cacheDuration", "-1s");
        rejects("jatos.studyCatalog.downloadTimeout", "30d");
        rejects("jatos.mcp.apiTimeout", "500us");
        rejects("jatos.api.tokens.apiGeneration.expiresAfter", "2147483648");
    }

    @Test
    public void checksGitTimeoutBeforeJGitConvertsSecondsToMilliseconds() {
        String path = "jatos.studyConnections.git.timeout";
        configure(Map.of(path, "2147483"));
        assertEquals(Duration.ofSeconds(2147483), Common.getStudyConnectionsGitTimeout());
        rejects(path, "2147484s");
    }

    @Test
    public void storesMcpOriginsAsSentByBrowsers() {
        configure(Map.of("jatos.mcp.enabled", true, "jatos.mcp.allowedOrigins", List.of(" https://example.org/ ")));
        assertEquals(List.of("https://example.org"), Common.getJatosMcpAllowedOrigins());
    }

    @Test
    public void checksLocationsAndDoesNotEchoSecrets() {
        rejects("jatos.studyCatalog.feedUrl", "https://private-value@example.org/feed");
        rejects("jatos.studyCatalog.allowedPrivateHosts", List.of("bad host"));
        rejects("jatos.mcp.allowedOrigins", List.of("https://example.org/path"));
        rejects("jatos.studyConnections.git.credentials.origin", "https://private-value@example.org");
        rejects("jatos.studyConnections.localFolder.allowedRoots", List.of("relative"));
        rejects("jatos.studyAssets.rootPath", "  ");
        rejects("jatos.resultsArchive.suffix", "../zip");
        rejects("jatos.logs.requestCategories", "[private-value");
    }

    @Test
    public void requiresCompleteGlobalGitCredentialsWithoutExposingTheSecret() {
        String prefix = "jatos.studyConnections.git.credentials.";
        var error = assertThrows(ConfigException.BadValue.class, () -> configure(Map.of(
                prefix + "origin", "https://git.example.org", prefix + "secret", "private-value")));
        assertTrue(error.getMessage().contains(prefix + "username"));
        assertFalse(error.getMessage().contains("private-value"));
        configure(Map.of(prefix + "origin", "https://git.example.org", prefix + "username", "user",
                prefix + "secret", "private-value"));
    }

    @Test
    public void acceptsOptionalAuthenticationSettingsAndRelativePaths() {
        String ldap = "jatos.user.authentication.ldap.";
        String oidc = "jatos.user.authentication.oidc.";
        configure(Map.of(ldap + "url", "ldaps://example.org:636", ldap + "timeout", "500",
                ldap + "basedn", "[\"dc=example,dc=org\"]", oidc + "clientId", "public",
                oidc + "discoveryUrl", "http://localhost:9000/discovery", "jatos.studyAssets.rootPath", "assets",
                "jatos.studyCatalog.cacheDuration", "0s", "jatos.studyCatalog.allowedPrivateHosts", List.of("internal.example.org")));
        assertEquals(Duration.ofMillis(500), Common.getLdapTimeout());
        assertEquals(List.of("dc=example,dc=org"), Common.getLdapBaseDn());
        assertEquals(Duration.ZERO, Common.getStudyCatalogCacheDuration());
        assertTrue(java.nio.file.Path.of(Common.getStudyAssetsRootPath()).endsWith("assets"));
    }

    @Test
    public void checksEnabledProviders() {
        String proxy = "jatos.ai.openai.proxy.";
        var error = assertThrows(ConfigException.BadValue.class, () -> configure(Map.of(
                proxy + "allowed", true, proxy + "callLimit", -2)));
        assertTrue(error.getMessage().contains(proxy + "callLimit"));
        assertThrows(ConfigException.BadValue.class, () -> configure(Map.of(
                proxy + "allowed", true, proxy + "allowedPaths", List.of("/a/../b"))));
        assertThrows(ConfigException.BadValue.class, () -> configure(Map.of(
                "jatos.user.authentication.oidc.clientId", "client", "jatos.user.authentication.oidc.usernameFrom", "other",
                "jatos.user.authentication.oidc.discoveryUrl", "https://example.org/openid")));
    }

    @Test
    public void acceptsLegacyUnitsZeroThresholdsAndDisabledServices() {
        configure(Map.ofEntries(
                Map.entry("play.server.http.port", 0),
                Map.entry("jatos.studyArchive.maxEntries", "123"),
                Map.entry("jatos.userSession.timeout", "45"),
                Map.entry("jatos.user.authentication.ldap.basedn", "dc=example,dc=org"),
                Map.entry("jatos.ai.openai.proxy.allowed", true),
                Map.entry("jatos.ai.openai.proxy.callLimit", -1),
                Map.entry("jatos.studyArchive.maxMemoryBuffer", "0 B"),
                Map.entry("jatos.studyResult.lastSeenDate.updateThreshold", 0),
                Map.entry("jatos.studyCatalog.cacheDuration", "0s"),
                Map.entry("jatos.studyCatalog.enabled", false),
                Map.entry("jatos.studyCatalog.feedUrl", ""),
                Map.entry("jatos.studyCatalog.allowedGitOrigins", List.of("invalid")),
                Map.entry("jatos.mcp.enabled", false),
                Map.entry("jatos.mcp.apiTimeout", "0s")));
        assertTrue(Common.getStudyCatalogAllowedGitOrigins().isEmpty());
        assertEquals(123, Common.getStudyArchiveMaxEntries());
        assertEquals(Duration.ofMinutes(45), Common.getUserSessionTimeout());
        assertEquals(List.of("dc=example,dc=org"), Common.getLdapBaseDn());
        assertEquals(Duration.ZERO, Common.getStudyCatalogCacheDuration());
        assertEquals(-1, Common.getOpenAiProxyCallLimit());
    }
}
