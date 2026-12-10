package daos.common;

import general.common.JpaTransactions;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import models.common.StudyResultUsage;

import javax.inject.Inject;
import javax.inject.Singleton;

@Singleton
public class StudyResultUsageDao extends AbstractDao {

    @Inject
    public StudyResultUsageDao(JpaTransactions transactions) {
        super(transactions);
    }

    /**
     * Atomically increments usage for a study result and metric (only if it stays within the supplied maximum)
     */
    public boolean checkAndIncrement(String studyResultUuid, String metric, long amount, long maximum) {
        if (amount > maximum) return false;

        return withTransaction(em -> {
            var ids = em.createQuery("SELECT sr.id FROM StudyResult sr WHERE sr.uuid = :uuid", Long.class)
                    .setParameter("uuid", studyResultUuid)
                    .getResultList();
            if (ids.isEmpty()) return false;

            long id = ids.getFirst();
            var key = new StudyResultUsage.Key(id, metric);
            if (em.find(StudyResultUsage.class, key) != null)
                // Usage exists for this study result and metric: check and increment
                return increment(em, id, metric, amount, maximum);

            // Lock the parent so concurrent requests cannot both create the first counter.
            boolean locked = em.createNativeQuery("SELECT id FROM StudyResult WHERE id = :id FOR UPDATE")
                    .setParameter("id", id)
                    .getResultList()
                    .isEmpty();
            if (locked) return false;

            // Another request may have created the counter while we waited for the parent lock.
            if (em.find(StudyResultUsage.class, key, LockModeType.PESSIMISTIC_WRITE) != null)
                return increment(em, id, metric, amount, maximum);

            // Create a new counter
            em.persist(new StudyResultUsage(id, metric, amount));
            return true;
        });
    }

    private boolean increment(EntityManager em, long id, String metric, long amount, long maximum) {
        // Subtract before comparing to avoid overflow when adding usage.
        return em.createQuery("""
                        UPDATE StudyResultUsage u SET u.usage = u.usage + :amount
                        WHERE u.studyResultId = :id AND u.metric = :metric AND u.usage <= :remaining
                        """)
                .setParameter("amount", amount)
                .setParameter("id", id)
                .setParameter("metric", metric)
                .setParameter("remaining", maximum - amount)
                .executeUpdate() == 1;
    }
}
