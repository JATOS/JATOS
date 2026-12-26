package controllers.gui;

import general.common.Common;
import general.common.JpaTransactions;
import models.common.Study;
import models.common.User;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.transport.Transport;
import org.eclipse.jgit.transport.URIish;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import play.inject.guice.GuiceApplicationBuilder;
import play.libs.Json;
import play.mvc.Http;
import play.test.Helpers;
import services.gui.catalog.CatalogDownload;
import services.gui.catalog.StudyCatalogService;
import services.gui.importexport.GitCredentialsResolver.ResolvedCredentials;
import services.gui.importexport.GitStudyRepositoryIO;
import services.gui.importexport.StudyImportService;
import testutils.JatosTest;
import utils.common.IOUtils;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static play.inject.Bindings.bind;
import static play.test.Helpers.*;

public class StudyCatalogTest extends JatosTest {

    private static final String CATALOG = "/jatos/studyCatalog";
    private static final String FEED = "https://example.org/studies.json";
    private static final String ARCHIVE = "https://example.org/template.jzip";
    private String catalogRef = "v1";
    private int feeds;
    private int archives;
    private boolean initiallyEmpty;
    private CatalogDownload downloader;
    private String csrf;
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();
    private Path repository;
    private Path stagedDirectory;

    private final GitStudyRepositoryIO gitIO = new GitStudyRepositoryIO() {
        @Override
        public FetchedStudy stage(String url, String ref, ResolvedCredentials credentials) throws IOException {
            assertEquals("anonymous", credentials.source());
            assertEquals("https://github.com/example/study.git", url);
            var fetched = super.stage(url, ref, credentials);
            stagedDirectory = fetched.content().getDirectory();
            return fetched;
        }

        @Override
        protected Transport openTransport(Repository local, String url) throws IOException {
            try {
                return Transport.open(local, new URIish(repository.toUri().toString()));
            } catch (java.net.URISyntaxException e) {
                throw new IOException(e);
            }
        }
    };

    @Override
    @Before
    public void startApp() {
        downloader = mock(CatalogDownload.class);
        try {
            doAnswer(call -> {
                OutputStream out = call.getArgument(1);
                String url = call.getArgument(0);
                if (url.equals(FEED)) {
                    feeds++;
                    if (initiallyEmpty && feeds == 1) {
                        out.write("{\"schemaVersion\":2,\"studies\":[]}".getBytes());
                        return null;
                    }
                    if (feeds > (initiallyEmpty ? 2 : 1)) throw new IOException("offline");
                    out.write("""
                            {"schemaVersion":2,"studies":[{"id":"template","title":"Template","tags":[],"badges":[],
                            "screenshot":{"url":"https://example.org/study.png"},
                            "description":"A study","testedWithJatosVersions":["99.0.0","99.1.0"],
                            "distribution":{"type":"archive","url":"https://example.org/template.jzip"}},
                            {"id":"git","title":"Git","description":"Example","distribution":{"type":"git",
                            "url":"https://github.com/example/study.git","ref":"%s","anonymous":false}},
                            {"id":"blocked","title":"Blocked","description":"Example","gitOriginAllowed":true,
                            "distribution":{"type":"git","url":"https://example.org/study.git"}},
                            {"id":"latest","title":"Latest","description":"Example",
                            "distribution":{"type":"git","url":"https://github.com/example/study.git"}}]}
                            """.formatted(catalogRef).getBytes());
                } else {
                    assertEquals(ARCHIVE, url);
                    archives++;
                    Files.copy(Path.of("test/resources/potato_compass.jzip"), out);
                }
                return null;
            }).when(downloader).download(anyString(), any(), anyLong());
        } catch (IOException e) {
            throw new AssertionError(e);
        }
        application = new GuiceApplicationBuilder().configure("jatos.studyCatalog.feedUrl", FEED)
                .configure("jatos.studyCatalog.maxFeedSize", "1 MiB")
                .overrides(bind(GitStudyRepositoryIO.class).toInstance(gitIO))
                .overrides(bind(CatalogDownload.class).toInstance(downloader)).build();
        Helpers.start(application);
        jpaApi = application.injector().instanceOf(JpaTransactions.class);
        admin = getAdmin();
        csrf = application.injector().instanceOf(play.filters.csrf.CSRF.TokenProvider.class).generateToken();
    }

