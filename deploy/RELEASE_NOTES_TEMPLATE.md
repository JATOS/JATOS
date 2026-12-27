Try out the new version on [cortex.jatos.org](https://cortex.jatos.org/).

---

## Changed

* **Major Internal Refactoring** (backward compatible with existing studies, imports, exports, and API responses)
    * **Java 21 or newer** is now required (bundled packages ship with Java 25).
    * **Upgraded embedded H2 database** to 2.4. Existing 1.x databases require explicit conversion. (see [Upgrading](#Upgrading))
    * **Framework & Core Upgrades:** Upgraded to Play Framework 3.0.12, replaced Akka with Apache Pekko, and migrated to Hibernate 6 / Jakarta Persistence.
    * **Refactored `jatos.js`** and added slim builds without jQuery dependencies.
    * **Launcher Scripts:** Refactored `loader.sh` and `loader.bat`.
* **Reworked batch/group channels and session** handling to support multi-node messaging, group reassignment, acknowledged direct messages, cluster-readiness checks, and automatic cleanup.
    * Add opt-in session patch retries and automatic session synchronization
* **Deployment:** Added a multi-node Docker Compose setup example in `/deploy/multi-node/`.
* **Data Integrity & Cleanup:**
    * Fixed study/batch deletion ordering and result upload cleanup; filesystem cleanup is now deferred until after a successful database commit.
    * Improved result export streaming and temporary file cleanup.
* **Performance & Networking:**
    * Added a dedicated thread pool for serving study assets.
    * Added selective gzip compression for text-based HTTP responses.
* **Configuration & Logging:**
    * Added support for setting the admin password via jatos.conf / environment variable.
    * Added configurable logging levels and request log categories.
* **Maintenance & Testing:**
    * Improved auto-update handling.
    * Expanded test coverage
 
---

## Upgrading

### Old H2 1.x databases require an explicit migration

H2 2.x cannot open an embedded H2 1.x database file. The commands below were
tested with a stopped JATOS 3.11.3 installation (H2 1.4.197) and a staged
JATOS 4.0 build (H2 2.4.240). Back up the old installation, keep it stopped
during export, and import into a separate database path that does not yet
contain a database. Adjust the paths and use your configured database
credentials if you changed the default empty username and password.

```bash
old_jatos=/absolute/path/to/jatos-3.11.3
new_jatos=/absolute/path/to/jatos-4.0
migration_dir=/absolute/path/to/h2-migration
mkdir -p "$migration_dir" "$new_jatos/database"

old_url="jdbc:h2:$old_jatos/database/jatos;MODE=MYSQL;DATABASE_TO_UPPER=FALSE;IGNORECASE=TRUE;IFEXISTS=TRUE;SELECT_FOR_UPDATE_MVCC=FALSE;ACCESS_MODE_DATA=r"
new_url="jdbc:h2:$new_jatos/database/jatos;MODE=MYSQL;DATABASE_TO_UPPER=FALSE;IGNORECASE=TRUE;NON_KEYWORDS=USER;CASE_INSENSITIVE_IDENTIFIERS=TRUE"

java -cp "$old_jatos/lib/com.h2database.h2-1.4.197.jar" org.h2.tools.Script \
  -url "$old_url" -user '' -script "$migration_dir/export.sql"

sed -E 's/^(    [A-Z_]+ )DATETIME([[:space:],]|$)/\1TIMESTAMP(3)\2/' \
  "$migration_dir/export.sql" > "$migration_dir/precision.sql"

java -cp "$new_jatos/lib/com.h2database.h2-2.4.240.jar" org.h2.tools.RunScript \
  -url "$new_url" -user '' -script "$migration_dir/precision.sql" -options FROM_1X
```

The `sed` command adjusts the column declarations in the tested H2 dump format.
The first import rounded a fractional timestamp to whole seconds. Explicit
`TIMESTAMP(3)` declarations preserved the fixture's millisecond precision.
Review the changed declarations and check your source timestamps before
importing. If your data has finer precision, use a matching timestamp precision
and verify the converted values.

Configure JATOS 4.0 to use the imported database. Put the same URL used for
`new_url` in `jatos.db.url` in `conf/jatos.conf` or set `JATOS_DB_URL` when
starting JATOS. Keep `NON_KEYWORDS=USER` and `CASE_INSENSITIVE_IDENTIFIERS=TRUE`.
The latter lets JATOS query the uppercase identifiers from the legacy export.
`SELECT_FOR_UPDATE_MVCC=FALSE` is used only on the H2 1.x export connection.

Start 4.0 to apply the JATOS database evolutions, compare the converted data
with the backup, and restart to verify it opens again. See the
[H2 migration instructions](https://h2database.com/html/migration.html) for
background.

**MySQL and MariaDB do not need an H2 conversion.**

### Java 21 or newer required

**GUI auto-update can install bundled Java automatically.** On supported single-node
Linux and macOS installations, if your running Java is too old, the updater downloads
JATOS bundled with Java 25 and uses that runtime after restarting. It does not update
system Java. If you **do not** (want to) use the GUI auto-update, you need to install
Java 21 or newer manually.

**Always back up and test a migration before deployment.**

---

Previous releases: [github.com/JATOS/JATOS/releases](https://github.com/JATOS/JATOS/releases)

---

## Which variant do I need?

- If you have **Java >= 21** already installed (all OS): _jatos.zip_
- **Not Java >= 21** installed: Choose the package for your operating system. These packages
  include [Eclipse Temurin](https://adoptium.net/temurin/releases):
    - jatos_win_java25.zip — Windows
    - jatos_mac_aarch64_java25.zip — macOS (Apple Silicon)
    - jatos_mac_x64_java25.zip — macOS (Intel)
    - jatos_linux_java25.zip — Linux
- If you prefer **Docker**: [hub.docker.com/r/jatos/jatos](https://hub.docker.com/r/jatos/jatos/tags?page=1)
