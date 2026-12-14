package id.nearyou.app.admin.moderationqueue

import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.admin.auth.AdminAuditLogger
import id.nearyou.app.admin.auth.AdminAuthTestSupport
import id.nearyou.app.admin.moderation.UserModerationTestSupport
import id.nearyou.app.admin.ratelimit.ModerationQueueFlagRateLimiter
import id.nearyou.app.admin.reportqueue.ReportQueueTestSupport
import id.nearyou.app.admin.reportqueue.ReportResolutionTestSupport
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource

/**
 * Repository tests for [ModerationQueueFlagRepository] (`admin-flag-for-review`
 * task 3.1): insert, the pending no-op, the resolved reopen, the concurrent-insert
 * race, coexistence with another trigger's row, target lookup per type, the audit
 * row's `after_state.user_id`, the 30/hour cap, and the no-side-effect guard.
 *
 * DB-backed; tagged `database`. Seeded users/targets (and their queue rows, swept by
 * `target_id`) are cleaned per test; admin audit rows go with `cleanupAdmin`.
 */
@Tags("database")
class ModerationQueueFlagRepositoryTest : StringSpec({

    val dataSource: HikariDataSource = AdminAuthTestSupport.hikari()
    afterSpec { dataSource.close() }

    val repo = ModerationQueueFlagRepository(dataSource, AdminAuditLogger(dataSource), ModerationQueueFlagRateLimiter())

    val seeded = mutableListOf<UUID>()
    val seededAdmins = mutableListOf<UUID>()
    afterEach {
        ReportQueueTestSupport.cleanup(dataSource, seeded)
        seeded.clear()
        seededAdmins.forEach { AdminAuthTestSupport.cleanupAdmin(dataSource, it) }
        seededAdmins.clear()
    }

    fun admin(): UUID = AdminAuthTestSupport.seedAdmin(dataSource, role = "moderator").id.also { seededAdmins += it }

    fun user(): UUID = ReportResolutionTestSupport.seedUser(dataSource).also { seeded += it }

    fun post(author: UUID): UUID = ReportQueueTestSupport.seedPost(dataSource, author).also { seeded += it }

    fun flag(
        type: FlagTargetType,
        id: UUID,
        adminId: UUID,
        note: String = "looks off",
    ): FlagOutcome = repo.flag(type, id, note, adminId, "203.0.113.7", "kotest")

    fun flagAudits(queueId: UUID) =
        UserModerationTestSupport.auditRowsForTarget(dataSource, queueId, AdminAuditLogger.MODERATION_QUEUE_FLAGGED)

    fun afterState(queueId: UUID) = Json.parseToJsonElement(flagAudits(queueId).single().afterStateJson!!).jsonObject

    "a first flag inserts a pending admin_flag row at priority 5 with NULL resolution fields and one audit row" {
        val adminId = admin()
        val author = user()
        val postId = post(author)

        val outcome = flag(FlagTargetType.POST, postId, adminId, note = "check this")

        val queueId = outcome.shouldBeInstanceOf<FlagOutcome.Flagged>().queueId
        val row = loadRow(dataSource, queueId)
        row.targetType shouldBe "post"
        row.targetId shouldBe postId
        row.trigger shouldBe "admin_flag"
        row.priority shouldBe 5
        row.status shouldBe "pending"
        row.resolution shouldBe null
        row.resolvedBy shouldBe null
        row.resolvedAt shouldBe null
        row.notes shouldBe "check this"

        val audit = flagAudits(queueId).single()
        audit.adminId shouldBe adminId
        audit.targetType shouldBe "moderation_queue"
        audit.reason shouldBe "check this"
        audit.beforeStateJson shouldBe null
        audit.ip shouldBe "203.0.113.7"
        audit.userAgent shouldBe "kotest"
        val after = afterState(queueId)
        after["status"]!!.jsonPrimitive.content shouldBe "pending"
        after["trigger"]!!.jsonPrimitive.content shouldBe "admin_flag"
        after["target_type"]!!.jsonPrimitive.content shouldBe "post"
        after["target_id"]!!.jsonPrimitive.content shouldBe postId.toString()
        after["user_id"]!!.jsonPrimitive.content shouldBe author.toString()
    }

    "a repeat flag on a pending row is a no-op: notes and created_at unchanged, no second audit row" {
        val adminId = admin()
        val postId = post(user())
        val queueId = flag(FlagTargetType.POST, postId, adminId, note = "first").shouldBeInstanceOf<FlagOutcome.Flagged>().queueId
        val before = loadRow(dataSource, queueId)

        flag(FlagTargetType.POST, postId, adminId, note = "second") shouldBe FlagOutcome.AlreadyPending

        val after = loadRow(dataSource, queueId)
        after.notes shouldBe "first"
        after.createdAt shouldBe before.createdAt
        flagAudits(queueId) shouldHaveSize 1
    }

    "a flag on a resolved admin_flag row reopens the same id, clears the resolution, and audits the prior state" {
        val adminId = admin()
        val postId = post(user())
        val oldCreatedAt = Instant.now().minus(3, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MICROS)
        val queueId =
            ReportQueueTestSupport.seedQueueRow(dataSource, "post", postId, "admin_flag", status = "resolved", createdAt = oldCreatedAt)
        ReportQueueTestSupport.exec(
            dataSource,
            "UPDATE moderation_queue SET resolution = 'keep', resolved_by = ?, resolved_at = NOW(), notes = 'old' WHERE id = ?",
            adminId,
            queueId,
        )

        flag(FlagTargetType.POST, postId, adminId, note = "again") shouldBe FlagOutcome.Reopened(queueId)

        val row = loadRow(dataSource, queueId)
        row.status shouldBe "pending"
        row.resolution shouldBe null
        row.resolvedBy shouldBe null
        row.resolvedAt shouldBe null
        row.notes shouldBe "again"
        (row.createdAt > oldCreatedAt) shouldBe true
        countFlagRows(dataSource, "post", postId) shouldBe 1
        val before = Json.parseToJsonElement(flagAudits(queueId).single().beforeStateJson!!).jsonObject
        before["status"]!!.jsonPrimitive.content shouldBe "resolved"
        before["resolution"]!!.jsonPrimitive.content shouldBe "keep"
    }

    "concurrent first flags leave one row: exactly one Flagged, the rest AlreadyPending, none errors" {
        val adminId = admin()
        val postId = post(user())
        val threads = 6
        val barrier = CyclicBarrier(threads)
        val pool = Executors.newFixedThreadPool(threads)
        val outcomes =
            try {
                (1..threads).map {
                    pool.submit<FlagOutcome> {
                        barrier.await(10, TimeUnit.SECONDS)
                        flag(FlagTargetType.POST, postId, adminId)
                    }
                }.map { it.get(30, TimeUnit.SECONDS) }
            } finally {
                pool.shutdownNow()
            }

        outcomes.filterIsInstance<FlagOutcome.Flagged>() shouldHaveSize 1
        outcomes.count { it == FlagOutcome.AlreadyPending } shouldBe threads - 1
        countFlagRows(dataSource, "post", postId) shouldBe 1
        flagAudits(outcomes.filterIsInstance<FlagOutcome.Flagged>().single().queueId) shouldHaveSize 1
    }

    "a flag whose insert loses to an uncommitted concurrent insert resolves to AlreadyPending, not an error" {
        val adminId = admin()
        val postId = post(user())
        dataSource.connection.use { other ->
            other.autoCommit = false
            other.prepareStatement(
                "INSERT INTO moderation_queue (target_type, target_id, trigger) VALUES ('post', ?, 'admin_flag')",
            ).use { ps ->
                ps.setObject(1, postId)
                ps.executeUpdate()
            }
            val pool = Executors.newSingleThreadExecutor()
            try {
                // The flag's INSERT blocks on the unique index until `other` commits.
                val pending = pool.submit<FlagOutcome> { flag(FlagTargetType.POST, postId, adminId) }
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                while (!hasLockWaiter(dataSource) && System.nanoTime() < deadline) Thread.sleep(20)
                hasLockWaiter(dataSource) shouldBe true // the flag really is blocked before `other` commits
                other.commit()
                pending.get(30, TimeUnit.SECONDS) shouldBe FlagOutcome.AlreadyPending
            } finally {
                pool.shutdownNow()
                other.autoCommit = true
            }
        }
        countFlagRows(dataSource, "post", postId) shouldBe 1
        AdminAuthTestSupport.latestAuditRows(dataSource, adminId).shouldBeEmpty()
    }

    "a flag coexists with a uu_ite_keyword_match row on the same target" {
        val adminId = admin()
        val postId = post(user())
        val keywordRow = ReportQueueTestSupport.seedQueueRow(dataSource, "post", postId, "uu_ite_keyword_match")

        val queueId = flag(FlagTargetType.POST, postId, adminId).shouldBeInstanceOf<FlagOutcome.Flagged>().queueId

        (queueId == keywordRow) shouldBe false
        loadRow(dataSource, keywordRow).status shouldBe "pending"
        loadRow(dataSource, queueId).trigger shouldBe "admin_flag"
    }

    "a target that does not exist writes nothing, for each type" {
        val adminId = admin()
        FlagTargetType.entries.forEach { type ->
            val missing = UUID.randomUUID()
            flag(type, missing, adminId) shouldBe FlagOutcome.TargetNotFound
            countFlagRows(dataSource, type.wire, missing) shouldBe 0
        }
        AdminAuthTestSupport.latestAuditRows(dataSource, adminId).shouldBeEmpty()
    }

    "after_state.user_id is the post author, the reply author, the user itself and the chat sender" {
        val adminId = admin()
        val postAuthor = user()
        val replyAuthor = user()
        val sender = user()
        val flaggedUser = user()
        val postId = post(postAuthor)
        val replyId = ReportQueueTestSupport.seedReply(dataSource, postId, replyAuthor).also { seeded += it }
        val messageId = ReportQueueTestSupport.seedChatMessage(dataSource, sender).also { seeded += it }

        listOf(
            Triple(FlagTargetType.POST, postId, postAuthor),
            Triple(FlagTargetType.REPLY, replyId, replyAuthor),
            Triple(FlagTargetType.USER, flaggedUser, flaggedUser),
            Triple(FlagTargetType.CHAT_MESSAGE, messageId, sender),
        ).forEach { (type, id, expected) ->
            val queueId = flag(type, id, adminId, note = "note for ${type.wire}").shouldBeInstanceOf<FlagOutcome.Flagged>().queueId
            afterState(queueId)["user_id"]!!.jsonPrimitive.content shouldBe expected.toString()
            afterState(queueId)["target_type"]!!.jsonPrimitive.content shouldBe type.wire
            val audit = flagAudits(queueId).single()
            audit.reason shouldBe "note for ${type.wire}"
            val before = audit.beforeStateJson
            (before == null || Json.parseToJsonElement(before) == JsonNull) shouldBe true
        }
    }

    "at 30 flags in the trailing hour the 31st is RateLimited with no row and no audit row; 29 still flags" {
        val adminId = admin()
        repeat(ModerationQueueFlagRateLimiter.MODERATION_QUEUE_FLAG_CAP - 1) {
            insertAudit(dataSource, adminId, "moderation_queue_flagged")
        }
        val first = post(user())
        flag(FlagTargetType.POST, first, adminId).shouldBeInstanceOf<FlagOutcome.Flagged>() // the 30th

        val second = post(user())
        flag(FlagTargetType.POST, second, adminId) shouldBe FlagOutcome.RateLimited
        countFlagRows(dataSource, "post", second) shouldBe 0
        AdminAuthTestSupport.countAuditRows(dataSource, adminId) shouldBe ModerationQueueFlagRateLimiter.MODERATION_QUEUE_FLAG_CAP
    }

    "flags older than an hour do not count toward the cap" {
        val adminId = admin()
        repeat(ModerationQueueFlagRateLimiter.MODERATION_QUEUE_FLAG_CAP) {
            insertAudit(dataSource, adminId, "moderation_queue_flagged", ageMinutes = 120)
        }

        flag(FlagTargetType.POST, post(user()), adminId).shouldBeInstanceOf<FlagOutcome.Flagged>()
    }

    "an admin at the destructive-action cap can still flag, and a flag is not a destructive action" {
        val adminId = admin()
        repeat(20) { insertAudit(dataSource, adminId, "user_suspended") }

        flag(FlagTargetType.POST, post(user()), adminId).shouldBeInstanceOf<FlagOutcome.Flagged>()
        id.nearyou.app.admin.ratelimit.DestructiveActionRateLimiter(dataSource).countInTrailingHour(adminId) shouldBe 20
    }

    "a flag leaves the target, the author's moderation state and notifications unchanged" {
        val adminId = admin()
        val author = user()
        val postId = post(author)
        val replyId = ReportQueueTestSupport.seedReply(dataSource, postId, author).also { seeded += it }
        val messageId = ReportQueueTestSupport.seedChatMessage(dataSource, author).also { seeded += it }
        val content = ReportQueueTestSupport.chatMessageContent(dataSource, messageId)
        val postContent = textColumn(dataSource, "posts", postId)
        val replyContent = textColumn(dataSource, "post_replies", replyId)
        val redactedAt = chatRedactedAt(dataSource, messageId)
        val userBefore = ReportResolutionTestSupport.loadUserModeration(dataSource, author)

        flag(FlagTargetType.POST, postId, adminId).shouldBeInstanceOf<FlagOutcome.Flagged>()
        flag(FlagTargetType.REPLY, replyId, adminId).shouldBeInstanceOf<FlagOutcome.Flagged>()
        flag(FlagTargetType.CHAT_MESSAGE, messageId, adminId).shouldBeInstanceOf<FlagOutcome.Flagged>()
        flag(FlagTargetType.USER, author, adminId).shouldBeInstanceOf<FlagOutcome.Flagged>()

        ReportResolutionTestSupport.loadAutoHidden(dataSource, "post", postId) shouldBe false
        ReportResolutionTestSupport.loadAutoHidden(dataSource, "reply", replyId) shouldBe false
        ReportQueueTestSupport.chatMessageContent(dataSource, messageId) shouldBe content
        textColumn(dataSource, "posts", postId) shouldBe postContent
        textColumn(dataSource, "post_replies", replyId) shouldBe replyContent
        chatRedactedAt(dataSource, messageId) shouldBe redactedAt
        ReportResolutionTestSupport.loadUserModeration(dataSource, author) shouldBe userBefore
        UserModerationTestSupport.notificationsForUser(dataSource, author).shouldBeEmpty()
    }

    "the flag repository is the only main-source SQL that writes an admin_flag row" {
        val writesQueue = Regex("""(INSERT\s+INTO|UPDATE)\s+moderation_queue""", RegexOption.IGNORE_CASE)
        // Every module's main sources: this one plus the trigger-specific queue writers in infra/ and core/.
        val writers =
            listOf(File("src/main/kotlin"), File("../../infra"), File("../../core"))
                .onEach { check(it.isDirectory) { "scan root ${it.path} missing" } }
                .flatMap { it.absoluteFile.walkTopDown() }
                .filter { it.isFile && it.extension == "kt" && MAIN_SOURCE.containsMatchIn(it.invariantSeparatorsPath) }
                .filter { f -> f.readText().let { it.contains("admin_flag") && writesQueue.containsMatchIn(it) } }
                .map { it.name }
                .toList()
        writers shouldBe listOf("ModerationQueueFlagRepository.kt")
    }

    "before_state is JSON null on a first flag (not an object)" {
        val adminId = admin()
        val queueId = flag(FlagTargetType.USER, user(), adminId).shouldBeInstanceOf<FlagOutcome.Flagged>().queueId
        val raw = flagAudits(queueId).single().beforeStateJson
        (raw == null || Json.parseToJsonElement(raw) == JsonNull) shouldBe true
    }
})