    private Http.RequestBuilder request(User user, String method, String path) {
        return fakeRequest(method, path).header("Cookie", "PLAY_SESSION=test-session")
                .cookie(Http.Cookie.builder("PLAY_SESSION", "test-session").build())
                .session("username", user.getUsername()).session("csrfToken", csrf)
                .session("sessionVersion", String.valueOf(user.getSessionVersion()))
                .session("signinTime", String.valueOf(System.currentTimeMillis()))
                .session("lastActivityTime", String.valueOf(System.currentTimeMillis()));
    }

    private long importCopy(User user) {
        var response = route(application, request(user, POST, CATALOG + "/template").header("Csrf-Token", csrf));
        assertEquals(contentAsString(response), OK, response.status());
        return Json.parse(contentAsString(response)).get("id").asLong();
    }

    @Test
    public void reportsMissingTagAndInvalidGitLayoutWithoutExposingFilenames() throws Exception {
        repository = temporary.newFolder("repo").toPath();
        try (Git git = Git.init().setDirectory(repository.toFile()).setInitialBranch("main").call()) {
            Files.writeString(repository.resolve("private-name.jas"), "{}");
            Files.writeString(repository.resolve("study.jas"), "{}");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("First").setAuthor("Test", "test@example.org").setCommitter("Test", "test@example.org").call();
        }
        var missing = route(application, request(admin, POST, CATALOG + "/git").header("Csrf-Token", csrf));
        assertEquals(BAD_REQUEST, missing.status());
        assertTrue(Json.parse(contentAsString(missing)).get("catalogError").asText().contains("branch or tag"));
        var response = route(application, request(admin, POST, CATALOG + "/latest").header("Csrf-Token", csrf));
        assertEquals(BAD_REQUEST, response.status());
        assertEquals("The Git source contains more than one .jas file.",
                Json.parse(contentAsString(response)).get("catalogError").asText());
    }

    @Test
    public void importsPinnedCommitEvenAfterDefaultBranchMoves() throws Exception {
        repository = temporary.newFolder("repo").toPath();
        try (Git git = Git.init().setDirectory(repository.toFile()).setInitialBranch("main").call()) {
            String uuid = java.util.UUID.randomUUID().toString();
            Files.writeString(repository.resolve("study.jas"), Json.newObject().put("version", "3")
                    .set("data", Json.newObject().put("uuid", uuid).put("title", "Reviewed").put("dirName", uuid)).toString());
            Path asset = Files.createDirectory(repository.resolve("assets")).resolve("index.html");
            Files.writeString(asset, "reviewed");
            git.add().addFilepattern(".").call();
            catalogRef = git.commit().setMessage("First").setAuthor("Test", "test@example.org")
                    .setCommitter("Test", "test@example.org").call().name();
            Files.writeString(asset, "changed");
            git.commit().setAll(true).setMessage("Next").setAuthor("Test", "test@example.org")
                    .setCommitter("Test", "test@example.org").call();
        }
        var response = route(application, request(admin, POST, CATALOG + "/git").header("Csrf-Token", csrf));
        assertEquals(contentAsString(response), OK, response.status());
        long id = Json.parse(contentAsString(response)).get("id").asLong();
        String directory = jpaApi.forReadOnly(em -> {
            Study study = em.find(Study.class, id);
            assertFalse(study.getConfiguration().has("connections"));
            return study.getDirName();
        });
        assertEquals("reviewed", Files.readString(Path.of(Common.getStudyAssetsRootPath(), directory, "index.html")));
        assertFalse(Files.exists(stagedDirectory));
    }

