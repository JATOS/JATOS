package general.common;

import org.apache.commons.lang3.SystemUtils;
import org.junit.Test;
import play.libs.Json;

import static org.junit.Assert.*;
import static org.mockito.Mockito.mockStatic;

public class JatosUpdaterTest {

    private JatosUpdater.ReleaseInfo release(String installed, String tag, boolean prerelease) {
        var json = Json.newObject().put("tag_name", tag).put("prerelease", prerelease).put("body", "Release notes");
        json.putArray("assets");
        try (var common = mockStatic(Common.class)) {
            common.when(Common::getJatosVersion).thenReturn(installed);
            return new JatosUpdater.ReleaseInfo(json, true);
        }
    }

    @Test
    public void comparesReleaseVersionsNumerically() {
        assertTrue(release("3.9.9", "v3.12.0", false).isNewerVersion);
        assertFalse(release("3.12.0", "v3.12.0", false).isNewerVersion);
        assertFalse(release("3.12.0", "v3.11.9", false).isNewerVersion);
    }

    @Test
    public void preservesFullTagsButIgnoresPrereleaseAndBuildNumbersWhenComparing() {
        var info = release("3.12.0-SNAPSHOT", "v3.12.0-rc1+build.42", true);
        assertEquals("3.12.0-SNAPSHOT", info.currentVersionFull);
        assertEquals("v3.12.0-rc1+build.42", info.versionFull);
        assertEquals("3.12.0", info.currentVersion);
        assertEquals("3.12.0", info.version);
        assertTrue(info.isPrerelease);
        assertFalse(info.isNewerVersion);
        assertTrue(release("3.12.0-rc2", "v3.12.1", false).isNewerVersion);
    }

    @Test
    public void nauBlocksAutomaticUpdatesEvenForNewerReleases() {
        assertEquals(SystemUtils.IS_OS_MAC || SystemUtils.IS_OS_LINUX || SystemUtils.IS_OS_UNIX,
                release("3.12.0", "v3.13.0", false).isUpdateAllowed);
        for (String tag : new String[]{"v3.13.0-nau", "v3.13.0-rc1-nau", "v3.13.0-NAU+build.1"}) {
            var info = release("3.12.0", tag, false);
            assertTrue(tag, info.isNewerVersion);
            assertFalse(tag, info.isUpdateAllowed);
        }
    }
}
