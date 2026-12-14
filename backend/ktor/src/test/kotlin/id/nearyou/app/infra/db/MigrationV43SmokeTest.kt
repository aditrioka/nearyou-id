package id.nearyou.app.infra.db

import id.nearyou.app.TestDb
import id.nearyou.app.admin.SuspensionUnbanWorker
import id.nearyou.app.admin.auth.AdminAppRole
import id.nearyou.app.admin.auth.withAuditLogImmutabilityBypassed
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.postgresql.util.PSQLException
import java.sql.Connection
import java.util.UUID

/**
 * Database-dependent smoke test for V43 (`V43__admin_actions_log_immutable.sql`, #546):
 *
 *   - V43 present in `flyway_schema_history` with success; both triggers installed and enabled.
 *   - As the table owner (the migrator, #657): INSERT works; UPDATE, DELETE and TRUNCATE are
 *     rejected by the trigger (P0001, "append-only").
 *   - Re-applying the whole V43 file is clean (staging branch deploys may re-run it).
 *   - As the scoped `admin_app` role: INSERT works; UPDATE / DELETE / TRUNCATE are refused by the
 *     grants (42501) and the role cannot switch the trigger off via `session_replication_role`.
 *   - The test-cleanup bypass is scoped to its own owner session: other sessions stay guarded.
 *   - No production source issues either bypass (`DISABLE TRIGGER`, `session_replication_role`).
 *
 * Rows the rejection checks read back are committed and removed via the cleanup bypass; the
 * admin_app checks run in rolled-back transactions.
 */
