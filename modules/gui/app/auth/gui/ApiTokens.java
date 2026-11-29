package auth.gui;

import actions.common.AsyncAction.Executor;
import auth.gui.AuthAction.Auth;
import com.google.common.base.Strings;
import http.common.Http.Context;
import models.common.User;
import org.jsoup.Jsoup;
import org.jsoup.safety.Safelist;
import play.mvc.Controller;
import play.mvc.Result;
import services.gui.ApiTokenService;

import javax.inject.Inject;
import javax.inject.Singleton;

import static actions.common.AsyncAction.Async;
import static auth.gui.AuthAction.SIGNEDIN_USER;
import static models.common.User.Role.*;

/**
 * All JATOS GUI endpoints concerning API tokens (personal access tokens)
 */
@Singleton
public class ApiTokens extends Controller {

    private final ApiTokenService apiTokenService;

    @Inject
    ApiTokens(ApiTokenService apiTokenService) {
        this.apiTokenService = apiTokenService;
    }

    @Async(Executor.IO)
    @Auth(roles = {VIEWER, USER, ADMIN, SUPERUSER})
    public Result generate(String name, Integer expires) {
        User signedinUser = Context.current().args().get(SIGNEDIN_USER);
        if (Strings.isNullOrEmpty(name)) return badRequest("Name must not be empty");
        if (!Jsoup.isValid(name, Safelist.none())) return badRequest("No HTML allowed");
        if (expires == null || expires < 0) return badRequest("Expiration must be >= 0");
        Integer expiresWithNull = expires == 0 ? null : expires; // 0 => null and means the token never expires
        String apiTokenStr = apiTokenService.create(signedinUser, name, expiresWithNull).getRight();
        return ok(apiTokenStr);
    }

}