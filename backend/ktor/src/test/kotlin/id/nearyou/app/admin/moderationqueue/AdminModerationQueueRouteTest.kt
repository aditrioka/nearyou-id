package id.nearyou.app.admin.moderationqueue

import com.zaxxer.hikari.HikariDataSource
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
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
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
 * Route tests for `GET /admin/moderation-queue` and for resolving from it via
 * the shared `POST /admin/moderation-queue/{id}/resolve` with
 * `surface=moderation-queue` (`admin-moderation-queue` tasks 4.2 + 4.3): per-role
 * access, HTMX vs full page, escaping, read-only GET, form rendering, every
 * resolution from this surface with its audit row, the gates, and the
 * unchanged report-queue response without the surface field.
 *
 * DB-backed; tagged `database`. `withAdminApp` mounts the full admin module.
 * The queue is global, so render assertions key on the seeded target ids.
 */
@Tags("database")
class AdminModerationQueueRouteTest : StringSpec({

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

    fun queue(
        targetType: String,
        targetId: UUID,
        trigger: String,
        status: String = "pending",
        createdAt: Instant? = null,
    ): UUID = ReportQueueTestSupport.seedQueueRow(dataSource, targetType, targetId, trigger, status = status, createdAt = createdAt)

    fun cookie(s: Session) = "${AdminAuthProvider.COOKIE_NAME}=${s.token}"

    suspend fun HttpClient.list(
        s: Session,
        query: String = "",
        htmx: Boolean = false,
    ): HttpResponse =
        get("/admin/moderation-queue$query") {
            header(HttpHeaders.Cookie, cookie(s))
            if (htmx) header("HX-Request", "true")
        }

    /** No-JS form POST (`_csrf` in the body) or HTMX POST (`X-CSRF-Token` header). */
    suspend fun HttpClient.resolve(
        s: Session,
        queueId: UUID,
        resolution: String,
        htmx: Boolean = false,
        surface: String? = "moderation-queue",
        extra: List<Pair<String, String>> = emptyList(),
    ): HttpResponse =
        post("/admin/moderation-queue/$queueId/resolve") {
            header(HttpHeaders.Cookie, cookie(s))
            contentType(ContentType.Application.FormUrlEncoded)
            val fields = mutableListOf("resolution" to resolution)
            surface?.let { fields += "surface" to it }
            fields += extra
            if (htmx) {
                header("HX-Request", "true")
                header(AdminCsrfGate.X_CSRF_TOKEN_HEADER, AdminAuthTestSupport.csrfFor(s.token))
            } else {
                fields += "_csrf" to AdminAuthTestSupport.csrfFor(s.token)
            }
            setBody(fields.formUrlEncode())
        }

    fun queueState(id: UUID) = ReportResolutionTestSupport.loadQueue(dataSource, id)

    fun audit(queueId: UUID) = UserModerationTestSupport.auditRowsForTarget(dataSource, queueId, "moderation_queue_resolved")

    // ============================ 4.2 listing ==================================

    "every admin role can view the listing; a report-less row renders with the nav item active" {
        val target = post()
        val q = queue("post", target, "perspective_api_high_score", createdAt = FAR_FUTURE)
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            listOf("owner", "admin", "moderator", "read_only").forEach { role ->
                val res = client.list(session(role))
                res.status shouldBe HttpStatusCode.OK
                val body = res.bodyAsText()
                // Scoped to the row's card: the trigger name is also a filter <option>.
                val c = card(body, q)
                c shouldContain target.toString()
                c shouldContain "<span class=\"st reason\">perspective_api_high_score</span>"
                c shouldContain "<span class=\"st info\">post</span>"
                c shouldContain ">pending</span>"
                c shouldContain "no user report"
                body shouldContain "nitem active\" href=\"/admin/moderation-queue\""
            }
        }
    }

    "unauthenticated GET redirects to login and discloses no row" {
        val target = post()
        queue("post", target, "area_spam")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res = client.get("/admin/moderation-queue")
            res.status shouldBe HttpStatusCode.Found
            res.headers[HttpHeaders.Location] shouldBe "/admin/login"
            res.bodyAsText() shouldNotContain target.toString()
        }
    }

    "HTMX GET returns only the fragment; plain GET returns the full page with the CSRF field" {
        val s = session()
        val q = queue("post", post(), "area_spam", createdAt = FAR_FUTURE)
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val fragment = client.list(s, htmx = true).bodyAsText()
            fragment shouldContain "id=\"moderation-queue-table\""
            fragment shouldNotContain "<html"
            val page = client.list(s).bodyAsText()
            page shouldContain "<html"
            page shouldContain "id=\"moderation-queue-table\""
            // Scoped to the row's form: the layout's logout form carries the same field.
            card(page, q) shouldContain "name=\"_csrf\" value=\"${AdminAuthTestSupport.csrfFor(s.token)}\""
        }
    }

    "a malformed cursor falls back to the first page" {
        val s = session()
        val q = queue("user", user(), "anomaly_detection", createdAt = FAR_FUTURE)
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res = client.list(s, "?cursor=not-a-cursor")
            res.status shouldBe HttpStatusCode.OK
            res.bodyAsText() shouldContain "id=\"mq-$q\""
        }
    }

    "Load older carries the active filters and the cursor; the older page continues without overlap" {
        val s = session()
        val rows = (0 until 51).map { i -> queue("user", user(), "anomaly_detection", createdAt = FAR_FUTURE.plusSeconds(i.toLong())) }
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val first = client.list(s, "?status=pending&trigger=anomaly_detection").bodyAsText()
            val olderUrl =
                Regex("""class="pagination-older"\s+href="([^"]+)"""").find(first)!!.groupValues[1].replace("&amp;", "&")
            olderUrl shouldStartWith "/admin/moderation-queue?"
            olderUrl shouldContain "status=pending"
            olderUrl shouldContain "trigger=anomaly_detection"
            olderUrl shouldContain "cursor="
            val firstPage = rows.filter { first.contains("id=\"mq-$it\"") }
            firstPage shouldHaveSize 50
            firstPage.contains(rows.first()) shouldBe false
            val second = client.list(s, olderUrl.removePrefix("/admin/moderation-queue")).bodyAsText()
            second shouldContain "id=\"mq-${rows.first()}\""
            firstPage.none { second.contains("id=\"mq-$it\"") } shouldBe true
        }
    }

    "notes are HTML-escaped; the anomaly row deep-links to the flagged user" {
        val s = session()
        val flagged = user()
        val q = queue("user", flagged, "anomaly_detection")
        ReportQueueTestSupport.exec(dataSource, "UPDATE moderation_queue SET notes = ? WHERE id = ?", "<script>alert(1)</script>", q)
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val body = client.list(s, "?trigger=anomaly_detection").bodyAsText()
            body shouldContain "&lt;script&gt;alert(1)"
            body shouldNotContain "<script>alert(1)"
            body shouldContain "href=\"/admin/users?q=$flagged\""
        }
    }

    "filters are echoed into the form and the in-row hidden inputs" {
        val s = session()
        queue("post", post(), "area_spam")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val body = client.list(s, "?status=pending&trigger=area_spam").bodyAsText()
            body shouldContain "<option value=\"area_spam\" selected>"
            body shouldContain "<input type=\"hidden\" name=\"trigger\" value=\"area_spam\">"
            body shouldContain "<input type=\"hidden\" name=\"status\" value=\"pending\">"
            body shouldContain "<input type=\"hidden\" name=\"surface\" value=\"moderation-queue\">"
        }
    }

    "target_type is parsed from the query and composes; an injection-shaped value is inert" {
        val s = session()
        val onPost = queue("post", post(), "area_spam", createdAt = FAR_FUTURE)
        val onUser = queue("user", user(), "area_spam", createdAt = FAR_FUTURE)
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val body = client.list(s, "?status=pending&trigger=area_spam&target_type=post").bodyAsText()
            body shouldContain "id=\"mq-$onPost\""
            body shouldNotContain "id=\"mq-$onUser\""
            val injected = client.list(s, "?target_type=post%27%20OR%201%3D1--")
            injected.status shouldBe HttpStatusCode.OK
            injected.bodyAsText() shouldNotContain "id=\"mq-$onPost\""
        }
    }

    "a card renders target state, report count, deep-links and a UTC timestamp" {
        val s = session()
        val hiddenPost = post()
        ReportQueueTestSupport.exec(dataSource, "UPDATE posts SET is_auto_hidden = TRUE WHERE id = ?", hiddenPost)
        ReportQueueTestSupport.seedReport(dataSource, user(), "post", hiddenPost, FAR_FUTURE)
        ReportQueueTestSupport.seedReport(dataSource, user(), "post", hiddenPost, FAR_FUTURE)
        val postRow = queue("post", hiddenPost, "perspective_api_high_score", createdAt = FAR_FUTURE)
        val message = ReportQueueTestSupport.seedChatMessage(dataSource, user()).also { seeded += it }
        val chatRow = queue("chat_message", message, "uu_ite_keyword_match", createdAt = FAR_FUTURE)
        val missing = UUID.randomUUID().also { seeded += it }
        val goneRow = queue("post", missing, "admin_flag", createdAt = FAR_FUTURE)
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val body = client.list(s).bodyAsText()
            val p = card(body, postRow)
            p shouldContain "<span class=\"st err\">auto-hidden</span>"
            p shouldContain "Reports <b>2</b>"
            p shouldNotContain "no user report"
            p shouldContain "href=\"/admin/posts/$hiddenPost/edits\""
            p shouldContain "2098-01-01 00:00 UTC"
            val c = card(body, chatRow)
            c shouldContain "<span class=\"st ok\">visible</span>"
            c shouldContain "href=\"/admin/chat-messages/$message\""
            val g = card(body, goneRow)
            g shouldContain "<span class=\"st neut\">gone</span>"
            g shouldContain "<span class=\"code\">$missing</span>"
            g shouldNotContain "/admin/users?q="
        }
    }

    "pending rows carry a form (hide only on content targets); a resolved row shows its resolution and no form" {
        val s = session()
        val p = queue("post", post(), "area_spam", createdAt = FAR_FUTURE)
        val u = queue("user", user(), "anomaly_detection", createdAt = FAR_FUTURE)
        val resolved = queue("post", post(), "uu_ite_keyword_match", status = "resolved", createdAt = FAR_FUTURE)
        ReportQueueTestSupport.exec(dataSource, "UPDATE moderation_queue SET resolution = 'keep' WHERE id = ?", resolved)
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val body = client.list(s).bodyAsText()
            val postCard = card(body, p)
            postCard shouldContain "<option value=\"hide\">"
            val userCard = card(body, u)
            userCard shouldNotContain "<option value=\"hide\">"
            userCard shouldContain "dismiss, no action"
            val resolvedCard = card(body, resolved)
            resolvedCard shouldContain "resolved · keep"
            resolvedCard shouldNotContain "/resolve"
        }
    }

    "the GET listing writes nothing" {
        val s = session()
        val q = queue("post", post(), "area_spam")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            client.list(s)
            client.list(s, htmx = true)
        }
        AdminAuthTestSupport.countAuditRows(dataSource, s.adminId) shouldBe 0
        queueState(q).status shouldBe "pending"
    }

    "POST on the bare collection is not routed" {
        val s = session()
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res =
                client.post("/admin/moderation-queue") {
                    header(HttpHeaders.Cookie, cookie(s))
                    header(AdminCsrfGate.X_CSRF_TOKEN_HEADER, AdminAuthTestSupport.csrfFor(s.token))
                }
            res.status shouldBeIn listOf(HttpStatusCode.NotFound, HttpStatusCode.MethodNotAllowed)
        }
        AdminAuthTestSupport.countAuditRows(dataSource, s.adminId) shouldBe 0
    }

    // ===================== 4.3 resolving from this surface =====================

    "moderator keep restores an auto-hidden, unreported post; no-JS 303 back here with filters; one audit row" {
        val s = session("moderator")
        val p = post()
        ReportResolutionTestSupport.setAutoHidden(dataSource, "post", p, hidden = true)
        val q = queue("post", p, "perspective_api_high_score")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res =
                client.resolve(s, q, "keep", extra = listOf("status" to "pending", "trigger" to "perspective_api_high_score"))
            res.status shouldBe HttpStatusCode.SeeOther
            val location = res.headers[HttpHeaders.Location]!!
            location shouldStartWith "/admin/moderation-queue"
            location shouldContain "status=pending"
            location shouldContain "trigger=perspective_api_high_score"
        }
        ReportResolutionTestSupport.loadAutoHidden(dataSource, "post", p) shouldBe false
        queueState(q).resolution shouldBe "keep"
        queueState(q).resolvedBy shouldBe s.adminId
        audit(q).single().adminId shouldBe s.adminId
    }

    "HTMX hide on an area_spam post re-renders this surface's fragment" {
        val s = session("admin")
        val p = post()
        val q = queue("post", p, "area_spam", createdAt = FAR_FUTURE)
        val otherTrigger = queue("post", post(), "perspective_api_high_score", createdAt = FAR_FUTURE)
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res = client.resolve(s, q, "hide", htmx = true, extra = listOf("trigger" to "area_spam"))
            res.status shouldBe HttpStatusCode.OK
            val body = res.bodyAsText()
            body shouldContain "id=\"moderation-queue-table\""
            body shouldNotContain "id=\"reports-table\""
            body shouldNotContain "<html"
            // The re-render keeps the submitted filter: the resolved row shows, the other trigger does not.
            card(body, q) shouldContain "resolved · hide"
            body shouldNotContain "id=\"mq-$otherTrigger\""
        }
        ReportResolutionTestSupport.loadAutoHidden(dataSource, "post", p) shouldBe true
        audit(q).single().adminId shouldBe s.adminId
    }

    "keep on an anomaly user dismisses: resolved, user untouched, no notification" {
        val s = session("moderator")
        val flagged = user()
        val q = queue("user", flagged, "anomaly_detection")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            client.resolve(s, q, "keep").status shouldBe HttpStatusCode.SeeOther
        }
        queueState(q).resolution shouldBe "keep"
        ReportResolutionTestSupport.loadUserModeration(dataSource, flagged) shouldBe
            ReportResolutionTestSupport.UserModState(isBanned = false, suspendedUntil = null, isShadowBanned = false)
        UserModerationTestSupport.notificationsForUser(dataSource, flagged) shouldHaveSize 0
        audit(q).single().adminId shouldBe s.adminId
    }

    "keep on a uu_ite chat message dismisses it" {
        val s = session()
        val message = ReportQueueTestSupport.seedChatMessage(dataSource, user()).also { seeded += it }
        val q = queue("chat_message", message, "uu_ite_keyword_match")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            client.resolve(s, q, "keep", htmx = true).status shouldBe HttpStatusCode.OK
        }
        queueState(q).resolution shouldBe "keep"
        audit(q).single().adminId shouldBe s.adminId
    }

    "suspend_author_7d from this surface suspends the post author" {
        val s = session("moderator")
        val author = user()
        val q = queue("post", post(author), "uu_ite_keyword_match")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            client.resolve(s, q, "suspend_author_7d").headers[HttpHeaders.Location]!! shouldStartWith "/admin/moderation-queue"
        }
        val mod = ReportResolutionTestSupport.loadUserModeration(dataSource, author)
        mod.isBanned shouldBe true
        mod.suspendedUntil shouldNotBe null
        queueState(q).resolution shouldBe "suspend_author_7d"
        audit(q).single().adminId shouldBe s.adminId
    }

    "shadow_ban_author from this surface shadow-bans the flagged user with no notification" {
        val s = session("moderator")
        val flagged = user()
        val q = queue("user", flagged, "anomaly_detection")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            client.resolve(s, q, "shadow_ban_author", htmx = true).status shouldBe HttpStatusCode.OK
        }
        ReportResolutionTestSupport.loadUserModeration(dataSource, flagged).isShadowBanned shouldBe true
        UserModerationTestSupport.notificationsForUser(dataSource, flagged) shouldHaveSize 0
        audit(q).single().adminId shouldBe s.adminId
    }

    "moderator ban_author is an in-band rejection rendered on this surface; nothing written" {
        val s = session("moderator")
        val author = user()
        val q = queue("post", post(author), "area_spam")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res = client.resolve(s, q, "ban_author", htmx = true)
            res.status shouldBe HttpStatusCode.OK
            val body = res.bodyAsText()
            body shouldContain "id=\"moderation-queue-table\""
            body shouldContain "requires owner or admin role"
        }
        queueState(q).status shouldBe "pending"
        ReportResolutionTestSupport.loadUserModeration(dataSource, author).isBanned shouldBe false
        audit(q) shouldHaveSize 0
    }

    "keep on a username_flagged row (owned by Username oversight) is rejected in-band; nothing written" {
        val s = session("owner")
        val flagged = user()
        val q = queue("user", flagged, "username_flagged")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res = client.resolve(s, q, "keep", htmx = true)
            res.status shouldBe HttpStatusCode.OK
            val body = res.bodyAsText()
            body shouldContain "id=\"moderation-queue-table\""
            body shouldContain "resolved on its own page"
        }
        queueState(q).status shouldBe "pending"
        audit(q) shouldHaveSize 0
    }

    "a second resolve of the same row is an in-band no-op on this surface; still one audit row" {
        val s = session("moderator")
        val q = queue("user", user(), "anomaly_detection")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            client.resolve(s, q, "keep", htmx = true).status shouldBe HttpStatusCode.OK
            val again = client.resolve(s, q, "keep", htmx = true).bodyAsText()
            again shouldContain "id=\"moderation-queue-table\""
            again shouldContain "already resolved"
        }
        audit(q) shouldHaveSize 1
    }

    "an owned-elsewhere rejection without the surface field renders on the report queue" {
        val s = session()
        val q = queue("user", user(), "username_flagged")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val body = client.resolve(s, q, "keep", htmx = true, surface = null).bodyAsText()
            body shouldContain "id=\"reports-table\""
            body shouldContain "resolved on its own page"
        }
        queueState(q).status shouldBe "pending"
        audit(q) shouldHaveSize 0
    }

    "owner ban_author from this surface bans the author" {
        val s = session("owner")
        val author = user()
        val q = queue("post", post(author), "area_spam")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res = client.resolve(s, q, "ban_author")
            res.status shouldBe HttpStatusCode.SeeOther
            res.headers[HttpHeaders.Location]!! shouldStartWith "/admin/moderation-queue"
        }
        ReportResolutionTestSupport.loadUserModeration(dataSource, author) shouldBe
            ReportResolutionTestSupport.UserModState(isBanned = true, suspendedUntil = null, isShadowBanned = false)
        audit(q).single().adminId shouldBe s.adminId
    }

    "no-JS in-band rejection (hide on a user) re-renders the full page here with the message" {
        val s = session()
        val q = queue("user", user(), "anomaly_detection")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res = client.resolve(s, q, "hide")
            res.status shouldBe HttpStatusCode.OK
            val body = res.bodyAsText()
            body shouldContain "<html"
            body shouldContain "id=\"moderation-queue-table\""
            body shouldContain "Hide applies only to post or reply targets"
            // The page renders at the POST URL; the no-JS filter form must still target the listing.
            body shouldContain "action=\"/admin/moderation-queue\""
        }
        queueState(q).status shouldBe "pending"
        audit(q) shouldHaveSize 0
    }

    "read_only cannot resolve from this surface" {
        val s = session("read_only")
        val q = queue("user", user(), "anomaly_detection")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            client.resolve(s, q, "keep").status shouldBe HttpStatusCode.Forbidden
        }
        queueState(q).status shouldBe "pending"
        audit(q) shouldHaveSize 0
    }

    "a resolve without a CSRF token is rejected and audited as a CSRF violation" {
        val s = session()
        val q = queue("post", post(), "area_spam")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res =
                client.post("/admin/moderation-queue/$q/resolve") {
                    header(HttpHeaders.Cookie, cookie(s))
                    contentType(ContentType.Application.FormUrlEncoded)
                    setBody(listOf("resolution" to "hide", "surface" to "moderation-queue").formUrlEncode())
                }
            res.status shouldBe HttpStatusCode.Forbidden
        }
        queueState(q).status shouldBe "pending"
        audit(q) shouldHaveSize 0
        AdminAuthTestSupport.latestAuditRows(dataSource, s.adminId).any { it.actionType == "admin_csrf_violation" } shouldBe true
    }

    "without the surface field the response still returns to the report queue" {
        val s = session()
        val q = queue("post", post(), "area_spam")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res = client.resolve(s, q, "hide", surface = null)
            res.status shouldBe HttpStatusCode.SeeOther
            res.headers[HttpHeaders.Location]!! shouldStartWith "/admin/reports"
        }
    }
})

/** The `<article id="mq-<queueId>">` card for one queue row. */
private fun card(
    body: String,
    queueId: UUID,
): String = body.split("<article").single { it.contains("id=\"mq-$queueId\"") }

/** Newer than any other row in the shared DB, so these rows sort first. */
private val FAR_FUTURE: Instant = Instant.parse("2098-01-01T00:00:00Z")
