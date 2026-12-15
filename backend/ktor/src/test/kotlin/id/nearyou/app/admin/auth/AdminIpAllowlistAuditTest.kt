package id.nearyou.app.admin.auth

import ch.qos.logback.classic.Level
import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.TestDb
import id.nearyou.app.admin.SuspensionUnbanWorker
import id.nearyou.app.admin.actionslog.ActionsLogTestSupport
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.sql.Connection
import java.sql.SQLException
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource
import kotlin.time.Duration.Companion.seconds

/**
 * `admin-ip-allowlist` "Every allowlist change is recorded in the admin audit log". Every call to
 * [recordAdminIpAllowlistChange] stands for one application start. Runs as `admin_app`, the
 * admin module's own role, unless a test needs more connections than that pool has.
 */
@Tags("database")
class AdminIpAllowlistAuditTest : StringSpec({

    val dataSource: HikariDataSource = AdminAuthTestSupport.hikari()
    afterSpec { dataSource.close() }

    fun deleteRows() =
        withAuditLogImmutabilityBypassed { owner ->
            owner.createStatement().use {
                it.executeUpdate("DELETE FROM admin_actions_log WHERE action_type IN ('$ACTION', '$OTHER_ACTION')")
            }
        }
    beforeEach { deleteRows() }
    afterEach { deleteRows() }

    fun start(
        raw: String,
        revision: String? = null,
        on: DataSource = AdminAppRole.dataSource,
    ) = recordAdminIpAllowlistChange(on, AdminIpAllowlist.load(raw, "test"), revision)

    fun rows(): List<Row> =
        dataSource.connection.use { conn ->
            conn.createStatement().use { st ->
                st.executeQuery(
                    """
                    SELECT admin_id, reason, before_state::text, after_state::text, created_at,
                           num_nonnulls(target_type, target_id, host(ip), user_agent) AS extras
                      FROM admin_actions_log WHERE action_type = '$ACTION' ORDER BY created_at
                    """.trimIndent(),
                ).use { rs ->
                    buildList {
                        while (rs.next()) {
                            add(
                                Row(
                                    adminId = rs.getObject("admin_id", UUID::class.java),
                                    reason = rs.getString("reason"),
                                    before = Json.parseToJsonElement(rs.getString("before_state")),
                                    after = Json.parseToJsonElement(rs.getString("after_state")),
                                    createdAt = rs.getTimestamp("created_at").toInstant(),
                                    extras = rs.getInt("extras"),
                                ),
                            )
                        }
                    }
                }
            }
        }

    /**
     * Starts one instance per value while the recorder's lock is held, and releases it once all
     * of them wait for it, so every transaction began before any of them could record. Returns
     * the database time just before the release.
     */
    suspend fun startTogether(values: List<String>): Instant =
        coroutineScope {
            TestDb.migratorConnection().use { holder ->
                holder.autoCommit = false
                holder.createStatement().use { it.execute("SELECT pg_advisory_xact_lock($ALLOWLIST_AUDIT_LOCK_KEY)") }
                val instances = values.map { async(Dispatchers.IO) { start(it, on = dataSource) } }
                eventually(10.seconds) { holder.waitersForAuditLock() shouldBe values.size }
                val released = holder.databaseTime()
                holder.commit()
                instances.awaitAll()
                released
            }
        }

    "the default state writes nothing" {
        start("off")
        start("")
        rows().shouldBeEmpty()
    }

    "turning it on writes one row as the system actor, and reordering the entries is not a change" {
        start("2001:db8::/32,203.0.113.7/24")
        start("203.0.113.7/24, 2001:db8::/32")
        // Host bits and duplicates are not a change either.
        start("203.0.113.0/24,2001:db8:1::/32,203.0.113.99/24")

        val row = rows().single()
        row.adminId shouldBe SuspensionUnbanWorker.SYSTEM_ACTOR_ID
        row.before shouldBe json("""{"enabled": false}""")
        row.after shouldBe json("""{"enabled": true, "ranges": ["2001:db8:0:0:0:0:0:0/32", "203.0.113.0/24"]}""")
        row.reason shouldBe null
        row.extras shouldBe 0
    }

    "changing the ranges and turning it off each record the previous state" {
        start("203.0.113.0/24")
        // A newer row of another action is not the recorded state.
        ActionsLogTestSupport.seedActionLog(
            dataSource,
            SuspensionUnbanWorker.SYSTEM_ACTOR_ID,
            OTHER_ACTION,
            createdAt = Instant.now().plusSeconds(60),
            afterStateJson = """{"enabled": true, "ranges": ["198.51.100.7/32"]}""",
        )
        start("198.51.100.7")
        start("off")
        start("off")

        val states = rows()
        states.map { it.after } shouldBe
            listOf(
                json("""{"enabled": true, "ranges": ["203.0.113.0/24"]}"""),
                json("""{"enabled": true, "ranges": ["198.51.100.7/32"]}"""),
                json("""{"enabled": false}"""),
            )
        states.shouldChain()
    }

    "skipped entries are recorded as a count, never as text" {
        start("203.0.113.0/24,not-an-address")
        rows().single().after shouldBe json("""{"enabled": true, "ranges": ["203.0.113.0/24"], "invalid_entries": 1}""")
    }

    "instances that start together with the same state record one change once" {
        startTogether(List(POOL) { "203.0.113.0/24" })
        rows() shouldHaveSize 1
    }

    "instances that start together with different states keep an unbroken chain" {
        val released = startTogether(List(POOL) { "203.0.113.$it" })
        val recorded = rows()
        recorded shouldHaveSize POOL
        recorded.shouldChain()
        // Stamped after the lock was held, not at transaction start, which was before the release.
        recorded.all { it.createdAt > released } shouldBe true
    }

    "the row names the revision, and a new revision with the same allowlist is not a change" {
        start("203.0.113.0/24", revision = "svc-00001-abc")
        start("203.0.113.0/24", revision = "svc-00002-def")
        rows().single().reason shouldBe "revision=svc-00001-abc"
    }

    "an unreachable database is reported without throwing and without the ranges" {
        val down =
            object : DataSource by dataSource {
                override fun getConnection(): Connection = throw SQLException("no route while recording 203.0.113.0/24")
            }
        val (_, lines) = capturingAllowlistLogs { start("203.0.113.0/24", on = down) }
        val error = lines.single { it.level == Level.ERROR }
        error.formattedMessage shouldBe "event=admin_ip_allowlist_audit_failed reason=SQLException"
        error.throwableProxy shouldBe null
        error.formattedMessage shouldNotContain "203.0.113"
    }

    "a database that answers at the third try records the change without an error" {
        var tries = 0
        val slow =
            object : DataSource by dataSource {
                override fun getConnection(): Connection = if (++tries < 3) throw SQLException("timed out") else dataSource.connection
            }
        val (_, lines) = capturingAllowlistLogs { start("203.0.113.0/24", on = slow) }
        lines.none { it.level == Level.ERROR } shouldBe true
        rows() shouldHaveSize 1
        tries shouldBe 3
    }

    "a failed insert is rolled back and the next start records the change" {
        withFailingConstraint("admin_actions_log", "zzz_fail_allowlist_audit", "action_type <> '$ACTION'") {
            val (_, lines) = capturingAllowlistLogs { start("203.0.113.0/24") }
            lines.count { it.formattedMessage.startsWith("event=admin_ip_allowlist_audit_failed") } shouldBe 1
        }
        rows().shouldBeEmpty()
        start("203.0.113.0/24")
        rows() shouldHaveSize 1
    }
})

