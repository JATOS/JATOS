package services.gui;

import configuration.common.StudyConnectionsAccessor;
import general.common.Common;
import general.common.JpaTransactions;
import http.common.Http.Context;
import models.common.Study;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.transport.Transport;
import org.eclipse.jgit.transport.URIish;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import play.inject.guice.GuiceApplicationBuilder;
import play.libs.Json;
import play.test.Helpers;
import services.gui.importexport.GitStudyRepositoryIO;
import testutils.JatosTest;
import utils.common.IOUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static auth.gui.AuthAction.SIGNEDIN_USER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assert.*;
import static play.inject.Bindings.bind;

public class GitStudyCreationIntegrationTest extends JatosTest {

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();
    private Git git;
    private Path repository;
    private String uuid;
    private String commit;
    private int fetches;

    @Override
    @Before
    public void startApp() {
        try {
            repository = temporary.newFolder("repo").toPath();
            git = Git.init().setDirectory(repository.toFile()).setInitialBranch("main").call();
        } catch (Exception e) {throw new RuntimeException(e);}
        var io = new GitStudyRepositoryIO() {
            @Override
            protected Transport openTransport(Repository local, String url) throws IOException {
                fetches++;
                try {return Transport.open(local, new URIish(repository.toUri().toString()));} catch (
                        java.net.URISyntaxException e) {throw new IOException(e);}
            }
        };
        application = new GuiceApplicationBuilder().overrides(bind(GitStudyRepositoryIO.class).toInstance(io)).build();
        Helpers.start(application);
        jpaApi = application.injector().instanceOf(JpaTransactions.class);
        admin = getAdmin();
        apiToken = createApiToken(admin);
        Context.setCurrent(new Context(Helpers.fakeRequest().build()));
        Context.current().args().put(SIGNEDIN_USER, admin);
    }

    @Before
    public void content() throws Exception {
        uuid = UUID.randomUUID().toString();
        Files.writeString(repository.resolve("study.jas"), Json.newObject().put("version", "3")
                .set("data", Json.newObject().put("uuid", uuid).put("title", "Git study").put("dirName", "git-study")).toString());
        Files.createDirectory(repository.resolve("assets"));
        Files.writeString(repository.resolve("assets/index.html"), "Git content");
        Files.writeString(repository.resolve("README.md"), "ignored");
        commit();
    }

    private void commit() throws Exception {
        git.add().addFilepattern(".").call();
        git.add().addFilepattern(".").setUpdate(true).call();
        commit = git.commit().setMessage("Test snapshot").setAuthor("Test", "test@example.org").setCommitter("Test", "test@example.org").call().name();
    }

    @After
    public void closeRepository() {
        if (git != null) git.close();
    }

    private com.fasterxml.jackson.databind.node.ObjectNode request() {
        return Json.newObject().set("connection", Json.newObject().set("git", Json.newObject()
                .put("url", "https://example.org/repo.git").put("ref", "main")));
    }

    private void noStaging() throws Exception {
        try (var paths = Files.list(IOUtils.tmpDir())) {
            assertFalse(paths.anyMatch(p -> p.getFileName().toString().startsWith("study-git-")));
        }
    }

    private long createGitStudy() {
        var response = api("/jatos/api/v1/studies").post(request());
        assertEquals(response.getBody(), 201, response.getStatus());
        return response.asJson().path("data").path("id").asLong();
    }

    @Test
    public void occupiedUuidDirectoryUsesTitleAndExtendsPrefix() throws Exception {
        Path jas = repository.resolve("study.jas");
        Files.writeString(jas, Files.readString(jas).replace("git-study", uuid));
        commit();
        Files.createDirectory(IOUtils.generateStudyAssetsPath(uuid));
        Files.createDirectory(IOUtils.generateStudyAssetsPath("Git_study_" + uuid.substring(0, 8)));
        Path imported = assets(createGitStudy());
        assertEquals("Git_study_" + uuid.replace("-", "").substring(0, 9), imported.getFileName().toString());
        assertEquals("Git content", Files.readString(imported.resolve("index.html")));
    }