    @Test
    public void importsPublicGitTagAsDisconnectedCloneAndRejectsBlockedOrigin() throws Exception {
        var listing = Json.parse(contentAsString(route(application, request(admin, GET, CATALOG))));
        assertTrue(listing.at("/studies/1/gitOriginAllowed").asBoolean());
        assertFalse(listing.at("/studies/2/gitOriginAllowed").asBoolean(true));
        var blocked = route(application, request(admin, POST, CATALOG + "/blocked").header("Csrf-Token", csrf));
        assertEquals(BAD_REQUEST, blocked.status());
        assertNull(stagedDirectory);

        repository = temporary.newFolder("repo").toPath();
        String uuid = java.util.UUID.randomUUID().toString();
        try (Git git = Git.init().setDirectory(repository.toFile()).setInitialBranch("main").call()) {
            Files.writeString(repository.resolve("study.jas"), Json.newObject().put("version", "3")
                    .set("data", Json.newObject().put("uuid", uuid).put("title", "Tagged study").put("dirName", uuid)).toString());
            Path asset = Files.createDirectory(repository.resolve("assets")).resolve("index.html");
            Files.writeString(asset, "tagged");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("First").setAuthor("Test", "test@example.org").setCommitter("Test", "test@example.org").call();
            git.tag().setName("v1").setAnnotated(false).call();
            Files.writeString(asset, "latest");
            Files.delete(repository.resolve("study.jas"));
            git.commit().setAll(true).setMessage("Next").setAuthor("Test", "test@example.org").setCommitter("Test", "test@example.org").call();
        }

        var response = route(application, request(admin, POST, CATALOG + "/git").header("Csrf-Token", csrf));
        assertEquals(contentAsString(response), OK, response.status());
        long id = Json.parse(contentAsString(response)).get("id").asLong();
        String directory = jpaApi.forReadOnly(em -> {
            Study study = em.find(Study.class, id);
            assertNotEquals(uuid, study.getUuid());
            assertEquals("Tagged study", study.getTitle());
            assertEquals("Tagged_study_" + study.getUuid().substring(0, 8), study.getDirName());
            assertFalse(study.getConfiguration().has("connections"));
            assertEquals(admin.getUsername(), study.getOwner().getUsername());
            return study.getDirName();
        });
        assertEquals("tagged", Files.readString(Path.of(Common.getStudyAssetsRootPath(), directory, "index.html")));
        assertFalse(Files.exists(stagedDirectory));
        assertEquals(0, archives);

        // The default branch now has assets only. Don't create an empty study from it.
        stagedDirectory = null;
        var latest = route(application, request(admin, POST, CATALOG + "/latest").header("Csrf-Token", csrf));
        assertEquals(BAD_REQUEST, latest.status());
        assertTrue(Json.parse(contentAsString(latest)).get("catalogError").asText().contains(".jas"));
        assertFalse(Files.exists(stagedDirectory));
    }

    @Test
    public void catalogErrorsDoNotExposeServerDetails() throws IOException {
        doThrow(new IOException("internal.example.org:8443")).doAnswer(call -> {
            OutputStream out = call.getArgument(1);
            out.write("invalid feed".getBytes());
            return null;
        }).when(downloader).download(eq(FEED), any(), anyLong());
        var offline = route(application, request(admin, GET, CATALOG));
        assertEquals(503, offline.status());
        assertEquals("Could not load the study catalog. Try refreshing it later.",
                Json.parse(contentAsString(offline)).get("catalogError").asText());
        assertEquals(503, route(application, request(admin, GET, CATALOG)).status());
        verify(downloader, times(1)).download(eq(FEED), any(), anyLong());
        var invalid = route(application, request(admin, GET, CATALOG + "?refresh=true"));
        assertEquals("The study catalog format is invalid or unsupported.",
                Json.parse(contentAsString(invalid)).get("catalogError").asText());
    }

    @Test
    public void importErrorsDoNotExposeServerDetails() throws IOException {
        doThrow(new IllegalStateException("/private/path")).doNothing()
                .when(downloader).download(eq(ARCHIVE), any(), anyLong());
        for (String message : new String[]{"Could not import this study.",
                "The downloaded file is not a valid JATOS study archive."}) {
            var result = route(application, request(admin, POST, CATALOG + "/template").header("Csrf-Token", csrf));
            assertEquals(BAD_REQUEST, result.status());
            assertEquals(message, Json.parse(contentAsString(result)).get("catalogError").asText());
        }
    }

    @Test
    public void failedRefreshDelaysAutomaticRetriesButAllowsManualRefresh() {
        assertEquals(OK, route(application, request(admin, GET, CATALOG)).status());
        for (String query : new String[]{"?refresh=true", ""}) {
            var response = route(application, request(admin, GET, CATALOG + query));
            var feed = Json.parse(contentAsString(response));
            assertTrue(feed.get("stale").asBoolean());
            assertEquals("template", feed.at("/studies/0/id").asText());
        }
        assertEquals(BAD_REQUEST, route(application, request(admin, POST, CATALOG + "/missing")
                .header("Csrf-Token", csrf)).status());
        assertEquals(2, feeds);
        assertEquals(OK, route(application, request(admin, GET, CATALOG + "?refresh=true")).status());
        assertEquals(3, feeds);
    }

