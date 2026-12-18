package services.gui.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import exceptions.common.ImportExportException;
import exceptions.common.JatosException;
import general.common.Common;
import general.common.JatosVersion;
import models.common.Study;
import models.gui.StagedStudySource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import play.libs.Json;
import services.gui.importexport.StudyArchiveImportExport;
import services.gui.importexport.StudyImportService;
import utils.common.IOUtils;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.concurrent.TimeUnit;

import static services.gui.catalog.CatalogException.Reason.*;

@Singleton
public class StudyCatalogService {

    private static final Logger LOGGER = LoggerFactory.getLogger(StudyCatalogService.class);
    private static final long RETRY_DELAY_NANOS = TimeUnit.MINUTES.toNanos(1);

    private final CatalogDownload catalogDownload;
    private final StudyImportService studyImportService;
    private final IOUtils ioUtils;

    // Last successfully validated catalog, retained if a refresh fails. Null until the first successful fetch.
    private ObjectNode cached;
    // System.nanoTime() at the last successful refresh, used to calculate the age of the cached catalog.
    private long fetchedAt;
    // Automatic requests share a retry delay after a failure, even before the first successful fetch.
    private Long failedAt;

    @Inject
    public StudyCatalogService(CatalogDownload catalogDownload, StudyImportService studyImportService, IOUtils ioUtils) {
        this.catalogDownload = catalogDownload;
        this.studyImportService = studyImportService;
        this.ioUtils = ioUtils;
    }

    public synchronized ObjectNode catalog(boolean refresh) throws IOException {
        if (refresh || (!cacheIsFresh() && !retryDelayed())) {
            try {
                var bytes = new ByteArrayOutputStream();
                catalogDownload.download(Common.getStudyCatalogUrl(), bytes, Common.getStudyCatalogMaxFeedSize());
                try {
                    cached = validate(Json.parse(bytes.toByteArray()), Common.getJatosVersion());
                } catch (RuntimeException e) {
                    throw new CatalogException(INVALID_CATALOG, e);
                }
                fetchedAt = System.nanoTime();
                failedAt = null;
            } catch (IOException | RuntimeException e) {
                failedAt = System.nanoTime();
                if (cached == null) {
                    if (e instanceof CatalogException failure) throw failure;
                    throw new CatalogException(UNAVAILABLE, e);
                }
            }
        }
        if (cached == null) throw new CatalogException(UNAVAILABLE);
        return Json.newObject().put("stale", failedAt != null).set("studies", cached.get("studies"));
    }

    private boolean retryDelayed() {
        return failedAt != null && System.nanoTime() - failedAt < RETRY_DELAY_NANOS;
    }

    private boolean cacheIsFresh() {
        return cached != null && failedAt == null && System.nanoTime() - fetchedAt < Common.getStudyCatalogCacheDuration().toNanos();
    }

    static ObjectNode validate(JsonNode feed, String version) {
        JsonNode studies = feed.path("studies");
        if (!feed.path("schemaVersion").isInt() || feed.path("schemaVersion").intValue() != 2
                || !studies.isArray())
            throw new IllegalArgumentException("Unsupported catalog");

        String currentVersion = JatosVersion.normalize(version);
        var valid = Json.newArray();
        var ids = new HashSet<String>();
        for (JsonNode study : studies) {
            try {
                validateStudy(study, currentVersion);
                if (ids.add(study.get("id").asText())) valid.add(study);
            } catch (IllegalArgumentException ignored) {
                // Report skipped entries together to avoid flooding the log on a malformed feed.
            }
        }
        if (valid.size() != studies.size()) {
            LOGGER.warn("Skipped {} invalid or duplicate study catalog entries",
                    studies.size() - valid.size());
            if (valid.isEmpty()) throw new IllegalArgumentException("No valid studies in catalog");
        }
        return ((ObjectNode) feed).set("studies", valid);
    }