    @Test
    public void assetsCollisionUsesSourceUuidPrefix() throws Exception {
        Path original = Files.createDirectory(IOUtils.generateStudyAssetsPath("git-study"));
        Path imported = assets(createGitStudy());
        assertEquals("git-study_" + uuid.substring(0, 8), imported.getFileName().toString());
        assertEquals("Git content", Files.readString(imported.resolve("index.html")));
        assertFalse(Files.exists(original.resolve("index.html")));
    }

    private String pullUrl(long id) {
        return "/jatos/api/v1/studies/" + id + "/connections/git/pull";
    }

    private Path assets(long id) throws IOException {
        String name = jpaApi.withTransaction(em -> {return em.find(Study.class, id).getDirName();});
        return application.injector().instanceOf(StudyAssetsDirectoryService.class).resolve(name);
    }

    private void properties(String sourceUuid, String title) throws Exception {
        Files.writeString(repository.resolve("study.jas"), Json.newObject().put("version", "3")
                .set("data", Json.newObject().put("uuid", sourceUuid).put("title", title).put("dirName", "changed-name")).toString());
    }

    private String pushUrl(long id) {
        return "/jatos/api/v1/studies/" + id + "/connections/git/push";
    }

    @Test
    public void memberPushesWithoutPreviewAndReportsCommitAndNoChanges() throws Exception {
        long id = createGitStudy();
        var member = createUser("push-member");
        jpaApi.withTransaction(em -> {
            em.find(Study.class, id).addUser(em.find(models.common.User.class, member.getUsername()));
            em.find(Study.class, id).setTitle("Exported title");
        });
        var preview = api("/jatos/api/v1/studies/" + uuid + "/connections/git/push").get();
        assertEquals(preview.getBody(), 200, preview.getStatus());
        assertEquals(commit, preview.asJson().path("data").path("commitId").asText());
        String token = createApiToken(member);
        var selection = Json.newObject().put("properties", true).put("assets", true);
        var response = api(pushUrl(id)).token(token).post(selection);
        assertEquals(response.getBody(), 200, response.getStatus());
        assertTrue(response.asJson().path("data").path("changed").asBoolean());
        String pushed = response.asJson().path("data").path("commitId").asText();
        assertEquals(pushed, git.getRepository().resolve("refs/heads/main").name());
        try (var walk = new org.eclipse.jgit.revwalk.RevWalk(git.getRepository())) {
            var revision = walk.parseCommit(org.eclipse.jgit.lib.ObjectId.fromString(pushed));
            try (var tree = org.eclipse.jgit.treewalk.TreeWalk.forPath(git.getRepository(), "study.jas", revision.getTree())) {
                String json = new String(git.getRepository().open(tree.getObjectId(0)).getBytes(), java.nio.charset.StandardCharsets.UTF_8);
                assertTrue(json.contains("Exported title"));
                assertFalse(json.contains("gitUrl"));
                assertFalse(json.contains("encryptedSecret"));
            }
        }
        response = api(pushUrl(id)).token(token).post(selection);
        assertEquals(response.getBody(), 200, response.getStatus());
        assertFalse(response.asJson().path("data").path("changed").asBoolean());
        assertEquals(pushed, response.asJson().path("data").path("commitId").asText());
        String log = Files.readString(Path.of(Common.getStudyLogsPath(), uuid + ".log"), java.nio.charset.StandardCharsets.ISO_8859_1);
        assertTrue(log.contains("Pushed properties and assets to Git at commit " + pushed));
        noStaging();
    }

