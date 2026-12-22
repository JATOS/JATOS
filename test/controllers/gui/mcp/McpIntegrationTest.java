package controllers.gui.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import daos.common.UserDao;
import general.common.Common;
import general.common.JpaTransactions;
import models.common.User;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import play.Application;
import play.inject.guice.GuiceApplicationBuilder;
import play.libs.Json;
import play.test.Helpers;
import play.test.TestServer;
import services.gui.ApiTokenService;
import services.gui.UserService;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static services.gui.mcp.McpProtocolUtils.*;

/**
 * Real HTTP MCP -> loopback API -> database, including Play routes and filters.
 */
public class McpIntegrationTest {

    private static final int MAX_REQUEST_BYTES = 64 * 1024;

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    /**
     * Exercises the same workflow with a configured URL prefix.
     */
    @Test
    public void rootDeployment() throws Exception {
        checkDeployment("/");
    }

    @Test
    public void prefixedDeployment() throws Exception {
        checkDeployment("/mcp-test/");
    }

    /**
     * Starts an isolated JATOS instance and verifies discovery, all tools, access isolation, limits and token
     * revocation.
     */
    private void checkDeployment(String prefix) throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {port = socket.getLocalPort();}
        String root = temp.getRoot().getAbsolutePath();
        Application app = new GuiceApplicationBuilder()
                .configure("db.default.url", "jdbc:h2:mem:mcp-" + UUID.randomUUID()
                        + ";MODE=MYSQL;DATABASE_TO_UPPER=FALSE;IGNORECASE=TRUE;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1")
                .configure("play.http.context", prefix)
                .configure("jatos.urlBasePath", prefix)
                .configure("jatos.mcp.enabled", true)
                .configure("jatos.user.role.allowSuperuser", true)
                .configure("play.server.http.port", port)
                .configure("jatos.mcp.maxResponseSize", "8KiB")
                .configure("jatos.mcp.maxRequestSize", MAX_REQUEST_BYTES)
                .configure("jatos.user.admin.password", "Mcp-Test-Only-42!")
                .configure("jatos.studyAssets.rootPath", root + "/assets")
                .configure("jatos.studyLogs.path", root + "/study-logs")
                .configure("jatos.resultUploads.path", root + "/uploads")
                .configure("jatos.logs.path", root + "/logs")
                .configure("jatos.tmpPath", root + "/tmp")
                .build();
        TestServer server = Helpers.testServer(port, app);
        Helpers.start(server);
        try (HttpClient client = HttpClient.newHttpClient()) {
            assertThat(Path.of(Common.getStudyAssetsRootPath())).isEqualTo(Path.of(root, "assets"));
            User admin = app.injector().instanceOf(UserDao.class).findByUsernameWithStudies(UserService.ADMIN_USERNAME);
            var tokenPair = app.injector().instanceOf(ApiTokenService.class).create(admin, "mcp-test", 0);
            String token = tokenPair.getRight();
            String base = "http://127.0.0.1:" + port + prefix + "jatos";
            HttpResponse<String> initialized = post(client, base + "/mcp", token, """
                    {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25",
                    "capabilities":{},"clientInfo":{"name":"integration-test","version":"1"}}}
                    """);
            assertThat(initialized.statusCode()).isEqualTo(200);
            assertThat(Json.parse(initialized.body()).path("result").path("serverInfo").path("name").asText()).isEqualTo("JATOS");
            assertThat(initialized.headers().firstValue("MCP-Session-Id")).isEmpty();
            assertThat(post(client, base + "/mcp", token, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}").statusCode()).isEqualTo(202);
            JsonNode tools = Json.parse(post(client, base + "/mcp", token,
                    "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}").body()).path("result").path("tools");
            assertThat(tools.size()).isEqualTo(46);

            HttpResponse<String> created = post(client, base + "/api/v1/studies", token,
                    "{\"title\":\"MCP study\",\"dirName\":\"mcp_study\",\"studyInput\":{}}");
            assertThat(created.statusCode()).isEqualTo(201);
            long studyId = Json.parse(created.body()).path("data").path("id").asLong();
            JsonNode component = Json.parse(post(client, base + "/api/v1/studies/" + studyId + "/components", token,
                    "{\"title\":\"MCP component\",\"htmlFilePath\":\"index.html\"}").body()).path("data");
            long componentId = component.path("id").asLong();
            assertThat(componentId).isPositive();
            JsonNode batches = Json.parse(client.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/studies/" + studyId + "/batches"))
                            .header("Authorization", "Bearer " + token).GET().build(), HttpResponse.BodyHandlers.ofString())
                    .body()).path("data");
            long batchId = batches.get(0).path("id").asLong();
            assertThat(batchId).isPositive();
            Path assetDir = Path.of(root, "assets", "mcp_study");
            Files.createDirectories(assetDir.resolve("js"));
            String assetText = "const message = '你好';\n";
            Files.writeString(assetDir.resolve("js/my file.js"), assetText);
            JsonNode tokenMetadata = toolData(client, base, token, "get_current_token", Json.newObject());
            assertThat(tokenMetadata.path("userId").asLong()).isPositive();
            assertThat(tokenMetadata.path("roles").isArray()).isTrue();
            assertThat(tokenMetadata.has("expirationDate")).isTrue();
            assertThat(tokenMetadata.has("tokenHash")).isFalse();
            assertThat(tokenMetadata.toString()).doesNotContain(token);
            var studyArgs = Json.newObject().put("study_id", studyId);
            JsonNode compact = toolData(client, base, token, "get_study", studyArgs);
            assertThat(compact.path("components").get(0).has("title")).isFalse();
            assertThat(compact.path("batches").get(0).has("title")).isFalse();
            JsonNode expanded = toolData(client, base, token, "get_study",
                    studyArgs.deepCopy().put("with_components", true).put("with_batches", true));
            assertThat(expanded.path("components").get(0).path("title").asText()).isEqualTo("MCP component");
            assertThat(expanded.path("batches").get(0).has("title")).isTrue();
            byte[] assetBytes = new byte[]{0, (byte) 255, 42};
            Files.write(assetDir.resolve("js/my binary.bin"), assetBytes);
            for (String name : new String[]{"download_study_asset", "download_study_log"}) {
                var args = studyArgs.deepCopy();
                if (name.equals("download_study_asset")) args.put("filepath", "js/my binary.bin");
                JsonNode download = toolData(client, base, token, name, args);
                assertThat(download.path("method").asText()).isEqualTo("GET");
                assertThat(download.has("body")).isFalse();
                assertThat(download.toString()).doesNotContain(token);
                String url = download.path("url").asText();
                assertThat(url).startsWith(base + "/api/v1/studies/" + studyId + "/");
                var response = client.send(HttpRequest.newBuilder(URI.create(url))
                        .header("Authorization", "Bearer " + token).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
                assertThat(response.statusCode()).isEqualTo(200);
                if (name.equals("download_study_asset")) assertThat(response.body()).isEqualTo(assetBytes);
                else assertThat(response.body()).isNotEmpty();
                assertThat(client.send(HttpRequest.newBuilder(URI.create(url)).GET().build(),
                        HttpResponse.BodyHandlers.ofByteArray()).statusCode()).isEqualTo(401);
            }


            for (String version : new String[]{VERSION_2025_03_26, VERSION_2025_06_18, VERSION_2025_11_25, VERSION_2026_07_28}) {
                if (version.equals(VERSION_2026_07_28)) {
                    JsonNode discovery = Json.parse(postVersion(client, base + "/mcp", token,
                            "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"server/discover\"}", version).body()).path("result");
                    assertThat(discovery.path("supportedVersions").size()).isEqualTo(4);
                    assertThat(discovery.path("resultType").asText()).isEqualTo("complete");
                } else {
                    var init = Json.newObject().put("jsonrpc", "2.0").put("id", 3).put("method", "initialize");
                    var params = init.putObject("params").put("protocolVersion", version);
                    params.putObject("capabilities");
                    params.putObject("clientInfo").put("name", "integration-test").put("version", "1");
                    JsonNode handshake = Json.parse(postVersion(client, base + "/mcp", token,
                            Json.stringify(init), version).body()).path("result");
                    assertThat(handshake.path("protocolVersion").asText()).isEqualTo(version);
                }
                for (String name : new String[]{"list_batches", "get_batch", "get_batch_session", "list_components", "get_component",
                        "list_studies", "get_study", "get_study_log", "list_study_assets", "read_study_asset"}) {
                    var args = Json.newObject();
                    if (name.equals("get_component")) args.put("component_id", componentId);
                    else if (name.equals("get_batch") || name.equals("get_batch_session"))
                        args.put("batch_id", batchId);
                    else if (!name.equals("list_studies")) args.put("study_id", studyId);
                    if (name.equals("read_study_asset")) args.put("filepath", "js/my file.js");
                    if (name.equals("get_study_log")) args.put("entry_limit", 5);
                    var message = Json.newObject().put("jsonrpc", "2.0").put("id", 4).put("method", "tools/call");
                    message.putObject("params").put("name", name).set("arguments", args);
                    HttpResponse<String> response = postVersion(client, base + "/mcp", token, Json.stringify(message), version);
                    assertThat(response.statusCode()).isEqualTo(200);
                    JsonNode result = Json.parse(response.body()).path("result");
                    assertThat(result.path("isError").asBoolean()).as(version + " " + name + ": " + result).isFalse();
                    assertThat(result.has("structuredContent")).isEqualTo(!version.equals(VERSION_2025_03_26));
                    assertThat(result.has("resultType")).isEqualTo(version.equals(VERSION_2026_07_28));
                    JsonNode content = Json.parse(result.path("content").get(0).path("text").asText()).path("data");
                    assertThat(content.isMissingNode()).isFalse();
                    if (name.equals("get_study")) assertThat(content.path("id").asLong()).isEqualTo(studyId);
                    if (name.equals("get_component")) assertThat(content.path("id").asLong()).isEqualTo(componentId);
                    if (name.equals("get_batch")) assertThat(content.path("id").asLong()).isEqualTo(batchId);
                    if (name.equals("get_study_log")) assertThat(content.isArray()).isTrue();
                    if (name.equals("read_study_asset")) assertThat(content.asText()).isEqualTo(assetText);
                }
            }

            var resultDao = app.injector().instanceOf(daos.common.ComponentResultDao.class);
            long[] resultIds = app.injector().instanceOf(JpaTransactions.class).withTransaction(em -> {
                var worker = new models.common.workers.PersonalSingleWorker();
                em.persist(worker);
                var link = new models.common.StudyLink(em.find(models.common.Batch.class, batchId), worker);
                link.setComment("MCP result fixture");
                em.persist(link);
                var run = new models.common.StudyResult(link, worker);
                var result = new models.common.ComponentResult(em.find(models.common.Component.class, componentId));
                result.setStudyResult(run);
                run.addComponentResult(result);
                em.persist(run);
                worker.addStudyResult(run);
                em.flush();
                return new long[]{run.getId(), result.getId()};
            });
            resultDao.replaceData(resultIds[1], "answer=42; café");
            Path uploadDir = utils.common.IOUtils.getResultUploadsDir(resultIds[0], resultIds[1]);
            Files.createDirectories(uploadDir);
            byte[] uploadedBytes = new byte[]{0, 1, (byte) 255, 42};
            Files.write(uploadDir.resolve("fixture.bin"), uploadedBytes);
            Files.write(uploadDir.resolve("my file.bin"), uploadedBytes);
            JsonNode singleFile = toolData(client, base, token, "get_result_file",
                    Json.newObject().put("component_result_id", resultIds[1]).put("filename", "my file.bin"));
            assertThat(singleFile.path("method").asText()).isEqualTo("GET");
            assertThat(singleFile.has("body")).isFalse();
            var fileRequest = HttpRequest.newBuilder(URI.create(singleFile.path("url").asText()))
                    .header("Authorization", "Bearer " + token).GET().build();
            var fileReply = client.send(fileRequest, HttpResponse.BodyHandlers.ofByteArray());
            assertThat(fileReply.statusCode()).isEqualTo(200);
            assertThat(fileReply.body()).isEqualTo(uploadedBytes);

            var resultArgs = Json.newObject();
            resultArgs.putObject("properties").put("studyIds", studyId);
            JsonNode metadata = toolData(client, base, token, "get_result_metadata", resultArgs);
            assertThat(metadata.isArray()).isTrue();
            assertThat(metadata.toString()).contains("fixture.bin");
            assertThat(toolData(client, base, token, "get_result_data", resultArgs).asText()).contains("answer=42; café");
            for (String name : new String[]{"get_results", "get_result_files"}) {
                JsonNode download = toolData(client, base, token, name, resultArgs);
                assertThat(download.path("url").asText()).startsWith(base + "/api/v1/results");
                var builder = HttpRequest.newBuilder(URI.create(download.path("url").asText()))
                        .header("Content-Type", download.path("contentType").asText())
                        .POST(HttpRequest.BodyPublishers.ofString(Json.stringify(download.get("body"))));
                assertThat(client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray()).statusCode()).isEqualTo(401);
                var archive = client.send(builder.header("Authorization", "Bearer " + token).build(), HttpResponse.BodyHandlers.ofByteArray());
                assertThat(archive.statusCode()).isEqualTo(200);
                assertThat(archive.headers().firstValue("Content-Type").orElse("")).contains("application/zip");
                boolean foundFile = false;
                boolean foundData = false;
                try (var zip = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(archive.body()))) {
                    java.util.zip.ZipEntry entry;
                    while ((entry = zip.getNextEntry()) != null) {
                        byte[] bytes = zip.readAllBytes();
                        if (entry.getName().endsWith("fixture.bin")) {
                            assertThat(bytes).isEqualTo(uploadedBytes);
                            foundFile = true;
                        }
                        if (entry.getName().endsWith("data.txt")) {
                            assertThat(new String(bytes, java.nio.charset.StandardCharsets.UTF_8)).contains("answer=42; café");
                            foundData = true;
                        }
                    }
                }
                assertThat(foundFile).isTrue();
                assertThat(foundData).isEqualTo(name.equals("get_results"));
            }