    @Test
    public void cleanupFailureDoesNotMaskSuccessfulImport() throws IOException {
        var imports = mock(StudyImportService.class);
        var study = new Study();
        when(imports.importAsClone(any())).thenReturn(study);
        var service = new StudyCatalogService(downloader, imports, gitIO, application.injector().instanceOf(IOUtils.class));
        try (var files = mockStatic(IOUtils.class, CALLS_REAL_METHODS)) {
            files.when(() -> IOUtils.deleteRecursivelyIfExists(argThat(path ->
                    path.getFileName().toString().startsWith("study-catalog-")))).thenAnswer(call -> {
                call.callRealMethod();
                throw new IOException("Simulated cleanup failure");
            });
            assertSame(study, service.importStudy("template"));
            files.verify(() -> IOUtils.deleteRecursivelyIfExists(argThat(path ->
                    path.getFileName().toString().startsWith("study-catalog-"))));
        }
    }

    @Test
    public void importRefreshesOnceForNewStudy() throws IOException {
        initiallyEmpty = true;
        assertEquals(OK, route(application, request(admin, GET, CATALOG)).status());
        assertEquals(1, feeds);
        verify(downloader).download(eq(FEED), any(), eq(1024L * 1024));
        importCopy(admin);
        assertEquals(2, feeds);
        assertEquals(1, archives);
    }

    @Test
    public void independentCopiesAndOfflineBrowsing() throws IOException {
        assertEquals(0, feeds);
        var viewer = createUser("catalog-viewer");
        jpaApi.withTransaction(em -> {em.find(User.class, viewer.getUsername()).updateRoles(User.Role.VIEWER);});
        assertEquals(FORBIDDEN, route(application, request(viewer, GET, CATALOG)).status());
        assertEquals(FORBIDDEN, route(application, request(admin, POST, CATALOG + "/template")
                .header("Content-Type", "application/x-www-form-urlencoded")).status());
        assertEquals(0, feeds);
        var listing = route(application, request(admin, GET, CATALOG));
        assertEquals(contentAsString(listing), OK, listing.status());
        assertEquals("https://example.org/study.png", Json.parse(contentAsString(listing))
                .at("/studies/0/screenshot/url").asText());
        assertEquals(0, archives);
        var missing = route(application, request(admin, POST, CATALOG + "/missing").header("Csrf-Token", csrf));
        assertEquals(BAD_REQUEST, missing.status());
        assertEquals("This study is no longer available in the catalog.",
                Json.parse(contentAsString(missing)).get("catalogError").asText());
        assertEquals(0, archives);
        long first = importCopy(admin);
        User other = createUser("catalog-user");
        long second = importCopy(other);
        assertEquals(2, feeds);
        assertEquals(2, archives);
        jpaApi.withTransaction(em -> {
            Study a = em.find(Study.class, first);
            Study b = em.find(Study.class, second);
            assertNotEquals(a.getUuid(), b.getUuid());
            assertNotEquals(a.getComponentList().getFirst().getUuid(), b.getComponentList().getFirst().getUuid());
            assertNotEquals(a.getBatchList().getFirst().getUuid(), b.getBatchList().getFirst().getUuid());
            assertEquals(other.getUsername(), b.getOwner().getUsername());
            assertEquals(1, b.getUserList().size());
            assertEquals("Potato Compass", a.getTitle());
            assertEquals("potatoCompass_" + a.getUuid().substring(0, 8), a.getDirName());
            assertEquals("potatoCompass_" + b.getUuid().substring(0, 8), b.getDirName());
            for (Study study : new Study[]{a, b}) {
                assertTrue(Files.exists(Path.of(Common.getStudyAssetsRootPath(), study.getDirName(),
                        study.getComponentList().getFirst().getHtmlFilePath())));
            }
        });
        var offline = route(application, request(admin, GET, CATALOG + "?refresh=true"));
        assertTrue(Json.parse(contentAsString(offline)).get("stale").asBoolean());
        try (var files = Files.list(IOUtils.tmpDir())) {
            assertFalse(files.anyMatch(path -> path.getFileName().toString().startsWith("study-catalog-")));
        }
    }
}