    @Test
    public void pushChecksMembersLocksAndDestinationProperties() throws Exception {
        long id = createGitStudy();
        String outsider = createApiToken(createUser("push-outsider"));
        var selection = Json.newObject().put("assets", true);
        int before = fetches;
        assertEquals(403, api(pushUrl(id)).token(outsider).get().getStatus());
        assertEquals(403, api(pushUrl(id)).token(outsider).post(selection).getStatus());
        assertEquals(before, fetches);
        try (var held = application.injector().instanceOf(services.gui.importexport.StudyImportExportFileOperations.class).lock(id)) {
            assertTrue(held.lock().isValid());
            assertEquals(409, api(pushUrl(id)).post(selection).getStatus());
        }
        properties(UUID.randomUUID().toString(), "Different study");
        commit();
        assertEquals(400, api(pushUrl(id)).get().getStatus());
        assertEquals(400, api(pushUrl(id)).post(selection).getStatus());
        Files.writeString(repository.resolve("study.jas"), "invalid JSON");
        commit();
        assertEquals(400, api(pushUrl(id)).post(selection).getStatus());
        properties(uuid, "Correct study");
        Files.copy(repository.resolve("study.jas"), repository.resolve("other.jas"));
        commit();
        assertEquals(400, api(pushUrl(id)).post(selection).getStatus());
        assertEquals(commit, git.getRepository().resolve("refs/heads/main").name());
        noStaging();
    }

    @Test
    public void pushRejectsTagsLockedStudiesAndMissingSelections() throws Exception {
        long id = createGitStudy();
        git.tag().setName("release").setAnnotated(false).call();
        jpaApi.withTransaction(em -> {
            {
                var config = em.find(Study.class, id).getConfiguration();
                new StudyConnectionsAccessor(config).setGitRef("release");
                em.find(Study.class, id).setConfiguration(config);
            }
        });
        var selection = Json.newObject().put("properties", true);
        assertEquals(400, api(pushUrl(id)).get().getStatus());
        assertEquals(400, api(pushUrl(id)).post(selection).getStatus());
        assertEquals(200, api(pullUrl(id)).get().getStatus());
        jpaApi.withTransaction(em -> {
            {
                var config = em.find(Study.class, id).getConfiguration();
                new StudyConnectionsAccessor(config).setGitRef("main");
                em.find(Study.class, id).setConfiguration(config);
            }
            em.find(Study.class, id).setLocked(true);
        });
        assertEquals(403, api(pushUrl(id)).get().getStatus());
        assertEquals(403, api(pushUrl(id)).post(selection).getStatus());
        jpaApi.withTransaction(em -> {em.find(Study.class, id).setLocked(false);});
        assertEquals(400, api(pushUrl(id)).post(Json.newObject()).getStatus());
        assertEquals(commit, git.getRepository().resolve("refs/heads/main").name());
        noStaging();
    }

    @Test
    public void memberPullsWithoutPreviewAndPreservesLocalSettings() throws Exception {
        long id = createGitStudy();
        var member = createUser("git-member");
        jpaApi.withTransaction(em -> {
            em.find(Study.class, id).addUser(em.find(models.common.User.class, member.getUsername()));
        });
        Path assets = assets(id);
        Files.writeString(assets.resolve("obsolete.txt"), "remove me");
        properties(uuid, "Pulled title");
        Files.writeString(repository.resolve("assets/index.html"), "Updated Git content");
        commit();
        var response = api(pullUrl(id)).token(createApiToken(member))
                .post(Json.newObject().put("properties", true).put("assets", true));
        assertEquals(response.getBody(), 200, response.getStatus());
        assertTrue(response.asJson().path("data").path("message").asText().contains(commit));
        assertEquals("Updated Git content", Files.readString(assets.resolve("index.html")));
        assertFalse(Files.exists(assets.resolve("obsolete.txt")));
        jpaApi.withTransaction(em -> {
            Study study = em.find(Study.class, id);
            assertEquals("Pulled title", study.getTitle());
            assertEquals("git-study", study.getDirName());
            assertEquals(admin.getUsername(), study.getOwner().getUsername());
            assertTrue(study.getUserList().stream().anyMatch(user -> user.getUsername().equals(member.getUsername())));
            assertEquals("https://example.org/repo.git", new StudyConnectionsAccessor(study.getConfiguration()).getGitUrl());
        });
        String log = Files.readString(Path.of(Common.getStudyLogsPath(), uuid + ".log"), java.nio.charset.StandardCharsets.ISO_8859_1);
        assertTrue(log.contains("Pulled properties and assets from Git at commit " + commit));
        noStaging();
    }

