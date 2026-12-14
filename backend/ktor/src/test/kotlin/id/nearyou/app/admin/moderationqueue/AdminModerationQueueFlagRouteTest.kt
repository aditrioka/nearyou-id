package id.nearyou.app.admin.moderationqueue

import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.admin.auth.AdminAuditLogger
import id.nearyou.app.admin.auth.AdminAuthProvider
import id.nearyou.app.admin.auth.AdminAuthTestSupport
import id.nearyou.app.admin.auth.AdminCsrfGate
import id.nearyou.app.admin.moderation.UserModerationTestSupport
import id.nearyou.app.admin.reportqueue.ReportQueueTestSupport
import id.nearyou.app.admin.reportqueue.ReportResolutionTestSupport
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeIn
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.formUrlEncode
import java.time.Instant
import java.util.UUID

/**
 * Route tests for `POST /admin/moderation-queue/flag` (`admin-flag-for-review`
 * task 3.2) and the flag entry points it serves (task 3.3): the moderation-queue
 * card, the user profile tile, the post edit-history form and the chat redaction
 * form; plus the Report Queue representative row skipping `admin_flag` (design
 * D10) and the flag's profile-history entry (task 3.4).
 *
 * DB-backed; tagged `database`. `withAdminApp` mounts the full admin module on the
 * scoped `admin_app` pool, so these also prove the grants cover the flag write.
 */
