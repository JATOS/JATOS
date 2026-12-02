package controllers.gui.api;

import models.common.Study;
import org.junit.Test;
import testutils.JatosTest;

import static org.assertj.core.api.Assertions.assertThat;
import static play.test.Helpers.*;

public class StudySizeApiTest extends JatosTest {
    @Test
    public void sizesAcceptIdsAndUuidsAndReturnBytes() {
        Study study = importAndGetExampleStudy();
        for (String path : new String[]{"assets/size", "results/data/size", "results/files/size"}) {
            var byId = api("/jatos/api/v1/studies/" + study.getId() + "/" + path).get();
            var byUuid = api("/jatos/api/v1/studies/" + study.getUuid() + "/" + path).get();
            assertThat(byId.getStatus()).isEqualTo(OK);
            assertThat(byUuid.getStatus()).isEqualTo(OK);
            var data = byId.asJson().path("data");
            assertThat(data).isEqualTo(byUuid.asJson().path("data"));
            assertThat(data.path("size").isIntegralNumber()).isTrue();
            assertThat(data.path("size").asLong()).isGreaterThanOrEqualTo(0);
            assertThat(data.has("humanReadable")).isFalse();
            if (path.startsWith("results")) {
                assertThat(data.path("averagePerResult").asLong()).isZero();
                assertThat(data.path("size").asLong()).isZero();
            }
            assertThat(api("/jatos/api/v1/studies/999999999/" + path).get().getStatus()).isEqualTo(NOT_FOUND);
        }
    }
}