    @Test
    public void pinnedCreationAndPullKeepTheRequestedCommitAndDisallowPush() throws Exception {
        String pin = commit;
        var body = request();
        body.withObject("/connection/git").put("ref", pin);
        var created = api("/jatos/api/v1/studies").post(body);
        assertEquals(created.getBody(), 201, created.getStatus());
        long id = created.asJson().at("/data/id").asLong();
        Files.writeString(repository.resolve("assets/index.html"), "newer");
        commit();
        Files.writeString(assets(id).resolve("index.html"), "local edit");
        var preview = api(pullUrl(id)).get().asJson().path("data");
        assertEquals(pin, preview.path("gitRef").asText());
        assertEquals(pin, preview.path("commitId").asText());
        var selection = Json.newObject().put("assets", true);
        assertEquals(200, api(pullUrl(id)).post(selection).getStatus());
        assertEquals("Git content", Files.readString(assets(id).resolve("index.html")));
        assertEquals(400, api(pushUrl(id)).get().getStatus());
        assertEquals(400, api(pushUrl(id)).post(selection).getStatus());
        noStaging();
    }

    @Test
    public void previewUsesUuidAndPullFetchesAgain() throws Exception {
        long id = createGitStudy();
        var response = api("/jatos/api/v1/studies/" + uuid + "/connections/git/pull").get();
        assertEquals(response.getBody(), 200, response.getStatus());
        var preview = response.asJson().path("data");
        assertEquals(commit, preview.path("commitId").asText());
        assertEquals("anonymous", preview.path("credentialSource").asText());
        assertTrue(preview.path("propertiesAvailable").asBoolean());
        assertTrue(preview.path("assetsAvailable").asBoolean());
        properties(uuid, "Changed after preview");
        commit();
        response = api(pullUrl(id)).post(Json.newObject().put("properties", true));
        assertEquals(response.getBody(), 200, response.getStatus());
        assertEquals("Changed after preview", jpaApi.withTransaction(em -> {
            return em.find(Study.class, id).getTitle();
        }));
        assertEquals("Git content", Files.readString(assets(id).resolve("index.html")));
        noStaging();
    }

    @Test
    public void rejectsMismatchedUuidEvenForAssetsOnlyAndMissingSelections() throws Exception {
        long id = createGitStudy();
        properties(UUID.randomUUID().toString(), "Wrong study");
        commit();
        assertEquals(400, api(pullUrl(id)).get().getStatus());
        assertEquals(400, api(pullUrl(id)).post(Json.newObject().put("assets", true)).getStatus());
        assertEquals("Git content", Files.readString(assets(id).resolve("index.html")));
        Files.delete(repository.resolve("study.jas"));
        commit();
        assertEquals(400, api(pullUrl(id)).post(Json.newObject().put("properties", true)).getStatus());
        assertEquals(200, api(pullUrl(id)).post(Json.newObject().put("assets", true)).getStatus());
        properties(uuid, "Properties only");
        Files.delete(repository.resolve("assets/index.html"));
        commit();
        assertEquals(400, api(pullUrl(id)).post(Json.newObject().put("properties", true).put("assets", true)).getStatus());
        assertEquals("Git study", jpaApi.withTransaction(em -> {return em.find(Study.class, id).getTitle();}));
        assertEquals("Git content", Files.readString(assets(id).resolve("index.html")));
        assertEquals(200, api(pullUrl(id)).post(Json.newObject().put("properties", true)).getStatus());
        assertEquals(400, api(pullUrl(id)).post(Json.newObject()).getStatus());
        noStaging();
    }

