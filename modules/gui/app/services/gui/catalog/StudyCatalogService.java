package services.gui.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import exceptions.common.FieldValidationException;
import exceptions.common.ImportExportException;
import exceptions.common.JatosException;
import general.common.Common;
import general.common.JatosVersion;
import http.common.HttpUtils;
import models.common.Study;
import models.gui.StagedStudySource;
import models.gui.StudyConnectionsProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import play.libs.Json;
import services.gui.importexport.GitCredentialsResolver;
import services.gui.importexport.GitStudyRepositoryIO;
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
import java.util.List;
import java.util.concurrent.TimeUnit;

import static services.gui.catalog.CatalogException.Reason.*;

@Singleton
public class StudyCatalogService {

    private static final Logger LOGGER = LoggerFactory.getLogger(StudyCatalogService.class);
    private static final long RETRY_DELAY_NANOS = TimeUnit.MINUTES.toNanos(1); // 1 min
    private static final List<String> OPTIONAL_LIST_FIELDS = List.of("tags", "badges", "authors", "testedWithJatosVersions");

    private final CatalogDownload catalogDownload;
    private final StudyImportService studyImportService;
    private final GitStudyRepositoryIO gitStudyRepositoryIO;
    private final IOUtils ioUtils;

    // Last successfully validated catalog, retained if a refresh fails. Null until the first successful fetch.
    private ObjectNode cached;
    // System.nanoTime() at the last successful refresh, used to calculate the age of the cached catalog.
    private long fetchedAt;
    // Automatic requests share a retry delay after a failure, even before the first successful fetch.
    private Long failedAt;

    /**
     * Creates the service with its download, import, Git and file handling dependencies.
     */
    @Inject
    public StudyCatalogService(CatalogDownload catalogDownload,
                               StudyImportService studyImportService,
                               GitStudyRepositoryIO gitStudyRepositoryIO,
                               IOUtils ioUtils) {
        this.catalogDownload = catalogDownload;
        this.studyImportService = studyImportService;
        this.gitStudyRepositoryIO = gitStudyRepositoryIO;
        this.ioUtils = ioUtils;
    }

