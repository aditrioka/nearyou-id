package id.nearyou.app.admin.reportqueue

import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.admin.auth.AdminAuthProvider
import id.nearyou.app.admin.auth.AdminAuthTestSupport
import id.nearyou.app.admin.auth.AdminCsrfGate
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import java.time.Instant
import java.util.UUID

/**
 * Integration tests for the `GET /admin/reports` route — the HTTP/render half
 * of the `admin-report-queue` capability (tasks.md Section 5). DB-backed;
 * tagged `database`. Uses the `AdminAuthTestSupport` harness for the
 * authenticated-session wiring (`withAdminApp` mounts the full admin module,
 * including this route) + `ReportQueueTestSupport` for report seeding.
 *
 * The queue is a GLOBAL list, so render assertions key on unique `reason_note`
 * markers (robust to any pre-existing `reports` rows); the page-size-sensitive
 * pagination tests isolate their rows in a disjoint far-future date window via
 * the `from` / `to` filter.
 */
@Tags("database")
class ReportQueueRouteTest : StringSpec({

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

    fun user(username: String? = null): UUID = ReportQueueTestSupport.seedUser(dataSource, username).also { seeded.add(it) }

    /** Seed an admin + session and return the session-cookie token. */
    fun authToken(role: String = "owner"): String {
        val admin = AdminAuthTestSupport.seedAdmin(dataSource, role = role).also { seededAdmins.add(it.id) }
        return AdminAuthTestSupport.seedSession(dataSource, admin.id)
    }

    fun cookie(token: String) = "${AdminAuthProvider.COOKIE_NAME}=$token"

    val base = Instant.parse("2090-01-01T00:00:00Z")

    "5.1 — authenticated GET renders the table (reason_category + status) + base layout" {
        val token = authToken()
        val reporter = user()
        ReportQueueTestSupport.seedReport(
            dataSource,
            reporter,
            "user",
            user(),
            base,
            reasonCategory = "harassment",
            status = "pending",
            reasonNote = "rq-5-1-marker",
        )
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res = client.get("/admin/reports") { header(HttpHeaders.Cookie, cookie(token)) }
            res.status shouldBe HttpStatusCode.OK
            val body = res.bodyAsText()
            body shouldContain "harassment"
            body shouldContain "pending"
            body shouldContain "rq-5-1-marker"
            body shouldContain "<header>" // full page extends layout
            body shouldContain "<nav>"
            // created_at in the panel's minute-precision UTC stamp (frame 4), never an ISO instant
            body shouldContain "2090-01-01 00:00 UTC"
            body shouldNotContain "2090-01-01T00:00"
        }
    }

    "5.2 — unauthenticated GET redirects (302) to /admin/login, no content" {
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res = client.get("/admin/reports")
            res.status shouldBe HttpStatusCode.Found
            res.headers[HttpHeaders.Location] shouldBe "/admin/login"
            res.bodyAsText() shouldNotContain "Report Queue"
        }
    }

    "5.3 — rows render newest-first (created_at DESC)" {
        val token = authToken()
        val reporter = user()
        ReportQueueTestSupport.seedReport(dataSource, reporter, "user", user(), base, reasonNote = "rq53-old")
        ReportQueueTestSupport.seedReport(dataSource, reporter, "user", user(), base.plusSeconds(60), reasonNote = "rq53-mid")
        ReportQueueTestSupport.seedReport(dataSource, reporter, "user", user(), base.plusSeconds(120), reasonNote = "rq53-new")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val body = client.get("/admin/reports") { header(HttpHeaders.Cookie, cookie(token)) }.bodyAsText()
            body.indexOf("rq53-new") shouldBe minOf(body.indexOf("rq53-new"), body.indexOf("rq53-mid"), body.indexOf("rq53-old"))
            (body.indexOf("rq53-new") < body.indexOf("rq53-mid")) shouldBe true
            (body.indexOf("rq53-mid") < body.indexOf("rq53-old")) shouldBe true
        }
    }

    "5.4 — no-match filter returns 200 with an empty-state message" {
        val token = authToken()
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res =
                client.get("/admin/reports?status=matches_nothing_at_all") { header(HttpHeaders.Cookie, cookie(token)) }
            res.status shouldBe HttpStatusCode.OK
            res.bodyAsText() shouldContain "No reports match"
        }
    }

    "5.5a — page capped at fixed size + older control; following the cursor returns the next-older, non-overlapping page" {
        val token = authToken()
        val reporter = user()
        // 60 reports within one far-future UTC day, markers evt-00..evt-59 (evt-59 newest).
        // target_id has no FK, so random ids keep the UNIQUE(reporter,type,target) distinct.
        val day = Instant.parse("2091-03-10T00:00:00Z")
        repeat(60) { i ->
            ReportQueueTestSupport.seedReport(
                dataSource,
                reporter,
                "user",
                UUID.randomUUID(),
                day.plusSeconds(i.toLong()),
                reasonNote = "evt-%02d".format(i),
            )
        }
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val page1 =
                client.get("/admin/reports?from=2091-03-10&to=2091-03-10") {
                    header(HttpHeaders.Cookie, cookie(token))
                }.bodyAsText()
            page1 shouldContain "evt-59"
            page1 shouldContain "evt-10"
            page1 shouldNotContain "evt-09"
            page1 shouldContain "pagination-older"

            val olderUrl =
                Regex("class=\"pagination-older\"\\s+href=\"([^\"]+)\"")
                    .find(page1)!!
                    .groupValues[1]
                    .replace("&amp;", "&")
            val page2 = client.get(olderUrl) { header(HttpHeaders.Cookie, cookie(token)) }.bodyAsText()
            page2 shouldContain "evt-09"
            page2 shouldContain "evt-00"
            page2 shouldNotContain "evt-59"
            page2 shouldNotContain "evt-10"
        }
    }

    "5.5b — malformed cursor falls back to the newest page (no error)" {
        val token = authToken()
        val reporter = user()
        ReportQueueTestSupport.seedReport(dataSource, reporter, "user", user(), base, reasonNote = "rq55b-marker")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res =
                client.get("/admin/reports?cursor=not-a-valid-cursor") { header(HttpHeaders.Cookie, cookie(token)) }
            res.status shouldBe HttpStatusCode.OK
            res.bodyAsText() shouldContain "rq55b-marker"
        }
    }

    "5.5c — a short page (fewer than page size) omits the older control" {
        val token = authToken()
        val reporter = user()
        ReportQueueTestSupport.seedReport(dataSource, reporter, "user", user(), Instant.parse("2091-04-10T00:00:00Z"), reasonNote = "rq55c")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val body =
                client.get("/admin/reports?from=2091-04-10&to=2091-04-10") {
                    header(HttpHeaders.Cookie, cookie(token))
                }.bodyAsText()
            body shouldContain "rq55c"
            body shouldNotContain "pagination-older"
        }
    }

    "5.6 — status / target_type / reason_category filters narrow; compose with AND" {
        val token = authToken()
        val reporter = user()
        ReportQueueTestSupport.seedReport(
            dataSource,
            reporter,
            "post",
            user(),
            base.plusSeconds(1),
            reasonCategory = "spam",
            status = "pending",
            reasonNote = "rq56-pp",
        )
        ReportQueueTestSupport.seedReport(
            dataSource,
            reporter,
            "user",
            user(),
            base.plusSeconds(2),
            reasonCategory = "harassment",
            status = "dismissed",
            reasonNote = "rq56-uh",
        )
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val byStatus = client.get("/admin/reports?status=pending") { header(HttpHeaders.Cookie, cookie(token)) }.bodyAsText()
            byStatus shouldContain "rq56-pp"
            byStatus shouldNotContain "rq56-uh"

            val byType = client.get("/admin/reports?target_type=user") { header(HttpHeaders.Cookie, cookie(token)) }.bodyAsText()
            byType shouldContain "rq56-uh"
            byType shouldNotContain "rq56-pp"

            val anded =
                client.get("/admin/reports?status=pending&target_type=post") {
                    header(HttpHeaders.Cookie, cookie(token))
                }.bodyAsText()
            anded shouldContain "rq56-pp"
            anded shouldNotContain "rq56-uh"
        }
    }

    "5.7 — trigger filter returns only reports whose target has a matching moderation_queue row" {
        val token = authToken()
        val reporter = user()
        val withQueue = user()
        val withoutQueue = user()
        ReportQueueTestSupport.seedReport(dataSource, reporter, "user", withQueue, base.plusSeconds(2), reasonNote = "rq57-with")
        ReportQueueTestSupport.seedReport(dataSource, reporter, "user", withoutQueue, base.plusSeconds(1), reasonNote = "rq57-without")
        ReportQueueTestSupport.seedQueueRow(dataSource, "user", withQueue, trigger = "auto_hide_3_reports")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val body =
                client.get("/admin/reports?trigger=auto_hide_3_reports") {
                    header(HttpHeaders.Cookie, cookie(token))
                }.bodyAsText()
            body shouldContain "rq57-with"
            body shouldNotContain "rq57-without"
        }
    }

    "5.8 — a status value carrying SQL is bound as a parameter; the reports table survives" {
        val token = authToken()
        val reporter = user()
        ReportQueueTestSupport.seedReport(dataSource, reporter, "user", user(), base, reasonNote = "rq58")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res =
                client.get("/admin/reports?status=pending'); DROP TABLE reports;--") {
                    header(HttpHeaders.Cookie, cookie(token))
                }
            res.status shouldBe HttpStatusCode.OK
        }
        ReportQueueTestSupport.reportsTableExists(dataSource) shouldBe true
    }

    "5.9 — moderation_queue context renders the representative trigger; a report without a queue row renders fine" {
        val token = authToken()
        val reporter = user()
        val tWith = user()
        ReportQueueTestSupport.seedReport(dataSource, reporter, "user", tWith, base.plusSeconds(2), reasonNote = "rq59-with")
        ReportQueueTestSupport.seedQueueRow(dataSource, "user", tWith, trigger = "auto_hide_3_reports", priority = 5)
        ReportQueueTestSupport.seedReport(dataSource, reporter, "user", user(), base.plusSeconds(1), reasonNote = "rq59-without")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val body = client.get("/admin/reports") { header(HttpHeaders.Cookie, cookie(token)) }.bodyAsText()
            body shouldContain "rq59-with"
            body shouldContain "auto_hide_3_reports"
            body shouldContain "rq59-without" // renders without crashing
        }
    }

    "5.10 — deep-links resolve per target_type; a hard-deleted target renders without a link" {
        val token = authToken()
        val reporter = user()

        val targetUser = user()
        ReportQueueTestSupport.seedReport(dataSource, reporter, "user", targetUser, base.plusSeconds(5))

        val postAuthor = user()
        val postId = ReportQueueTestSupport.seedPost(dataSource, postAuthor).also { seeded.add(it) }
        ReportQueueTestSupport.seedReport(dataSource, reporter, "post", postId, base.plusSeconds(4))

        val replyAuthor = user()
        val replyId = ReportQueueTestSupport.seedReply(dataSource, postId, replyAuthor).also { seeded.add(it) }
        ReportQueueTestSupport.seedReport(dataSource, reporter, "reply", replyId, base.plusSeconds(3))

        val sender = user()
        val msgId = ReportQueueTestSupport.seedChatMessage(dataSource, sender).also { seeded.add(it) }
        ReportQueueTestSupport.seedReport(dataSource, reporter, "chat_message", msgId, base.plusSeconds(2))

        val ghost = ReportQueueTestSupport.seedUser(dataSource).also { seeded.add(it) }
        ReportQueueTestSupport.seedReport(dataSource, reporter, "user", ghost, base.plusSeconds(1))
        ReportQueueTestSupport.hardDeleteUser(dataSource, ghost)

        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val body = client.get("/admin/reports") { header(HttpHeaders.Cookie, cookie(token)) }.bodyAsText()
            body shouldContain "/admin/users?q=$targetUser"
            body shouldContain "/admin/users?q=$postAuthor"
            body shouldContain "/admin/users?q=$replyAuthor"
            body shouldContain "/admin/users?q=$sender"
            // hard-deleted target → no link to it, but the target_id is still rendered as text
            body shouldNotContain "/admin/users?q=$ghost"
            body shouldContain ghost.toString()
        }
    }

    "5.11 — reason_note containing <script> renders escaped, not as a live tag" {
        val token = authToken()
        val reporter = user()
        ReportQueueTestSupport.seedReport(
            dataSource,
            reporter,
            "user",
            user(),
            base,
            reasonNote = "<script>alert(1)</script>",
        )
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val body = client.get("/admin/reports") { header(HttpHeaders.Cookie, cookie(token)) }.bodyAsText()
            body shouldContain "&lt;script&gt;"
            body shouldNotContain "<script>alert(1)</script>"
        }
    }

    "5.12 — HX-Request returns only the fragment; plain GET returns the full page" {
        val token = authToken()
        val reporter = user()
        ReportQueueTestSupport.seedReport(dataSource, reporter, "user", user(), base, reasonNote = "rq512")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val fragment =
                client.get("/admin/reports") {
                    header(HttpHeaders.Cookie, cookie(token))
                    header("HX-Request", "true")
                }.bodyAsText()
            fragment shouldContain "id=\"reports-table\""
            fragment shouldNotContain "<html"
            fragment shouldNotContain "<header>"

            val full = client.get("/admin/reports") { header(HttpHeaders.Cookie, cookie(token)) }.bodyAsText()
            full shouldContain "<header>"
            full shouldContain "id=\"reports-table\""
        }
    }

    "5.13 — serving the page writes no audit row and mutates no reports / moderation_queue row" {
        val admin = AdminAuthTestSupport.seedAdmin(dataSource).also { seededAdmins.add(it.id) }
        val token = AdminAuthTestSupport.seedSession(dataSource, admin.id)
        val reporter = user()
        val t = user()
        ReportQueueTestSupport.seedReport(dataSource, reporter, "user", t, base, reasonNote = "rq513")
        ReportQueueTestSupport.seedQueueRow(dataSource, "user", t)

        val auditBefore = AdminAuthTestSupport.countAuditRows(dataSource, admin.id)
        val reportsBefore = ReportQueueTestSupport.totalReportCount(dataSource)
        val queueBefore = ReportQueueTestSupport.totalQueueCount(dataSource)

        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            client.get("/admin/reports") { header(HttpHeaders.Cookie, cookie(token)) }
            client.get("/admin/reports?status=pending&cursor=bad") { header(HttpHeaders.Cookie, cookie(token)) }
        }

        AdminAuthTestSupport.countAuditRows(dataSource, admin.id) shouldBe auditBefore
        ReportQueueTestSupport.totalReportCount(dataSource) shouldBe reportsBefore
        ReportQueueTestSupport.totalQueueCount(dataSource) shouldBe queueBefore
    }

    /** A post by [author]; with [edited], it also gets one `post_edits` snapshot. */
    fun post(
        author: UUID,
        edited: Boolean,
    ): UUID =
        ReportQueueTestSupport.seedPost(dataSource, author).also {
            if (edited) ReportQueueTestSupport.seedPostEdit(dataSource, it, author)
        }

    "5.14a — has_edit_history=true keeps only reports on edited posts; reply / user / chat_message targets drop out" {
        val token = authToken()
        val reporter = user()
        val author = user()
        val edited = post(author, edited = true)
        val plain = post(author, edited = false)
        ReportQueueTestSupport.seedReport(dataSource, reporter, "post", edited, base.plusSeconds(5), reasonNote = "eh-a-edited")
        ReportQueueTestSupport.seedReport(dataSource, reporter, "post", plain, base.plusSeconds(4), reasonNote = "eh-a-plain")
        // A reply ON the edited post is still not a post target.
        val reply = ReportQueueTestSupport.seedReply(dataSource, edited, author)
        ReportQueueTestSupport.seedReport(dataSource, reporter, "reply", reply, base.plusSeconds(3), reasonNote = "eh-a-reply")
        ReportQueueTestSupport.seedReport(dataSource, reporter, "user", author, base.plusSeconds(2), reasonNote = "eh-a-user")
        val msg = ReportQueueTestSupport.seedChatMessage(dataSource, author)
        ReportQueueTestSupport.seedReport(dataSource, reporter, "chat_message", msg, base.plusSeconds(1), reasonNote = "eh-a-chat")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res = client.get("/admin/reports?has_edit_history=true") { header(HttpHeaders.Cookie, cookie(token)) }
            res.status shouldBe HttpStatusCode.OK
            val body = res.bodyAsText()
            body shouldContain "eh-a-edited"
            body shouldNotContain "eh-a-plain"
            body shouldNotContain "eh-a-reply"
            body shouldNotContain "eh-a-user"
            body shouldNotContain "eh-a-chat"
        }
    }

    "5.14b — absent, false, or any non-true has_edit_history applies no filter (200)" {
        val token = authToken()
        val reporter = user()
        val author = user()
        val edited = post(author, edited = true)
        val plain = post(author, edited = false)
        ReportQueueTestSupport.seedReport(dataSource, reporter, "post", edited, base.plusSeconds(2), reasonNote = "eh-b-edited")
        ReportQueueTestSupport.seedReport(dataSource, reporter, "post", plain, base.plusSeconds(1), reasonNote = "eh-b-plain")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val offQueries =
                listOf("", "?has_edit_history=false", "?has_edit_history=1", "?has_edit_history=yes%27--", "?has_edit_history=")
            offQueries.forEach { qs ->
                val res = client.get("/admin/reports$qs") { header(HttpHeaders.Cookie, cookie(token)) }
                res.status shouldBe HttpStatusCode.OK
                val body = res.bodyAsText()
                body shouldContain "eh-b-edited"
                body shouldContain "eh-b-plain"
            }
            // case-insensitive + trimmed "true" is on
            val upper = client.get("/admin/reports?has_edit_history=%20TRUE%20") { header(HttpHeaders.Cookie, cookie(token)) }.bodyAsText()
            upper shouldContain "eh-b-edited"
            upper shouldNotContain "eh-b-plain"
        }
    }

    "5.14c — has_edit_history composes with status by AND" {
        val token = authToken()
        val reporter = user()
        val author = user()
        ReportQueueTestSupport.seedReport(
            dataSource,
            reporter,
            "post",
            post(author, edited = true),
            base.plusSeconds(3),
            status = "pending",
            reasonNote = "eh-c-edited-pending",
        )
        ReportQueueTestSupport.seedReport(
            dataSource,
            reporter,
            "post",
            post(author, edited = true),
            base.plusSeconds(2),
            status = "dismissed",
            reasonNote = "eh-c-edited-dismissed",
        )
        ReportQueueTestSupport.seedReport(
            dataSource,
            reporter,
            "post",
            post(author, edited = false),
            base.plusSeconds(1),
            status = "pending",
            reasonNote = "eh-c-plain-pending",
        )
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val body =
                client.get("/admin/reports?status=pending&has_edit_history=true") {
                    header(HttpHeaders.Cookie, cookie(token))
                }.bodyAsText()
            body shouldContain "eh-c-edited-pending"
            body shouldNotContain "eh-c-edited-dismissed"
            body shouldNotContain "eh-c-plain-pending"
        }
    }

    "5.14d — the older link carries has_edit_history=true; page 2 stays filtered with no overlap" {
        val token = authToken()
        val reporter = user()
        val author = user()
        // 51 reports on edited posts (one more than a page) interleaved with unedited-post
        // reports, all inside one far-future UTC day so the date filter isolates them.
        val day = Instant.parse("2091-05-10T00:00:00Z")
        repeat(51) { i ->
            val at = day.plusSeconds(i * 2L + 1)
            val edited = post(author, edited = true)
            ReportQueueTestSupport.seedReport(dataSource, reporter, "post", edited, at, reasonNote = "ehd-%02d".format(i))
            if (i % 10 == 0) {
                ReportQueueTestSupport.seedReport(
                    dataSource,
                    reporter,
                    "post",
                    post(author, edited = false),
                    at.minusSeconds(1),
                    reasonNote = "ehd-plain-$i",
                )
            }
        }
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val page1 =
                client.get("/admin/reports?from=2091-05-10&to=2091-05-10&has_edit_history=true") {
                    header(HttpHeaders.Cookie, cookie(token))
                }.bodyAsText()
            page1 shouldContain "ehd-50"
            page1 shouldContain "ehd-01"
            page1 shouldNotContain "ehd-00"
            page1 shouldNotContain "ehd-plain"
            // the checkbox renders checked while the filter is on
            page1 shouldContain """name="has_edit_history" value="true" checked>"""

            val olderUrl =
                Regex("class=\"pagination-older\"\\s+href=\"([^\"]+)\"")
                    .find(page1)!!
                    .groupValues[1]
                    .replace("&amp;", "&")
            olderUrl shouldContain "has_edit_history=true"
            val page2 = client.get(olderUrl) { header(HttpHeaders.Cookie, cookie(token)) }.bodyAsText()
            page2 shouldContain "ehd-00"
            page2 shouldNotContain "ehd-01"
            page2 shouldNotContain "ehd-plain"
            page2 shouldNotContain "pagination-older"
        }
    }

    "5.14e — the has_edit_history checkbox renders unchecked when the filter is off" {
        val token = authToken()
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val body = client.get("/admin/reports") { header(HttpHeaders.Cookie, cookie(token)) }.bodyAsText()
            body shouldContain """name="has_edit_history" value="true">"""
            body shouldNotContain """name="has_edit_history" value="true" checked"""
        }
    }

    "5.15 — reporter renders the resolved username, not the bare reporter UUID" {
        val token = authToken()
        val reporter = user(username = "rq_http_reporter")
        ReportQueueTestSupport.seedReport(dataSource, reporter, "user", user(), base, reasonNote = "rq515")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val body = client.get("/admin/reports") { header(HttpHeaders.Cookie, cookie(token)) }.bodyAsText()
            body shouldContain "rq_http_reporter"
            body shouldNotContain reporter.toString() // reporter_id UUID is never rendered raw
        }
    }

    "5.16 — malformed filters are tolerated (200): unparseable from, out-of-enum status, from > to" {
        val token = authToken()
        val reporter = user()
        ReportQueueTestSupport.seedReport(dataSource, reporter, "user", user(), base, reasonNote = "rq516")
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            // unparseable from → ignored, the row still renders
            val badDate = client.get("/admin/reports?from=13th-of-never") { header(HttpHeaders.Cookie, cookie(token)) }
            badDate.status shouldBe HttpStatusCode.OK
            badDate.bodyAsText() shouldContain "rq516"

            // out-of-enum status → empty state, never 400/500
            val badStatus = client.get("/admin/reports?status=definitely-not-an-enum") { header(HttpHeaders.Cookie, cookie(token)) }
            badStatus.status shouldBe HttpStatusCode.OK
            badStatus.bodyAsText() shouldContain "No reports match"

            // from later than to → empty, not an error
            val inverted =
                client.get("/admin/reports?from=2090-12-31&to=2090-01-01") { header(HttpHeaders.Cookie, cookie(token)) }
            inverted.status shouldBe HttpStatusCode.OK
            inverted.bodyAsText() shouldContain "No reports match"
        }
    }

    "5.18 — POST /admin/reports returns 405 (only GET is wired)" {
        val token = authToken()
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res =
                client.post("/admin/reports") {
                    header(HttpHeaders.Cookie, cookie(token))
                    header(AdminCsrfGate.X_CSRF_TOKEN_HEADER, AdminAuthTestSupport.csrfFor(token))
                }
            res.status shouldBe HttpStatusCode.MethodNotAllowed
        }
    }
})
