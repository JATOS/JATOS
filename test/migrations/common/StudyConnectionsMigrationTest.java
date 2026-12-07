package migrations.common;

import org.junit.Test;
import play.db.Database;
import play.db.Databases;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.UUID;

import static org.junit.Assert.*;

public class StudyConnectionsMigrationTest {

    @Test
    public void storesConfigurationWithoutConnectionTable() throws Exception {
        Database db = Databases.createFrom("org.h2.Driver", "jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_UPPER=FALSE;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1");
        try {
            sql(db, "CREATE TABLE Study (id bigint PRIMARY KEY)");
            sql(db, "CREATE TABLE `User` (username varchar(255) PRIMARY KEY)");
            sql(db, "INSERT INTO Study VALUES (1),(2)");
            sql(db, "INSERT INTO `User` VALUES ('alice')");
            try (var stream = getClass().getResourceAsStream("/evolutions/default/27.sql")) {
                assertNotNull(stream);
                String up = new String(stream.readAllBytes(), StandardCharsets.UTF_8)
                        .split("# --- !Ups")[1].split("# --- !Downs")[0].replaceAll("(?m)^#.*$", "");
                for (String statement : up.split(";")) if (!statement.isBlank()) sql(db, statement);
            }
            assertThrows(SQLException.class, () -> count(db, "StudyConnectionsAccessor"));
            sql(db, "UPDATE Study SET configuration='{\"git\":{\"anonymous\":true}}' WHERE id=1");
            sql(db, "UPDATE `User` SET configuration='{\"git\":{\"anonymous\":true}}' WHERE username='alice'");
            sql(db, "DELETE FROM Study WHERE id=1");
            assertEquals(1, count(db, "Study"));
            sql(db, "DELETE FROM `User` WHERE username='alice'");
        } finally {db.shutdown();}
    }

    private long count(Database db, String table) throws SQLException {
        try (var c = db.getConnection(); var s = c.createStatement(); var rs = s.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private void sql(Database db, String statement) throws SQLException {
        try (var c = db.getConnection(); var s = c.createStatement()) {s.execute(statement);}
    }
}
