package id.nearyou.app.infra.db

import id.nearyou.app.TestDb
import id.nearyou.app.admin.SuspensionUnbanWorker
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.postgresql.util.PSQLException
import java.sql.Connection
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Database-dependent smoke test for V42 (`V42__moderation_action_start_and_appeal_supersede.sql`),
 * the schema half of `appeal-eligibility-edge-cases` (#632):
 *
 *   - V42 present in `flyway_schema_history` with success.
 *   - `users.banned_at` (timestamptz) + `users.ban_origin` (text, CHECK 'admin'|'csam') exist.
 *   - `appeals.status` accepts 'superseded'; an unknown status is still rejected (23514); exactly
 *     one CHECK on `appeals` references `status` (the swap replaced the V34 constraint).
 *   - Re-applying the whole V42 file is clean (staging branch deploys may re-run it) and its two
 *     backfills behave: a live CSAM-takedown ban gets `ban_origin = 'csam'` (an unbanned one does
 *     not) and a still-suspended one is escalated to permanent, and a pending appeal whose action
 *     no longer matches the live action is superseded while a matching one stays pending.
 *
 * Every write runs inside a rolled-back transaction on the shared test pool (`autoClose`).
 */
@Tags("database")
class MigrationV42SmokeTest : StringSpec({

    // Schema subject: the migrator (owner), not the suite DB_USER (main_app in CI, #657).
    val dataSource = autoClose(TestDb.migratorPool(maxPoolSize = 4))

    val migrationSql =
        MigrationV42SmokeTest::class.java.classLoader
            .getResourceAsStream("db/migration/V42__moderation_action_start_and_appeal_supersede.sql")!!
            .bufferedReader()
            .use { it.readText() }

    fun seedUser(
        conn: Connection,
        banned: Boolean = false,
        suspendedUntil: Instant? = null,
    ): UUID {
        val id = UUID.randomUUID()
        val short = id.toString().replace("-", "").take(8)
        conn.prepareStatement(
            "INSERT INTO users (id, username, display_name, date_of_birth, invite_code_prefix, is_banned, suspended_until) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?)",
        ).use { ps ->
            ps.setObject(1, id)
            ps.setString(2, "v42_$short")
            ps.setString(3, "V42 Smoke")
            ps.setDate(4, java.sql.Date.valueOf(LocalDate.of(1990, 1, 1)))
            ps.setString(5, "x${short.take(7)}")
            ps.setBoolean(6, banned)
            ps.setTimestamp(7, suspendedUntil?.let { Timestamp.from(it) })
            ps.executeUpdate()
        }
        return id
    }

    fun insertAppeal(
        conn: Connection,
        userId: UUID,
        actionType: String,
        status: String = "pending",
    ): UUID {
        val id = UUID.randomUUID()
        conn.prepareStatement(
            "INSERT INTO appeals (id, user_id, action_type, appeal_text, status) VALUES (?, ?, ?, 'Mohon ditinjau.', ?)",
        ).use { ps ->
            ps.setObject(1, id)
            ps.setObject(2, userId)
            ps.setString(3, actionType)
            ps.setString(4, status)
            ps.executeUpdate()
        }
        return id
    }

    fun insertCsamTakedownAudit(
        conn: Connection,
        uploader: UUID,
    ) {
        conn.prepareStatement(
            "INSERT INTO admin_actions_log (admin_id, action_type, target_type, target_id) VALUES (?, 'csam_takedown', 'user', ?)",
        ).use { ps ->
            ps.setObject(1, SuspensionUnbanWorker.SYSTEM_ACTOR_ID)
            ps.setString(2, uploader.toString())
            ps.executeUpdate()
        }
    }

    fun banOrigin(
        conn: Connection,
        userId: UUID,
    ): String? =
        conn.prepareStatement("SELECT ban_origin FROM users WHERE id = ?").use { ps ->
            ps.setObject(1, userId)
            ps.executeQuery().use { rs ->
                rs.next()
                rs.getString(1)
            }
        }

    fun appealStatus(
        conn: Connection,
        appealId: UUID,
    ): String =
        conn.prepareStatement("SELECT status FROM appeals WHERE id = ?").use { ps ->
            ps.setObject(1, appealId)
            ps.executeQuery().use { rs ->
                rs.next()
                rs.getString(1)
            }
        }

    fun userTimestamp(
        conn: Connection,
        id: UUID,
        column: String,
    ): Instant? =
        conn.prepareStatement("SELECT $column FROM users WHERE id = ?").use { ps ->
            ps.setObject(1, id)
            ps.executeQuery().use { rs ->
                rs.next()
                rs.getTimestamp(1)?.toInstant()
            }
        }

    fun sqlStateOf(block: () -> Unit): String? = (runCatching(block).exceptionOrNull() as? PSQLException)?.sqlState

    /** Runs [block] in a transaction that is always rolled back (nothing persists). */
    fun <T> inRolledBackTx(block: (Connection) -> T): T =
        dataSource.connection.use { conn ->
            conn.autoCommit = false
            try {
                block(conn)
            } finally {
                conn.rollback()
                conn.autoCommit = true
            }
        }

    "V42 present in flyway_schema_history with success" {
        dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT success FROM flyway_schema_history WHERE version = '42'").use { ps ->
                ps.executeQuery().use { rs ->
                    rs.next() shouldBe true
                    rs.getBoolean(1) shouldBe true
                }
            }
        }
    }

    "users.banned_at is timestamptz and users.ban_origin is text, both nullable" {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "SELECT column_name, data_type, is_nullable FROM information_schema.columns " +
                    "WHERE table_name = 'users' AND column_name IN ('banned_at', 'ban_origin')",
            ).use { ps ->
                ps.executeQuery().use { rs ->
                    val cols = buildMap { while (rs.next()) put(rs.getString(1), rs.getString(2) to rs.getString(3)) }
                    cols shouldBe
                        mapOf(
                            "banned_at" to ("timestamp with time zone" to "YES"),
                            "ban_origin" to ("text" to "YES"),
                        )
                }
            }
        }
    }

    "ban_origin accepts 'admin' and 'csam' and rejects anything else (23514)" {
        inRolledBackTx { conn ->
            val u = seedUser(conn, banned = true)

            fun setOrigin(origin: String) =
                conn.prepareStatement("UPDATE users SET ban_origin = ? WHERE id = ?").use { ps ->
                    ps.setString(1, origin)
                    ps.setObject(2, u)
                    ps.executeUpdate()
                }
            setOrigin("admin")
            setOrigin("csam")
            sqlStateOf { setOrigin("report") } shouldBe "23514"
        }
    }

    "appeals.status accepts 'superseded' and still rejects an unknown status (23514)" {
        inRolledBackTx { conn ->
            val u = seedUser(conn, banned = true)
            insertAppeal(conn, u, "permanent_ban", status = "superseded")
            sqlStateOf { insertAppeal(conn, u, "permanent_ban", status = "withdrawn") } shouldBe "23514"
        }
    }

    "exactly one CHECK constraint on appeals references status, and it allows superseded" {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                SELECT conname, pg_get_constraintdef(oid) AS def
                  FROM pg_constraint
                 WHERE conrelid = 'appeals'::regclass
                   AND contype = 'c'
                   AND pg_get_constraintdef(oid) ~ '\mstatus\M'
                """.trimIndent(),
            ).use { ps ->
                ps.executeQuery().use { rs ->
                    val defs = buildMap { while (rs.next()) put(rs.getString("conname"), rs.getString("def")) }
                    defs.keys shouldBe setOf("appeals_status_check")
                    defs.getValue("appeals_status_check") shouldContain "superseded"
                }
            }
        }
    }

    "re-applying V42 is clean, and its backfills set the CSAM origin and supersede stale pending appeals" {
        inRolledBackTx { conn ->
            // CSAM origin backfill: a live ban with a csam_takedown audit row → 'csam';
            // an unbanned user with the same audit row → untouched.
            val csamBanned = seedUser(conn, banned = true)
            insertCsamTakedownAudit(conn, csamBanned)
            val csamLifted = seedUser(conn, banned = false)
            insertCsamTakedownAudit(conn, csamLifted)
            // A pre-V42 takedown skipped an already-suspended uploader: the backfill escalates it to a
            // permanent CSAM ban, and its pending suspension appeal is then superseded.
            val csamSuspended = seedUser(conn, banned = true, suspendedUntil = Instant.now().plus(5, ChronoUnit.DAYS))
            insertCsamTakedownAudit(conn, csamSuspended)
            val csamSuspendedAppeal = insertAppeal(conn, csamSuspended, "suspension")
            // Stale-appeal supersede: a pending suspension appeal under a live permanent ban → superseded;
            // a pending suspension appeal under a live suspension → stays pending; an unbanned user's
            // pending appeal → stays pending.
            val escalated = seedUser(conn, banned = true)
            val staleAppeal = insertAppeal(conn, escalated, "suspension")
            val suspended = seedUser(conn, banned = true, suspendedUntil = Instant.now().plus(3, ChronoUnit.DAYS))
            val liveAppeal = insertAppeal(conn, suspended, "suspension")
            val unbanned = seedUser(conn, banned = false)
            val unbannedAppeal = insertAppeal(conn, unbanned, "permanent_ban")

            conn.createStatement().use { it.execute(migrationSql) }

            banOrigin(conn, csamBanned) shouldBe "csam"
            banOrigin(conn, csamLifted) shouldBe null
            banOrigin(conn, csamSuspended) shouldBe "csam"
            userTimestamp(conn, csamSuspended, "suspended_until") shouldBe null
            // banned_at is deliberately not backfilled (no reliable source).
            userTimestamp(conn, csamBanned, "banned_at") shouldBe null
            userTimestamp(conn, csamSuspended, "banned_at") shouldBe null
            appealStatus(conn, csamSuspendedAppeal) shouldBe "superseded"
            appealStatus(conn, staleAppeal) shouldBe "superseded"
            appealStatus(conn, liveAppeal) shouldBe "pending"
            appealStatus(conn, unbannedAppeal) shouldBe "pending"

            // A second run converges: nothing it touched changes again.
            conn.createStatement().use { it.execute(migrationSql) }
            banOrigin(conn, csamBanned) shouldBe "csam"
            appealStatus(conn, liveAppeal) shouldBe "pending"
        }
    }
})