    /**
     * Simple study entry validation. A faulty entry is excluded.
     */
    private static void validateStudy(JsonNode study, String version) {
        String id = study.path("id").textValue();
        var source = study.path("distribution");
        String type = source.path("type").asText();
        if (id == null || !id.matches("[a-z0-9]+(?:-[a-z0-9]+)*+")
                || !study.path("title").isTextual() || study.path("title").asText().isBlank()
                || !study.path("description").isTextual() || !(type.equals("archive") || type.equals("git")))
            throw new IllegalArgumentException("Invalid study listing");
        CatalogDownload.https(source.path("url").asText());

        ObjectNode entry = (ObjectNode) study;
        for (String field : new String[]{"tags", "badges", "authors"}) {
            if (!study.has(field)) entry.putArray(field);
            if (!entry.path(field).isArray()) throw new IllegalArgumentException("Invalid " + field);
            for (JsonNode item : entry.path(field)) {
                if (field.equals("authors") ? !item.path("name").isTextual() : !item.isTextual())
                    throw new IllegalArgumentException("Invalid " + field);
            }
        }
        if (!study.path("screenshot").path("url").isTextual()) entry.remove("screenshot");
        String minimum = study.path("minJatosVersion").asText("");
        if (study.has("minJatosVersion") && !JatosVersion.isNormalized(minimum))
            throw new IllegalArgumentException("Invalid minimum version");
        entry.put("compatible", minimum.isEmpty() || JatosVersion.compare(version, minimum) >= 0);
    }

    private synchronized JsonNode listing(String id) throws IOException {
        // Another node may have shown a newer catalog. Refresh once on a cache miss.
        boolean refreshOnMiss = cacheIsFresh();
        if (refreshOnMiss) {
            JsonNode study = findStudy(cached, id);
            if (study != null) return study;
        }
        JsonNode study = findStudy(catalog(refreshOnMiss), id);
        if (study == null) throw new CatalogException(UNKNOWN_STUDY);
        return study;
    }

    private static JsonNode findStudy(JsonNode catalog, String id) {
        for (JsonNode study : catalog.get("studies")) {
            if (study.get("id").asText().equals(id)) return study;
        }
        return null;
    }

    public Study importStudy(String id) throws IOException {
        JsonNode study = listing(id);
        if (!study.get("compatible").asBoolean()) throw new CatalogException(INCOMPATIBLE);
        JsonNode source = study.get("distribution");
        if (!source.get("type").asText().equals("archive")) throw new CatalogException(GIT);
        return importArchive(source.get("url").asText());
    }

    private Study importArchive(String archiveUrl) throws IOException {
        Path work = Files.createTempDirectory(IOUtils.tmpDir(), "study-catalog-");
        try {
            Path archive = work.resolve("study.zip");
            try (var output = Files.newOutputStream(archive)) {
                long limit = Math.min(Common.getStudyCatalogMaxDownloadSize(), Common.getStudyArchiveMaxSize());
                catalogDownload.download(archiveUrl, output, limit);
            }
            Path content;
            try {
                content = StudyArchiveImportExport.extractStudyArchive(archive, work.resolve("content"));
            } catch (JatosException e) {
                throw new CatalogException(INVALID_ARCHIVE, e);
            }
            Path[] properties = ioUtils.findFiles(content, "", ".jas");
            Path[] assets = ioUtils.findDirectories(content);
            if (properties.length != 1 || !Files.isRegularFile(properties[0]) || assets.length > 1)
                throw new CatalogException(INVALID_ARCHIVE);
            if (StudyArchiveImportExport.exceedsPropertiesSizeLimit(properties[0]))
                throw new CatalogException(PROPERTIES_TOO_LARGE);
            return studyImportService.importAsClone(new StagedStudySource(work, properties[0],
                    assets.length == 0 ? null : assets[0]));
        } catch (ImportExportException e) {
            throw new CatalogException(INVALID_ARCHIVE, e);
        } finally {
            // The import may already have committed. Cleanup must not change its outcome.
            try {
                IOUtils.deleteRecursivelyIfExists(work);
            } catch (IOException | RuntimeException e) {
                LOGGER.warn("Could not remove temporary study catalog directory {}", work, e);
            }
        }
    }
}
