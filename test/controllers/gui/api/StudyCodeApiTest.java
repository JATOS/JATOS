package controllers.gui.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import models.common.Study;
import models.common.StudyLink;
import models.common.workers.WorkerType;
import org.junit.Test;
import play.libs.Json;
import play.libs.ws.WSResponse;
import testutils.JatosTest;

import static org.assertj.core.api.Assertions.assertThat;
import static play.test.Helpers.*;

/**
 * Integration tests for {@link controllers.gui.api.StudyCodeApi}.
 */
public class StudyCodeApiTest extends JatosTest {

    @Test
    public void commentsBelongToLinksAndUpdatesAreAtomic() {
        Study study = importAndGetExampleStudy();
        String createPath = "/jatos/api/v1/studies/" + study.getId() + "/studyCodes";
        String code = api(createPath).post(Json.newObject().put("type", "PersonalSingle")
                .put("amount", 1).put("comment", "Original")).asJson().path("data").get(0).asText();
        String path = "/jatos/api/v1/studyCodes/" + code;
        assertThat(api(path).get().asJson().path("data").path("comment").asText()).isEqualTo("Original");
        var linkDao = application.injector().instanceOf(daos.common.StudyLinkDao.class);
        String otherCode = jpaApi.withTransaction(em -> {
            var link = em.find(models.common.StudyLink.class, code);
            var other = new models.common.StudyLink(link.getBatch(), link.getWorker());
            other.setComment("Other link");
            em.persist(other);
            return other.getStudyCode();
        });
        Long resultId = jpaApi.withTransaction(em -> {
            var link = em.find(models.common.StudyLink.class, code);
            var result = new models.common.StudyResult(link, link.getWorker());
            em.persist(result);
            link.getWorker().addStudyResult(result);
            em.flush();
            return result.getId();
        });
        assertThat(api(path).patch(Json.newObject().put("comment", "Changed 日本語")).getStatus()).isEqualTo(OK);
        assertThat(api(path).get().asJson().path("data").path("active").asBoolean()).isTrue();
        assertThat(linkDao.findByStudyCode(otherCode).getComment()).isEqualTo("Other link");
        assertThat(api(path).patch(Json.newObject().put("active", false).put("comment", "<b>bad</b>"))
                .getStatus()).isEqualTo(play.test.Helpers.BAD_REQUEST);
        JsonNode unchanged = api(path).get().asJson().path("data");
        assertThat(unchanged.path("active").asBoolean()).isTrue();
        assertThat(unchanged.path("comment").asText()).isEqualTo("Changed 日本語");
        var resultDao = application.injector().instanceOf(daos.common.StudyResultDao.class);
        var mapper = application.injector().instanceOf(json.common.DomainJsonMapper.class);
        var result = resultDao.findByIds(java.util.List.of(resultId), 0, 100).getFirst();
        assertThat(mapper.studyResultMetadata(result).path("comment").asText()).isEqualTo("Changed 日本語");
        assertThat(api(path).patch(Json.newObject().put("active", false)).getStatus()).isEqualTo(OK);
        assertThat(api(path).get().asJson().path("data").path("comment").asText()).isEqualTo("Changed 日本語");
        assertThat(api(path).patch(Json.newObject().put("comment", "")).getStatus()).isEqualTo(OK);
        assertThat(api(path).get().asJson().path("data").path("comment").asText()).isEmpty();
        String generalCode = api(createPath).post(Json.newObject().put("type", "GeneralSingle").put("amount", 1))
                .asJson().path("data").get(0).asText();
        assertThat(api("/jatos/api/v1/studyCodes/" + generalCode).patch(Json.newObject().put("comment", "No"))
                .getStatus()).isEqualTo(play.test.Helpers.BAD_REQUEST);
    }

    // ---------- /jatos/api/v1/studies/:id/studyCodes ----------

    @Test
    public void getOrGenerateStudyCodes_createsAndReturnsCodes() {
        Study study = importAndGetExampleStudy();
        ObjectNode body = Json.newObject();
        body.put("type", "PersonalSingle");
        body.put("amount", 2);

        WSResponse resp = api("/jatos/api/v1/studies/" + study.getId() + "/studyCodes").post(body);

        assertThat(resp.getStatus()).isEqualTo(OK);
        JsonNode data = resp.asJson().get("data");
        assertThat(data.isArray()).isTrue();
        assertThat(data.size()).isEqualTo(2);
    }

    @Test
    public void getOrGenerateStudyCodes_mturkOnlyReturnsExistingCodes() {
        Study study = importAndGetExampleStudy();
        String path = "/jatos/api/v1/studies/" + study.getId() + "/studyCodes";
        var body = Json.newObject().put("type", "MTurk");
        assertThat(api(path).post(body).getStatus()).isEqualTo(BAD_REQUEST);
        assertThat(api(path + "?type=mt").post(Json.newObject()).getStatus()).isEqualTo(BAD_REQUEST);

        String code = jpaApi.withTransaction(em -> {
            var batch = em.find(Study.class, study.getId()).getDefaultBatch();
            var link = new StudyLink(batch, WorkerType.MT);
            em.persist(link);
            return link.getStudyCode();
        });
        assertThat(api(path).post(body).asJson().path("data")).isEqualTo(Json.newArray().add(code));
        assertThat(api(path + "?type=mt").post(Json.newObject()).asJson().path("data"))
                .isEqualTo(Json.newArray().add(code));
    }

    // ---------- /jatos/api/v1/studyCodes/:code ----------

    @Test
    public void getStudyCode_withUnknownCode_returnsNotFound() {
        WSResponse resp = api("/jatos/api/v1/studyCodes/non-existent-code").get();

        assertThat(resp.getStatus()).isEqualTo(NOT_FOUND);
    }

    @Test
    public void toggleStudyCodeActive_withUnknownCode_returnsNotFound() {
        ObjectNode body = Json.newObject();
        body.put("active", false);

        WSResponse resp = api("/jatos/api/v1/studyCodes/non-existent-code").patch(body);

        assertThat(resp.getStatus()).isEqualTo(NOT_FOUND);
    }
}