private const val ACTION = "admin_ip_allowlist_changed"
private const val OTHER_ACTION = "test_unrelated_action"

/** `AdminAuthTestSupport.hikari()`'s pool size: how many instances can wait for the lock at once. */
private const val POOL = 4

private data class Row(
    val adminId: UUID,
    val reason: String?,
    val before: JsonElement,
    val after: JsonElement,
    val createdAt: Instant,
    /** How many of target_type, target_id, ip and user_agent are set. */
    val extras: Int,
)

private fun json(text: String): JsonElement = Json.parseToJsonElement(text)

private fun List<Row>.shouldChain() {
    first().before shouldBe json("""{"enabled": false}""")
    zipWithNext().forEach { (previous, next) -> next.before shouldBe previous.after }
}

private fun Connection.waitersForAuditLock(): Int =
    prepareStatement(
        """
        SELECT count(*) FROM pg_locks
         WHERE locktype = 'advisory' AND NOT granted AND objsubid = 1
           AND ((classid::bigint << 32) | objid::bigint) = ?
           AND database = (SELECT oid FROM pg_database WHERE datname = current_database())
        """.trimIndent(),
    ).use { ps ->
        ps.setLong(1, ALLOWLIST_AUDIT_LOCK_KEY)
        ps.executeQuery().use { rs ->
            rs.next()
            rs.getInt(1)
        }
    }

private fun Connection.databaseTime(): Instant =
    createStatement().use { st ->
        st.executeQuery("SELECT clock_timestamp()").use { rs ->
            rs.next()
            rs.getTimestamp(1).toInstant()
        }
    }