@Tags("database")
class AdminModerationQueueFlagRouteTest : StringSpec({

    val dataSource: HikariDataSource = AdminAuthTestSupport.hikari()
    afterSpec { dataSource.close() }

    val seeded = mutableListOf<UUID>()
    val seededAdmins = mutableListOf<UUID>()
    afterEach {
        ReportQueueTestSupport.cleanup(dataSource, seeded)
        seeded.clear()
        seededAdmins.forEach { AdminAuthTestSupport.cleanupAdmin(dataSource, it) }
        seededAdmins.clear()
    }

    class Session(val adminId: UUID, val token: String)

    fun session(role: String = "owner"): Session {
        val admin = AdminAuthTestSupport.seedAdmin(dataSource, role = role).also { seededAdmins += it.id }
        return Session(admin.id, AdminAuthTestSupport.seedSession(dataSource, admin.id))
    }

    fun user(): UUID = ReportResolutionTestSupport.seedUser(dataSource).also { seeded += it }

    fun post(author: UUID = user()): UUID = ReportQueueTestSupport.seedPost(dataSource, author).also { seeded += it }

    fun reply(author: UUID = user()): UUID = ReportQueueTestSupport.seedReply(dataSource, post(), author).also { seeded += it }

    fun chatMessage(sender: UUID = user()): UUID = ReportQueueTestSupport.seedChatMessage(dataSource, sender).also { seeded += it }

    fun cookie(s: Session) = "${AdminAuthProvider.COOKIE_NAME}=${s.token}"

    suspend fun HttpClient.flag(
        s: Session,
        targetType: String,
        targetId: String,
        note: String? = "needs a look",
        csrf: Boolean = true,
        htmx: Boolean = false,
    ): HttpResponse =
        post("/admin/moderation-queue/flag") {
            header(HttpHeaders.Cookie, cookie(s))
            contentType(ContentType.Application.FormUrlEncoded)
            if (htmx) header("HX-Request", "true")
            val fields = mutableListOf("target_type" to targetType, "target_id" to targetId)
            if (note != null) fields += "note" to note
            if (csrf) fields += "_csrf" to AdminAuthTestSupport.csrfFor(s.token)
            setBody(fields.formUrlEncode())
        }

    suspend fun HttpClient.page(
        s: Session,
        path: String,
        htmx: Boolean = false,
    ): String =
        get(path) {
            header(HttpHeaders.Cookie, cookie(s))
            if (htmx) header("HX-Request", "true")
        }.also { it.status shouldBe HttpStatusCode.OK }.bodyAsText()

    fun flagRow(
        type: String,
        id: UUID,
    ): Pair<UUID, String>? =
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "SELECT id, status FROM moderation_queue WHERE target_type = ? AND target_id = ? AND trigger = 'admin_flag'",
            ).use { ps ->
                ps.setString(1, type)
                ps.setObject(2, id)
                ps.executeQuery().use { rs -> if (rs.next()) rs.getObject("id", UUID::class.java) to rs.getString("status") else null }
            }
        }

    fun flagAudits(adminId: UUID) =
        AdminAuthTestSupport.latestAuditRows(dataSource, adminId).filter { it.actionType == AdminAuditLogger.MODERATION_QUEUE_FLAGGED }

    // ============================ 3.2 the route ================================

    "a moderator flagging a post gets 303 to the pending admin_flag listing and a pending row with the note" {
        val s = session("moderator")
        val p = post()
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res = client.flag(s, "post", p.toString(), note = "spam ring, check author")
            res.status shouldBe HttpStatusCode.SeeOther
            res.headers[HttpHeaders.Location] shouldBe "/admin/moderation-queue?status=pending&trigger=admin_flag"
        }
        flagRow("post", p)!!.second shouldBe "pending"
        flagAudits(s.adminId) shouldHaveSize 1
    }

    "an owner can flag each of the four target types" {
        val s = session("owner")
        val targets = listOf("post" to post(), "reply" to reply(), "user" to user(), "chat_message" to chatMessage())
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            targets.forEach { (type, id) -> client.flag(s, type, id.toString()).status shouldBe HttpStatusCode.SeeOther }
        }
        targets.forEach { (type, id) -> flagRow(type, id)!!.second shouldBe "pending" }
    }

    "an unauthenticated flag redirects to login and writes nothing" {
        val p = post()
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res =
                client.post("/admin/moderation-queue/flag") {
                    contentType(ContentType.Application.FormUrlEncoded)
                    setBody(listOf("target_type" to "post", "target_id" to p.toString(), "note" to "x").formUrlEncode())
                }
            res.status shouldBe HttpStatusCode.Found
            res.headers[HttpHeaders.Location] shouldBe "/admin/login"
        }
        flagRow("post", p) shouldBe null
    }

    "a missing CSRF token gets 403, one admin_csrf_violation row and no queue row" {
        val s = session("moderator")
        val p = post()
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            client.flag(s, "post", p.toString(), csrf = false).status shouldBe HttpStatusCode.Forbidden
        }
        flagRow("post", p) shouldBe null
        AdminAuthTestSupport.latestAuditRows(dataSource, s.adminId).map { it.actionType } shouldBe listOf("admin_csrf_violation")
    }

    "a read_only session gets 403 with no write" {
        val s = session("read_only")
        val p = post()
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            client.flag(s, "post", p.toString()).status shouldBe HttpStatusCode.Forbidden
        }
        flagRow("post", p) shouldBe null
        AdminAuthTestSupport.countAuditRows(dataSource, s.adminId) shouldBe 0
    }

    "a moderator cannot flag a chat message (403, no write); an admin can (303)" {
        val moderator = session("moderator")
        val admin = session("admin")
        val m = chatMessage()
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            client.flag(moderator, "chat_message", m.toString()).status shouldBe HttpStatusCode.Forbidden
            flagRow("chat_message", m) shouldBe null
            AdminAuthTestSupport.countAuditRows(dataSource, moderator.adminId) shouldBe 0

            client.flag(admin, "chat_message", m.toString()).status shouldBe HttpStatusCode.SeeOther
        }
        flagRow("chat_message", m)!!.second shouldBe "pending"
    }

    "invalid input is a 400 that writes nothing" {
        val s = session("moderator")
        val p = post()
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            listOf(
                Triple("dm", p.toString(), "ok"),
                Triple("post", "not-a-uuid", "ok"),
                Triple("post", p.toString(), "   "),
                Triple("post", p.toString(), "​​​"),
                Triple("post", p.toString(), "a".repeat(501)),
                Triple("post", p.toString(), null),
            ).forEach { (type, id, note) ->
                client.flag(s, type, id, note = note).status shouldBe HttpStatusCode.BadRequest
            }
        }
        flagRow("post", p) shouldBe null
        AdminAuthTestSupport.countAuditRows(dataSource, s.adminId) shouldBe 0
    }

    "a 500-character note is accepted" {
        val s = session("moderator")
        val u = user()
        val note = "n".repeat(500)
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            client.flag(s, "user", u.toString(), note = note).status shouldBe HttpStatusCode.SeeOther
        }
        flagAudits(s.adminId).single().reason shouldBe note
        flagNotes(dataSource, u) shouldBe note
    }

    "not found, a mistyped id, already pending and quota render the queue page with a message and no audit row" {
        val s = session("moderator")
        val p = post()
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            // No such reply.
            client.flag(s, "reply", UUID.randomUUID().toString()).let {
                it.status shouldBe HttpStatusCode.OK
                it.bodyAsText() shouldContain "No such target. No change made."
            }
            // A post id sent as a user id.
            client.flag(s, "user", p.toString()).bodyAsText() shouldContain "No such target. No change made."
            flagRow("user", p) shouldBe null

            client.flag(s, "post", p.toString()).status shouldBe HttpStatusCode.SeeOther
            client.flag(s, "post", p.toString(), note = "again").let {
                it.status shouldBe HttpStatusCode.OK
                val body = it.bodyAsText()
                body shouldContain "This target is already flagged and pending review. No change made."
                body shouldContain "<html"
            }
            flagAudits(s.adminId) shouldHaveSize 1

            repeat(29) { insertFlagAudit(dataSource, s.adminId) }
            client.flag(s, "post", post().toString()).bodyAsText() shouldContain "Flag quota exceeded (30/hour)."
        }
        flagAudits(s.adminId) shouldHaveSize 30
    }

    "a reopen answers 303; with HX-Request a success still answers 303 and an in-band outcome the full page" {
        val s = session("moderator")
        val u = user()
        ReportQueueTestSupport.seedQueueRow(dataSource, "user", u, "admin_flag", status = "resolved")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            client.flag(s, "user", u.toString()).status shouldBe HttpStatusCode.SeeOther
            client.flag(s, "post", post().toString(), htmx = true).let {
                it.status shouldBe HttpStatusCode.SeeOther
                it.headers[HttpHeaders.Location] shouldBe "/admin/moderation-queue?status=pending&trigger=admin_flag"
            }
            // An in-band outcome is the whole queue page even when HX-Request is sent.
            client.flag(s, "user", u.toString(), htmx = true).let {
                it.status shouldBe HttpStatusCode.OK
                val body = it.bodyAsText()
                body shouldContain "This target is already flagged and pending review. No change made."
                body shouldContain "<html"
            }
        }
        flagRow("user", u)!!.second shouldBe "pending"
    }

    "following the redirect lists the flagged row with its note escaped; it resolves through /{id}/resolve with keep" {
        val s = session("moderator")
        val u = user()
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val location = client.flag(s, "user", u.toString(), note = "<script>alert(1)</script>").headers[HttpHeaders.Location]!!
            val (queueId, _) = flagRow("user", u)!!
            val listing = client.page(s, location)
            val card = listing.split("<article").single { it.contains("id=\"mq-$queueId\"") }
            card shouldContain "&lt;script&gt;alert(1)"
            listing shouldNotContain "<script>alert(1)"

            val resolved =
                client.post("/admin/moderation-queue/$queueId/resolve") {
                    header(HttpHeaders.Cookie, cookie(s))
                    contentType(ContentType.Application.FormUrlEncoded)
                    setBody(
                        listOf(
                            "resolution" to "keep",
                            "surface" to "moderation-queue",
                            "_csrf" to AdminAuthTestSupport.csrfFor(s.token),
                        ).formUrlEncode(),
                    )
                }
            resolved.status shouldBe HttpStatusCode.SeeOther
            ReportResolutionTestSupport.loadQueue(dataSource, queueId).let {
                it.status shouldBe "resolved"
                it.resolution shouldBe "keep"
            }
            UserModerationTestSupport.auditRowsForTarget(dataSource, queueId, "moderation_queue_resolved") shouldHaveSize 1
        }
    }

    "the bare POST /admin/moderation-queue stays unrouted" {
        val s = session()
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res =
                client.post("/admin/moderation-queue") {
                    header(HttpHeaders.Cookie, cookie(s))
                    header(AdminCsrfGate.X_CSRF_TOKEN_HEADER, AdminAuthTestSupport.csrfFor(s.token))
                }
            res.status shouldBeIn listOf(HttpStatusCode.NotFound, HttpStatusCode.MethodNotAllowed)
        }
    }

    // ========================= 3.3 entry-point renders =========================

    "the queue page carries the flag form (chat_message for owners only); the HTMX fragment does not" {
        val owner = session("owner")
        val moderator = session("moderator")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val ownerForm = flagForm(client.page(owner, "/admin/moderation-queue"))
            ownerForm shouldContain "name=\"_csrf\" value=\"${AdminAuthTestSupport.csrfFor(owner.token)}\""
            listOf("post", "reply", "user", "chat_message").forEach { ownerForm shouldContain "<option value=\"$it\">" }
            ownerForm shouldContain "name=\"target_id\""
            ownerForm shouldContain "name=\"note\" required maxlength=\"500\""

            val moderatorForm = flagForm(client.page(moderator, "/admin/moderation-queue"))
            listOf("post", "reply", "user").forEach { moderatorForm shouldContain "<option value=\"$it\">" }
            moderatorForm shouldNotContain "chat_message"

            client.page(owner, "/admin/moderation-queue", htmx = true) shouldNotContain FLAG_ACTION
        }
    }

    "the user profile has the flag tile; an unknown user shows none" {
        val s = session("moderator")
        val u = user()
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val form = flagForm(client.page(s, "/admin/users/$u"))
            form shouldContain "name=\"target_type\" value=\"user\""
            form shouldContain "name=\"target_id\" value=\"$u\""
            form shouldContain "name=\"note\" required maxlength=\"500\""
            form shouldContain "name=\"_csrf\" value=\"${AdminAuthTestSupport.csrfFor(s.token)}\""
            client.page(s, "/admin/users/${UUID.randomUUID()}") shouldNotContain FLAG_ACTION
        }
    }

    "post edits show the form and a banner naming both queues; a missing post shows no form" {
        val s = session("moderator")
        val p = post()
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val body = client.page(s, "/admin/posts/$p/edits")
            val form = flagForm(body)
            form shouldContain "name=\"target_type\" value=\"post\""
            form shouldContain "name=\"target_id\" value=\"$p\""
            form shouldContain "name=\"note\" required maxlength=\"500\""
            form shouldContain "name=\"_csrf\" value=\"${AdminAuthTestSupport.csrfFor(s.token)}\""
            val banner = body.substringAfter("<div class=\"banner info\">").substringBefore("</div>")
            banner shouldContain "Report Queue"
            banner shouldContain "Moderation Queue"
            client.page(s, "/admin/posts/${UUID.randomUUID()}/edits") shouldNotContain FLAG_ACTION
        }
    }

    "the chat page has the flag form; the HTMX redaction fragment does not; a redacted message still offers it" {
        val s = session("owner")
        val m = chatMessage()
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val form = flagForm(client.page(s, "/admin/chat-messages/$m"))
            form shouldContain "name=\"target_type\" value=\"chat_message\""
            form shouldContain "name=\"target_id\" value=\"$m\""
            form shouldContain "name=\"note\" required maxlength=\"500\""
            form shouldContain "name=\"_csrf\" value=\"${AdminAuthTestSupport.csrfFor(s.token)}\""

            val fragment =
                client.post("/admin/chat-messages/$m/redact") {
                    header(HttpHeaders.Cookie, cookie(s))
                    header("HX-Request", "true")
                    contentType(ContentType.Application.FormUrlEncoded)
                    setBody(listOf("_csrf" to AdminAuthTestSupport.csrfFor(s.token), "reason" to "doxxing").formUrlEncode())
                }
            fragment.status shouldBe HttpStatusCode.OK
            fragment.bodyAsText() shouldNotContain FLAG_ACTION

            flagForm(client.page(s, "/admin/chat-messages/$m")) shouldContain "name=\"target_id\" value=\"$m\""
        }
    }

    "the Report Queue's representative row skips a newer admin_flag row; a flag-only target shows no queue context" {
        val s = session("owner")
        val both = post()
        val flagOnly = post()
        ReportQueueTestSupport.seedReport(dataSource, user(), "post", both, FAR_FUTURE)
        ReportQueueTestSupport.seedReport(dataSource, user(), "post", flagOnly, FAR_FUTURE.plusSeconds(1))
        val autoHide =
            ReportQueueTestSupport.seedQueueRow(
                dataSource,
                "post",
                both,
                "auto_hide_3_reports",
                createdAt = Instant.now().minusSeconds(60),
            )
        val newerFlag = ReportQueueTestSupport.seedQueueRow(dataSource, "post", both, "admin_flag")
        val onlyFlag = ReportQueueTestSupport.seedQueueRow(dataSource, "post", flagOnly, "admin_flag")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val body = client.page(s, "/admin/reports")
            val bothCard = body.split("<article").single { it.contains(both.toString()) }
            bothCard shouldContain "<b>auto_hide_3_reports</b>"
            bothCard shouldContain "/admin/moderation-queue/$autoHide/resolve"
            bothCard shouldNotContain newerFlag.toString()
            val flagOnlyCard = body.split("<article").single { it.contains(flagOnly.toString()) }
            flagOnlyCard shouldContain "no queue row"
            flagOnlyCard shouldNotContain onlyFlag.toString()
        }
    }

    // ============================ 3.4 history ==================================

    "a flag on a user's post appears as moderation_queue_flagged in the author's profile history" {
        val s = session("moderator")
        val author = user()
        val p = post(author)
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            client.flag(s, "post", p.toString(), note = "pattern of bait posts").status shouldBe HttpStatusCode.SeeOther
            val body = client.page(s, "/admin/users/$author")
            body shouldContain "moderation_queue_flagged"
            body shouldContain "pattern of bait posts"
        }
    }
})