@Tags("database")
class MigrationV43SmokeTest : StringSpec({

    // The table owner: the migrator, not the suite's DB_USER (main_app in CI).
    val dataSource = autoClose(TestDb.migratorPool())

    val migrationSql =
        MigrationV43SmokeTest::class.java.classLoader
            .getResourceAsStream("db/migration/V43__admin_actions_log_immutable.sql")!!
            .bufferedReader()
            .use { it.readText() }

    fun insertAuditRow(conn: Connection): UUID {
        val id = UUID.randomUUID()
        conn.prepareStatement(
            "INSERT INTO admin_actions_log (id, admin_id, action_type, reason) VALUES (?, ?, 'v43_smoke', 'original')",
        ).use { ps ->
            ps.setObject(1, id)
            ps.setObject(2, SuspensionUnbanWorker.SYSTEM_ACTOR_ID)
            ps.executeUpdate()
        }
        return id
    }

    fun inRolledBackTx(
        source: javax.sql.DataSource,
        block: (Connection) -> Unit,
    ) = source.connection.use { conn ->
        conn.autoCommit = false
        try {
            block(conn)
        } finally {
            conn.rollback()
            conn.autoCommit = true
        }
    }

    fun rejected(
        conn: Connection,
        sql: String,
    ): PSQLException = shouldThrow<PSQLException> { conn.createStatement().use { it.execute(sql) } }

    fun triggers(conn: Connection): List<String> =
        conn.createStatement().use { st ->
            st.executeQuery(
                "SELECT tgname || ':' || tgenabled::text FROM pg_trigger " +
                    "WHERE tgrelid = 'admin_actions_log'::regclass AND NOT tgisinternal",
            ).use { rs -> buildList { while (rs.next()) add(rs.getString(1)) } }
        }

    // TRUNCATE and the re-apply's DROP TRIGGER take ACCESS EXCLUSIVE: fail fast instead of
    // hanging behind another session's open transaction on a shared dev DB.
    fun failFastOnLocks(conn: Connection) = conn.createStatement().use { it.execute("SET lock_timeout = '5s'") }

    val enabledTriggers = listOf("admin_actions_log_immutable:O", "admin_actions_log_no_truncate:O")

    // On an autocommit owner connection: a committed row survives UPDATE, DELETE and TRUNCATE
    // unchanged (each rejected with P0001), then is removed through the cleanup bypass.
    fun assertOwnerMutationsRejected(conn: Connection) {
        failFastOnLocks(conn)
        val id = insertAuditRow(conn)
        try {
            listOf(
                "UPDATE admin_actions_log SET reason = 'rewritten' WHERE id = '$id'",
                "DELETE FROM admin_actions_log WHERE id = '$id'",
                "TRUNCATE admin_actions_log",
            ).forEach { sql ->
                val e = rejected(conn, sql)
                e.sqlState shouldBe "P0001"
                e.message!! shouldContain "admin_actions_log is append-only"
                conn.createStatement().use { st ->
                    st.executeQuery("SELECT reason FROM admin_actions_log WHERE id = '$id'").use { rs ->
                        rs.next() shouldBe true
                        rs.getString(1) shouldBe "original"
                    }
                }
            }
        } finally {
            withAuditLogImmutabilityBypassed { owner ->
                owner.createStatement().use { it.executeUpdate("DELETE FROM admin_actions_log WHERE id = '$id'") }
            }
        }
    }

    "V43 is applied and both triggers are installed and enabled" {
        dataSource.connection.use { conn ->
            conn.createStatement().use { st ->
                st.executeQuery("SELECT success FROM flyway_schema_history WHERE version = '43'").use { rs ->
                    rs.next() shouldBe true
                    rs.getBoolean(1) shouldBe true
                }
            }
            triggers(conn) shouldContainExactlyInAnyOrder enabledTriggers
        }
    }

    "as the table owner, INSERT works but UPDATE, DELETE and TRUNCATE are rejected and the row is unchanged" {
        dataSource.connection.use { conn -> assertOwnerMutationsRejected(conn) }
    }

    "re-applying the V43 file is clean and keeps the guard" {
        dataSource.connection.use { conn ->
            // Committed, as a staging branch-deploy re-apply would be; one transaction so no
            // other session ever sees the table between DROP TRIGGER and CREATE TRIGGER.
            failFastOnLocks(conn)
            conn.autoCommit = false
            try {
                conn.createStatement().use { it.execute(migrationSql) }
                conn.commit()
            } finally {
                conn.autoCommit = true
            }
            triggers(conn) shouldContainExactlyInAnyOrder enabledTriggers
            assertOwnerMutationsRejected(conn)
        }
    }

    "as admin_app, INSERT works but UPDATE, DELETE, TRUNCATE and the trigger bypass are refused" {
        listOf(
            "UPDATE admin_actions_log SET reason = 'rewritten' WHERE id = '%s'",
            "DELETE FROM admin_actions_log WHERE id = '%s'",
            "TRUNCATE admin_actions_log",
            "SET session_replication_role = replica",
        ).forEach { template ->
            inRolledBackTx(AdminAppRole.dataSource) { conn ->
                conn.createStatement().use { st ->
                    st.executeQuery("SELECT current_user").use { rs ->
                        rs.next()
                        rs.getString(1) shouldBe AdminAppRole.ROLE
                    }
                }
                val id = insertAuditRow(conn)
                rejected(conn, template.format(id)).sqlState shouldBe "42501"
            }
        }
    }

    "the cleanup bypass deletes on its own owner session, and every other session stays guarded" {
        dataSource.connection.use { conn ->
            val id = insertAuditRow(conn)
            val deleted =
                withAuditLogImmutabilityBypassed { owner ->
                    owner.createStatement().use { st ->
                        st.executeQuery("SELECT current_setting('session_replication_role')").use { rs ->
                            rs.next()
                            rs.getString(1) shouldBe "replica"
                        }
                        st.executeUpdate("DELETE FROM admin_actions_log WHERE id = '$id'")
                    }
                }
            deleted shouldBe 1
            val again = insertAuditRow(conn)
            try {
                rejected(conn, "DELETE FROM admin_actions_log WHERE id = '$again'").sqlState shouldBe "P0001"
            } finally {
                withAuditLogImmutabilityBypassed { owner ->
                    owner.createStatement().use { it.executeUpdate("DELETE FROM admin_actions_log WHERE id = '$again'") }
                }
            }
        }
    }

    // admin-schema § "admin_actions_log is append-only for every database role": application
    // code never issues either bypass (and main_app could not: MigrationV47SmokeTest).
    "no production source disables the audit-log trigger or sets session_replication_role" {
        val srcRoot = java.nio.file.Paths.get("src/main/kotlin")
        java.nio.file.Files.exists(srcRoot) shouldBe true
        val forbidden = Regex("""disable\s+trigger|session_replication_role""", RegexOption.IGNORE_CASE)
        val offenders =
            java.nio.file.Files.walk(srcRoot).use { paths ->
                paths
                    .filter { it.toString().endsWith(".kt") }
                    .filter { forbidden.containsMatchIn(java.nio.file.Files.readString(it)) }
                    .map { it.toString() }
                    .toList()
            }
        offenders shouldBe emptyList()
    }
})
