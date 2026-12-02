package migrations.common;

import org.junit.Test;
import play.db.Database;
import play.db.Databases;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.Assert.*;

public class StudyLinkCommentMigrationTest {

    private Database database() throws Exception {
        Database db = Databases.createFrom("org.h2.Driver", "jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_UPPER=FALSE;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1");
        sql(db, "CREATE TABLE Worker (id bigint PRIMARY KEY, workerType varchar(255), comment varchar(255))");
        sql(db, "CREATE TABLE StudyLink (studyCode varchar(255) PRIMARY KEY, worker_id bigint, batch_id bigint)");
        sql(db, "CREATE TABLE StudyResult (id bigint PRIMARY KEY, worker_id bigint, batch_id bigint, studyLink_studyCode varchar(255))");
        return db;
    }

    private void sql(Database db, String sql) throws Exception {
        try (var c = db.getConnection(); var st = c.createStatement()) {st.execute(sql);}
    }

    private void migrate(Database db) throws Exception {
        try (var stream = getClass().getResourceAsStream("/evolutions/default/29.sql")) {
            String up = new String(stream.readAllBytes(), StandardCharsets.UTF_8)
                    .split("# --- !Ups")[1].split("# --- !Downs")[0].replaceAll("(?m)^#.*$", "");
            for (String statement : up.split(";")) if (!statement.isBlank()) sql(db, statement);
        }
    }

    @Test
    public void copiesOnlyPersonalCommentsAndBackfillsResults() throws Exception {
        Database db = database();
        try {
            sql(db, "INSERT INTO Worker VALUES (1,'PersonalSingle','Alice'),(2,'PersonalMultiple',''),(3,'GeneralSingle','ignore'),(4,'PersonalSingle',NULL)");
            sql(db, "INSERT INTO StudyLink VALUES ('a',1,10),('b',1,20),('c',2,10),('d',3,10),('e',4,10)");
            sql(db, "INSERT INTO StudyResult VALUES (1,1,10,NULL),(2,1,20,''),(3,3,10,NULL),(4,1,10,'a')");
            migrate(db);
            try (var c = db.getConnection(); var st = c.createStatement()) {
                try (var rs = st.executeQuery("SELECT comment FROM StudyLink ORDER BY studyCode")) {
                    rs.next();
                    assertEquals("Alice", rs.getString(1));
                    rs.next();
                    assertEquals("Alice", rs.getString(1));
                    rs.next();
                    assertEquals("", rs.getString(1));
                    rs.next();
                    assertNull(rs.getString(1));
                    rs.next();
                    assertNull(rs.getString(1));
                }
                try (var rs = st.executeQuery("SELECT studyLink_studyCode FROM StudyResult ORDER BY id")) {
                    rs.next();
                    assertEquals("a", rs.getString(1));
                    rs.next();
                    assertEquals("b", rs.getString(1));
                    rs.next();
                    assertNull(rs.getString(1));
                    rs.next();
                    assertEquals("a", rs.getString(1));
                }
                assertThrows(java.sql.SQLException.class, () -> st.executeQuery("SELECT comment FROM Worker"));
            }
        } finally {db.shutdown();}
    }

    @Test
    public void toleratesMissingAndAmbiguousLinks() throws Exception {
        for (boolean ambiguous : new boolean[]{false, true}) {
            Database db = database();
            try {
                sql(db, "INSERT INTO Worker VALUES (1,'PersonalSingle','Participant')");
                if (ambiguous) sql(db, "INSERT INTO StudyLink VALUES ('b',1,10),('a',1,10)");
                sql(db, "INSERT INTO StudyResult VALUES (1,1,10,NULL)");
                migrate(db);
                try (var c = db.getConnection(); var st = c.createStatement(); var rs = st.executeQuery("SELECT studyLink_studyCode FROM StudyResult")) {
                    rs.next();
                    assertEquals(ambiguous ? "a" : null, rs.getString(1));
                    assertThrows(java.sql.SQLException.class, () -> st.executeQuery("SELECT comment FROM Worker"));
                }
            } finally {db.shutdown();}
        }
    }
}