private data class FlagRow(
    val targetType: String,
    val targetId: UUID,
    val trigger: String,
    val priority: Int,
    val status: String,
    val resolution: String?,
    val resolvedBy: UUID?,
    val resolvedAt: Instant?,
    val notes: String?,
    val createdAt: Instant,
)

private fun loadRow(
    dataSource: DataSource,
    id: UUID,
): FlagRow =
    dataSource.connection.use { conn ->
        conn.prepareStatement(
            "SELECT target_type, target_id, trigger, priority, status, resolution, resolved_by, resolved_at, notes, created_at " +
                "FROM moderation_queue WHERE id = ?",
        ).use { ps ->
            ps.setObject(1, id)
            ps.executeQuery().use { rs ->
                check(rs.next()) { "no moderation_queue row $id" }
                FlagRow(
                    targetType = rs.getString("target_type"),
                    targetId = rs.getObject("target_id", UUID::class.java),
                    trigger = rs.getString("trigger"),
                    priority = rs.getInt("priority"),
                    status = rs.getString("status"),
                    resolution = rs.getString("resolution"),
                    resolvedBy = rs.getObject("resolved_by", UUID::class.java),
                    resolvedAt = rs.getTimestamp("resolved_at")?.toInstant(),
                    notes = rs.getString("notes"),
                    createdAt = rs.getTimestamp("created_at").toInstant(),
                )
            }
        }
    }