    @Test
    public void pullRejectsNonMembersWrongSourceAndConcurrentImportExport() throws Exception {
        long id = createGitStudy();
        var outsider = createUser("git-outsider");
        String token = createApiToken(outsider);
        int before = fetches;
        assertEquals(403, api(pullUrl(id)).token(token).get().getStatus());
        assertEquals(403, api(pullUrl(id)).token(token).post(Json.newObject().put("assets", true)).getStatus());
        assertEquals(before, fetches);
        var io = application.injector().instanceOf(services.gui.importexport.StudyImportExportFileOperations.class);
        try (var held = io.lock(id)) {
            assertTrue(held.lock().isValid());
            assertEquals(409, api(pullUrl(id)).post(Json.newObject().put("assets", true)).getStatus());
        }
        jpaApi.withTransaction(em -> {
            {
                var config = em.find(Study.class, id).getConfiguration();
                new StudyConnectionsAccessor(config).setGitUrl(null);
                em.find(Study.class, id).setConfiguration(config);
            }
        });
        assertEquals(400, api(pullUrl(id)).get().getStatus());
        assertEquals(400, api(pullUrl(id)).post(Json.newObject().put("assets", true)).getStatus());
        assertEquals(before, fetches);
        noStaging();
    }

    @Test
    public void memberUsesOwnersCredentialsAndSessionPullRequiresCsrf() throws Exception {
        long id = createGitStudy();
        application.injector().instanceOf(services.gui.importexport.GitCredentialsService.class)
                .saveGitCredentialsForUser("owner-git", "https://example.org", "owner-secret-marker");
        var member = createUser("credentials-member");
        jpaApi.withTransaction(em -> {
            em.find(Study.class, id).addUser(em.find(models.common.User.class, member.getUsername()));
        });
        var response = api(pullUrl(id)).token(createApiToken(member)).get();
        assertEquals(response.getBody(), 200, response.getStatus());
        assertEquals("owner", response.asJson().path("data").path("credentialSource").asText());
        assertFalse(response.getBody().contains("owner-secret-marker"));
        assertFalse(response.getBody().contains("owner-git"));
        String csrf = application.injector().instanceOf(play.filters.csrf.CSRF.TokenProvider.class).generateToken();
        var request = Helpers.fakeRequest("POST", pullUrl(id))
                .header("Cookie", "PLAY_SESSION=test-session")
                .cookie(play.mvc.Http.Cookie.builder("PLAY_SESSION", "test-session").build())
                .session("username", member.getUsername())
                .session("sessionVersion", String.valueOf(member.getSessionVersion()))
                .session("signinTime", String.valueOf(System.currentTimeMillis()))
                .session("lastActivityTime", String.valueOf(System.currentTimeMillis()))
                .session("csrfToken", csrf).bodyJson(Json.newObject().put("assets", true));
        assertEquals(403, Helpers.route(application, request).status());
        var result = Helpers.route(application, request.header("Csrf-Token", csrf));
        assertEquals(Helpers.contentAsString(result), 200, result.status());
        assertTrue(result.flash().get("success").orElseThrow().contains("Pulled assets from Git"));
        jpaApi.withTransaction(em -> {em.find(Study.class, id).setLocked(true);});
        assertEquals(403, api(pullUrl(id)).get().getStatus());
        assertEquals(403, api(pullUrl(id)).post(Json.newObject().put("assets", true)).getStatus());
        noStaging();
    }

