package id.nearyou.app.infra.db

import id.nearyou.app.TestDb
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import java.sql.Connection
import java.time.LocalDate
import java.util.UUID

/**
 * Database-dependent smoke test for V51 (`V51__chat_read_receipts.sql`), the schema half of
 * `chat-read-receipts` § "V51 stores the switch on users and a shared read cursor on conversation_participants":
 *
 *   - existing rows read the defaults (`read_receipts_enabled = TRUE`, `receipt_read_at = NULL`);
 *   - `visible_users` is the V50 column list plus `read_receipts_enabled`, without V42's `banned_at` / `ban_origin`;
 *   - the view still hides shadow-banned and deleted users;
 *   - re-applying the file changes nothing (view definition, columns, defaults, the `main_app` grant).
 *
 * Every write runs inside a rolled-back transaction on the migrator pool (`autoClose`).
 */
@Tags("database")
class MigrationV51SmokeTest : StringSpec({

    // Schema subject: the migrator (owner), not the suite DB_USER (main_app in CI, #657).
    val dataSource = autoClose(TestDb.migratorPool(maxPoolSize = 2))

    val migrationSql =
        MigrationV51SmokeTest::class.java.classLoader
            .getResourceAsStream("db/migration/V51__chat_read_receipts.sql")!!
            .bufferedReader()
            .use { it.readText() }

    // The view's columns at V50 (V25's frozen `SELECT u.*`), in order. V51 appends only the switch.
    val v50ViewColumns =
        listOf(
            "id", "username", "display_name", "bio", "email", "google_id_hash", "apple_id_hash",
            "apple_relay_email", "date_of_birth", "private_profile_opt_in", "privacy_flip_scheduled_at",
            "is_shadow_banned", "is_banned", "suspended_until", "device_fingerprint_hash", "token_version",
            "username_last_changed_at", "invite_code_prefix", "analytics_consent", "subscription_status",
            "inviter_reward_claimed_at", "created_at", "deleted_at", "hide_distance_opt_in",
        )

    fun seedUser(
        conn: Connection,
        shadowBanned: Boolean = false,
        deleted: Boolean = false,
    ): UUID {
        val id = UUID.randomUUID()
        val short = id.toString().replace("-", "").take(8)
        conn.prepareStatement(
            "INSERT INTO users (id, username, display_name, date_of_birth, invite_code_prefix, is_shadow_banned, deleted_at) " +
                "VALUES (?, ?, 'V51 Smoke', ?, ?, ?, CASE WHEN ? THEN NOW() END)",
        ).use { ps ->
            ps.setObject(1, id)
            ps.setString(2, "v51_$short")
            ps.setDate(3, java.sql.Date.valueOf(LocalDate.of(1990, 1, 1)))
            ps.setString(4, "x${short.take(7)}")
            ps.setBoolean(5, shadowBanned)
            ps.setBoolean(6, deleted)
            ps.executeUpdate()
        }
        return id
    }

    fun seedConversation(
        conn: Connection,
        a: UUID,
        b: UUID,
    ): UUID {
        val id = UUID.randomUUID()
        conn.prepareStatement("INSERT INTO conversations (id, created_by) VALUES (?, ?)").use { ps ->
            ps.setObject(1, id)
            ps.setObject(2, a)
            ps.executeUpdate()
        }
        listOf(a, b).forEachIndexed { i, user ->
            conn.prepareStatement("INSERT INTO conversation_participants (conversation_id, user_id, slot) VALUES (?, ?, ?)").use { ps ->
                ps.setObject(1, id)
                ps.setObject(2, user)
                ps.setShort(3, (i + 1).toShort())
                ps.executeUpdate()
            }
        }
        return id
    }

    fun viewColumns(conn: Connection): List<String> =
        conn.prepareStatement(
            "SELECT column_name FROM information_schema.columns WHERE table_name = 'visible_users' ORDER BY ordinal_position",
        ).use { ps -> ps.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getString(1)) } } }

    /** Everything re-applying V51 must leave alone, as one comparable snapshot. */
    fun schemaSnapshot(conn: Connection): List<String?> =
        conn.prepareStatement(
            """
            SELECT pg_get_viewdef('visible_users'),
                   (SELECT string_agg(column_name || ':' || data_type || ':' || is_nullable || ':' || coalesce(column_default, ''), ',')
                      FROM information_schema.columns
                     WHERE (table_name = 'users' AND column_name = 'read_receipts_enabled')
                        OR (table_name = 'conversation_participants' AND column_name = 'receipt_read_at')),
                   has_table_privilege('main_app', 'visible_users', 'SELECT')::text
            """.trimIndent(),
        ).use { ps ->
            ps.executeQuery().use { rs ->
                rs.next()
                listOf(rs.getString(1), rs.getString(2), rs.getString(3))
            }
        }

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

    "V51 present in flyway_schema_history with success" {
        dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT success FROM flyway_schema_history WHERE version = '51'").use { ps ->
                ps.executeQuery().use { rs ->
                    rs.next() shouldBe true
                    rs.getBoolean(1) shouldBe true
                }
            }
        }
    }

    /**
     * Puts back the V50 shape, seeds two users and a conversation, then runs V51 over them, so V51's CREATE OR
     * REPLACE meets an existing V50 view and pre-existing rows as it does on deploy. Returns (a, b, conversation).
     */
    fun migrateOverV50Rows(conn: Connection): Triple<UUID, UUID, UUID> {
        conn.createStatement().use {
            it.execute("DROP VIEW visible_users")
            it.execute("ALTER TABLE users DROP COLUMN read_receipts_enabled")
            it.execute("ALTER TABLE conversation_participants DROP COLUMN receipt_read_at")
            it.execute(
                "CREATE VIEW visible_users AS SELECT " + v50ViewColumns.joinToString { "u.$it" } +
                    " FROM users u WHERE u.deleted_at IS NULL AND u.is_shadow_banned = FALSE",
            )
        }
        val a = seedUser(conn)
        val b = seedUser(conn)
        val conversation = seedConversation(conn, a, b)
        conn.createStatement().use { it.execute(migrationSql) }
        return Triple(a, b, conversation)
    }

    fun receiptReadAts(
        conn: Connection,
        conversation: UUID,
    ): List<java.sql.Timestamp?> =
        conn.prepareStatement("SELECT receipt_read_at FROM conversation_participants WHERE conversation_id = ?").use { ps ->
            ps.setObject(1, conversation)
            ps.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getTimestamp(1)) } }
        }

    "Existing rows read the defaults" {
        inRolledBackTx { conn ->
            val (a, b, conversation) = migrateOverV50Rows(conn)
            conn.prepareStatement("SELECT read_receipts_enabled FROM users WHERE id = ?").use { ps ->
                ps.setObject(1, a)
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.getBoolean(1) shouldBe true
                }
            }
            conn.prepareStatement(
                "SELECT receipt_read_at FROM conversation_participants WHERE conversation_id = ? AND user_id = ?",
            ).use { ps ->
                ps.setObject(1, conversation)
                ps.setObject(2, b)
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.getTimestamp(1) shouldBe null
                }
            }
        }
    }

    "receipt_read_at exists post-V51" {
        inRolledBackTx { conn ->
            conn.prepareStatement(
                "SELECT data_type, is_nullable, column_default FROM information_schema.columns " +
                    "WHERE table_name = 'conversation_participants' AND column_name = 'receipt_read_at'",
            ).use { ps ->
                ps.executeQuery().use { rs ->
                    rs.next() shouldBe true
                    rs.getString(1) shouldBe "timestamp with time zone"
                    rs.getString(2) shouldBe "YES"
                    rs.getString(3) shouldBe null
                }
            }
            // Both participant rows that existed before V51 read NULL (no backfill).
            val (_, _, conversation) = migrateOverV50Rows(conn)
            val values = receiptReadAts(conn, conversation)
            values.size shouldBe 2
            values.all { it == null } shouldBe true
        }
    }

    "The view gains exactly the switch" {
        dataSource.connection.use { conn ->
            val columns = viewColumns(conn)
            columns shouldContainExactly v50ViewColumns + "read_receipts_enabled"
            columns shouldNotContain "banned_at"
            columns shouldNotContain "ban_origin"
        }
    }

    "The view still hides shadow-banned and deleted users" {
        inRolledBackTx { conn ->
            val active = seedUser(conn)
            val shadowBanned = seedUser(conn, shadowBanned = true)
            val deleted = seedUser(conn, deleted = true)
            conn.prepareStatement("SELECT id FROM visible_users WHERE id IN (?, ?, ?)").use { ps ->
                ps.setObject(1, active)
                ps.setObject(2, shadowBanned)
                ps.setObject(3, deleted)
                ps.executeQuery().use { rs ->
                    buildList { while (rs.next()) add(rs.getObject(1, UUID::class.java)) } shouldContainExactly listOf(active)
                }
            }
        }
    }

    "Re-applying V51 changes nothing" {
        inRolledBackTx { conn ->
            val before = schemaSnapshot(conn)
            conn.createStatement().use { it.execute(migrationSql) }
            schemaSnapshot(conn) shouldBe before
            viewColumns(conn) shouldContainExactly v50ViewColumns + "read_receipts_enabled"
        }
    }
})
