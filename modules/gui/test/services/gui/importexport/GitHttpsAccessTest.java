package services.gui.importexport;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import exceptions.common.BadRequestException;
import general.common.Common;
import http.common.HttpUtils;
import models.common.User;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.transport.*;
import org.eclipse.jgit.transport.http.HttpConnection;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import utils.common.GitCredentialsEncryption;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;

public class GitHttpsAccessTest {

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();
    private HttpsServer server;
    private volatile boolean legacy;
    private Git git;
    private Path tmp;
    private String url;
    private TrustManager[] trust;
    private final AtomicInteger authenticated = new AtomicInteger();
    private final AtomicInteger requests = new AtomicInteger();
    private volatile boolean redirect;
    private volatile boolean slow;

    @Before
    public void setup() throws Exception {
        tmp = temporary.newFolder("tmp").toPath();
        Path keys = temporary.getRoot().toPath().resolve("https.p12");
        Process generator = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "test", "-keyalg", "RSA", "-keysize", "2048", "-validity", "1",
                "-dname", "CN=localhost", "-ext", "SAN=dns:localhost", "-storetype", "PKCS12",
                "-keystore", keys.toString(), "-storepass", "changeit", "-keypass", "changeit", "-noprompt")
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        assertEquals(0, generator.waitFor());
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(keys)) {store.load(input, "changeit".toCharArray());}
        KeyManagerFactory managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(store, "changeit".toCharArray());
        TrustManagerFactory trusts = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trusts.init(store);
        trust = trusts.getTrustManagers();
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(managers.getKeyManagers(), trust, null);
        Path working = temporary.newFolder("repository").toPath();
        git = Git.init().setDirectory(working.toFile()).setInitialBranch("main").call();
        Files.createDirectory(working.resolve("assets"));
        Files.writeString(working.resolve("assets/index.html"), "HTTPS study");
        git.add().addFilepattern(".").call();
        var commit = git.commit().setMessage("Initial").setAuthor("Test", "test@example.org").setCommitter("Test", "test@example.org").call();
        Path repository = git.getRepository().getDirectory().toPath();
        Files.createDirectories(repository.resolve("info"));
        Files.writeString(repository.resolve("info/refs"), commit.name() + "\trefs/heads/main\n");
        server = HttpsServer.create(new InetSocketAddress("localhost", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(ssl));
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            try (exchange) {
                if (redirect) {
                    exchange.getResponseHeaders().set("Location", "http://localhost:" + server.getAddress().getPort() + "/elsewhere");
                    exchange.sendResponseHeaders(302, -1);
                    return;
                }
                if (slow) {
                    try {Thread.sleep(2200);} catch (InterruptedException e) {Thread.currentThread().interrupt();}
                }
                String expected = "Basic " + Base64.getEncoder().encodeToString("user:token".getBytes(StandardCharsets.UTF_8));
                if (!expected.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    exchange.getResponseHeaders().set("WWW-Authenticate", "Basic realm=git");
                    exchange.sendResponseHeaders(401, -1);
                    return;
                }
                authenticated.incrementAndGet();
                String path = exchange.getRequestURI().getPath();
                if (!path.startsWith("/repo.git/")) {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
                var output = new ByteArrayOutputStream();
                try (UploadPack pack = new UploadPack(git.getRepository())) {
                    pack.setBiDirectionalPipe(false);
                    if (legacy) {
                        output.write(Files.readAllBytes(repository.resolve("info/refs")));
                    } else if (path.endsWith("/info/refs")) {
                        exchange.getResponseHeaders().set("Content-Type", "application/x-git-upload-pack-advertisement");
                        var lines = new PacketLineOut(output);
                        lines.writeString("# service=git-upload-pack\n");
                        lines.end();
                        pack.sendAdvertisedRefs(new RefAdvertiser.PacketLineOutRefAdvertiser(lines));
                    } else {
                        exchange.getResponseHeaders().set("Content-Type", "application/x-git-upload-pack-result");
                        var input = exchange.getRequestBody();
                        if ("gzip".equals(exchange.getRequestHeaders().getFirst("Content-Encoding")))
                            input = new java.util.zip.GZIPInputStream(input);
                        pack.upload(input, output, null);
                    }
                }
                byte[] bytes = output.toByteArray();
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        url = "https://localhost:" + server.getAddress().getPort() + "/repo.git";
    }

    @After
    public void stop() {
        if (server != null) server.stop(0);
        if (git != null) git.close();
    }

    private GitCredentialsResolver.ResolvedCredentials credentials(String secret) {
        var props = play.libs.Json.newObject().put("url", url);
        props.putObject("credentials").put("username", "user").put("secret", secret);
        return new GitCredentialsResolver(mock(GitCredentialsEncryption.class)).forStudyCreation(props, new User("user", "User", "u@example.org"));
    }

    @SuppressWarnings("ResultOfMethodCallIgnored")
    private org.mockito.MockedStatic<Common> configuration(int timeout) {
        var common = mockStatic(Common.class);
        common.when(Common::getStudyArchiveMaxPropertiesSize).thenReturn(1000000L);
        common.when(Common::getStudyArchiveMaxEntries).thenReturn(50000);
        common.when(Common::getStudyArchiveMaxSize).thenReturn(2000000000L);
        common.when(Common::getTmpPath).thenReturn(tmp.toString());
        common.when(Common::getStudyConnectionsGitTimeout).thenReturn(java.time.Duration.ofSeconds(timeout));
        common.when(Common::getStudyConnectionsGitMaxDownloadSize).thenReturn(1000000L);
        common.when(Common::getStudyConnectionsGitMaxObjectSize).thenReturn(1000000L);
        return common;
    }

    private GitStudyRepositoryIO trustedIO() {
        return new GitStudyRepositoryIO() {
            @Override
            protected Transport openTransport(Repository repository, String url) throws IOException {
                TransportHttp http = (TransportHttp) super.openTransport(repository, url);
                assertEquals("false", repository.getConfig().getString("http", null, "followRedirects"));
                assertTrue(repository.getConfig().getBoolean("http", null, "sslVerify", false));
                http.setHttpConnectionFactory(new OriginConnectionFactory(HttpUtils.getGitOriginFromRepositoryUrl(url)) {
                    @Override
                    public HttpConnection create(URL url, Proxy proxy) throws IOException {
                        HttpConnection connection = super.create(url, proxy);
                        try {
                            connection.configure(null, trust, null);
                            return connection;
                        } catch (java.security.GeneralSecurityException e) {throw new IOException(e);}
                    }
                });
                return http;
            }
        };
    }

    private void noStaging() throws IOException {
        try (var files = Files.list(tmp)) {assertEquals(0, files.count());}
    }

    @SuppressWarnings("ResultOfMethodCallIgnored")
    @Test
    public void checksOriginIncludingPortBeforeFetchAndPushPreparation() throws Exception {
        try (var common = configuration(15); var access = credentials("token")) {
            common.when(Common::getStudyConnectionsGitAllowedOrigins).thenReturn(List.of("https://localhost"));
            assertThrows(GitStudyRepositoryIO.GitStudyException.class, () -> trustedIO().stage(url, "main", access));
            assertThrows(GitStudyRepositoryIO.GitStudyException.class, () -> trustedIO().preparePush(url, "main", access));
            assertEquals(0, requests.get());
            noStaging();

            common.when(Common::getStudyConnectionsGitAllowedOrigins).thenReturn(List.of(HttpUtils.getGitOriginFromRepositoryUrl(url)));
            try (var fetched = trustedIO().stage(url, "main", access)) {
                assertTrue(fetched.content().getAssets().isPresent());
            }
            noStaging();
        }
    }

    @Test
    public void fetchesPrivateHttpsRepositoryAndRejectsWrongCredentials() throws Exception {
        try (var ignored = configuration(15); var access = credentials("token")) {
            try (var fetched = trustedIO().stage(url, "", access)) {
                assertEquals("HTTPS study", Files.readString(fetched.content().getAssets().orElseThrow().resolve("index.html")));
            }
            assertTrue(authenticated.get() > 0);
            noStaging();
        }
        authenticated.set(0);
        try (var ignored = configuration(15); var access = credentials("wrong-private-secret")) {
            var error = assertThrows(BadRequestException.class, () -> trustedIO().stage(url, "main", access));
            assertEquals(0, authenticated.get());
            assertFalse(error.getMessage().contains("wrong-private-secret"));
            noStaging();
        }
    }

    @Test
    public void rejectsRedirectsAndUntrustedCertificatesAndTimesOut() throws Exception {
        try (var ignored = configuration(15); var access = credentials("token")) {
            assertThrows(BadRequestException.class, () -> new GitStudyRepositoryIO().stage(url, "main", access));
            noStaging();
            redirect = true;
            requests.set(0);
            assertThrows(BadRequestException.class, () -> trustedIO().stage(url, "main", access));
            assertEquals(1, requests.get());
            noStaging();
        }
        redirect = false;
        slow = true;
        try (var ignored = configuration(1); var access = credentials("token")) {
            var error = assertThrows(BadRequestException.class, () -> trustedIO().stage(url, "main", access));
            assertTrue(error.getMessage(), error.getMessage().contains("timed out"));
            noStaging();
        }
    }

    @SuppressWarnings("ResultOfMethodCallIgnored")
    @Test
    public void countsResponseBodiesTogetherAndAcceptsExactLimit() throws Exception {
        try (var common = configuration(15)) {
            common.when(Common::getStudyConnectionsGitMaxDownloadSize).thenReturn(5L);
            var factory = new GitStudyRepositoryIO.OriginConnectionFactory("https://localhost");
            assertEquals(3, factory.limit(new ByteArrayInputStream(new byte[3])).readAllBytes().length);
            var second = factory.limit(new ByteArrayInputStream(new byte[2]));
            assertEquals(0, second.read());
            assertEquals(1, second.readAllBytes().length);
            assertThrows(IOException.class, () -> factory.limit(new ByteArrayInputStream(new byte[1])).read());
        }
    }

    @SuppressWarnings("ResultOfMethodCallIgnored")
    @Test
    public void rejectsOversizedDownloadsAndObjectsAndCleansUp() throws Exception {
        try (var common = configuration(15); var access = credentials("token")) {
            common.when(Common::getStudyConnectionsGitMaxDownloadSize).thenReturn(32L);
            var download = assertThrows(BadRequestException.class, () -> trustedIO().stage(url, "main", access));
            assertTrue(download.getMessage(), download.getMessage().contains("download exceeds"));
            noStaging();
            common.when(Common::getStudyConnectionsGitMaxDownloadSize).thenReturn(1000000L);
            common.when(Common::getStudyConnectionsGitMaxObjectSize).thenReturn(10L);
            var object = assertThrows(BadRequestException.class, () -> trustedIO().preparePush(url, "main", access));
            assertTrue(object.getMessage(), object.getMessage().contains("object exceeds"));
            noStaging();
        }
    }

    @Test
    public void rejectsLooseObjectFetches() throws Exception {
        try (var ignored = configuration(15); var access = credentials("token")) {
            legacy = true;
            var error = assertThrows(BadRequestException.class, () -> trustedIO().stage(url, "main", access));
            assertTrue(error.getMessage(), error.getMessage().contains("Smart HTTP"));
            noStaging();
        }
    }

    @Test
    public void secondaryRequestsCannotSendHeadersToAnotherOrigin() {
        var factory = new GitStudyRepositoryIO.OriginConnectionFactory("https://example.org");
        assertThrows(IOException.class, () -> factory.create(URI.create("https://other.example.org/objects/info/alternates").toURL()));
        assertThrows(IOException.class, () -> factory.create(URI.create("https://example.org:8443/objects/abc").toURL()));
        assertThrows(IOException.class, () -> factory.create(URI.create("http://example.org/objects/abc").toURL()));
    }
}