    @Test
    public void failedPullRestoresPropertiesAndAssetsAndDoesNotLogSuccess() throws Exception {
        long id = createGitStudy();
        properties(uuid, "Must roll back");
        Files.writeString(repository.resolve("assets/index.html"), "Must roll back");
        commit();
        var injector = application.injector();
        var failingIO = new services.gui.importexport.StudyImportExportFileOperations(jpaApi, injector.instanceOf(StudyAssetsDirectoryService.class)) {
            @Override
            public void replaceAssets(Path source, String dirName) throws IOException {
                super.replaceAssets(source, dirName);
                throw new IOException("Failure after replacement");
            }
        };
        var gitService = new services.gui.importexport.GitStudyPullPush(jpaApi,
                injector.instanceOf(services.gui.importexport.GitCredentialsResolver.class),
                injector.instanceOf(GitStudyRepositoryIO.class),
                injector.instanceOf(services.gui.importexport.StudyImportService.class),
                injector.instanceOf(services.gui.importexport.StudyConnectionsService.class),
                injector.instanceOf(json.common.DomainJsonMapper.class),
                injector.instanceOf(general.common.StudyLogger.class),
                injector.instanceOf(daos.common.UserDao.class), failingIO, injector.instanceOf(StudyAssetsDirectoryService.class));
        var sync = new services.gui.importexport.StudyConnectionsImportExport(jpaApi,
                injector.instanceOf(daos.common.StudyDao.class), injector.instanceOf(daos.common.UserDao.class),
                injector.instanceOf(AuthorizationService.class), failingIO, injector.instanceOf(general.common.StudyLogger.class),
                injector.instanceOf(services.gui.importexport.LocalFolderStudyImportExport.class), gitService);
        var selection = new models.gui.StudyConnectionsImportExportProperties();
        selection.setProperties(true);
        selection.setAssets(true);
        assertThrows(exceptions.common.ImportExportException.class, () -> sync.pullFromGit(id, selection));
        assertEquals("Git study", jpaApi.withTransaction(em -> {return em.find(Study.class, id).getTitle();}));
        assertEquals("Git content", Files.readString(assets(id).resolve("index.html")));
        String log = Files.readString(Path.of(Common.getStudyLogsPath(), uuid + ".log"), java.nio.charset.StandardCharsets.ISO_8859_1);
        assertFalse(log.contains("Pulled "));
        noStaging();
        try (var paths = Files.list(Path.of(Common.getStudyAssetsRootPath()))) {
            assertFalse(paths.anyMatch(path -> path.getFileName().toString().startsWith(".study-import-export-")));
        }
    }

    @Test
    public void createsStudySavesSourceAndLogsCommitWithoutExportingSettings() throws Exception {
        var body = request();
        ((com.fasterxml.jackson.databind.node.ObjectNode) body.path("connection").path("git"))
                .set("credentials", Json.parse("{\"username\":\"study-user\",\"secret\":\"private-token-marker\"}"));
        var response = api("/jatos/api/v1/studies").post(body);
        assertEquals(response.getBody(), 201, response.getStatus());
        long id = response.asJson().path("data").path("id").asLong();
        assertFalse(response.getBody().contains("private-token-marker"));
        String dirName = jpaApi.withTransaction(em -> {
            Study study = em.find(Study.class, id);
            assertEquals(uuid, study.getUuid());
            assertEquals("Git study", study.getTitle());
            assertEquals(admin.getUsername(), study.getOwner().getUsername());
            var source = new StudyConnectionsAccessor(study.getConfiguration());
            assertNotNull(source.getGitUrl());
            assertEquals("https://example.org/repo.git", source.getGitUrl());
            assertEquals("main", source.getGitRef());
            assertNotNull(source.getGitCredentials());
            assertFalse(source.getGitCredentials().encryptedSecret().contains("private-token-marker"));
            return study.getDirName();
        });
        Path assets = application.injector().instanceOf(StudyAssetsDirectoryService.class).resolve(dirName);
        assertEquals("Git content", Files.readString(assets.resolve("index.html")));
        assertFalse(Files.exists(assets.resolve(".git")));
        assertFalse(Files.exists(assets.resolve("README.md")));
        String log = Files.readString(Path.of(Common.getStudyLogsPath(), uuid + ".log"), java.nio.charset.StandardCharsets.ISO_8859_1);
        assertTrue(log.contains(commit));
        assertTrue(log.contains("https://example.org/repo.git"));
        assertFalse(log.contains("private-token-marker"));
        assertEquals(409, api("/jatos/api/v1/studies").post(request()).getStatus());
        noStaging();
    }

