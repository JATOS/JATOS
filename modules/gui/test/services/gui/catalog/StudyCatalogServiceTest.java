package services.gui.catalog;

import org.junit.Test;
import play.libs.Json;

import java.net.InetAddress;

import static org.junit.Assert.*;

public class StudyCatalogServiceTest {

    @Test
    public void restrictDestinations() throws Exception {
        for (String url : new String[]{"file:///tmp/study", "http://example.org", "https://user@example.org/path",
                "https:///missing-host", "https://example.org/#fragment", "https://[fe80::1%25eth0]/",
                "https://example.org:/", "https://example.org:0/", "https://example.org:65536/"}) {
            assertThrows(IllegalArgumentException.class, () -> CatalogDownload.https(url));
        }
        String feed = "https://example.org:8443/studies.json?version=2";
        assertEquals(feed, CatalogDownload.https(feed).toString());
        for (String ip : new String[]{"0.0.0.0", "127.0.0.1", "::ffff:127.0.0.1", "169.254.169.254",
                "100.100.100.200", "::1", "fe80::1", "2002::1", "ff02::1", "64:ff9b::1"}) {
            assertFalse(ip, CatalogDownload.allowed(InetAddress.getByName(ip), true));
        }
        for (String ip : new String[]{"10.10.0.1", "172.16.0.4", "192.168.3.1", "fc00::", "fdff:ffff:ffff:ffff:ffff:ffff:ffff:ffff"}) {
            assertFalse(ip, CatalogDownload.allowed(InetAddress.getByName(ip), false));
            assertTrue(ip, CatalogDownload.allowed(InetAddress.getByName(ip), true));
        }
        for (String ip : new String[]{"185.199.108.153", "2606:50c0:8000::153"}) {
            assertTrue(ip, CatalogDownload.allowed(InetAddress.getByName(ip), false));
        }
    }

    @Test
    public void specialPurposeRangesAreBlockedEvenForTrustedHosts() throws Exception {
        for (String ip : new String[]{
                "0.255.255.255", "100.64.0.0", "100.127.255.255", "192.0.0.1", "192.0.2.1",
                "192.88.99.1", "198.18.0.0", "198.19.255.255", "198.51.100.1", "203.0.113.1",
                "240.0.0.0", "255.255.255.255", "2001::", "2001:1ff:ffff:ffff:ffff:ffff:ffff:ffff",
                "2001:db8::1", "2002::1", "3fff::", "3fff:fff:ffff:ffff:ffff:ffff:ffff:ffff",
                "4000::", "fe00::1", "fec0::1"}) {
            assertFalse(ip, CatalogDownload.allowed(InetAddress.getByName(ip), true));
        }
    }

    @Test
    public void adjacentPublicRangesRemainAccessible() throws Exception {
        for (String ip : new String[]{
                "1.0.0.0", "100.63.255.255", "100.128.0.0", "192.0.1.1", "198.17.255.255", "198.20.0.0",
                "2000::", "2001:200::", "2001:db9::", "2003::", "3ffe:ffff:ffff:ffff:ffff:ffff:ffff:ffff",
                "3fff:1000::", "3fff:ffff:ffff:ffff:ffff:ffff:ffff:ffff"}) {
            assertTrue(ip, CatalogDownload.allowed(InetAddress.getByName(ip), false));
        }
    }

    @Test
    public void versionCompatibilityUsesNumericMinimumOnly() {
        var feed = Json.parse("""
                {"schemaVersion":2,"studies":[{"id":"test","title":"Test","description":"Example",
                "tags":[],"badges":[],"minJatosVersion":"3.12.0","testedWithJatosVersions":["4.0.0","4.1.0"],
                "distribution":{"type":"git","url":"https://example.org/test.git","ref":"v1"}}]}
                """);
        var study = StudyCatalogService.validate(feed, "v3.12.0-rc1").at("/studies/0");
        assertTrue(study.get("compatible").asBoolean());
        assertEquals(2, study.get("testedWithJatosVersions").size());
    }

    @Test
    public void skipsInvalidGitRefsInsteadOfFallingBackToDefaultBranch() {
        var feed = Json.parse("""
                {"schemaVersion":2,"studies":[
                  {"id":"bad","title":"Bad","description":"","distribution":{"type":"git","url":"https://example.org/r","ref":42}},
                  {"id":"expr","title":"Expr","description":"","distribution":{"type":"git","url":"https://example.org/r","ref":"main~1"}},
                  {"id":"valid","title":"Valid","description":"","distribution":{"type":"git","url":"https://example.org/r"}}
                ]}
                """);
        var studies = StudyCatalogService.validate(feed, "3.12.0").get("studies");
        assertEquals(1, studies.size());
        assertEquals("valid", studies.get(0).get("id").asText());
    }

    @Test
    public void keepsFirstValidListingPerId() {
        var feed = Json.newObject().put("schemaVersion", 2);
        var studies = feed.putArray("studies");
        var study = Json.newObject().put("id", "example").put("title", "First").put("description", "Example");
        study.putObject("distribution").put("type", "archive").put("url", "https://example.org/study.jzip");
        studies.addNull();
        studies.add(study.deepCopy().put("minJatosVersion", "1.x.y"));
        studies.add(study.deepCopy().put("id", "scalar").put("testedWithJatosVersions", "3.12.0"));
        var invalidVersions = study.deepCopy().put("id", "bad-versions");
        invalidVersions.putArray("testedWithJatosVersions").add("3.10.1").add("3.12");
        studies.add(invalidVersions);
        studies.add(study.deepCopy());
        studies.add(study.deepCopy().put("title", "Duplicate"));
        var invalid = study.deepCopy().put("id", "bad-author");
        invalid.putArray("authors").addNull();
        studies.add(invalid);
        var original = invalid.deepCopy();
        studies.add(study.deepCopy().put("id", "next").put("minJatosVersion", "4.0.0"));

        var result = StudyCatalogService.validate(feed, "3.12.0").get("studies");
        assertEquals(2, result.size());
        assertEquals(original, invalid);
        assertEquals("First", result.get(0).get("title").asText());
        assertTrue(result.get(0).get("tags").isArray());
        assertEquals(Json.newArray(), result.get(0).get("testedWithJatosVersions"));
        assertFalse(result.get(1).get("compatible").asBoolean());
    }

    @Test
    public void rejectsBrokenCatalogButAllowsEmptyCatalog() {
        var feed = Json.newObject().put("schemaVersion", 2);
        assertThrows(IllegalArgumentException.class, () -> StudyCatalogService.validate(feed, "3.12.0"));
        feed.putArray("studies").addNull();
        assertThrows(IllegalArgumentException.class, () -> StudyCatalogService.validate(feed, "3.12.0"));
        feed.putArray("studies");
        assertTrue(StudyCatalogService.validate(feed, "3.12.0").get("studies").isEmpty());
    }
}