private const val FLAG_ACTION = "action=\"/admin/moderation-queue/flag\""

/** Newer than any other row in the shared DB, so these reports sort first. */
private val FAR_FUTURE: Instant = Instant.parse("2098-01-01T00:00:00Z")

/** The `notes` of the admin_flag row on [targetId]. */
private fun flagNotes(
    dataSource: javax.sql.DataSource,
    targetId: UUID,
): String? =
    dataSource.connection.use { conn ->
        conn.prepareStatement("SELECT notes FROM moderation_queue WHERE target_id = ? AND trigger = 'admin_flag'").use { ps ->
            ps.setObject(1, targetId)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
        }
    }

/** The flag form's markup (from its `<form` to `</form>`). */
private fun flagForm(body: String): String {
    val at = body.indexOf(FLAG_ACTION)
    check(at >= 0) { "no flag form" }
    val start = body.lastIndexOf("<form", at)
    return body.substring(start, body.indexOf("</form>", at))
}

/** A flag ledger row one minute old (the cap counts these). */
private fun insertFlagAudit(
    dataSource: javax.sql.DataSource,
    adminId: UUID,
) {
    dataSource.connection.use { conn ->
        conn.prepareStatement(
            "INSERT INTO admin_actions_log (admin_id, action_type, target_type, target_id, created_at) " +
                "VALUES (?, 'moderation_queue_flagged', 'moderation_queue', ?, NOW() - INTERVAL '1 minute')",
        ).use { ps ->
            ps.setObject(1, adminId)
            ps.setString(2, UUID.randomUUID().toString())
            ps.executeUpdate()
        }
    }
}
