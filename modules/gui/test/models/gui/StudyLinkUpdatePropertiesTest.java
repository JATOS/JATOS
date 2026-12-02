package models.gui;

import models.common.Batch;
import models.common.StudyLink;
import models.common.workers.WorkerType;
import org.junit.Test;

import static org.junit.Assert.*;

public class StudyLinkUpdatePropertiesTest {

    @Test
    public void updatesRequireSuppliedPropertiesAndRejectNullComments() {
        StudyLink link = new StudyLink(new Batch(), WorkerType.PERSONAL_SINGLE);
        link.setComment("Original");
        StudyLinkUpdateProperties props = new StudyLinkUpdateProperties(link);
        assertNotNull(props.validate());
        props.setActive(false);
        assertNull(props.validate());
        assertEquals("Original", props.getComment());
        props.setComment(null);
        assertNotNull(props.validate());
        props.setComment("");
        assertNull(props.validate());
    }

    @Test
    public void generalLinksAllowActivationButNotCommentUpdates() {
        StudyLinkUpdateProperties props = new StudyLinkUpdateProperties(new StudyLink(new Batch(), WorkerType.GENERAL_SINGLE));
        props.setActive(false);
        assertNull(props.validate());
        props.setComment("Participant");
        assertNotNull(props.validate());
    }
}
