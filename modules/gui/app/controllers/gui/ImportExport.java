package controllers.gui;

import actions.common.AsyncAction.Async;
import actions.common.AsyncAction.Executor;
import auth.gui.AuthAction.Auth;
import com.fasterxml.jackson.databind.JsonNode;
import general.common.Common;
import http.common.Http.Context;
import http.common.UploadBodyParsers;
import json.common.DefaultJson;
import models.common.Study;
import play.Logger;
import play.Logger.ALogger;
import play.libs.Files.TemporaryFile;
import play.mvc.BodyParser;
import play.mvc.Controller;
import play.mvc.Http;
import play.mvc.Result;
import services.gui.importexport.StudyArchiveImportExport;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.nio.file.Path;

import static messaging.common.FlashMessagingHelper.SUCCESS;
import static models.common.User.Role.SUPERUSER;
import static models.common.User.Role.USER;

/**
 * Controller that cares for import/export of components and studies.
 */
@Singleton
public class ImportExport extends Controller {

    private static final ALogger LOGGER = Logger.of(ImportExport.class);

    private final StudyArchiveImportExport studyArchiveImportExport;
    private final DefaultJson defaultJson;

    @Inject
    ImportExport(StudyArchiveImportExport studyArchiveImportExport,
                 DefaultJson defaultJson) {
        this.studyArchiveImportExport = studyArchiveImportExport;
        this.defaultJson = defaultJson;
    }

    /**
     * POST request that checks whether this is a legitimate import of a JATOS study archive, e.g. if the study or its
     * directory already exists. The actual import happens in the method importStudyConfirmed().
     */
    @Async(Executor.IO)
    @Auth(roles = {USER, SUPERUSER})
    @BodyParser.Of(UploadBodyParsers.StudyArchive.class)
    public Result importStudy(Http.Request request) {
        // Get file from request
        Http.MultipartFormData<TemporaryFile> body = request.body().asMultipartFormData();
        Http.MultipartFormData.FilePart<TemporaryFile> filePart = body == null ? null : body.getFile(Study.STUDY);

        if (filePart == null) {
            return badRequest("File missing");
        }

        if (filePart.getFileSize() > Common.getStudyArchiveMaxSize()) {
            return status(413, "Uploaded file exceeds the configured size limit");
        }

        try {
            Path file = filePart.getRef().path();
            var preview = studyArchiveImportExport.importStudy(file);
            return ok(defaultJson.objAsJsonNode(preview));
        } catch (Exception e) {
            studyArchiveImportExport.cleanupAfterStudyImport();
            throw e;
        }
    }

    /**
     * Confirms and imports the study archive staged by {@link #importStudy(Http.Request)}. Used by the GUI.
     *
     * The JSON request body accepts four flags.
     * <ol>
     *   <li>{@code keepProperties} preserves the installed study properties on update when true. Defaults to false.</li>
     *   <li>{@code keepAssets} preserves installed assets on update when true. Defaults to false. A missing archive
     *       assets directory always preserves installed assets. An empty directory clears them when this flag is false.</li>
     *   <li>{@code keepCurrentAssetsName} keeps the installed directory name when replacing assets. Defaults to true,
     *       which the GUI uses by omitting the flag. Set it to false to use the archive's directory name if supplied.</li>
     *   <li>{@code renameAssets} allows a new study to use an available directory name derived from its UUID when the
     *       requested name is taken. Defaults to false. The GUI sends true when the preview reports a naming conflict.</li>
     * </ol>
     */
    @Async(Executor.IO)
    @Auth(roles = {USER, SUPERUSER})
    public Result importStudyConfirmed(Http.Request request) {
        // Get confirmation: overwrite study's properties and/or study assets
        JsonNode json = request.body().asJson();
        if (json == null
                || json.findPath("keepProperties") == null
                || json.findPath("keepAssets") == null) {
            LOGGER.error(".importStudyConfirmed: " + "JSON is malformed");
            return badRequest("Import of study failed");
        }
        boolean keepProperties = json.findPath("keepProperties").asBoolean();
        boolean keepAssets = json.findPath("keepAssets").asBoolean();
        boolean keepCurrentAssetsName = json.path("keepCurrentAssetsName").asBoolean(true);
        boolean renameAssets = json.findPath("renameAssets").booleanValue();

        long importedStudyId;
        try {
            Study study = studyArchiveImportExport.importStudyConfirmed(keepProperties, keepAssets,
                    keepCurrentAssetsName, renameAssets);
            importedStudyId = study.getId();
        } finally {
            studyArchiveImportExport.cleanupAfterStudyImport();
        }
        String scope = !keepProperties ? (!keepAssets ? "properties and assets" : "properties") : "assets";
        Context.current().response().putFlash(SUCCESS, "Replaced " + scope + " with those from the study archive.");
        return ok(Long.toString(importedStudyId));
    }

    @Async(Executor.IO)
    @Auth(roles = {USER, SUPERUSER})
    public Result cancelStudyImport() {
        studyArchiveImportExport.cancelStudyImport();
        return noContent();
    }

}
