package id.nearyou.app.account

import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.TestDb
import id.nearyou.app.admin.SuspensionUnbanWorker
import id.nearyou.app.admin.auth.AdminAuditLogger
import id.nearyou.app.admin.auth.AdminAuthTestSupport
import id.nearyou.app.admin.auth.withAuditLogImmutabilityBypassed
import id.nearyou.app.admin.chatredaction.ChatRedactionRepository
import id.nearyou.app.admin.chatredaction.RedactionOutcome
import id.nearyou.app.admin.moderation.UserModerationRepository
import id.nearyou.app.admin.moderationqueue.FlagOutcome
import id.nearyou.app.admin.moderationqueue.FlagTargetType
import id.nearyou.app.admin.moderationqueue.ModerationQueueFlagRepository
import id.nearyou.app.admin.ratelimit.DestructiveActionRateLimiter
import id.nearyou.app.admin.ratelimit.ModerationQueueFlagRateLimiter
import id.nearyou.app.admin.reportqueue.QueueResolution
import id.nearyou.app.admin.reportqueue.QueueResolutionOutcome
import id.nearyou.app.admin.reportqueue.ReportQueueTestSupport
import id.nearyou.app.admin.reportqueue.ReportResolutionRepository
import id.nearyou.app.admin.reportqueue.ReportResolutionTestSupport
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.ByteArrayInputStream
import java.time.Instant
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * `data-export-moderation-fidelity`:
 *  - #604: the moderation-actions category includes enforcement applied through the report queue
 *    (a `moderation_queue_resolved` row whose `after_state.user_id` names the user), labelled with
 *    the `user_suspended` / `user_banned` vocabulary a direct admin action produces; both arms are
 *    allowlists. Driven through the REAL queue writer (`ReportResolutionRepository`) so the
 *    writer's `after_state` shape and the export read are proven to agree. Negative guards: a
 *    queue shadow ban, a shadow-unban, a content-only resolution, appeal/deletion rows,
 *    `csam_takedown`, admin bookkeeping and another user's rows never surface. Plus the
 *    index-served plan and the CSV shape.
 *  - #659: a chat message an admin redacted (REAL `ChatRedactionRepository`) is exported with
 *    empty content + `redacted = true` in BOTH participants' archives; other messages stay intact.
 *  - admin-flag-for-review: a `moderation_queue_flagged` row naming the user (REAL
 *    `ModerationQueueFlagRepository`) stays out: a flag is a pending review, not enforcement.
 *  - Found while reviewing: a shadow-banned sender's messages reach only that sender's archive
 *    (the chat data plane's visibility rule), so a recipient's export can't reveal the shadow ban.
 *
 * DB-backed; tagged `database`. Cleanup per test on a pool closed LAST in `afterSpec`.
 */
@Tags("database")
class DataExportModerationFidelityTest : StringSpec({

    val dataSource: HikariDataSource = AdminAuthTestSupport.hikari()
    afterSpec { dataSource.close() }

    val auditLogger = AdminAuditLogger(dataSource)
    val rateLimiter = DestructiveActionRateLimiter(dataSource)
    val queueRepo =
        ReportResolutionRepository(dataSource, auditLogger, UserModerationRepository(dataSource, auditLogger, rateLimiter), rateLimiter)
    val gatherRepo = DataExportGatherRepository(dataSource, PeerIdHasher.fromSecret(null))
    val redactionRepo = ChatRedactionRepository(dataSource, auditLogger, rateLimiter)
    val flagRepo = ModerationQueueFlagRepository(dataSource, auditLogger, ModerationQueueFlagRateLimiter())

    val seededIds = mutableListOf<UUID>()
    val seededAdmins = mutableListOf<UUID>()
    afterEach {
        // Users last-in: chat rows/participants/conversations are swept by sender/user/creator id.
        ReportQueueTestSupport.cleanup(dataSource, seededIds)
        seededIds.clear()
        seededAdmins.forEach { AdminAuthTestSupport.cleanupAdmin(dataSource, it) }
        seededAdmins.clear()
    }

    fun seedAdmin(): UUID = AdminAuthTestSupport.seedAdmin(dataSource, role = "owner").id.also { seededAdmins += it }

    fun seedUser(isShadowBanned: Boolean = false): UUID =
        ReportResolutionTestSupport.seedUser(dataSource, isShadowBanned = isShadowBanned).also { seededIds += it }

    /** Seed a post by [author] + a pending queue row for it, then resolve it through the real writer. */
    fun resolveOnPostOf(
        author: UUID,
        resolution: QueueResolution,
        admin: UUID,
    ) {
        val post = ReportQueueTestSupport.seedPost(dataSource, author).also { seededIds += it }
        val queue = ReportQueueTestSupport.seedQueueRow(dataSource, "post", post, trigger = "admin_flag")
        queueRepo.resolveQueueItem(queue, resolution, admin, "owner", IP, UA) shouldBe QueueResolutionOutcome.Applied
    }

    fun insertAudit(
        admin: UUID,
        actionType: String,
        targetType: String,
        targetId: String,
        afterStateJson: String? = null,
    ) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "INSERT INTO admin_actions_log (admin_id, action_type, target_type, target_id, after_state) " +
                    "VALUES (?, ?, ?, ?, ?::jsonb)",
            ).use { ps ->
                ps.setObject(1, admin)
                ps.setString(2, actionType)
                ps.setString(3, targetType)
                ps.setString(4, targetId)
                ps.setString(5, afterStateJson)
                ps.executeUpdate()
            }
        }
    }

    suspend fun actionTypes(user: UUID): List<String> = gatherRepo.gather(user).moderationActions.map { it.actionType }

    suspend fun archiveFiles(user: UUID): Map<String, String> =
        unzip(DataExportArchiveService().serialize(gatherRepo.gather(user), Instant.now()).bytes)

    fun exec(
        sql: String,
        vararg args: Any,
    ) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                args.forEachIndexed { i, a -> ps.setObject(i + 1, a) }
                ps.executeUpdate()
            }
        }
    }

    /** A 1:1 conversation between [a] (slot 1, creator) and [b] (slot 2). */
    fun seedConversation(
        a: UUID,
        b: UUID,
    ): UUID {
        val conv = UUID.randomUUID()
        exec("INSERT INTO conversations (id, created_by) VALUES (?, ?)", conv, a)
        exec("INSERT INTO conversation_participants (conversation_id, user_id, slot) VALUES (?, ?, 1)", conv, a)
        exec("INSERT INTO conversation_participants (conversation_id, user_id, slot) VALUES (?, ?, 2)", conv, b)
        return conv
    }

    fun seedMessage(
        conv: UUID,
        sender: UUID,
        content: String,
    ): UUID {
        val id = UUID.randomUUID()
        exec("INSERT INTO chat_messages (id, conversation_id, sender_id, content) VALUES (?, ?, ?, ?)", id, conv, sender, content)
        return id
    }

    "a suspension applied through the report queue appears as user_suspended" {
        val admin = seedAdmin()
        val author = seedUser()
        resolveOnPostOf(author, QueueResolution.SUSPEND_AUTHOR_7D, admin)

        actionTypes(author) shouldContainExactly listOf("user_suspended")
    }

    "a ban applied through the report queue appears as user_banned" {
        val admin = seedAdmin()
        val author = seedUser()
        resolveOnPostOf(author, QueueResolution.BAN_AUTHOR, admin)

        actionTypes(author) shouldContainExactly listOf("user_banned")
    }

    "a shadow ban applied through the report queue never appears (stealth)" {
        val admin = seedAdmin()
        val author = seedUser()
        resolveOnPostOf(author, QueueResolution.SHADOW_BAN_AUTHOR, admin)

        actionTypes(author).shouldBeEmpty()
    }

    "a direct shadow ban and its lift never appear (stealth)" {
        val admin = seedAdmin()
        val user = seedUser()
        insertAudit(admin, "user_shadow_banned", "user", user.toString())
        insertAudit(admin, "user_shadow_unbanned", "user", user.toString())

        actionTypes(user).shouldBeEmpty()
    }

    "a content-only queue resolution (hide) on the user's post does not appear" {
        val admin = seedAdmin()
        val author = seedUser()
        resolveOnPostOf(author, QueueResolution.HIDE, admin)
        // The real writer gives hide/keep no user_id; these synthetic rows DO name the author, so
        // only the queue arm's resolution allowlist keeps them out.
        listOf("hide", "keep").forEach {
            insertAudit(
                admin,
                "moderation_queue_resolved",
                "moderation_queue",
                UUID.randomUUID().toString(),
                """{"resolution":"$it","user_id":"$author"}""",
            )
        }

        actionTypes(author).shouldBeEmpty()
    }

    "another user's queue enforcement does not leak into the export" {
        val admin = seedAdmin()
        val a = seedUser()
        val b = seedUser()
        resolveOnPostOf(b, QueueResolution.BAN_AUTHOR, admin)
        insertAudit(admin, "user_warned", "user", b.toString())

        actionTypes(a).shouldBeEmpty()
        // Positive control: the same rows DO surface in B's own export.
        actionTypes(b) shouldContainExactly listOf("user_banned", "user_warned")
    }

    "direct and queue enforcement merge oldest-first, each row once" {
        val admin = seedAdmin()
        val user = seedUser()
        insertAudit(admin, "user_warned", "user", user.toString())
        resolveOnPostOf(user, QueueResolution.SUSPEND_AUTHOR_7D, admin)
        // A direct row that ALSO names the user in after_state.user_id — still one row.
        insertAudit(
            admin,
            "user_banned",
            "user",
            user.toString(),
            """{"user_id":"$user","is_banned":true}""",
        )

        actionTypes(user) shouldContainExactly listOf("user_warned", "user_suspended", "user_banned")
    }

    "appeal decisions and a deletion expedite naming the user do not appear" {
        val admin = seedAdmin()
        val user = seedUser()
        val ref = UUID.randomUUID().toString()
        insertAudit(admin, "appeal_approved", "appeal", ref, """{"status":"approved","lifted_ban":true,"user_id":"$user"}""")
        insertAudit(admin, "appeal_rejected", "appeal", ref, """{"status":"rejected","user_id":"$user"}""")
        insertAudit(admin, "deletion_request_expedited", "deletion_request", ref, """{"user_id":"$user","expedited":true}""")

        actionTypes(user).shouldBeEmpty()
    }

    "admin flags naming the user (on the account and on its post) do not appear (admin-flag-for-review)" {
        val admin = seedAdmin()
        val user = seedUser()
        val post = ReportQueueTestSupport.seedPost(dataSource, user).also { seededIds += it }
        listOf(FlagTargetType.USER to user, FlagTargetType.POST to post).forEach { (type, id) ->
            flagRepo.flag(type, id, "review please", admin, IP, UA).shouldBeInstanceOf<FlagOutcome.Flagged>()
        }

        actionTypes(user).shouldBeEmpty()
    }

    "direct allowlist: warn/suspend/ban/unban appear; csam_takedown and admin bookkeeping do not" {
        val admin = seedAdmin()
        val user = seedUser()
        listOf(
            "user_warned",
            "csam_takedown",
            "user_suspended",
            "subscription_grace_expedite",
            "referral_manual_grant",
            "privacy_flip_resolved",
            "username_flag_resolved",
            "user_banned",
            "user_unbanned",
        ).forEach { insertAudit(admin, it, "user", user.toString()) }

        actionTypes(user) shouldContainExactly listOf("user_warned", "user_suspended", "user_banned", "user_unbanned")
    }

    "an auto-expired suspension exports as user_unbanned; the premium privacy flip does not appear" {
        val admin = seedAdmin()
        val user =
            ReportResolutionTestSupport
                .seedUser(dataSource, isBanned = true, suspendedUntil = Instant.now().minusSeconds(60))
                .also { seededIds += it }
        try {
            insertAudit(admin, "user_suspended", "user", user.toString())
            // The real worker writes the auto-expiry row (system actor), pinning its action_type.
            SuspensionUnbanWorker(dataSource).execute().unbannedUserIds shouldContain user
            insertAudit(admin, "system_privacy_flip_applied", "user", user.toString())

            actionTypes(user) shouldContainExactly listOf("user_suspended", "user_unbanned")
        } finally {
            withAuditLogImmutabilityBypassed { conn ->
                conn.prepareStatement(
                    "DELETE FROM admin_actions_log WHERE action_type = 'system_unban_applied' AND target_id = ?",
                ).use { ps ->
                    ps.setString(1, user.toString())
                    ps.executeUpdate()
                }
            }
        }
    }

    "a redacted chat message is exported empty + redacted=true for BOTH participants; others stay intact" {
        val admin = seedAdmin()
        val sender = seedUser()
        val recipient = seedUser()
        val conv = seedConversation(sender, recipient)
        val secret = "doxx-${UUID.randomUUID()}"
        seedMessage(conv, sender, "halo, apa kabar")
        val redactedId = seedMessage(conv, sender, secret)
        seedMessage(conv, recipient, "baik, makasih")
        val reason = "reason-${UUID.randomUUID()}"
        redactionRepo.redact(redactedId, admin, reason, IP, UA) shouldBe RedactionOutcome.Applied

        for (user in listOf(sender, recipient)) {
            withClue("export of ${if (user == sender) "sender" else "recipient"}") {
                val rows = gatherRepo.gather(user).chatMessages
                rows.map { it.content } shouldContainExactly listOf("halo, apa kabar", null, "baik, makasih")
                rows.map { it.redacted } shouldContainExactly listOf(false, true, false)

                val files = archiveFiles(user)
                files.values.none { it.contains(secret) } shouldBe true
                files.values.none { it.contains(reason) } shouldBe true
                files["README.txt"]!! shouldContain "redacted = true"
                val lines = files["chat_messages.csv"]!!.trimEnd().split("\r\n")
                lines.first() shouldBe "conversation_id,peer_id_hash,direction,content,created_at,redacted"
                lines.size shouldBe 4
                lines[1] shouldContain "\"halo, apa kabar\""
                lines[1].endsWith(",false") shouldBe true
                // The redacted row: conversation_id,peer_id_hash,direction,<empty content>,created_at,true.
                val redactedRow = lines[2].split(",")
                redactedRow.size shouldBe 6
                redactedRow[3] shouldBe ""
                redactedRow[5] shouldBe "true"
                lines[3] shouldContain "\"baik, makasih\""
                lines[3].endsWith(",false") shouldBe true
            }
        }
    }

    "a shadow-banned sender's messages are in their own export but not the recipient's" {
        val shadowBanned = seedUser(isShadowBanned = true)
        val recipient = seedUser()
        val conv = seedConversation(shadowBanned, recipient)
        val hidden = "from-shadow-${UUID.randomUUID()}"
        seedMessage(conv, shadowBanned, hidden)
        seedMessage(conv, recipient, "pesan dari penerima")

        // Recipient: only their own message — the in-app view never showed the other one.
        gatherRepo.gather(recipient).chatMessages.map { it.content } shouldContainExactly listOf("pesan dari penerima")
        archiveFiles(recipient).values.none { it.contains(hidden) } shouldBe true
        // The shadow-banned sender still gets their own message AND the reply they can see.
        gatherRepo.gather(shadowBanned).chatMessages.map { it.content } shouldContainExactly
            listOf(hidden, "pesan dari penerima")
    }

    "moderation_actions.csv keeps its two-column shape and carries the enforcement label" {
        val admin = seedAdmin()
        val author = seedUser()
        resolveOnPostOf(author, QueueResolution.BAN_AUTHOR, admin)

        val bundle = gatherRepo.gather(author)
        val csv = unzip(DataExportArchiveService().serialize(bundle, Instant.now()).bytes)["moderation_actions.csv"]!!
        val lines = csv.trimEnd().split("\r\n")
        lines.first() shouldBe "action_type,created_at"
        lines.size shouldBe 2
        lines[1].startsWith("user_banned,") shouldBe true
        csv shouldNotContain "moderation_queue"
        csv shouldNotContain "ban_author"
    }

    "the moderation-actions read is index-served: both OR arms use an index, no seq scan" {
        val user = UUID.randomUUID().toString()
        // Same technique as UserProfileHistoryTest: seq scans + plain index scans off leave only
        // bitmap paths, which need an index qual on EACH OR arm. SET LOCAL + rollback keeps the
        // settings off the pooled connection. Plans the production predicate alone (no join).
        // Unlike that predicate, both arms here also filter action_type, so V16's
        // admin_actions_type_idx (action_type, created_at) is a competing bitmap source that can
        // tie on a near-empty table and flip between planners (the #631 precedent). Dropping it
        // inside this rolled-back transaction pins the plan to the two indexes the read relies on.
        // DROP INDEX needs the owner: the migrator, not the suite DB_USER (main_app in CI, #657).
        val plan =
            TestDb.migratorConnection().use { conn ->
                conn.autoCommit = false
                try {
                    conn.createStatement().use {
                        it.execute("SET LOCAL lock_timeout = '10s'")
                        it.execute("SET LOCAL enable_seqscan = off")
                        it.execute("SET LOCAL enable_indexscan = off")
                        it.execute("DROP INDEX admin_actions_type_idx")
                    }
                    conn.prepareStatement(
                        "EXPLAIN SELECT 1 FROM admin_actions_log WHERE $DATA_EXPORT_MODERATION_ACTIONS_PREDICATE",
                    ).use { ps ->
                        ps.setString(1, user)
                        ps.setString(2, user)
                        ps.executeQuery().use { rs -> buildString { while (rs.next()) appendLine(rs.getString(1)) } }
                    }
                } finally {
                    conn.rollback()
                    conn.autoCommit = true
                }
            }
        withClue("EXPLAIN:\n$plan") {
            plan shouldNotContain "Seq Scan on admin_actions_log"
            plan shouldContain "BitmapOr"
            plan shouldContain "admin_actions_after_user_idx"
            plan shouldContain "admin_actions_target_idx"
        }
    }
})

private const val IP = "203.0.113.7"
private const val UA = "kotest"

private fun unzip(bytes: ByteArray): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
        var entry = zis.nextEntry
        while (entry != null) {
            out[entry.name] = zis.readBytes().toString(Charsets.UTF_8)
            entry = zis.nextEntry
        }
    }
    return out
}