private fun countFlagRows(
    dataSource: DataSource,
    targetType: String,
    targetId: UUID,
): Int =
    dataSource.connection.use { conn ->
        conn.prepareStatement(
            "SELECT COUNT(*) FROM moderation_queue WHERE target_type = ? AND target_id = ? AND trigger = 'admin_flag'",
        ).use { ps ->
            ps.setString(1, targetType)
            ps.setObject(2, targetId)
            ps.executeQuery().use { rs ->
                rs.next()
                rs.getInt(1)
            }
        }
    }

/** A ledger row aged [ageMinutes] (the `DestructiveActionRateLimiterTest` seeding shape). */
private fun insertAudit(
    dataSource: DataSource,
    adminId: UUID,
    actionType: String,
    ageMinutes: Int = 1,
) {
    dataSource.connection.use { conn ->
        conn.prepareStatement(
            "INSERT INTO admin_actions_log (admin_id, action_type, target_type, target_id, created_at) " +
                "VALUES (?, ?, 'moderation_queue', ?, ?)",
        ).use { ps ->
            ps.setObject(1, adminId)
            ps.setString(2, actionType)
            ps.setString(3, UUID.randomUUID().toString())
            ps.setTimestamp(4, Timestamp.from(Instant.now().minus(ageMinutes.toLong(), ChronoUnit.MINUTES)))
            ps.executeUpdate()
        }
    }
}

