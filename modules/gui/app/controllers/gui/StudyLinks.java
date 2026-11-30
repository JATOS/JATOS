package controllers.gui;

import actions.common.AsyncAction.Async;
import actions.common.AsyncAction.Executor;
import actions.common.TransactionalAction.Transactional;
import auth.gui.AuthAction.Auth;
import com.fasterxml.jackson.databind.JsonNode;
import daos.common.*;
import daos.common.worker.WorkerDao;
import exceptions.common.ForbiddenException;
import exceptions.common.NotFoundException;
import http.common.Http.Context;
import json.common.DefaultJson;
import json.common.DomainJsonMapper;
import models.common.*;
import models.common.GroupResult.GroupState;
import models.common.workers.Worker;
import models.common.workers.WorkerType;
import play.mvc.Controller;
import play.mvc.Http;
import play.mvc.Result;
import services.gui.*;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static auth.gui.AuthAction.SIGNEDIN_USER;
import static controllers.gui.actionannotations.SaveLastVisitedPageUrlAction.SaveLastVisitedPageUrl;
import static models.common.User.Role.*;

/**
 * Controller for all actions regarding study links, batches, and workers within the JATOS GUI.
 */
@Singleton
public class StudyLinks extends Controller {

    private final AuthorizationService authorizationService;
    private final WorkerService workerService;
    private final GroupService groupService;
    private final BreadcrumbsService breadcrumbsService;
    private final StudyDao studyDao;
    private final BatchDao batchDao;
    private final WorkerDao workerDao;
    private final StudyResultDao studyResultDao;
    private final GroupResultDao groupResultDao;
    private final StudyLinkDao studyLinkDao;
    private final DefaultJson defaultJson;
    private final DomainJsonMapper domainJsonMapper;

    @Inject
    StudyLinks(AuthorizationService authorizationService,
               WorkerService workerService,
               GroupService groupService,
               BreadcrumbsService breadcrumbsService,
               StudyDao studyDao,
               BatchDao batchDao,
               WorkerDao workerDao,
               StudyResultDao studyResultDao,
               GroupResultDao groupResultDao,
               StudyLinkDao studyLinkDao,
               DefaultJson defaultJson,
               DomainJsonMapper domainJsonMapper) {
        this.authorizationService = authorizationService;
        this.workerService = workerService;
        this.groupService = groupService;
        this.breadcrumbsService = breadcrumbsService;
        this.studyDao = studyDao;
        this.batchDao = batchDao;
        this.workerDao = workerDao;
        this.studyResultDao = studyResultDao;
        this.groupResultDao = groupResultDao;
        this.studyLinkDao = studyLinkDao;
        this.defaultJson = defaultJson;
        this.domainJsonMapper = domainJsonMapper;
    }

    /**
     * GET request to get the Study Links page
     */
    @Async(Executor.IO)
    @Auth(roles = {VIEWER, USER, SUPERUSER})
    @SaveLastVisitedPageUrl
    public Result studyLinks(Http.Request request, Long studyId) {
        Study study = studyDao.findById(studyId);
        User signedinUser = Context.current().args().get(SIGNEDIN_USER);
        authorizationService.canUserAccessStudy(study, signedinUser);

        String breadcrumbs = breadcrumbsService.generateForStudy(study, BreadcrumbsService.STUDY_LINKS);
        return ok(views.html.gui.studyLinks.studyLinks.render(signedinUser, breadcrumbs, study, request.asScala()));
    }

    /**
     * GET request that returns Batch data belonging to the given study as JSON. It includes the count of its
     * StudyResults and GroupResults.
     */
    @Async(Executor.IO)
    @Auth(roles = {VIEWER, USER, SUPERUSER})
    public Result batchById(Long studyId, Long batchId) {
        Study study = studyDao.findById(studyId);
        Batch batch = batchDao.findById(batchId);
        User signedinUser = Context.current().args().get(SIGNEDIN_USER);
        authorizationService.canUserAccessStudy(study, signedinUser);
        authorizationService.canUserAccessBatch(batch, signedinUser);

        Integer resultCount = studyResultDao.countByBatchExcludingWorkerType(batch, WorkerType.JATOS);
        Integer groupCount = groupResultDao.countByBatch(batch);
        return ok(domainJsonMapper.getBatchByStudyForUI(batch, resultCount, groupCount));
    }

