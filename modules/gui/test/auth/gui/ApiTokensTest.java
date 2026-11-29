package auth.gui;

import http.common.Http.Context;
import models.common.ApiToken;
import models.common.User;
import org.apache.commons.lang3.tuple.Pair;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import play.mvc.Result;
import play.test.Helpers;
import services.gui.ApiTokenService;

import static auth.gui.AuthAction.SIGNEDIN_USER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static play.mvc.Http.Status.*;
import static play.test.Helpers.contentAsString;

/**
 * Unit tests for ApiTokens controller.
 */
public class ApiTokensTest {

    private ApiTokenService apiTokenService;
    private ApiTokens apiTokens;

    private User user;

    @Before
    public void setUp() {
        apiTokenService = mock(ApiTokenService.class);
        apiTokens = new ApiTokens(apiTokenService);

        user = new User();
        user.setUsername("alice");

        setCurrentContextWithSignedinUser(user);
    }

    @After
    public void tearDown() {
        Context.clear();
    }

    private void setCurrentContextWithSignedinUser(User user) {
        Context context = new Context(Helpers.fakeRequest().build());
        context.args().put(SIGNEDIN_USER, user);
        Context.setCurrent(context);
    }

    @Test
    public void generate_valid_callsService_andReturnsTokenString() {
        ApiToken token = new ApiToken();
        token.setUser(user);
        token.setName("mytoken");
        when(apiTokenService.create(eq(user), eq("mytoken"), isNull())).thenReturn(Pair.of(token, "TOKEN123"));

        Result res = apiTokens.generate("mytoken", 0); // 0 = never expires

        assertThat(res.status()).isEqualTo(OK);
        assertThat(contentAsString(res)).isEqualTo("TOKEN123");
        verify(apiTokenService).create(eq(user), eq("mytoken"), isNull());
    }

    @Test
    public void generate_emptyName_returnsBadRequest() {
        Result res = apiTokens.generate("", 10);
        assertThat(res.status()).isEqualTo(BAD_REQUEST);
        assertThat(contentAsString(res)).contains("Name must not be empty");
        verifyNoInteractions(apiTokenService);
    }

    @Test
    public void generate_nameWithHtml_returnsBadRequest() {
        Result res = apiTokens.generate("<b>x</b>", 10);
        assertThat(res.status()).isEqualTo(BAD_REQUEST);
        assertThat(contentAsString(res)).contains("No HTML allowed");
        verifyNoInteractions(apiTokenService);
    }

    @Test
    public void generate_negativeExpires_returnsBadRequest() {
        Result res = apiTokens.generate("name", -1);
        assertThat(res.status()).isEqualTo(BAD_REQUEST);
        assertThat(contentAsString(res)).contains("Expiration must be >= 0");
        verifyNoInteractions(apiTokenService);
    }

}
