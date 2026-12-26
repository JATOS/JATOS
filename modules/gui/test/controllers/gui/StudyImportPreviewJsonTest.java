package controllers.gui;

import json.common.DefaultJson;
import org.junit.Test;
import services.gui.importexport.StudyArchiveImportExport.StudyImportPreview;

import static org.junit.Assert.*;

public class StudyImportPreviewJsonTest {

    private final DefaultJson defaultJson = new DefaultJson();

    @Test
    public void newStudyHasNullInstalledFieldsAndIncludesProposedNameOnCollision() {
        var preview = new StudyImportPreview(false, "uuid", "Uploaded", "assets", true,
                null, null, null, "assets_12345678");

        var json = defaultJson.objAsJsonNode(preview);

        assertEquals(9, json.size());
        assertFalse(json.has("currentStudyTitle"));
        assertTrue(json.get("currentDirName").isNull());
        assertTrue(json.get("assetsAvailable").isNull());
        assertTrue(json.get("assetsEmpty").isNull());
        assertFalse(json.get("studyExists").booleanValue());
        assertEquals("uuid", json.get("uuid").textValue());
        assertEquals("Uploaded", json.get("uploadedStudyTitle").textValue());
        assertEquals("assets", json.get("uploadedDirName").textValue());
        assertTrue(json.get("uploadedDirExists").booleanValue());
        assertEquals("assets_12345678", json.get("newDirName").textValue());
    }

    @Test
    public void existingStudyIncludesFalseAssetFlagsAndHasNullProposedName() {
        var preview = new StudyImportPreview(true, "uuid", "Uploaded", "assets", false,
                "installed_assets", false, false, null);

        var json = defaultJson.objAsJsonNode(preview);

        assertEquals(9, json.size());
        assertFalse(json.has("currentStudyTitle"));
        assertEquals("installed_assets", json.get("currentDirName").textValue());
        assertFalse(json.get("assetsAvailable").booleanValue());
        assertFalse(json.get("assetsEmpty").booleanValue());
        assertTrue(json.get("newDirName").isNull());
    }
}
