package controllers.gui.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import models.common.Study;
import org.junit.Test;
import play.libs.Json;
import play.libs.ws.WSResponse;
import testutils.JatosTest;

import static org.assertj.core.api.Assertions.assertThat;
import static play.test.Helpers.NOT_FOUND;
import static play.test.Helpers.OK;

/**
 * Integration tests for {@link controllers.gui.api.ComponentApi}.
 */
public class ComponentApiTest extends JatosTest {

    // ---------- /jatos/api/v1/studies/:id/components ----------

    @Test
    public void getComponentsByStudy_returnsComponentList() {
        Study study = importAndGetExampleStudy();

        WSResponse resp = api("/jatos/api/v1/studies/" + study.getId() + "/components").get();

        assertThat(resp.getStatus()).isEqualTo(OK);
        JsonNode data = resp.asJson().get("data");
        assertThat(data.isArray()).isTrue();
        assertThat(data.size()).isGreaterThanOrEqualTo(1);
    }

    @Test
    public void createComponent_withValidData_returnsCreatedComponent() {
        Study study = importAndGetExampleStudy();
        ObjectNode body = Json.newObject();
        body.put("title", "New Integration Test Component");
        body.put("htmlFilePath", "index.html");
        body.set("componentInput", Json.newObject());

        WSResponse resp = api("/jatos/api/v1/studies/" + study.getId() + "/components").post(body);

        assertThat(resp.getStatus()).isEqualTo(OK);
        JsonNode data = resp.asJson().get("data");
        assertThat(data.get("title").asText()).isEqualTo("New Integration Test Component");
        assertThat(data.get("id")).isNotNull();
    }

    @Test
    public void createComponent_insertsAtRequestedPositionAndRejectsInvalidPositions() {
        Study study = importAndGetExampleStudy();
        String path = "/jatos/api/v1/studies/" + study.getId() + "/components";
        java.util.List<Long> expected = new java.util.ArrayList<>();
        api(path).get().asJson().path("data").forEach(c -> expected.add(c.path("id").asLong()));
        for (int position : new int[]{1, 2, expected.size() + 3}) {
            WSResponse response = api(path).post(Json.newObject().put("title", "Inserted component")
                    .put("htmlFilePath", "index.html").put("position", position));
            assertThat(response.getStatus()).isEqualTo(OK);
            expected.add(position - 1, response.asJson().path("data").path("id").asLong());
            java.util.List<Long> actual = new java.util.ArrayList<>();
            api(path).get().asJson().path("data").forEach(c -> actual.add(c.path("id").asLong()));
            assertThat(actual).containsExactlyElementsOf(expected);
        }
        JsonNode before = api(path).get().asJson().path("data");
        for (JsonNode position : java.util.List.of(Json.toJson(0), Json.toJson(-1),
                Json.toJson(expected.size() + 2), Json.toJson(1.5), Json.toJson("1"),
                com.fasterxml.jackson.databind.node.NullNode.instance)) {
            ObjectNode body = Json.newObject().put("title", "Invalid component");
            body.set("position", position);
            assertThat(api(path).post(body).getStatus()).isEqualTo(play.test.Helpers.BAD_REQUEST);
            assertThat(api(path).get().asJson().path("data")).isEqualTo(before);
        }
        WSResponse invalidRange = api(path).post(Json.newObject().put("title", "Invalid component")
                .put("position", 0).put("maxPosition", 1000));
        assertThat(invalidRange.getStatus()).isEqualTo(play.test.Helpers.BAD_REQUEST);
        assertThat(invalidRange.asJson().path("error").path("fields").path("position").isArray()).isTrue();
        WSResponse appended = api(path).post(Json.newObject().put("title", "Appended component"));
        assertThat(appended.getStatus()).isEqualTo(OK);
        assertThat(api(path).get().asJson().path("data").get(expected.size()).path("id"))
                .isEqualTo(appended.asJson().path("data").path("id"));
    }

    // ---------- /jatos/api/v1/components/:id ----------

    @Test
    public void getComponent_returnsComponentData() {
        Study study = importAndGetExampleStudy();
        Long componentId = study.getComponentList().get(0).getId();

        WSResponse resp = api("/jatos/api/v1/components/" + componentId).get();

        assertThat(resp.getStatus()).isEqualTo(OK);
        JsonNode data = resp.asJson().get("data");
        assertThat(data.get("id").asLong()).isEqualTo(componentId);
    }

    @Test
    public void updateComponent_changesProperties() {
        Study study = importAndGetExampleStudy();
        Long componentId = study.getComponentList().get(0).getId();

        ObjectNode body = Json.newObject();
        body.put("title", "Updated Component Title");

        WSResponse resp = api("/jatos/api/v1/components/" + componentId).patch(body);

        assertThat(resp.getStatus()).isEqualTo(OK);
        assertThat(resp.asJson().get("data").get("title").asText()).isEqualTo("Updated Component Title");
    }

    @Test
    public void deleteComponent_removesComponent() {
        Study study = importAndGetExampleStudy();
        // Create a component first so we can delete it safely
        ObjectNode body = Json.newObject();
        body.put("title", "To Be Deleted");
        body.put("htmlFilePath", "index.html");
        JsonNode created = api("/jatos/api/v1/studies/" + study.getId() + "/components").post(body).asJson().get("data");
        String componentId = created.get("id").asText();

        WSResponse resp = api("/jatos/api/v1/components/" + componentId).delete();

        assertThat(resp.getStatus()).isEqualTo(OK);
        assertThat(resp.asJson().get("message").asText()).contains("Component deleted successfully");

        WSResponse getResp = api("/jatos/api/v1/components/" + componentId).get();
        assertThat(getResp.getStatus()).isEqualTo(NOT_FOUND);
    }
}