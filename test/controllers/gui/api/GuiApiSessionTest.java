package controllers.gui.api;

import com.fasterxml.jackson.databind.JsonNode;
import exceptions.common.ForbiddenException;
import exceptions.common.NotFoundException;
import models.common.Study;
import models.common.User;
import org.junit.Test;
import play.libs.Json;
import play.mvc.Http;
import play.mvc.Result;
import testutils.JatosTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static play.test.Helpers.*;

/**
 * Checks the API contracts used by GUI callers with session authentication rather than bearer tokens.
 */
public class GuiApiSessionTest extends JatosTest {

    private Http.RequestBuilder request(User user, String method, String path) {
        String csrf = application.injector().instanceOf(play.filters.csrf.CSRF.TokenProvider.class).generateToken();
        return fakeRequest(method, "/jatos/api/v1" + path)
                .header("Cookie", "PLAY_SESSION=test-session")
                .cookie(Http.Cookie.builder("PLAY_SESSION", "test-session").build())
                .session("username", user.getUsername())
                .session("sessionVersion", String.valueOf(user.getSessionVersion()))
                .session("signinTime", String.valueOf(System.currentTimeMillis()))
                .session("lastActivityTime", String.valueOf(System.currentTimeMillis()))
                .session("csrfToken", csrf)
                .header("Csrf-Token", csrf);
    }

    private JsonNode ok(Http.RequestBuilder request) {
        Result result = route(application, request);
        assertThat(result.status()).as(contentAsString(result)).isEqualTo(OK);
        return Json.parse(contentAsString(result));
    }

    @Test
    public void singleResultDataPreservesExactTextAndAuthorization() {
        Study study = importAndGetExampleStudy();
        long id = jpaApi.withTransaction(em -> {
            var worker = new models.common.workers.PersonalSingleWorker();
            em.persist(worker);
            var batch = em.find(models.common.Batch.class, study.getDefaultBatch().getId());
            var link = new models.common.StudyLink(batch, worker);
            em.persist(link);
            var run = new models.common.StudyResult(link, worker);
            var result = new models.common.ComponentResult(em.find(Study.class, study.getId()).getComponentList().getFirst());
            result.setStudyResult(run);
            run.addComponentResult(result);
            em.persist(run);
            worker.addStudyResult(run);
            em.flush();
            return result.getId();
        });
        var dao = application.injector().instanceOf(daos.common.ComponentResultDao.class);
        String path = "/results/data/" + id;
        for (String text : new String[]{"", "  café 日本語\r\nvalue\n", "{\"answer\":42}"}) {
            dao.replaceData(id, text);
            var response = api("/jatos/api/v1" + path).get();
            assertThat(response.getStatus()).isEqualTo(OK);
            assertThat(response.getBody()).isEqualTo(text);
            Result sessionResponse = route(application, request(admin, GET, path));
            assertThat(sessionResponse.status()).isEqualTo(OK);
            assertThat(contentAsString(sessionResponse)).isEqualTo(text);
        }
        User outsider = createUser("single-data-outsider");
        assertThatThrownBy(() -> route(application, request(outsider, GET, path)))
                .isInstanceOf(ForbiddenException.class);
        assertThat(api("/jatos/api/v1/results/data/999999999").get().getStatus()).isEqualTo(NOT_FOUND);
    }

    @Test
    public void studySizesAllowSessionsAndDenyNonMembers() {
        Study study = importAndGetExampleStudy();
        User outsider = createUser("size-outsider");
        for (String suffix : new String[]{"assets/size", "results/data/size", "results/files/size"}) {
            String path = "/studies/" + study.getId() + "/" + suffix;
            assertThat(ok(request(admin, GET, path)).path("data").path("size").isIntegralNumber()).isTrue();
            assertThatThrownBy(() -> route(application, request(outsider, GET, path)))
                    .isInstanceOf(ForbiddenException.class);
        }
    }