    @Test
    public void supportsAssetsOnlyAndPropertiesOnly() throws Exception {
        Files.delete(repository.resolve("study.jas"));
        commit();
        var assetsOnly = api("/jatos/api/v1/studies").post(request());
        assertEquals(assetsOnly.getBody(), 201, assetsOnly.getStatus());
        assertTrue(assetsOnly.asJson().path("message").asText().contains("assets only"));
        Files.delete(repository.resolve("assets/index.html"));
        Files.writeString(repository.resolve("study.jas"), Json.newObject().put("version", "3")
                .set("data", Json.newObject().put("uuid", uuid).put("title", "Properties only")).toString());
        commit();
        var propsOnly = api("/jatos/api/v1/studies").post(request());
        assertEquals(propsOnly.getBody(), 201, propsOnly.getStatus());
        assertTrue(propsOnly.asJson().path("message").asText().contains("properties only"));
        assertEquals("Properties_only_" + uuid.substring(0, 8), propsOnly.asJson().at("/data/dirName").asText());
        noStaging();
    }

    @Test
    public void validatesBeforeFetchingAndCleansUpInvalidStudy() throws Exception {
        for (String url : new String[]{"file:///tmp/repo", "ssh://example.org/repo", "http://example.org/repo", "https://user:token@example.org/repo"}) {
            var body = request();
            ((com.fasterxml.jackson.databind.node.ObjectNode) body.path("connection").path("git")).put("url", url);
            assertEquals(400, api("/jatos/api/v1/studies").post(body).getStatus());
        }
        assertEquals(0, fetches);
        Files.writeString(repository.resolve("study.jas"), "invalid");
        commit();
        assertEquals(400, api("/jatos/api/v1/studies").post(request()).getStatus());
        jpaApi.withTransaction(em -> {
            assertEquals(Long.valueOf(0), em.createQuery("select count(s) from Study s", Long.class).getSingleResult());
        });
        noStaging();
    }

    @Test
    public void rejectsInvalidCreationFieldsBeforeFetching() {
        for (String field : new String[]{"removeCredentials", "unknownField"}) {
            var body = request();
            ((com.fasterxml.jackson.databind.node.ObjectNode) body.get("connection")).put(field, true);
            assertEquals(400, api("/jatos/api/v1/studies").post(body).getStatus());
        }
        var body = request();
        ((com.fasterxml.jackson.databind.node.ObjectNode) body.get("connection")).put("type", "NONE");
        assertEquals(400, api("/jatos/api/v1/studies").post(body).getStatus());
        for (String invalid : java.util.List.of(
                "{\"connection\":{}}", "{\"connection\":{\"git\":null}}",
                "{\"connection\":{\"git\":{}}}", "{\"connection\":{\"localFolder\":null}}",
                "{\"connection\":{\"git\":{\"url\":\"https://example.org/repo.git\"},\"localFolder\":{\"path\":\"/tmp\"}}}",
                "{\"connection\":{\"git\":{\"url\":\"https://example.org/repo.git\",\"credentials\":{\"origin\":\"https://example.org\",\"username\":\"user\",\"secret\":\"token\"}}}}",
                "{\"connection\":{\"git\":{\"url\":\"https://example.org/repo.git\",\"ref\":true}}}")) {
            assertEquals(invalid, 400, api("/jatos/api/v1/studies").post(Json.parse(invalid)).getStatus());
        }
        assertEquals(0, fetches);
    }