    /**
     * Refreshes the catalog when requested or due. If the refresh fails, returns the last valid catalog when
     * available.
     */
    public synchronized ObjectNode catalog(boolean refresh) {
        if (refresh || (!cacheIsFresh() && !retryDelayed())) {
            try {
                var bytes = new ByteArrayOutputStream();
                catalogDownload.download(Common.getStudyCatalogFeedUrl(), bytes, Common.getStudyCatalogMaxFeedSize());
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

    /**
     * Checks whether automatic refreshes are paused after a failed download or validation. Prevents JATOS from
     * repeatedly trying to download the Study Catalog when the previous attempt failed.
     */
    private boolean retryDelayed() {
        return failedAt != null && System.nanoTime() - failedAt < RETRY_DELAY_NANOS;
    }

    /**
     * Checks whether the last refresh succeeded and the cached catalog is still within its lifetime.
     */
    private boolean cacheIsFresh() {
        return cached != null
                && failedAt == null
                && System.nanoTime() - fetchedAt < Common.getStudyCatalogCacheDuration().toNanos();
    }

    /**
     * Validates the feed structure and keeps the first valid listing for each study ID.
     */
    static ObjectNode validate(JsonNode feed, String version) {
        JsonNode studies = feed.path("studies");
        if (!feed.path("schemaVersion").isInt() || feed.path("schemaVersion").intValue() != 2
                || !studies.isArray())
            throw new IllegalArgumentException("Unsupported catalog");

        String currentVersion = JatosVersion.normalize(version);
        var valid = Json.newArray();
        var ids = new HashSet<String>();
        for (JsonNode node : studies) {
            if (!(node instanceof ObjectNode study)) continue;
            try {
                validateStudy(study);
                normalizeStudy(study);
                enrichStudy(study, currentVersion);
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
     * Checks the listing and its distribution without changing the supplied fields.
     */
    private static void validateStudy(JsonNode study) {
        String id = study.path("id").textValue();
        var source = study.path("distribution");
        String type = source.path("type").asText();
        if (id == null
                || !id.matches("[a-z0-9]+(?:-[a-z0-9]+)*+")
                || !study.path("title").isTextual()
                || study.path("title").asText().isBlank()
                || !study.path("description").isTextual()
                || !(type.equals("archive") || type.equals("git")))
            throw new IllegalArgumentException("Invalid study listing");
        CatalogDownload.https(source.path("url").asText());

        if (type.equals("git")) {
            var location = new StudyConnectionsProperties.Git();
            location.setUrl(source.get("url").asText());
            location.setRef(source.path("ref").textValue());
            if ((source.has("ref") && !source.get("ref").isTextual()) || !location.validate().isEmpty())
                throw new IllegalArgumentException("Invalid Git location");
        }
        for (String field : OPTIONAL_LIST_FIELDS) {
            if (!study.has(field)) continue;
            if (!study.get(field).isArray()) throw new IllegalArgumentException("Invalid " + field);
            for (JsonNode item : study.get(field)) {
                boolean valid = switch (field) {
                    case "authors" -> item.path("name").isTextual();
                    case "testedWithJatosVersions" -> JatosVersion.isNormalized(item.asText(""));
                    default -> item.isTextual();
                };
                if (!valid) throw new IllegalArgumentException("Invalid " + field);
            }
        }
        if (study.has("minJatosVersion") && !JatosVersion.isNormalized(study.get("minJatosVersion").asText("")))
            throw new IllegalArgumentException("Invalid minimum version");
    }

    /**
     * Supplies empty lists for missing fields and removes screenshots without a text URL.
     */
    private static void normalizeStudy(ObjectNode study) {
        for (String field : OPTIONAL_LIST_FIELDS) {
            if (!study.has(field)) study.putArray(field);
        }
        if (!study.path("screenshot").path("url").isTextual()) study.remove("screenshot");
    }

    /**
     * Adds version compatibility and Git access flags for this JATOS installation.
     */
    private static void enrichStudy(ObjectNode study, String currentVersion) {
        var source = study.get("distribution");
        if (source.get("type").asText().equals("git")) {
            String origin = HttpUtils.getGitOriginFromRepositoryUrl(source.get("url").asText());
            study.put("gitOriginAllowed", Common.getStudyCatalogAllowedGitOrigins().contains(origin));
        }
        String minimum = study.path("minJatosVersion").asText("");
        study.put("compatible", minimum.isEmpty() || JatosVersion.compare(currentVersion, minimum) >= 0);
    }

    /**
     * Looks up a study for import. In a multi-node installation, another node may have shown the user a newer catalog.
     * If this node cannot find the study ID, it refreshes once even if its cache has not expired.
     */
    private synchronized JsonNode listing(String id) {
        boolean refreshOnMiss = cacheIsFresh();
        if (refreshOnMiss) {
            JsonNode study = findStudy(cached, id);
            if (study != null) return study;
        }
        JsonNode study = findStudy(catalog(refreshOnMiss), id);
        if (study == null) throw new CatalogException(UNKNOWN_STUDY);
        return study;
    }

    /**
     * Returns the listing with the given ID, or null if the catalog has no match.
     */
    private static JsonNode findStudy(JsonNode catalog, String id) {
        for (JsonNode study : catalog.get("studies")) {
            if (study.get("id").asText().equals(id)) return study;
        }
        return null;
    }

    /**
     * Imports a compatible catalog study as an independent clone from Git or an archive.
     */
    public Study importStudy(String id) throws IOException {
        JsonNode study = listing(id);
        if (!study.get("compatible").asBoolean()) throw new CatalogException(INCOMPATIBLE);
        JsonNode source = study.get("distribution");
        String url = source.get("url").asText();
        if (source.get("type").asText().equals("git"))
            return importStudyFromGit(url, source.path("ref").asText(""));
        return importStudyArchive(url);
    }

    /**
     * Fetches the selected revision anonymously from an allowed origin and imports it without a Git connection.
     */
    private Study importStudyFromGit(String url, String ref) {
        String origin = HttpUtils.getGitOriginFromRepositoryUrl(url);
        if (!Common.getStudyCatalogAllowedGitOrigins().contains(origin)) throw new CatalogException(GIT_BLOCKED);

        StagedStudySource content;
        try (var credentials = GitCredentialsResolver.resolveForCatalog(origin)) {
            content = gitStudyRepositoryIO.stage(url, ref, credentials).content();
        } catch (FieldValidationException e) {
            throw new CatalogException(GIT_REF, e);
        } catch (IOException e) {
            throw new CatalogException(GIT_FETCH, e);
        }
        try {
            if (content.getProperties().isEmpty()) throw new CatalogException(INVALID_GIT_STUDY);
            return studyImportService.importAsClone(content);
        } catch (ImportExportException e) {
            throw new CatalogException(INVALID_GIT_STUDY, e);
        } finally {
            cleanup(content.getDirectory());
        }
    }

    /**
     * Downloads and extracts the archive within the configured limits and checks its layout before cloning.
     */
    private Study importStudyArchive(String archiveUrl) throws IOException {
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
            cleanup(work);
        }
    }

    /**
     * Removes temporary files and logs cleanup failures so they cannot mask the import outcome.
     */
    private void cleanup(Path work) {
        try {
            IOUtils.deleteRecursivelyIfExists(work);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Could not remove temporary study catalog directory {}", work, e);
        }
    }
}