            checkWriteTools(client, base, token, studyId);
            // Another valid user may discover tools, but cannot access this user's study.
            User other = new User();
            other.setUsername("mcp-other");
            other.setName("Other user");
            other = app.injector().instanceOf(UserService.class)
                    .createAndPersistUser(other, "Mcp-Test-Only-43!", false, User.AuthMethod.DB);
            String otherToken = app.injector().instanceOf(ApiTokenService.class).create(other, "other", 0).getRight();
            assertThat(tool(client, base, otherToken, "list_studies", Json.newObject())
                    .path("structuredContent").path("data").size()).isZero();
            assertThat(tool(client, base, otherToken, "get_study", Json.newObject().put("study_id", studyId))
                    .path("isError").asBoolean()).isTrue();
            var forbiddenUpdate = Json.newObject().put("study_id", studyId);
            forbiddenUpdate.putObject("properties").put("title", "Unauthorized change");
            assertThat(tool(client, base, otherToken, "update_study", forbiddenUpdate).path("isError").asBoolean()).isTrue();
            assertThat(tool(client, base, otherToken, "export_study", Json.newObject().put("study_id", studyId))
                    .path("isError").asBoolean()).isTrue();
            assertThat(tool(client, base, otherToken, "get_result_metadata", resultArgs).path("isError").asBoolean()).isTrue();
            assertThat(tool(client, base, otherToken, "get_result_data", resultArgs).path("isError").asBoolean()).isTrue();
            resultDao.replaceData(resultIds[1], "x".repeat(9000));
            assertThat(tool(client, base, token, "get_result_data", resultArgs).path("isError").asBoolean()).isTrue();
            checkStudyCodeTools(client, base, token, otherToken, studyId, batchId);
            checkGroupAndSessionTools(app, client, base, token, otherToken);
            var textAsset = Json.newObject().put("study_id", studyId).put("filepath", "new folder/script.js");
            for (String content : new String[]{"const greeting = '你好 café 😀';\r\n", "replacement\n", ""}) {
                textAsset.put("content", content);
                toolData(client, base, token, "write_study_asset", textAsset);
                assertThat(Files.readString(assetDir.resolve("new folder/script.js"))).isEqualTo(content);
            }
            textAsset.put("content", "unauthorized replacement");
            assertThat(tool(client, base, otherToken, "write_study_asset", textAsset).path("isError").asBoolean()).isTrue();
            assertThat(Files.readString(assetDir.resolve("new folder/script.js"))).isEmpty();
            checkMembershipTools(client, base, token, otherToken, studyId, other.getId());
            User superuser = new User("mcp-superuser", "Superuser", "superuser@example.org");
            superuser.updateRoles(User.Role.SUPERUSER);
            superuser = app.injector().instanceOf(UserService.class)
                    .createAndPersistUser(superuser, "Mcp-Test-Only-44!", false, User.AuthMethod.DB);
            // Remove USER so annotations must explicitly permit SUPERUSER, even with VIEWER as the base role.
            superuser.updateRoles(User.Role.VIEWER);
            superuser = app.injector().instanceOf(UserDao.class).merge(superuser);
            String superToken = app.injector().instanceOf(ApiTokenService.class).create(superuser, "super", 0).getRight();
            var superStudyArgs = Json.newObject();
            superStudyArgs.putObject("properties").put("title", "Superuser ownership test");
            long superStudyId = toolData(client, base, token, "create_study", superStudyArgs).path("id").asLong();
            assertThat(toolData(client, base, superToken, "list_studies", Json.newObject()).toString())
                    .contains("Superuser ownership test");
            checkWriteTools(client, base, superToken, superStudyId, token);
            checkGroupAndSessionTools(app, client, base, superToken, otherToken, token);
            long superBatchId = toolData(client, base, superToken, "list_batches",
                    Json.newObject().put("study_id", superStudyId)).get(0).path("id").asLong();
            checkStudyCodeTools(client, base, superToken, otherToken, superStudyId, superBatchId);
            var superActivation = Json.newObject().put("study_id", superStudyId);
            superActivation.putObject("properties").put("active", false);
            assertThat(tool(client, base, superToken, "set_study_active", superActivation).path("isError").asBoolean()).isTrue();
            assertThat(tool(client, base, superToken, "update_study", superActivation).path("isError").asBoolean()).isTrue();
            var superMemberArgs = Json.newObject().put("study_id", superStudyId).put("user_id", other.getId());
            toolData(client, base, superToken, "add_study_member", superMemberArgs);
            toolData(client, base, superToken, "remove_study_member", superMemberArgs);
            toolData(client, base, superToken, "add_study_member", superMemberArgs);
            HttpResponse<String> transfer = client.send(HttpRequest.newBuilder(URI.create(base
                            + "/api/v1/studies/" + superStudyId + "/owner/" + other.getId()))
                    .header("Authorization", "Bearer " + superToken)
                    .PUT(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(transfer.statusCode()).isEqualTo(200);
            HttpResponse<String> deletedBySuperuser = client.send(HttpRequest.newBuilder(URI.create(base
                            + "/api/v1/studies/" + superStudyId))
                    .header("Authorization", "Bearer " + superToken)
                    .DELETE().build(), HttpResponse.BodyHandlers.ofString());
            assertThat(deletedBySuperuser.statusCode()).isEqualTo(200);
            for (String entity : new String[]{"study", "component", "batch", "user"}) {
                long target = switch (entity) {
                    case "study" -> studyId;
                    case "component" -> componentId;
                    case "batch" -> batchId;
                    default -> other.getId();
                };
                var activeArgs = Json.newObject().put(entity + "_id", target);
                for (boolean active : new boolean[]{false, true}) {
                    activeArgs.putObject("properties").put("active", active);
                    if (!active) {
                        assertThat(tool(client, base, otherToken, "set_" + entity + "_active", activeArgs)
                                .path("isError").asBoolean()).isTrue();
                    }
                    assertThat(toolData(client, base, token, "set_" + entity + "_active", activeArgs)
                            .path("active").asBoolean()).isEqualTo(active);
                }
            }

            assertThat(post(client, base + "/mcp", "invalid", "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/list\"}").statusCode()).isEqualTo(401);
            // Origin validation happens before the API call, including when a valid token is present.
            HttpResponse<String> origin = client.send(HttpRequest.newBuilder(URI.create(base + "/mcp"))
                    .header("Authorization", "Bearer " + token).header("Origin", "https://untrusted.example")
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertThat(origin.statusCode()).isEqualTo(403);
            HttpResponse<String> get = client.send(HttpRequest.newBuilder(URI.create(base + "/mcp"))
                    .header("Authorization", "Bearer " + token).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertThat(get.statusCode()).isEqualTo(405);
            HttpResponse<String> anonymous = client.send(HttpRequest.newBuilder(URI.create(base + "/mcp"))
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertThat(anonymous.statusCode()).isEqualTo(401);
            assertThat(anonymous.headers().firstValue("WWW-Authenticate")).contains("Bearer");
            // ASCII JSON padded to the exact byte limit: size rejection must precede JSON parsing.
            String ping = "{\"jsonrpc\":\"2.0\",\"id\":30,\"method\":\"ping\"}";
            String atLimit = ping + " ".repeat(MAX_REQUEST_BYTES - ping.length());
            assertThat(post(client, base + "/mcp", token, atLimit).statusCode()).isEqualTo(200);
            assertThat(post(client, base + "/mcp", token, atLimit + " ").statusCode()).isEqualTo(413);

            var largeProps = Json.newObject();
            largeProps.putObject("studyInput").put("large", "x".repeat(10000));
            HttpResponse<String> updated = client.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/studies/" + studyId + "/properties"))
                    .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                    .method("PATCH", HttpRequest.BodyPublishers.ofString(Json.stringify(largeProps))).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(updated.statusCode()).isEqualTo(200);
            JsonNode oversized = tool(client, base, token, "get_study", Json.newObject().put("study_id", studyId));
            assertThat(oversized.path("isError").asBoolean()).isTrue();
            assertThat(oversized.path("content").get(0).path("text").asText())
                    .isEqualTo("JATOS API response exceeds the configured size limit");

            HttpResponse<String> revoked = client.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/tokens/" + tokenPair.getLeft().getId()))
                    .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                    .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"active\":false}")).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(revoked.statusCode()).isEqualTo(200);
            assertThat(post(client, base + "/mcp", token, "{\"jsonrpc\":\"2.0\",\"id\":20,\"method\":\"tools/list\"}").statusCode()).isEqualTo(401);
        } finally {
            Helpers.stop(server);
        }
    }

    /**
     * Invokes an MCP tool over HTTP, checks the response envelope and returns its result.
     */
    private JsonNode tool(HttpClient client, String base, String token, String name, JsonNode args) throws Exception {
        var message = Json.newObject().put("jsonrpc", "2.0").put("id", 10).put("method", "tools/call");
        message.putObject("params").put("name", name).set("arguments", args);
        HttpResponse<String> response = post(client, base + "/mcp", token, Json.stringify(message));
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = Json.parse(response.body());
        assertThat(body.has("result")).as(response.body()).isTrue();
        return body.get("result");
    }

    /**
     * Exercises create/update properties and authenticated archive downloads through MCP.
     */
    private void checkWriteTools(HttpClient client, String base, String token, long studyId) throws Exception {
        checkWriteTools(client, base, token, studyId, token);
    }

    private void checkWriteTools(HttpClient client, String base, String token, long studyId, String creatorToken) throws Exception {
        JsonNode created = toolData(client, base, creatorToken, "create_study",
                Json.parse("{\"properties\":{\"title\":\"Created through MCP\"}}"));
        long targetId = created.path("id").asLong();
        assertThat(targetId).isPositive().isNotEqualTo(studyId);
        var updateStudy = Json.newObject().put("study_id", targetId);
        updateStudy.putObject("properties").put("title", "Updated through MCP").putNull("comments");
        assertThat(toolData(client, base, token, "update_study", updateStudy).path("title").asText())
                .isEqualTo("Updated through MCP");

        var componentArgs = Json.newObject().put("study_id", targetId);
        componentArgs.putObject("properties").put("title", "New component").put("htmlFilePath", "index.html");
        JsonNode component = toolData(client, base, token, "create_component", componentArgs);
        var componentUpdate = Json.newObject().put("component_id", component.path("id").asLong());
        componentUpdate.putObject("properties").put("active", false);
        assertThat(toolData(client, base, token, "update_component", componentUpdate).path("active").asBoolean()).isFalse();
        var batchArgs = Json.newObject().put("study_id", targetId);
        batchArgs.putObject("properties").put("title", "New batch");
        JsonNode batch = toolData(client, base, token, "create_batch", batchArgs);
        var batchUpdate = Json.newObject().put("batch_id", batch.path("id").asLong());
        batchUpdate.putObject("properties").put("maxTotalWorkers", 5);
        assertThat(toolData(client, base, token, "update_batch", batchUpdate).path("maxTotalWorkers").asInt()).isEqualTo(5);
        JsonNode exported = toolData(client, base, token, "export_study", Json.newObject().put("study_id", studyId));
        assertThat(exported.path("url").asText()).isEqualTo(base + "/api/v1/studies/" + studyId);
        assertThat(exported.toString()).doesNotContain(token);
        URI download = URI.create(exported.path("url").asText());
        assertThat(client.send(HttpRequest.newBuilder(download).GET().build(), HttpResponse.BodyHandlers.ofString())
                .statusCode()).isEqualTo(401);
        HttpResponse<byte[]> archive = client.send(HttpRequest.newBuilder(download).header("Authorization", "Bearer " + token)
                .GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(archive.statusCode()).isEqualTo(200);
        JsonNode importRequest = toolData(client, base, token, "study_import",
                Json.newObject().put("keep_properties", true).put("keep_assets", true));
        assertThat(importRequest.path("maxFileSizeBytes").asLong()).isEqualTo(Common.getStudyArchiveMaxSize());
        var imported = client.send(HttpRequest.newBuilder(URI.create(importRequest.path("url").asText()))
                .header("Authorization", "Bearer " + token).header("Content-Type", importRequest.path("contentType").asText())
                .POST(HttpRequest.BodyPublishers.ofByteArray(archive.body())).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(imported.statusCode()).as(imported.body()).isEqualTo(200);
        assertThat(Json.parse(imported.body()).path("data").path("id").asLong()).isEqualTo(studyId);

        JsonNode upload = toolData(client, base, token, "upload_study_asset",
                Json.newObject().put("study_id", targetId).put("filepath", "media/my file.bin"));
        assertThat(upload.path("maxFileSizeBytes").asLong()).isEqualTo(Common.getStudyAssetsMaxFileSize());
        byte[] bytes = new byte[]{0, (byte) 255, 42};
        String boundary = "McpUploadTestBoundary";
        var multipart = HttpRequest.BodyPublishers.concat(
                HttpRequest.BodyPublishers.ofString("--" + boundary + "\r\nContent-Disposition: form-data; name=\""
                        + upload.path("fileField").asText() + "\"; filename=\"file.bin\"\r\nContent-Type: application/octet-stream\r\n\r\n"),
                HttpRequest.BodyPublishers.ofByteArray(bytes),
                HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n"));
        var uploaded = client.send(HttpRequest.newBuilder(URI.create(upload.path("url").asText()))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", upload.path("contentType").asText() + "; boundary=" + boundary)
                .POST(multipart).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(uploaded.statusCode()).as(uploaded.body()).isEqualTo(201);
        var downloaded = client.send(HttpRequest.newBuilder(URI.create(upload.path("url").asText()))
                .header("Authorization", "Bearer " + token).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(downloaded.statusCode()).isEqualTo(200);
        assertThat(downloaded.body()).isEqualTo(bytes);
    }

    /**
     * Generates personal links, inspects their paths, toggles access and checks study membership.
     */
    private void checkStudyCodeTools(HttpClient client, String base, String token, String otherToken,
                                     long studyId, long batchId) throws Exception {
        var args = Json.newObject().put("study_id", studyId);
        args.putObject("properties").put("type", "PersonalSingle").put("batchId", batchId)
                .put("amount", 2).put("comment", "MCP participants");
        JsonNode codes = toolData(client, base, token, "get_or_generate_study_codes", args);
        assertThat(codes.size()).isEqualTo(2);
        assertThat(codes.get(0).asText()).isNotEqualTo(codes.get(1).asText());
        var codeArgs = Json.newObject().put("code", codes.get(0).asText());
        JsonNode info = toolData(client, base, token, "get_study_code", codeArgs);
        assertThat(info.path("batchId").asLong()).isEqualTo(batchId);
        assertThat(info.path("comment").asText()).isEqualTo("MCP participants");
        assertThat(info.path("studyLinkPath").asText())
                .isEqualTo(Common.getJatosUrlBasePath() + "publix/" + codes.get(0).asText());
        for (boolean active : new boolean[]{false, true}) {
            var toggle = codeArgs.deepCopy();
            toggle.putObject("properties").put("active", active);
            assertThat(toolData(client, base, token, "set_study_code_active", toggle).path("active").asBoolean())
                    .isEqualTo(active);
            assertThat(toolData(client, base, token, "get_study_code", codeArgs).path("active").asBoolean())
                    .isEqualTo(active);
        }
        assertThat(tool(client, base, otherToken, "get_or_generate_study_codes", args).path("isError").asBoolean()).isTrue();
        assertThat(tool(client, base, otherToken, "get_study_code", codeArgs).path("isError").asBoolean()).isTrue();
        var toggle = codeArgs.deepCopy();
        toggle.putObject("properties").put("active", false);
        assertThat(tool(client, base, otherToken, "set_study_code_active", toggle).path("isError").asBoolean()).isTrue();
        assertThat(toolData(client, base, token, "get_study_code", codeArgs).path("active").asBoolean()).isTrue();
        args.putObject("properties").put("type", "GeneralMultiple");
        JsonNode general = toolData(client, base, token, "get_or_generate_study_codes", args);
        assertThat(toolData(client, base, token, "get_or_generate_study_codes", args)).isEqualTo(general);
        args.putObject("properties").put("type", "MTurk").put("batchId", batchId);
        assertThat(tool(client, base, token, "get_or_generate_study_codes", args).path("isError").asBoolean()).isTrue();
    }

    /**
     * Exercises group discovery and versioned session replacement against the real API.
     */
    private void checkGroupAndSessionTools(Application app, HttpClient client, String base, String token,
                                           String otherToken) throws Exception {
        checkGroupAndSessionTools(app, client, base, token, otherToken, token);
    }

    private void checkGroupAndSessionTools(Application app, HttpClient client, String base, String token,
                                           String otherToken, String creatorToken) throws Exception {
        var create = Json.newObject();
        create.putObject("properties").put("title", "Group session test").put("groupStudy", true);
        long studyId = toolData(client, base, creatorToken, "create_study", create).path("id").asLong();
        long batchId = toolData(client, base, token, "list_batches", Json.newObject().put("study_id", studyId))
                .get(0).path("id").asLong();
        var batchArgs = Json.newObject().put("batch_id", batchId);
        assertThat(toolData(client, base, token, "list_groups", batchArgs).size()).isZero();
        long groupId = app.injector().instanceOf(JpaTransactions.class).withTransaction(em -> {
            var batch = em.find(models.common.Batch.class, batchId);
            var active = new models.common.GroupResult(batch);
            em.persist(active);
            var finished = new models.common.GroupResult(batch);
            finished.setGroupState(models.common.GroupResult.GroupState.FINISHED);
            em.persist(finished);
            em.flush();
            return active.getId();
        });
        JsonNode groups = toolData(client, base, token, "list_groups", batchArgs);
        assertThat(groups.size()).isEqualTo(2);
        assertThat(tool(client, base, otherToken, "list_groups", batchArgs).path("isError").asBoolean()).isTrue();
        for (String kind : new String[]{"batch", "group"}) {
            var readArgs = Json.newObject().put(kind + "_id", kind.equals("batch") ? batchId : groupId);
            String read = "get_" + kind + "_session";
            String update = "update_" + kind + "_session";
            long version = toolData(client, base, token, read, readArgs).path("version").asLong();
            var writeArgs = readArgs.deepCopy().put("version", version);
            var replacement = writeArgs.putObject("properties").put("removedLater", true).putNull("nullable");
            replacement.putObject("nested").putArray("values").add("你好").add(7);
            long updatedVersion = toolData(client, base, token, update, writeArgs).path("version").asLong();
            assertThat(updatedVersion).isGreaterThan(version);
            assertThat(toolData(client, base, token, read, readArgs).path("sessionData")).isEqualTo(replacement);
            assertThat(tool(client, base, token, update, writeArgs).path("isError").asBoolean()).isTrue();
            assertThat(toolData(client, base, token, read, readArgs).path("sessionData")).isEqualTo(replacement);
            writeArgs.put("version", updatedVersion);
            assertThat(tool(client, base, otherToken, read, readArgs).path("isError").asBoolean()).isTrue();
            assertThat(tool(client, base, otherToken, update, writeArgs).path("isError").asBoolean()).isTrue();
            writeArgs.putObject("properties");
            toolData(client, base, token, update, writeArgs);
            assertThat(toolData(client, base, token, read, readArgs).path("sessionData").size()).isZero();
        }
    }

    /**
     * Membership changes grant/revoke access, while user listing remains admin-only.
     */
    private void checkMembershipTools(HttpClient client, String base, String token, String otherToken,
                                      long studyId, long userId) throws Exception {
        JsonNode users = toolData(client, base, token, "list_users", Json.newObject());
        assertThat(users.isArray()).isTrue();
        assertThat(java.util.stream.StreamSupport.stream(users.spliterator(), false)
                .allMatch(JsonNode::isIntegralNumber)).isTrue();
        assertThat(java.util.stream.StreamSupport.stream(users.spliterator(), false).map(JsonNode::asLong).toList()).contains(userId);
        assertThat(tool(client, base, otherToken, "list_users", Json.newObject()).path("isError").asBoolean()).isTrue();
        var selfArgs = Json.newObject().put("user_id", userId);
        assertThat(toolData(client, base, otherToken, "get_user", selfArgs).path("id").asLong()).isEqualTo(userId);
        var createArgs = Json.newObject();
        createArgs.putObject("properties").put("username", "mcp-created-user").put("name", "MCP User")
                .put("password", "McpTest-Password-42!").put("role", "VIEWER");
        assertThat(tool(client, base, otherToken, "add_user", createArgs).path("isError").asBoolean()).isTrue();
        JsonNode created = toolData(client, base, token, "add_user", createArgs);
        assertThat(created.has("password")).isFalse();
        assertThat(created.has("passwordHash")).isFalse();
        var userArgs = Json.newObject().put("user_id", created.path("id").asLong());
        assertThat(tool(client, base, otherToken, "get_user", userArgs).path("isError").asBoolean()).isTrue();
        assertThat(toolData(client, base, token, "get_user", userArgs).path("name").asText()).isEqualTo("MCP User");
        userArgs.putObject("properties").put("name", "Updated MCP User").put("active", false);
        assertThat(tool(client, base, otherToken, "update_user", userArgs).path("isError").asBoolean()).isTrue();
        JsonNode updated = toolData(client, base, token, "update_user", userArgs);
        assertThat(updated.path("name").asText()).isEqualTo("Updated MCP User");
        assertThat(updated.path("active").asBoolean()).isFalse();
        selfArgs.putObject("properties").put("name", "Updated self");
        assertThat(toolData(client, base, otherToken, "update_user", selfArgs).path("name").asText()).isEqualTo("Updated self");
        var studyArgs = Json.newObject().put("study_id", studyId);
        var memberArgs = studyArgs.deepCopy().put("user_id", userId);
        assertThat(tool(client, base, otherToken, "list_study_members", studyArgs).path("isError").asBoolean()).isTrue();
        for (String name : new String[]{"add_study_member", "remove_study_member"}) {
            assertThat(tool(client, base, otherToken, name, memberArgs).path("isError").asBoolean()).isTrue();
        }
        JsonNode added = toolData(client, base, token, "add_study_member", memberArgs);
        assertThat(java.util.stream.StreamSupport.stream(added.path("members").spliterator(), false).map(JsonNode::asLong).toList()).contains(userId);
        assertThat(toolData(client, base, token, "add_study_member", memberArgs)).isEqualTo(added);
        assertThat(toolData(client, base, otherToken, "list_study_members", studyArgs)).isEqualTo(added);
        assertThat(toolData(client, base, otherToken, "get_study", studyArgs).path("id").asLong()).isEqualTo(studyId);
        var activation = studyArgs.deepCopy();
        activation.putObject("properties").put("active", false);
        assertThat(tool(client, base, otherToken, "set_study_active", activation).path("isError").asBoolean()).isTrue();
        assertThat(tool(client, base, otherToken, "update_study", activation).path("isError").asBoolean()).isTrue();
        assertThat(toolData(client, base, token, "set_study_active", activation).path("active").asBoolean()).isFalse();
        activation.withObject("properties").put("active", true);
        toolData(client, base, token, "set_study_active", activation);

        assertThat(tool(client, base, otherToken, "add_study_member", memberArgs).path("isError").asBoolean()).isTrue();
        JsonNode removed = toolData(client, base, otherToken, "remove_study_member", memberArgs);
        assertThat(java.util.stream.StreamSupport.stream(removed.path("members").spliterator(), false).map(JsonNode::asLong).toList()).doesNotContain(userId);
        assertThat(toolData(client, base, token, "remove_study_member", memberArgs)).isEqualTo(removed);
        assertThat(tool(client, base, otherToken, "get_study", studyArgs).path("isError").asBoolean()).isTrue();
    }

    /**
     * Returns the data from a successful tool call, keeping failures informative in integration assertions.
     */
    private JsonNode toolData(HttpClient client, String base, String token, String name, JsonNode args) throws Exception {
        JsonNode result = tool(client, base, token, name, args);
        assertThat(result.path("isError").asBoolean()).as(name + ": " + result).isFalse();
        return result.path("structuredContent").path("data");
    }

    /**
     * Sends an authenticated JSON POST with MCP-compatible Accept headers and a bounded timeout.
     */
    private HttpResponse<String> post(HttpClient client, String url, String token, String body) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .header("MCP-Protocol-Version", VERSION_2025_11_25)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    /**
     * Sends a version-specific MCP request, adding modern metadata and mirrored headers when needed.
     */
    private HttpResponse<String> postVersion(HttpClient client, String url, String token, String body, String version) throws Exception {
        var message = (com.fasterxml.jackson.databind.node.ObjectNode) Json.parse(body);
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20))
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream").header("MCP-Protocol-Version", version);
        if (version.equals(VERSION_2026_07_28)) {
            var params = message.withObject("params");
            params.putObject("_meta").put("io.modelcontextprotocol/protocolVersion", version)
                    .putObject("io.modelcontextprotocol/clientCapabilities");
            request.header("Mcp-Method", message.path("method").asText());
            if (params.has("name")) request.header("Mcp-Name", params.path("name").asText());
        }
        return client.send(request.POST(HttpRequest.BodyPublishers.ofString(Json.stringify(message))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

}
