package gui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import http.common.Http.Context;
import models.common.Study;
import org.apache.pekko.stream.javadsl.FileIO;
import org.junit.Test;
import play.libs.Json;
import play.libs.ws.SourceBodyWritable;
import play.libs.ws.WSResponse;
import services.gui.importexport.StudyArchiveImportExport;
import testutils.JatosTest;
import utils.common.IOUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipInputStream;

import static auth.gui.AuthAction.SIGNEDIN_USER;
import static org.junit.Assert.*;

/**
 * Checks that study properties and assets survive archive export and re-import.
 */
public class StudyImportExportIntegrationTest extends JatosTest {

    /**
     * Imports the archive, exports it through the HTTP API, deletes the study and reimports the export. Compares
     * non-hidden study assets byte-for-byte (excluding the {@code .jas} metadata) and checks study, component and batch
     * properties after reimport, ignoring generated IDs and dates.
     */
    @Test
    public void legacyArchiveSurvivesExportDeleteAndReimport() throws Exception {
        Study study = importAndGetExampleStudy();
        JsonNode before = properties(study.getId());
        WSResponse exported = api("/jatos/api/v1/studies/" + study.getId()).get();
        assertEquals(200, exported.getStatus());
        assertTrue(exported.getContentType().startsWith("application/zip"));
        Map<String, byte[]> originalAssets = assets(Files.readAllBytes(Path.of("test/resources/potato_compass.jzip")));
        Map<String, byte[]> exportedAssets = assets(exported.asByteArray());
        assertEquals(originalAssets.keySet(), exportedAssets.keySet());
        originalAssets.forEach((name, bytes) -> assertArrayEquals(name, bytes, exportedAssets.get(name)));
        assertEquals(200, api("/jatos/api/v1/studies/" + study.getId()).delete().getStatus());
        Path archive = Files.createTempFile("jatos-study-roundtrip-", ".jzip");
        try {
            Files.write(archive, exported.asByteArray());
            Context.current().args().put(SIGNEDIN_USER, admin);
            StudyArchiveImportExport service = application.injector().instanceOf(StudyArchiveImportExport.class);
            try {
                service.importStudy(archive);
                Study restored = service.importStudyConfirmed(false, false, false, false);
                assertEquals(before, properties(restored.getId()));
            } finally {service.cleanupAfterStudyImport();}
        } finally {Files.deleteIfExists(archive);}
    }

    @Test
    public void chineseAssetsDirectorySurvivesExportDeleteAndReimport() throws Exception {
        String studies = "/jatos/api/v1/studies";
        String title = "记忆测试 第一组";
        WSResponse created = api(studies).post(Json.newObject().put("title", title));
        assertEquals(created.getBody(), 201, created.getStatus());
        JsonNode study = created.asJson().path("data");
        String uuid = study.path("uuid").asText();
        String directory = "记忆测试_第一组_" + uuid.substring(0, 8);
        assertEquals(directory, study.path("dirName").asText());
        Path folder = IOUtils.generateStudyAssetsPath(directory);
        Path asset = Files.writeString(folder.resolve("说明.html"), "<p>欢迎参加记忆测试</p>");
        byte[] expected = Files.readAllBytes(asset);

        String url = studies + "/" + study.path("id").asLong();
        WSResponse exported = api(url).get();
        assertEquals(200, exported.getStatus());
        byte[] zip = exported.asByteArray();
        assertArrayEquals(expected, assets(zip).get(directory + "/说明.html"));
        assertEquals(200, api(url).delete().getStatus());
        assertFalse(Files.exists(folder));

        Path archive = Files.createTempFile("jatos-chinese-roundtrip-", ".jzip");
        try {
            Files.write(archive, zip);
            WSResponse imported = api(studies).queryParam("renameAssets", "false").raw()
                    .addHeader("Content-Length", Long.toString(zip.length))
                    .setBody(new SourceBodyWritable(FileIO.fromPath(archive), "application/zip"))
                    .execute("POST").toCompletableFuture().get(30, TimeUnit.SECONDS);
            assertEquals(imported.getBody(), 201, imported.getStatus());
            JsonNode restored = imported.asJson().path("data");
            assertEquals(uuid, restored.path("uuid").asText());
            assertEquals(title, restored.path("title").asText());
            assertEquals(directory, restored.path("dirName").asText());
            assertArrayEquals(expected, Files.readAllBytes(asset));
        } finally {Files.deleteIfExists(archive);}
    }

    private JsonNode properties(Long id) {
        WSResponse response = api("/jatos/api/v1/studies/" + id + "/properties")
                .queryParam("withComponentProperties", "true").queryParam("withBatchProperties", "true").get();
        assertEquals(200, response.getStatus());
        JsonNode json = response.asJson().get("data");
        removeGeneratedIds(json);
        return json;
    }

    private void removeGeneratedIds(JsonNode node) {
        if (node.isObject()) ((ObjectNode) node).remove(Arrays.asList("id", "date"));
        node.forEach(this::removeGeneratedIds);
    }

    private Map<String, byte[]> assets(byte[] archive) throws Exception {
        Map<String, byte[]> files = new TreeMap<>();
        try (ZipInputStream zip = new ZipInputStream(new java.io.ByteArrayInputStream(archive))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                String name = entry.getName();
                if (!entry.isDirectory() && !name.endsWith(".jas") && !name.contains("/."))
                    files.put(name, zip.readAllBytes());
            }
        }
        return files;
    }
}
