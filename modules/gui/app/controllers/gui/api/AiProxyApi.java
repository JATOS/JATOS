package controllers.gui.api;

import actions.common.AsyncAction.Async;
import actions.common.AsyncAction.Executor;
import actions.common.TransactionalAction.Transactional;
import auth.gui.AuthAction.Auth;
import configuration.common.AiProvider;
import configuration.common.AiProxyConfigurationService;
import daos.common.StudyDao;
import daos.common.UserDao;
import general.common.ApiEnvelope;
import exceptions.common.ForbiddenException;
import exceptions.common.NotFoundException;
import http.common.Http.Context;
import models.common.Study;
import models.common.User;
import play.mvc.BodyParser;
import play.mvc.Controller;
import play.mvc.Http;
import play.mvc.Result;
import services.gui.ApiService;
import services.gui.AuthorizationService;
import services.gui.StudyService;

import javax.inject.Inject;

import static auth.gui.AuthAction.AuthMethod.Type.SESSION;
import static auth.gui.AuthAction.AuthMethod.Type.TOKEN;
import static auth.gui.AuthAction.SIGNEDIN_USER;
import static models.common.User.Role.*;

/**
 * Manages AI proxy configuration - it doesn't handle the actual proxy.
 */
public class AiProxyApi extends Controller {

    private final StudyService studyService;
    private final StudyDao studyDao;
    private final UserDao userDao;
    private final AuthorizationService authorizationService;
    private final AiProxyConfigurationService aiProxyConfigurationService;
    private final ApiService apiService;

    @Inject
    AiProxyApi(StudyService studyService,
               StudyDao studyDao,
               UserDao userDao,
               AuthorizationService authorizationService,
               AiProxyConfigurationService aiProxyConfigurationService,
               ApiService apiService) {
        this.studyService = studyService;
        this.studyDao = studyDao;
        this.userDao = userDao;
        this.authorizationService = authorizationService;
        this.aiProxyConfigurationService = aiProxyConfigurationService;
        this.apiService = apiService;
    }

    @Async(Executor.IO)
    @Transactional
    @Auth(roles = {USER, SUPERUSER}, types = {TOKEN, SESSION})
    @BodyParser.Of(ApiJsonBodyParser.class)
    public Result getOrUpdateStudyAiProxyConfiguration(Http.Request request, String id, String provider) {
        AiProvider aiProvider = AiProvider.fromKey(provider);
        Study study = studyService.getStudyFromIdOrUuid(id);
        User user = Context.current().args().get(SIGNEDIN_USER);
        authorizationService.checkStudyOwner(study, user, false);

        if (request.method().equals("PATCH")) {
            study = studyDao.findByIdAndLock(study.getId());
            authorizationService.checkStudyOwner(study, user, false);
            var configuration = aiProxyConfigurationService.update(
                    study.getConfiguration(),
                    apiService.getJsonFromBody(request),
                    "study",
                    aiProvider.encryptionContext(study, user),
                    aiProvider);
            study.setConfiguration(configuration);
        }

        var status = aiProxyConfigurationService.status(study, study.getOwner(), aiProvider);
        return ok(ApiEnvelope.wrap(status).asJsonNode());
    }

    @Async(Executor.IO)
    @Transactional
    @Auth(roles = {VIEWER, USER, ADMIN, SUPERUSER}, types = {TOKEN, SESSION})
    @BodyParser.Of(ApiJsonBodyParser.class)
    public Result getOrUpdateUserAiProxyConfiguration(Http.Request request, Long id, String provider) {
        AiProvider aiProvider = AiProvider.fromKey(provider);
        User signedin = Context.current().args().get(SIGNEDIN_USER);
        User user = userDao.findById(id);
        if (user == null) throw new NotFoundException("User doesn't exist.");
        if (!user.equals(signedin)) throw new ForbiddenException("You can only access your own AI proxy configuration.");
        if (request.method().equals("PATCH")) {
            user = userDao.findByUsernameAndLock(user.getUsername());
            if (user == null) throw new NotFoundException("User doesn't exist.");
            var configuration = aiProxyConfigurationService.update(
                    user.getConfiguration(),
                    apiService.getJsonFromBody(request),
                    "user",
                    aiProvider.encryptionContext(null, user),
                    aiProvider);
            user.setConfiguration(configuration);
        }
        var status = aiProxyConfigurationService.status(null, user, aiProvider);
        return ok(ApiEnvelope.wrap(status).asJsonNode());
    }
}
