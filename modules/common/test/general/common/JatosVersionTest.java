package general.common;

import org.junit.Test;

import static org.junit.Assert.*;

public class JatosVersionTest {

    @Test
    public void acceptsOnlyNumericTriplesAsNormalizedVersions() {
        assertTrue(JatosVersion.isNormalized("3.12.0"));
        assertFalse(JatosVersion.isNormalized("v3.12.0"));
        assertFalse(JatosVersion.isNormalized("3.12.0-SNAPSHOT"));
        assertFalse(JatosVersion.isNormalized("3.12.0+42"));
        assertFalse(JatosVersion.isNormalized("3.12"));
    }

    @Test
    public void ignoresPrereleaseAndBuildNumbers() {
        assertEquals("3.5.4", JatosVersion.normalize("g3.5.4"));
        assertEquals("3.12.0", JatosVersion.normalize("v3.12.0-rc1+build.42"));
        assertEquals("3.12.0", JatosVersion.normalize("3.12.0-SNAPSHOT"));
        assertEquals("3.12.0", JatosVersion.normalize("3.12.0+42"));
    }

    @Test
    public void comparesComponentsNumericallyInOrder() {
        assertEquals(0, JatosVersion.compare("3.12.0", "3.12.0"));
        assertTrue(JatosVersion.compare("4.0.0", "3.12.1") > 0);
        assertTrue(JatosVersion.compare("3.12.0", "3.9.9") > 0);
        assertTrue(JatosVersion.compare("3.12.0", "3.12.1") < 0);
    }

    @Test
    public void requiresThreeNumericComponents() {
        assertThrows(IllegalArgumentException.class, () -> JatosVersion.normalize("3.12"));
        assertThrows(IllegalArgumentException.class, () -> JatosVersion.normalize("3.x.0"));
    }
}