/** The `content` of one row of [table] (`posts` / `post_replies`). */
private fun textColumn(
    dataSource: DataSource,
    table: String,
    id: UUID,
): String? =
    dataSource.connection.use { conn ->
        conn.prepareStatement("SELECT content FROM $table WHERE id = ?").use { ps ->
            ps.setObject(1, id)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
        }
    }

/** True while some lock request is waiting (the blocked flag INSERT waits on the other transaction). */
private fun hasLockWaiter(dataSource: DataSource): Boolean =
    dataSource.connection.use { conn ->
        conn.createStatement().use { st ->
            st.executeQuery("SELECT EXISTS (SELECT 1 FROM pg_locks WHERE NOT granted)").use { rs ->
                rs.next()
                rs.getBoolean(1)
            }
        }
    }

/** `src/main`, `src/commonMain`, `src/jvmMain`, … (never a test or build dir). */
private val MAIN_SOURCE = Regex("/src/[A-Za-z]*[mM]ain/")

private fun chatRedactedAt(
    dataSource: DataSource,
    id: UUID,
): Instant? =
    dataSource.connection.use { conn ->
        conn.prepareStatement("SELECT redacted_at FROM chat_messages WHERE id = ?").use { ps ->
            ps.setObject(1, id)
            ps.executeQuery().use { rs ->
                rs.next()
                rs.getTimestamp("redacted_at")?.toInstant()
            }
        }
    }
