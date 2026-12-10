package daos.common;

import general.common.JpaTransactions;
import models.common.StudyResult;
import models.common.StudyResultUsage;
import org.junit.Test;
import services.common.StudyResultUsageService;
import testutils.JatosTest;

import javax.inject.Inject;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.Assert.*;

/**
 * Exercises real mappings, transactions and cascading deletion against the isolated H2 database.
 */
public class AiQuotaTest extends JatosTest {

    @Inject
    private StudyResultDao results;
    @Inject
    private StudyResultUsageService usage;
    @Inject
    private JpaTransactions transactions;

    private StudyResult createResult() {
        StudyResult result = new StudyResult();
        result.setUuid(UUID.randomUUID().toString());
        results.persist(result);
        return result;
    }

    private long usage(StudyResult result, String metric) {
        return transactions.forReadOnly(em -> {
            return em.find(StudyResultUsage.class,
                    new StudyResultUsage.Key(result.getId(), metric)).getUsage();
        });
    }

    @Test
    public void metricsAreIndependentAndBounded() {
        StudyResult result = createResult();
        String uuid = result.getUuid();
        assertFalse(usage.checkAndIncrement(uuid, "ai.anthropic.proxy.calls", 1, 0));
        assertTrue(usage.checkAndIncrement(uuid, "ai.openai.proxy.calls", 1, 1));
        assertFalse(usage.checkAndIncrement(uuid, "ai.openai.proxy.calls", 1, 1));
        assertTrue(usage.checkAndIncrement(uuid, "ai.anthropic.proxy.calls", 1, 2));
        assertTrue(usage.checkAndIncrement(uuid, "ai.anthropic.proxy.calls", 1, 2));
        assertFalse(usage.checkAndIncrement(uuid, "ai.anthropic.proxy.calls", 1, 2));
        assertEquals(1, usage(result, "ai.openai.proxy.calls"));
        assertEquals(2, usage(result, "ai.anthropic.proxy.calls"));
        for (String provider : new String[]{"gemini", "mistral"}) {
            String metric = "ai." + provider + ".proxy.calls";
            assertTrue(usage.checkAndIncrement(uuid, metric, 1, 1));
            assertFalse(usage.checkAndIncrement(uuid, metric, 1, 1));
            assertEquals(1, usage(result, metric));
        }
    }

    @Test
    public void amountsUnlimitedLimitsOverflowAndDeletion() {
        StudyResult result = createResult();
        String uuid = result.getUuid();
        assertTrue(usage.checkAndIncrement(uuid, "resultData.bytes", 3_000_000_000L, -1));
        assertEquals(3_000_000_000L, usage(result, "resultData.bytes"));
        assertTrue(usage.checkAndIncrement(uuid, "resultData.bytes", Long.MAX_VALUE - 3_000_000_000L, -1));
        assertFalse(usage.checkAndIncrement(uuid, "resultData.bytes", 1, -1));
        assertThrows(IllegalArgumentException.class, () -> usage.checkAndIncrement(uuid, "reloads", 0, 5));
        assertThrows(IllegalArgumentException.class, () -> usage.checkAndIncrement(uuid, "reloads", 1, -2));
        assertFalse(usage.checkAndIncrement("missing", "reloads", 1, 5));
        // Bulk deletion bypasses JPA entity cascades, exercising the database foreign key.
        transactions.withTransaction(em -> {
            em.createQuery("DELETE FROM StudyResult WHERE id = :id").setParameter("id", result.getId()).executeUpdate();
        });
        assertNull(transactions.forReadOnly(em -> {
            return em.find(StudyResultUsage.class,
                    new StudyResultUsage.Key(result.getId(), "resultData.bytes"));
        }));
    }

    @Test
    public void migrationPreservesOpenAiUsage() throws Exception {
        try (var connection = java.sql.DriverManager.getConnection("jdbc:h2:mem:usage-migration;MODE=MySQL");
             var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE StudyResult (id BIGINT PRIMARY KEY, openAiApiCount INT NOT NULL)");
            statement.execute("INSERT INTO StudyResult VALUES (1, 7), (2, 0)");
            String migration = java.nio.file.Files.readString(java.nio.file.Path.of(
                    "modules/common/conf/evolutions/default/30.sql"));
            String ups = migration.split("# --- !Ups")[1].split("# --- !Downs")[0];
            for (String sql : ups.split(";")) if (!sql.isBlank()) statement.execute(sql);
            try (var rows = statement.executeQuery("SELECT studyResultId, metric, usage FROM StudyResultUsage")) {
                assertTrue(rows.next());
                assertEquals(1, rows.getLong(1));
                assertEquals("ai.openai.proxy.calls", rows.getString(2));
                assertEquals(7, rows.getLong(3));
                assertFalse(rows.next());
            }
            statement.execute("DELETE FROM StudyResult WHERE id = 1");
            try (var rows = statement.executeQuery("SELECT COUNT(*) FROM StudyResultUsage")) {
                assertTrue(rows.next());
                assertEquals(0, rows.getLong(1));
            }
        }
    }

    @Test
    public void concurrentFirstReservationsRespectLimit() throws Exception {
        StudyResult result = createResult();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);
        try {
            var futures = new ArrayList<Future<Boolean>>();
            for (int i = 0; i < 16; i++)
                futures.add(pool.submit(() -> {
                    start.await();
                    return usage.checkAndIncrement(result.getUuid(), "ai.openai.proxy.calls", 1, 5);
                }));
            start.countDown();
            int accepted = 0;
            for (var future : futures) if (future.get(30, TimeUnit.SECONDS)) accepted++;
            assertEquals(5, accepted);
            assertEquals(5, usage(result, "ai.openai.proxy.calls"));
        } finally {
            pool.shutdownNow();
        }
    }
}
