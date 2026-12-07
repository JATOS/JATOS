package configuration.common;

import models.common.Study;
import org.junit.Test;

import static org.junit.Assert.*;

public class StudyConnectionsAccessorTest {

    @Test
    public void connectionsAreGroupedAndGitDisconnectPreservesLocalFolder() {
        var config = play.libs.Json.newObject();
        var accessor = new StudyConnectionsAccessor(config);
        accessor.setGitUrl("https://example.org/repo.git");
        accessor.setGitRef("main");
        accessor.setAnonymous(false);
        accessor.setGitCredentials(new GitCredentials("alice", "https://example.org", "cipher"));
        accessor.setLocalFolderPath("/srv/studies");
        assertEquals(play.libs.Json.parse("""
                {"connections":{"git":{"url":"https://example.org/repo.git","ref":"main","anonymous":false,
                  "credentials":{"username":"alice","origin":"https://example.org","encryptedSecret":"cipher"}},
                  "localFolder":{"path":"/srv/studies"}}}
                """), config);
        assertFalse(ConfigurationService.publicView(config).toString().contains("cipher"));
        assertEquals("cipher", accessor.getGitCredentials().encryptedSecret());
        accessor.disconnectGit();
        assertEquals(play.libs.Json.parse("{\"connections\":{\"localFolder\":{\"path\":\"/srv/studies\"}}}"), config);
        accessor.setLocalFolderPath(null);
        assertTrue(config.isEmpty());
    }

    @Test
    public void editsAreIsolatedUntilExplicitlySaved() {
        Study study = new Study();
        var config = study.getConfiguration();
        var accessor = new StudyConnectionsAccessor(config);
        accessor.setGitUrl("https://example.org/repo.git");
        assertNull(new StudyConnectionsAccessor(study.getConfiguration()).getGitUrl());
        study.setConfiguration(config);
        assertEquals("https://example.org/repo.git", new StudyConnectionsAccessor(study.getConfiguration()).getGitUrl());
        accessor.setGitUrl(null);
        assertNotNull(new StudyConnectionsAccessor(study.getConfiguration()).getGitUrl());
    }
}
