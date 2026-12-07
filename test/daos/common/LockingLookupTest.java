package daos.common;

import models.common.Study;
import models.common.User;
import org.junit.Test;
import testutils.JatosTest;

import static org.junit.Assert.*;

public class LockingLookupTest extends JatosTest {

    @Test
    public void missingRecordsReturnNull() {
        var users = application.injector().instanceOf(UserDao.class);
        var studies = application.injector().instanceOf(StudyDao.class);
        jpaApi.withTransaction(em -> {
            assertNull(users.findByUsernameAndLock("missing-lock-test-user"));
            assertNull(studies.findByIdAndLock(Long.MAX_VALUE));
            Study missing = new Study();
            missing.setId(Long.MAX_VALUE);
            assertNull(studies.findAndLock(missing));
        });
    }

    @Test
    public void repeatedLocksPreservePendingChanges() {
        var users = application.injector().instanceOf(UserDao.class);
        var studies = application.injector().instanceOf(StudyDao.class);
        long id = jpaApi.withTransaction(em -> {
            Study study = new Study();
            study.setTitle("Before lock");
            study.setOwner(em.find(User.class, admin.getUsername()));
            em.persist(study);
            em.flush();
            return study.getId();
        });
        jpaApi.withTransaction(em -> {
            User user = users.findByUsernameAndLock(admin.getUsername());
            user.setName("Pending user change");
            assertSame(user, users.findByUsernameAndLock(admin.getUsername()));
            assertEquals("Pending user change", user.getName());
            Study study = studies.findByIdAndLock(id);
            study.setTitle("Pending study change");
            assertSame(study, studies.findAndLock(study));
            assertSame(study, studies.findByIdAndLock(id));
            assertEquals("Pending study change", study.getTitle());
        });
    }
}
