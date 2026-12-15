package id.nearyou.app.infra.db

import id.nearyou.app.TestDb
import id.nearyou.app.admin.SuspensionUnbanWorker
import id.nearyou.app.admin.auth.AdminAuthTestSupport
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Instant

/**
 * Smoke test for V48 (`V48__admin_users_enrollment.sql`, `admin-account-management`
 * § "Migration V48 adds the enrollment-link columns to admin_users"): the two
 * nullable columns, the pair CHECK, the partial unique index (no `NOW()`), existing
 * rows untouched, re-apply is a no-op (staging branch deploys re-apply), and the SQL
 * is additive with no grant change.
 */
@Tags("database")
class MigrationV48SmokeTest : StringSpec({

    // The schema is the subject: migrator connections (#657), as every MigrationV*SmokeTest.
    // main_app cannot read flyway_schema_history or re-run the DDL.
    val dataSource = autoClose(TestDb.migratorPool())

    val migrationSql =
        MigrationV48SmokeTest::class.java.classLoader
            .getResourceAsStream("db/migration/V48__admin_users_enrollment.sql")!!
            .bufferedReader()
            .use { it.readText() }

    fun <T> rolledBack(block: (java.sql.Connection) -> T): T =
        dataSource.connection.use { conn ->
            conn.autoCommit = false
            try {
                block(conn)
            } finally {
                conn.rollback()
                conn.autoCommit = true
            }
        }

    "V48 present in flyway_schema_history with success" {
        dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT success FROM flyway_schema_history WHERE version = '48'").use { ps ->
                ps.executeQuery().use { rs ->
                    rs.next() shouldBe true
                    rs.getBoolean(1) shouldBe true
                }
            }
        }
    }

    "both columns exist, are nullable and have no default" {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                SELECT column_name, data_type, is_nullable, column_default
                  FROM information_schema.columns
                 WHERE table_name = 'admin_users'
                   AND column_name IN ('enrollment_token_hash', 'enrollment_expires_at')
                 ORDER BY column_name
                """.trimIndent(),
            ).use { ps ->
                ps.executeQuery().use { rs ->
                    val cols =
                        buildList {
                            while (rs.next()) add(listOf(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)))
                        }
                    cols shouldBe
                        listOf(
                            listOf("enrollment_expires_at", "timestamp with time zone", "YES", null),
                            listOf("enrollment_token_hash", "text", "YES", null),
                        )
                }
            }
        }
    }

    "the pair CHECK rejects a half-set enrollment" {
        val admin = AdminAuthTestSupport.seedAdmin(dataSource)
        try {
            val e =
                shouldThrow<SQLException> {
                    dataSource.connection.use { conn ->
                        conn.prepareStatement("UPDATE admin_users SET enrollment_token_hash = 'abc' WHERE id = ?").use { ps ->
                            ps.setObject(1, admin.id)
                            ps.executeUpdate()
                        }
                    }
                }
            e.sqlState shouldBe "23514"
            e.message!! shouldContain "admin_users_enrollment_pair_check"
        } finally {
            AdminAuthTestSupport.cleanupAdmin(dataSource, admin.id)
        }
    }

    "a duplicate token hash is rejected" {
        val a = AdminAuthTestSupport.seedAdmin(dataSource)
        val b = AdminAuthTestSupport.seedAdmin(dataSource)
        try {
            val sql = "UPDATE admin_users SET enrollment_token_hash = ?, enrollment_expires_at = ? WHERE id = ?"
            val hash = "dup-" + a.id
            val e =
                shouldThrow<SQLException> {
                    rolledBack { conn ->
                        for (id in listOf(a.id, b.id)) {
                            conn.prepareStatement(sql).use { ps ->
                                ps.setString(1, hash)
                                ps.setTimestamp(2, Timestamp.from(Instant.now().plusSeconds(3600)))
                                ps.setObject(3, id)
                                ps.executeUpdate()
                            }
                        }
                    }
                }
            e.sqlState shouldBe "23505"
        } finally {
            AdminAuthTestSupport.cleanupAdmin(dataSource, a.id)
            AdminAuthTestSupport.cleanupAdmin(dataSource, b.id)
        }
    }

    "the partial unique index exists and its predicate has no NOW()" {
        val def =
            dataSource.connection.use { conn ->
                conn.prepareStatement(
                    "SELECT indexdef FROM pg_indexes WHERE tablename = 'admin_users' AND indexname = 'admin_users_enrollment_token_idx'",
                ).use { ps -> ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null } }
            }!!
        def shouldContain "CREATE UNIQUE INDEX"
        def shouldContain "WHERE (enrollment_token_hash IS NOT NULL)"
        def.lowercase() shouldNotContain "now()"
    }

    "existing rows, including the V18 system actor, have both columns NULL" {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "SELECT enrollment_token_hash, enrollment_expires_at, is_active, role FROM admin_users WHERE id = ?",
            ).use { ps ->
                ps.setObject(1, SuspensionUnbanWorker.SYSTEM_ACTOR_ID)
                ps.executeQuery().use { rs ->
                    rs.next() shouldBe true
                    rs.getString(1) shouldBe null
                    rs.getTimestamp(2) shouldBe null
                    rs.getBoolean(3) shouldBe false
                    rs.getString(4) shouldBe "read_only"
                }
            }
        }
    }

    "re-applying the V48 DDL is a no-op (staging branch deploys re-apply)" {
        rolledBack { conn -> conn.createStatement().use { it.execute(migrationSql) } }
    }

    "V48 SQL is additive: no DELETE/UPDATE/DROP, no table, no GRANT/REVOKE" {
        val stripped =
            migrationSql.lineSequence()
                .map { it.replace(Regex("--.*$"), "") }
                .joinToString("\n")
        Regex("(?im)^\\s*DELETE\\b").containsMatchIn(stripped) shouldBe false
        Regex("(?im)^\\s*UPDATE\\b").containsMatchIn(stripped) shouldBe false
        Regex("(?im)\\bDROP\\b").containsMatchIn(stripped) shouldBe false
        Regex("(?im)\\bCREATE\\s+TABLE\\b").containsMatchIn(stripped) shouldBe false
        Regex("(?im)\\b(GRANT|REVOKE)\\b").containsMatchIn(stripped) shouldBe false
    }
})