    /**
     * GET request that returns the data of all Batches of the given study as JSON. It includes the count of their
     * StudyResults, the count of their GroupResults, and the count of their Workers.
     */
    @Async(Executor.IO)
    @Auth(roles = {VIEWER, USER, SUPERUSER})
    public Result batchesByStudy(Long studyId) {
        Study study = studyDao.findByIdWithBatches(studyId);
        User signedinUser = Context.current().args().get(SIGNEDIN_USER);
        authorizationService.canUserAccessStudy(study, signedinUser);

        List<Batch> batchList = study.getBatchList();
        List<Integer> resultCountList = new ArrayList<>();
        batchList.forEach(batch -> resultCountList.add(studyResultDao.countByBatchExcludingWorkerType(batch, WorkerType.JATOS)));
        List<Integer> groupCountList = new ArrayList<>();
        batchList.forEach(batch -> groupCountList.add(groupResultDao.countByBatch(batch)));
        return ok(domainJsonMapper.allBatchesByStudyForUI(batchList, resultCountList, groupCountList));
    }

    /**
     * GET request to toggle the group state FIXED / STARTED
     */
    @Async(Executor.IO)
    @Auth(roles = {USER, SUPERUSER})
    @SuppressWarnings("unused")
    public Result toggleGroupFixed(Long studyId, Long groupResultId, boolean fixed) {
        GroupResult groupResult = groupResultDao.findByIdWithBatch(groupResultId);
        User signedinUser = Context.current().args().get(SIGNEDIN_USER);
        authorizationService.canUserAccessGroupResult(groupResult, signedinUser);

        GroupState result = groupService.toggleGroupFixed(groupResult, fixed);
        return ok(defaultJson.objAsJsonNode(result));
    }

    /**
     * GET request that returns a JSON object use in the Study Links page with a list of data aggregated from StudyLink,
     * Worker, and Batch
     */
    @Async(Executor.IO)
    @Auth(roles = {VIEWER, USER, SUPERUSER})
    public Result studyLinksSetupData(Long studyId, Long batchId) {
        Study study = studyDao.findById(studyId);
        User signedinUser = Context.current().args().get(SIGNEDIN_USER);
        Batch batch = batchDao.findByIdWithStudy(batchId);
        authorizationService.canUserAccessStudy(study, signedinUser);
        authorizationService.canUserAccessBatch(batch, signedinUser);

        Map<WorkerType, Integer> studyResultCountsPerType = studyResultDao.countByBatchForAllWorkerTypes(batch);
        Integer personalSingleLinkCount = studyLinkDao.countByBatchAndWorkerType(batch, WorkerType.PERSONAL_SINGLE);
        Integer personalMultipleLinkCount = studyLinkDao
                .countByBatchAndWorkerType(batch, WorkerType.PERSONAL_MULTIPLE);
        JsonNode studyLinksSetupData = domainJsonMapper.studyLinksSetupData(batch, studyResultCountsPerType,
                personalSingleLinkCount, personalMultipleLinkCount);
        return ok(studyLinksSetupData);
    }

    /**
     * GET request that returns a JSON object used in the Study Links page to fill the study links table for the
     * Personal type workers
     */
    @Async(Executor.IO)
    @Auth(roles = {VIEWER, USER, SUPERUSER})
    public Result studyLinksData(Long studyId, Long batchId, String workerType) {
        Study study = studyDao.findById(studyId);
        Batch batch = batchDao.findById(batchId);
        User signedinUser = Context.current().args().get(SIGNEDIN_USER);
        authorizationService.canUserAccessStudy(study, signedinUser);
        authorizationService.canUserAccessBatch(batch, signedinUser);
        WorkerType standardizedWorkerType = WorkerType.fromWireValue(workerType);

        List<StudyLink> studyLinkList = studyLinkDao.findAllByBatchAndWorkerType(batch, standardizedWorkerType);
        return ok(domainJsonMapper.studyLinksData(studyLinkList));
    }

    /**
     * POST request to change a Worker's comment. Traditionally, comments are stored with the Worker and not with the
     * StudyLink.
     */
    @Async(Executor.IO)
    @Auth(roles = {USER, SUPERUSER})
    @Transactional
    public Result editWorkerComment(Http.Request request, Long workerId) {
        User signedinUser = Context.current().args().get(SIGNEDIN_USER);
        Worker worker = workerDao.findById(workerId);
        try {
            authorizationService.canUserAccessWorker(signedinUser, worker);
        } catch (NotFoundException | ForbiddenException e) {
            return forbidden("User is not allowed to access this Worker");
        }
        if (!request.body().asFormUrlEncoded().containsKey("comment")) {
            return badRequest("No comment provided.");
        }

        String comment = request.body().asFormUrlEncoded().get("comment")[0];
        worker.setComment(comment);
        workerService.validateWorker(worker);
        workerDao.merge(worker);
        return ok();
    }

}
