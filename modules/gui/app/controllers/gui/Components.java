package controllers.gui;

import actions.common.AsyncAction.Async;
import actions.common.TransactionalAction.Transactional;
import auth.gui.AuthAction.Auth;
import daos.common.ComponentDao;
import daos.common.StudyDao;
import daos.common.StudyLinkDao;
import general.common.Common;
import http.common.Http.Context;
import messaging.common.RequestScopeMessaging;
import models.common.*;
import play.mvc.Controller;
import play.mvc.Result;
import services.gui.AuthorizationService;
import services.gui.BatchService;
import services.gui.ComponentService;

import javax.inject.Inject;
import javax.inject.Singleton;

import static actions.common.AsyncAction.Executor;
import static auth.gui.AuthAction.SIGNEDIN_USER;
import static models.common.User.Role.*;

/**
 * Controller that deals with all requests regarding Components within the JATOS GUI.
 */
@Singleton
public class Components extends Controller {

    private final AuthorizationService authorizationService;
    private final ComponentService componentService;
    private final BatchService batchService;
    private final StudyDao studyDao;
    private final StudyLinkDao studyLinkDao;
    private final ComponentDao componentDao;

    @Inject
    Components(AuthorizationService authorizationService,
               ComponentService componentService,
               BatchService batchService,
               StudyDao studyDao,
               StudyLinkDao studyLinkDao,
               ComponentDao componentDao) {
        this.authorizationService = authorizationService;
        this.componentService = componentService;
        this.batchService = batchService;
        this.studyDao = studyDao;
        this.studyLinkDao = studyLinkDao;
        this.componentDao = componentDao;
    }

    /**
     * Runs a single component (in opposite to the whole study). Can run the component in multiple frames in parallel.
     * Uses a JatosWorker and the given batch. Redirects to /publix/runx.
     */
    @Async(Executor.IO)
    @Auth(roles = {USER, SUPERUSER})
    public Result runComponent(Long studyId, Long componentId, Long batchId, Long frames, Long hSplit, Long vSplit) {
        User signedinUser = Context.current().args().get(SIGNEDIN_USER);
        Study study = studyDao.findById(studyId);
        Batch batch = batchService.fetchBatch(batchId, study);
        Component component = componentDao.findById(componentId);

        authorizationService.canUserAccessStudy(study, signedinUser);
        authorizationService.canUserAccessBatch(batch, signedinUser);
        authorizationService.canUserAccessComponent(component, signedinUser);

        if (component.getHtmlFilePath() == null || component.getHtmlFilePath().trim().isEmpty()) {
            String errorMsg = "Component " + componentId + "'s HTML file path is empty.";
            return badRequest(errorMsg);
        }

        // Get a StudyLink, generate run URL, specify a component in session and redirect to jatos-publix to start the study
        StudyLink studyLink = studyLinkDao.findByBatchAndWorker(batch, signedinUser.getWorker())
                .orElseGet(() -> studyLinkDao.persist(new StudyLink(batch, signedinUser.getWorker())));
        String runUrl = Common.getJatosUrlBasePath() + "publix/runx?code=" + studyLink.getStudyCode()
                + "&frames=" + frames + "&hSplit=" + hSplit + "&vSplit=" + vSplit;
        Context.current().response().putSession("jatos_run", "RUN_COMPONENT_START");
        Context.current().response().putSession("run_component_uuid", component.getUuid());
        return redirect(runUrl);
    }

    /**
     * GET a request to clone a component.
     */
    @Async(Executor.IO)
    @Auth(roles = {USER, SUPERUSER})
    @Transactional
    public Result cloneComponent(Long studyId, Long componentId) {
        Study study = studyDao.findById(studyId);
        User signedinUser = Context.current().args().get(SIGNEDIN_USER);
        Component component = componentDao.findById(componentId);
        authorizationService.canUserAccessStudy(study, signedinUser, true);
        authorizationService.canUserAccessComponent(component, signedinUser);

        Component clone = componentService.cloneWholeComponent(component);
        componentService.createAndPersistComponent(study, clone);
        return ok(RequestScopeMessaging.asJson());
    }

}