    @Test
    public void groupFixedPreservesAccessAndValidation() {
        Study study = importAndGetExampleStudy();
        long groupId = jpaApi.withTransaction(em -> {
            var batch = em.find(models.common.Batch.class, study.getDefaultBatch().getId());
            var group = new models.common.GroupResult(batch);
            group.setGroupState(models.common.GroupResult.GroupState.STARTED);
            em.persist(group);
            em.flush();
            return group.getId();
        });
        String groupPath = "/groups/" + groupId + "/fixed";
        var fixed = Json.newObject().put("fixed", true);
        assertThat(route(application, request(admin, "PATCH", groupPath)
                .header("Csrf-Token", "invalid").bodyJson(fixed)).status()).isEqualTo(FORBIDDEN);
        assertThat(ok(request(admin, "PATCH", groupPath).bodyJson(fixed)).path("data").path("groupState").asText())
                .isEqualTo("FIXED");
        assertThat(ok(request(admin, "PATCH", groupPath).bodyJson(Json.newObject().put("fixed", false)))
                .path("data").path("groupState").asText()).isEqualTo("STARTED");
        jpaApi.withTransaction((java.util.function.Consumer<jakarta.persistence.EntityManager>) em ->
                em.find(models.common.GroupResult.class, groupId).setGroupState(models.common.GroupResult.GroupState.FINISHED));
        assertThat(ok(request(admin, "PATCH", groupPath).bodyJson(fixed)).path("data").path("groupState").asText())
                .isEqualTo("FINISHED");
        assertThat(api("/jatos/api/v1" + groupPath).patch(Json.newObject().put("fixed", "true"))
                .getStatus()).isEqualTo(BAD_REQUEST);
        User outsider = createUser("group-fixed-outsider");
        assertThatThrownBy(() -> route(application, request(outsider, "PATCH", groupPath).bodyJson(fixed)))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    public void adminPasswordChangeWorksWithSessionAndPreservesProfile() {
        User user = createUser("gui-password-target");
        String path = "/users/" + user.getId();
        String password = "Strong-replacement-password-123!";
        JsonNode before = ok(request(admin, GET, path)).path("data");
        assertThat(route(application, request(admin, "PATCH", path).header("Csrf-Token", "invalid")
                .bodyJson(Json.newObject().put("password", password))).status()).isEqualTo(FORBIDDEN);
        JsonNode after = ok(request(admin, "PATCH", path)
                .bodyJson(Json.newObject().put("password", password))).path("data");
        assertThat(after.path("name")).isEqualTo(before.path("name"));
        assertThat(after.path("roles")).isEqualTo(before.path("roles"));
        User reloaded = application.injector().instanceOf(daos.common.UserDao.class).findById(user.getId());
        assertThat(auth.gui.PasswordHasher.verify(password, reloaded.getPasswordHash())).isTrue();
        assertThatThrownBy(() -> route(application, request(admin, "PATCH", path)
                .bodyJson(Json.newObject().put("password", ""))))
                .isInstanceOf(exceptions.common.FieldValidationException.class).hasMessageContaining("password");
        User outsider = createUser("gui-password-outsider");
        assertThatThrownBy(() -> route(application, request(outsider, "PATCH", path)
                .bodyJson(Json.newObject().put("password", password))))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    public void componentPositionWorksWithSessionsAndProtectsStudyOrder() {
        Study study = importAndGetExampleStudy();
        String listPath = "/studies/" + study.getId() + "/components";
        JsonNode created = ok(request(admin, POST, listPath).bodyJson(Json.newObject()
                .put("title", "Move me").put("htmlFilePath", "index.html"))).path("data");
        String path = "/components/" + created.path("id").asLong();
        var first = Json.newObject().put("position", 1);
        assertThat(route(application, request(admin, "PATCH", path)
                .header("Csrf-Token", "invalid").bodyJson(first)).status()).isEqualTo(FORBIDDEN);
        JsonNode moved = ok(request(admin, "PATCH", path).bodyJson(first)).path("data");
        assertThat(moved.path("title")).isEqualTo(created.path("title"));
        assertThat(moved.path("htmlFilePath")).isEqualTo(created.path("htmlFilePath"));
        ok(request(admin, "PATCH", path).bodyJson(first));
        JsonNode ordered = ok(request(admin, GET, listPath)).path("data");
        assertThat(ordered.get(0).path("id")).isEqualTo(created.path("id"));
        for (var body : java.util.List.of(Json.newObject().put("position", 0),
                Json.newObject().put("position", ordered.size() + 1),
                Json.newObject().put("position", 1.5), Json.newObject().put("position", "1"),
                Json.newObject().putNull("position"))) {
            assertThatThrownBy(() -> route(application, request(admin, "PATCH", path).bodyJson(body)))
                    .isInstanceOfAny(exceptions.common.BadRequestException.class, exceptions.common.FieldValidationException.class);
        }
        assertThat(ok(request(admin, GET, listPath)).path("data")).isEqualTo(ordered);
        // UUIDs work too, including moving the component back to the last position.
        ok(request(admin, "PATCH", "/components/" + created.path("uuid").asText())
                .bodyJson(Json.newObject().put("position", ordered.size())));
        assertThat(ok(request(admin, GET, listPath)).path("data").get(ordered.size() - 1).path("id"))
                .isEqualTo(created.path("id"));
        ok(request(admin, "PATCH", path).bodyJson(Json.newObject().put("title", "Renamed").put("position", 1)));
        JsonNode combined = ok(request(admin, GET, listPath)).path("data").get(0);
        assertThat(combined.path("id")).isEqualTo(created.path("id"));
        assertThat(combined.path("title").asText()).isEqualTo("Renamed");
        User outsider = createUser("reorder-outsider");
        assertThatThrownBy(() -> route(application, request(outsider, "PATCH", path).bodyJson(first)))
                .isInstanceOf(ForbiddenException.class);
        ok(request(admin, "PATCH", "/studies/" + study.getId() + "/lock")
                .bodyJson(Json.newObject().put("locked", true)));
        assertThatThrownBy(() -> route(application, request(admin, "PATCH", path).bodyJson(first)))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    public void lockedStudyRequiresSeparateUnlockBeforePropertyChanges() {
        Study study = importAndGetExampleStudy();
        String path = "/studies/" + study.getId() + "/properties";
        String lockPath = "/studies/" + study.getId() + "/lock";
        assertThat(route(application, request(admin, "PATCH", lockPath).header("Csrf-Token", "invalid")
                .bodyJson(Json.newObject().put("locked", true))).status()).isEqualTo(FORBIDDEN);
        assertThat(ok(request(admin, "PATCH", lockPath).bodyJson(Json.newObject().put("locked", true)))
                .path("data").path("locked").asBoolean()).isTrue();
        for (var body : java.util.List.of(
                Json.newObject().put("title", "Changed"),
                Json.newObject().put("locked", false).put("title", "Changed"),
                Json.newObject().put("locked", false).put("active", false),
                Json.newObject().put("locked", "false"))) {
            assertThatThrownBy(() -> route(application, request(admin, "PATCH", path).bodyJson(body)))
                    .isInstanceOf(ForbiddenException.class);
        }
        JsonNode unchanged = ok(request(admin, GET, path)).path("data");
        assertThat(unchanged.path("locked").asBoolean()).isTrue();
        assertThat(unchanged.path("title").asText()).isEqualTo(study.getTitle());
        for (var body : java.util.List.of(Json.newObject(), Json.newObject().putNull("locked"),
                Json.newObject().put("locked", "false"),
                Json.newObject().put("locked", false).put("title", "Changed"))) {
            assertThatThrownBy(() -> route(application, request(admin, "PATCH", lockPath).bodyJson(body)))
                    .isInstanceOf(exceptions.common.BadRequestException.class);
        }
        User outsider = createUser("unlock-outsider");
        assertThatThrownBy(() -> route(application, request(outsider, "PATCH", lockPath)
                .bodyJson(Json.newObject().put("locked", false)))).isInstanceOf(ForbiddenException.class);
        assertThat(ok(request(admin, "PATCH", lockPath).bodyJson(Json.newObject().put("locked", false)))
                .path("data").path("locked").asBoolean()).isFalse();
        assertThatThrownBy(() -> route(application, request(admin, "PATCH", path)
                .bodyJson(Json.newObject().put("locked", true))))
                .isInstanceOf(exceptions.common.BadRequestException.class);
        assertThat(ok(request(admin, "PATCH", path).bodyJson(Json.newObject().put("title", "Changed")))
                .path("data").path("title").asText()).isEqualTo("Changed");
    }

    @Test
    public void userFormsWorkWithSessionsAndPreserveUneditedProperties() {
        var creation = Json.newObject().put("username", "gui-created-user").put("name", "Created user")
                .put("email", "created@example.org").put("password", "Strong-test-password-123!")
                .put("authMethod", "DB");
        assertThat(route(application, request(admin, POST, "/users")
                .header("Csrf-Token", "invalid").bodyJson(creation)).status()).isEqualTo(FORBIDDEN);
        Result result = route(application, request(admin, POST, "/users").bodyJson(creation));
        assertThat(result.status()).as(contentAsString(result)).isEqualTo(CREATED);
        JsonNode created = Json.parse(contentAsString(result)).path("data");
        String path = "/users/" + created.path("id").asLong();
        JsonNode edited = ok(request(admin, "PATCH", path).bodyJson(Json.newObject()
                .put("name", "Edited user").put("email", "edited@example.org"))).path("data");
        assertThat(edited.path("name").asText()).isEqualTo("Edited user");
        assertThat(edited.path("email").asText()).isEqualTo("edited@example.org");
        assertThat(edited.path("username")).isEqualTo(created.path("username"));
        assertThat(edited.path("roles")).isEqualTo(created.path("roles"));
        assertThat(edited.path("active")).isEqualTo(created.path("active"));
        assertThat(edited.path("authMethod")).isEqualTo(created.path("authMethod"));
        assertThatThrownBy(() -> route(application, request(admin, "PATCH", path)
                .bodyJson(Json.newObject().put("name", ""))))
                .isInstanceOf(exceptions.common.FieldValidationException.class)
                .hasMessageContaining("name");
        User other = createUser("gui-profile-other");
        assertThatThrownBy(() -> route(application, request(other, "PATCH", path)
                .bodyJson(Json.newObject().put("name", "Unauthorized"))))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    public void batchFormsWorkWithSessionsAndPreserveDefaults() {
        Study study = importAndGetExampleStudy();
        var creation = Json.newObject().put("title", "GUI batch");
        creation.putArray("allowedWorkerTypes").add("PersonalSingle").add("PersonalMultiple");
        String createPath = "/studies/" + study.getId() + "/batches";
        assertThat(route(application, request(admin, POST, createPath)
                .header("Csrf-Token", "invalid").bodyJson(creation)).status()).isEqualTo(FORBIDDEN);
        JsonNode created = ok(request(admin, POST, createPath).bodyJson(creation)).path("data");
        String path = "/batches/" + created.path("id").asLong();
        assertThat(created.path("allowedWorkerTypes").toString()).contains("PersonalSingle", "PersonalMultiple");
        assertThat(created.path("allowedWorkerTypes").size()).isEqualTo(2);
        ok(request(admin, "PATCH", path).bodyJson(Json.newObject().put("active", false)));
        var properties = Json.newObject().put("title", "Edited batch").put("comments", "Comments")
                .put("batchInput", "{\"message\":\"日本語\"}")
                .put("maxTotalWorkers", 100).put("maxTotalMembers", 10).put("maxActiveMembers", 5);
        properties.putArray("allowedWorkerTypes").add("PersonalSingle").add("GeneralMultiple");
        ok(request(admin, "PATCH", path).bodyJson(properties));
        JsonNode reloaded = ok(request(admin, GET, path)).path("data");
        assertThat(reloaded.path("title").asText()).isEqualTo("Edited batch");
        assertThat(reloaded.path("active").asBoolean()).isFalse();
        assertThat(reloaded.path("batchInput").path("message").asText()).isEqualTo("日本語");
        assertThat(reloaded.path("maxTotalWorkers").asInt()).isEqualTo(100);
        assertThat(reloaded.path("maxTotalMembers").asInt()).isEqualTo(10);
        assertThat(reloaded.path("maxActiveMembers").asInt()).isEqualTo(5);
        var unlimited = Json.newObject().put("batchInput", "");
        unlimited.putNull("maxTotalWorkers").putNull("maxTotalMembers").putNull("maxActiveMembers");
        unlimited.putArray("allowedWorkerTypes");
        ok(request(admin, "PATCH", path).bodyJson(unlimited));
        reloaded = ok(request(admin, GET, path)).path("data");
        assertThat(reloaded.path("allowedWorkerTypes").size()).isZero();
        assertThat(reloaded.path("maxTotalWorkers").isNull()).isTrue();
        assertThat(reloaded.path("maxTotalMembers").isNull()).isTrue();
        assertThat(reloaded.path("maxActiveMembers").isNull()).isTrue();
        var toggle = Json.newObject();
        toggle.putArray("allowedWorkerTypes").add("GeneralSingle");
        ok(request(admin, "PATCH", path).bodyJson(toggle));
        reloaded = ok(request(admin, GET, path)).path("data");
        assertThat(reloaded.path("allowedWorkerTypes").get(0).asText()).isEqualTo("GeneralSingle");
        assertThat(reloaded.path("title").asText()).isEqualTo("Edited batch");
        assertThat(reloaded.path("active").asBoolean()).isFalse();
        assertThatThrownBy(() -> route(application, request(admin, DELETE,
                "/batches/" + study.getDefaultBatch().getId()))).isInstanceOf(ForbiddenException.class);
        ok(request(admin, DELETE, path));
        assertThatThrownBy(() -> route(application, request(admin, GET, path))).isInstanceOf(NotFoundException.class);
    }

    @Test
    public void studyAndComponentPropertyFormsWorkWithSessions() throws Exception {
        Study study = importAndGetExampleStudy();
        String studyPath = "/studies/" + study.getId() + "/properties";
        String originalDescription = ok(request(admin, GET, studyPath)).path("data").path("description").asText();
        String dirName = study.getDirName() + "_renamed";
        var properties = Json.newObject().put("title", "Edited study").put("dirName", dirName)
                .put("comments", "Study comments").put("studyEntryMsg", "Welcome")
                .put("endRedirectUrl", "https://example.org/finished")
                .put("studyInput", "{\"message\":\"日本語\",\"items\":[1,2]}")
                .put("groupStudy", true).put("groupSessionWriteScope", "MEMBER")
                .put("linearStudy", true).put("allowPreview", true);
        JsonNode updated = ok(request(admin, "PATCH", studyPath).bodyJson(properties)).path("data");
        assertThat(updated.path("id").asLong()).isEqualTo(study.getId());
        assertThat(updated.path("description").asText()).isEqualTo(originalDescription);
        JsonNode reloaded = ok(request(admin, GET, studyPath)).path("data");
        assertThat(reloaded.path("studyInput").path("message").asText()).isEqualTo("日本語");
        assertThat(reloaded.path("groupStudy").asBoolean()).isTrue();
        var assets = java.nio.file.Path.of(general.common.Common.getStudyAssetsRootPath(), dirName);
        assertThat(java.nio.file.Files.isDirectory(assets)).isTrue();
        assertThat(java.nio.file.Files.exists(java.nio.file.Path.of(
                general.common.Common.getStudyAssetsRootPath(), study.getDirName()))).isFalse();
        ok(request(admin, "PATCH", studyPath).bodyJson(Json.newObject()
                .put("studyInput", "").put("groupStudy", false).put("groupSessionWriteScope", "SHARED")
                .put("linearStudy", false).put("allowPreview", false)));
        reloaded = ok(request(admin, GET, studyPath)).path("data");
        assertThat(reloaded.path("groupStudy").asBoolean()).isFalse();
        assertThat(reloaded.path("linearStudy").asBoolean()).isFalse();
        assertThat(reloaded.path("allowPreview").asBoolean()).isFalse();
        assertThat(reloaded.path("groupSessionWriteScope").asText()).isEqualTo("SHARED");

        JsonNode component = ok(request(admin, POST, "/studies/" + study.getId() + "/components")
                .bodyJson(Json.newObject().put("title", "New component").put("htmlFilePath", "form-original.html")))
                .path("data");
        String componentPath = "/components/" + component.path("id").asLong();
        java.nio.file.Files.writeString(assets.resolve("form-original.html"), "component content");
        // HEAD uses the existing download endpoint without transferring the HTML file.
        assertThat(api("/jatos/api/v1/studies/" + study.getId() + "/assets/form-original.html")
                .raw().execute("HEAD").toCompletableFuture().join().getStatus()).isEqualTo(OK);
        assertThat(api("/jatos/api/v1/studies/" + study.getId() + "/assets/missing.html")
                .raw().execute("HEAD").toCompletableFuture().join().getStatus()).isEqualTo(NOT_FOUND);
        ok(request(admin, "PATCH", componentPath).bodyJson(Json.newObject()
                .put("active", false)));
        ok(request(admin, "PATCH", componentPath).bodyJson(Json.newObject()
                .put("title", "Edited component").put("reloadable", true)
                .put("htmlFilePath", "form-renamed.html").put("htmlFileRename", true)
                .put("comments", "Component comments").put("componentInput", "[false,0,\"text\"]")));
        reloaded = ok(request(admin, GET, componentPath)).path("data");
        assertThat(reloaded.path("title").asText()).isEqualTo("Edited component");
        assertThat(reloaded.path("reloadable").asBoolean()).isTrue();
        assertThat(reloaded.path("active").asBoolean()).isFalse();
        assertThat(reloaded.path("componentInput").isArray()).isTrue();
        assertThat(java.nio.file.Files.readString(assets.resolve("form-renamed.html"))).isEqualTo("component content");
        assertThat(java.nio.file.Files.exists(assets.resolve("form-original.html"))).isFalse();
        ok(request(admin, "PATCH", componentPath).bodyJson(Json.newObject()
                .put("reloadable", false).put("componentInput", "")
                .put("htmlFilePath", "different.html").put("htmlFileRename", false)));
        reloaded = ok(request(admin, GET, componentPath)).path("data");
        assertThat(reloaded.path("reloadable").asBoolean()).isFalse();
        assertThat(reloaded.path("htmlFilePath").asText()).isEqualTo("different.html");
        assertThat(java.nio.file.Files.exists(assets.resolve("form-renamed.html"))).isTrue();
        assertThat(java.nio.file.Files.exists(assets.resolve("different.html"))).isFalse();
    }

    @Test
    public void titleOnlyStudyCreationWorksWithSessionAndCsrf() {
        User user = createUser("gui-study-creator");
        String path = "/studies?renameAssets=false";
        var body = Json.newObject().put("title", "New study ä 日本語");
        assertThat(route(application, request(user, POST, path)
                .header("Csrf-Token", "invalid").bodyJson(body)).status()).isEqualTo(FORBIDDEN);

        Result result = route(application, request(user, POST, path).bodyJson(body));
        assertThat(result.status()).as(contentAsString(result)).isEqualTo(CREATED);
        JsonNode data = Json.parse(contentAsString(result)).path("data");
        assertThat(data.path("id").asLong()).isPositive();
        assertThat(data.path("title").asText()).isEqualTo(body.path("title").asText());
        Study study = getStudy(data.path("id").asLong());
        assertThat(study.getOwner().getUsername()).isEqualTo(user.getUsername());
        assertThat(study.getBatchList()).hasSize(1);
        assertThat(study.getComponentList()).isEmpty();
        assertThat(study.getDirName()).isEqualTo("New_study_ä_日本語_" + study.getUuid().substring(0, 8));
        assertThat(java.nio.file.Files.isDirectory(java.nio.file.Path.of(
                general.common.Common.getStudyAssetsRootPath(), study.getDirName()))).isTrue();
        assertThat(route(application, request(user, GET, "/studies/" + study.getId() + "/properties"))
                .status()).isEqualTo(OK);
    }

    @Test
    public void statusAndTokenManagementWorkWithSessions() {
        assertThat(ok(request(admin, GET, "/admin/status")).path("data").path("userCount").asInt())
                .isGreaterThanOrEqualTo(1);
        User user = createUser("gui-token-owner");
        createApiToken(user);
        String listPath = "/users/" + user.getId() + "/tokens";
        JsonNode tokens = ok(request(user, GET, listPath)).path("data");
        assertThat(tokens.size()).isEqualTo(1);
        String tokenPath = "/tokens/" + tokens.get(0).path("id").asLong();
        assertThat(route(application, request(user, "PATCH", tokenPath)
                .header("Csrf-Token", "invalid")
                .bodyJson(Json.newObject().put("active", false))).status()).isEqualTo(FORBIDDEN);
        assertThat(ok(request(user, GET, listPath)).path("data").get(0).path("active").asBoolean()).isTrue();
        assertThat(ok(request(user, "PATCH", tokenPath).bodyJson(Json.newObject().put("active", false)))
                .path("data").path("active").asBoolean()).isFalse();
        assertThat(ok(request(user, GET, listPath)).path("data").get(0).path("active").asBoolean()).isFalse();

        User other = createUser("gui-token-other");
        assertThatThrownBy(() -> route(application, request(other, GET, listPath)))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> route(application, request(other, DELETE, tokenPath)))
                .isInstanceOf(ForbiddenException.class);
        ok(request(user, DELETE, tokenPath));
        assertThat(ok(request(user, GET, listPath)).path("data").size()).isZero();
    }

    @Test
    public void descriptionLinkActivationAndComponentDeletionWorkWithSessions() {
        Study study = importAndGetExampleStudy();
        String propertiesPath = "/studies/" + study.getId() + "/properties";
        String description = "# Updated description\nUnicode: ä & **example**";
        JsonNode updated = ok(request(admin, "PATCH", propertiesPath)
                .bodyJson(Json.newObject().put("description", description))).path("data");
        assertThat(updated.path("description").asText()).isEqualTo(description);
        assertThat(updated.path("title").asText()).isEqualTo(study.getTitle());
        assertThat(ok(request(admin, GET, propertiesPath)).path("data").path("description").asText())
                .isEqualTo(description);

        JsonNode codes = ok(request(admin, POST, "/studies/" + study.getId() + "/studyCodes")
                .bodyJson(Json.newObject().put("type", "PersonalSingle").put("amount", 1))).path("data");
        String codePath = "/studyCodes/" + codes.get(0).asText();
        var comment = Json.newObject().put("comment", "Session comment");
        assertThat(route(application, request(admin, "PATCH", codePath)
                .header("Csrf-Token", "invalid").bodyJson(comment)).status()).isEqualTo(FORBIDDEN);
        assertThat(ok(request(admin, "PATCH", codePath).bodyJson(comment)).path("data").path("comment").asText())
                .isEqualTo("Session comment");
        User outsider = createUser("comment-outsider");
        assertThatThrownBy(() -> route(application, request(outsider, "PATCH", codePath).bodyJson(comment)))
                .isInstanceOf(ForbiddenException.class);

        assertThat(ok(request(admin, "PATCH", codePath).bodyJson(Json.newObject().put("active", false)))
                .path("data").path("active").asBoolean()).isFalse();
        assertThat(ok(request(admin, GET, codePath)).path("data").path("active").asBoolean()).isFalse();

        String componentPath = "/components/" + study.getComponentList().getFirst().getId();
        ok(request(admin, DELETE, componentPath));
        assertThatThrownBy(() -> route(application, request(admin, GET, componentPath)))
                .isInstanceOf(NotFoundException.class);
    }
}
