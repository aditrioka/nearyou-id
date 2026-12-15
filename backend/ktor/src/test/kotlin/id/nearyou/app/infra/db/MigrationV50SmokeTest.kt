package id.nearyou.app.infra.db

import id.nearyou.app.TestDb
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import org.postgresql.util.PSQLException
import java.sql.Connection

/**
 * Database-dependent smoke test for V50 (`V50__deletion_log_append_only.sql`, #534): the runtime
 * role may add to and read `deletion_log`, and nothing else. Everything is rolled back.
 */
@Tags("database")
class MigrationV50SmokeTest : StringSpec({
    beforeSpec { TestDb.ensureMainAppLogin() }

    fun <T> asMainApp(block: (Connection) -> T): T =
        TestDb.mainAppConnection().use { conn ->
            conn.autoCommit = false
            try {
                block(conn)
            } finally {
                conn.rollback()
            }
        }

    "main_app inserts into and reads deletion_log" {
        asMainApp { conn ->
            conn.createStatement().use { st ->
                st.executeUpdate("INSERT INTO deletion_log (user_id, source) VALUES (gen_random_uuid(), 'v50_smoke')") shouldBe 1
                st.executeQuery("SELECT count(*) FROM deletion_log WHERE source = 'v50_smoke'").use { rs ->
                    rs.next()
                    rs.getInt(1) shouldBe 1
                }
            }
        }
    }

    listOf(
        "UPDATE deletion_log SET source = 'changed'",
        "DELETE FROM deletion_log",
        "TRUNCATE deletion_log",
    ).forEach { sql ->
        "main_app is refused: $sql" {
            asMainApp { conn ->
                shouldThrow<PSQLException> { conn.createStatement().use { it.execute(sql) } }.sqlState shouldBe "42501"
            }
        }
    }
})