    @Test
    public void usernameWithoutSecretIsRejectedBeforeFetching() {
        for (boolean anonymous : new boolean[]{false, true}) {
            var body = request();
            ((com.fasterxml.jackson.databind.node.ObjectNode) body.path("connection").path("git"))
                    .put("anonymous", anonymous).set("credentials", Json.newObject().put("username", "user"));
            var response = api("/jatos/api/v1/studies").post(body);
            assertEquals(400, response.getStatus());
            assertTrue(response.asJson().path("error").path("fields").has("git.credentials.secret"));
        }
        assertEquals(0, fetches);
    }

    @Test
    public void failedCreationRollsBackSourceCredentialsAndAssets() throws Exception {
        var injector = application.injector();
        var sources = org.mockito.Mockito.spy(injector.instanceOf(services.gui.importexport.StudyConnectionsService.class));
        org.mockito.Mockito.doAnswer(call -> {
            call.callRealMethod();
            throw new IllegalStateException("Failure after source configuration");
        }).when(sources).patch(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any());
        var service = new services.gui.importexport.GitStudyPullPush(jpaApi,
                injector.instanceOf(services.gui.importexport.GitCredentialsResolver.class),
                injector.instanceOf(GitStudyRepositoryIO.class),
                injector.instanceOf(services.gui.importexport.StudyImportService.class), sources,
                injector.instanceOf(json.common.DomainJsonMapper.class),
                injector.instanceOf(general.common.StudyLogger.class),
                injector.instanceOf(daos.common.UserDao.class),
                injector.instanceOf(services.gui.importexport.StudyImportExportFileOperations.class), injector.instanceOf(StudyAssetsDirectoryService.class));
        var props = Json.newObject().put("url", "https://example.org/repo.git");
        props.putObject("credentials").put("username", "user").put("secret", "token");
        assertEquals("Failure after source configuration",
                assertThrows(IllegalStateException.class, () -> service.createStudyFromGit(props)).getMessage());
        jpaApi.withTransaction(em -> {
            for (String entity : new String[]{"Study"})
                assertEquals(Long.valueOf(0), em.createQuery("select count(e) from " + entity + " e", Long.class).getSingleResult());
        });
        assertThat(Path.of(Common.getStudyAssetsRootPath())).isEmptyDirectory();
        noStaging();
    }

    @Test
    public void viewerCannotCloneAndSessionCreationRequiresCsrf() throws Exception {
        var viewer = createUser("viewer");
        jpaApi.withTransaction(em -> {
            em.find(models.common.User.class, viewer.getUsername()).updateRoles(models.common.User.Role.VIEWER);
        });
        assertEquals(403, api("/jatos/api/v1/studies").token(createApiToken(viewer)).post(request()).getStatus());
        String csrf = application.injector().instanceOf(play.filters.csrf.CSRF.TokenProvider.class).generateToken();
        var request = Helpers.fakeRequest("POST", "/jatos/api/v1/studies")
                .header("Cookie", "PLAY_SESSION=test-session")
                .cookie(play.mvc.Http.Cookie.builder("PLAY_SESSION", "test-session").build())
                .session("username", admin.getUsername())
                .session("sessionVersion", String.valueOf(admin.getSessionVersion()))
                .session("signinTime", String.valueOf(System.currentTimeMillis()))
                .session("lastActivityTime", String.valueOf(System.currentTimeMillis()))
                .session("csrfToken", csrf).bodyJson(request());
        assertEquals(403, Helpers.route(application, request).status());
        assertEquals(0, fetches);
        var result = Helpers.route(application, request.header("Csrf-Token", csrf));
        assertEquals(Helpers.contentAsString(result), 201, result.status());
        assertTrue(result.flash().get("success").orElseThrow().contains("Git"));
        noStaging();
    }
}
