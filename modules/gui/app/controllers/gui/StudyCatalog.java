package controllers.gui;

import actions.common.AsyncAction.Async;
import actions.common.AsyncAction.Executor;
import auth.gui.AuthAction.Auth;
import general.common.Common;
import models.common.Study;
import play.libs.Json;
import play.mvc.Controller;
import play.mvc.Result;
import services.gui.catalog.CatalogException;
import services.gui.catalog.StudyCatalogService;
import services.gui.importexport.GitStudyRepositoryIO.GitStudyException;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.io.IOException;

import static models.common.User.Role.SUPERUSER;
import static models.common.User.Role.USER;

@Singleton
public class StudyCatalog extends Controller {

    private final StudyCatalogService studyCatalogService;

    @Inject
    StudyCatalog(StudyCatalogService studyCatalogService) {
        this.studyCatalogService = studyCatalogService;
    }

    @Async(Executor.IO)
    @Auth(roles = {USER, SUPERUSER})
    public Result list(boolean refresh) {
        if (!Common.isStudyCatalogEnabled()) return notFound();
        try {
            return ok(studyCatalogService.catalog(refresh))
                    .withHeader("Cache-Control", "no-store");
        } catch (RuntimeException e) {
            String message = e instanceof CatalogException ? e.getMessage() : "Could not load the study catalog.";
            return status(503, Json.newObject().put("catalogError", message));
        }
    }

    @Async(Executor.IO)
    @Auth(roles = {USER, SUPERUSER})
    public Result importStudy(String id) {
        if (!Common.isStudyCatalogEnabled()) return notFound();
        try {
            Study study = studyCatalogService.importStudy(id);
            return ok(Json.newObject().put("id", study.getId()));
        } catch (CatalogException | GitStudyException e) {
            return badRequest(Json.newObject().put("catalogError", e.getMessage()));
        } catch (IOException | RuntimeException e) {
            return badRequest(Json.newObject().put("catalogError", "Could not import this study."));
        }
    }
}
