package controllers.gui;

import general.common.Common;
import general.common.JpaTransactions;
import models.common.Study;
import models.common.User;
import org.junit.Before;
import org.junit.Test;
import play.inject.guice.GuiceApplicationBuilder;
import play.libs.Json;
import play.mvc.Http;
import play.test.Helpers;
import services.gui.catalog.CatalogDownload;
import services.gui.catalog.StudyCatalogService;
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
    private int feeds;
    private int archives;
    private boolean initiallyEmpty;
    private CatalogDownload downloader;
    private String csrf;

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
                            "screenshot":{"url":"https://example.org/study.png","alt":"Study preview"},
                            "description":"A study","testedWithJatosVersion":"99.0.0",
                            "distribution":{"type":"archive","url":"https://example.org/template.jzip"}}]}
                            """.getBytes());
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
        application = new GuiceApplicationBuilder().configure("jatos.studyCatalog.url", FEED)
                .configure("jatos.studyCatalog.maxFeedSize", "1 MiB")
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
        var service = new StudyCatalogService(downloader, imports, application.injector().instanceOf(IOUtils.class));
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
            assertNotEquals(a.getDirName(), b.getDirName());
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
