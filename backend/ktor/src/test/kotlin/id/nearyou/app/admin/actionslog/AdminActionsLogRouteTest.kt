package id.nearyou.app.admin.actionslog

import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.admin.auth.AdminAppRole
import id.nearyou.app.admin.auth.AdminAuthProvider
import id.nearyou.app.admin.auth.AdminAuthTestSupport
import id.nearyou.app.admin.auth.AdminCsrfGate
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.longs.shouldBeGreaterThan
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
 * Integration tests for the `GET /admin/actions-log` route — the viewer half
 * of the `admin-actions-log-viewer` capability (tasks.md Section 7).
 *
 * DB-backed; tagged `database`. Uses the `AdminAuthTestSupport` harness for
 * the authenticated-session wiring + `ActionsLogTestSupport` for audit-row
 * seeding. Asserts the auth gate, render, HTMX/plain dual-mode, lenient
 * filtering, output escaping, the read-only/no-mutation posture, role access,
 * empty state, and the malformed-cursor fallback.
 */
@Tags("database")
class AdminActionsLogRouteTest : StringSpec({

    val dataSource: HikariDataSource = AdminAuthTestSupport.hikari()
    afterSpec { dataSource.close() }

    val seeded = mutableListOf<UUID>()
    afterEach {
        seeded.forEach { AdminAuthTestSupport.cleanupAdmin(dataSource, it) }
        seeded.clear()
    }

    fun seedAdmin(role: String = "owner"): AdminAuthTestSupport.SeededAdmin =
        AdminAuthTestSupport.seedAdmin(dataSource, role = role).also { seeded.add(it.id) }

    val base = Instant.parse("2026-05-20T00:00:00Z")

    fun cookie(token: String) = "${AdminAuthProvider.COOKIE_NAME}=$token"

    "7.2 — authenticated GET renders the table with a seeded row + actor display_name" {
        val admin = seedAdmin()
        val token = AdminAuthTestSupport.seedSession(dataSource, admin.id)
        ActionsLogTestSupport.seedActionLog(dataSource, admin.id, "admin_login_success", base)

        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res = client.get("/admin/actions-log") { header(HttpHeaders.Cookie, cookie(token)) }
            res.status shouldBe HttpStatusCode.OK
            val body = res.bodyAsText()
            body shouldContain "admin_login_success"
            body shouldContain "Test Admin"
            body shouldContain "<header>" // full page extends layout
        }
    }

    "7.2b — created_at renders as the panel's minute-precision UTC stamp, not an ISO instant" {
        val admin = seedAdmin()
        val token = AdminAuthTestSupport.seedSession(dataSource, admin.id)
        // 23:30 UTC is already the 21st in WIB: a host-local render would move the day.
        ActionsLogTestSupport.seedActionLog(dataSource, admin.id, "admin_login_success", Instant.parse("2026-05-20T23:30:45.5Z"))

        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val body =
                client.get("/admin/actions-log?admin_id=${admin.id}") { header(HttpHeaders.Cookie, cookie(token)) }.bodyAsText()
            body shouldContain "2026-05-20 23:30 UTC"
            body shouldNotContain "2026-05-20T23:30"
        }
    }

    "7.3 — unauthenticated GET redirects (302) to /admin/login" {
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res = client.get("/admin/actions-log")
            res.status shouldBe HttpStatusCode.Found
            res.headers[HttpHeaders.Location] shouldBe "/admin/login"
        }
    }

    "7.4 — HX-Request returns only the table fragment (no full-page layout)" {
        val admin = seedAdmin()
        val token = AdminAuthTestSupport.seedSession(dataSource, admin.id)
        ActionsLogTestSupport.seedActionLog(dataSource, admin.id, "admin_login_success", base)

        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res =
                client.get("/admin/actions-log") {
                    header(HttpHeaders.Cookie, cookie(token))
                    header("HX-Request", "true")
                }
            res.status shouldBe HttpStatusCode.OK
            val body = res.bodyAsText()
            body shouldContain "id=\"actions-log-table\""
            body shouldNotContain "<html"
            body shouldNotContain "<header>"
        }
    }

    "7.5 — plain GET with a filter returns the full page reflecting the filter" {
        val admin = seedAdmin()
        val token = AdminAuthTestSupport.seedSession(dataSource, admin.id)
        ActionsLogTestSupport.seedActionLog(dataSource, admin.id, "admin_login_success", base.plusSeconds(1))
        ActionsLogTestSupport.seedActionLog(dataSource, admin.id, "admin_logout", base.plusSeconds(2))

        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res =
                client.get("/admin/actions-log?action_type=admin_login_success") {
                    header(HttpHeaders.Cookie, cookie(token))
                }
            res.status shouldBe HttpStatusCode.OK
            val body = res.bodyAsText()
            body shouldContain "<header>" // full page
            body shouldContain "admin_login_success"
            body shouldNotContain "admin_logout"
        }
    }

    "7.6 — malformed admin_id / unparseable from are ignored; other filters still apply" {
        val admin = seedAdmin()
        val token = AdminAuthTestSupport.seedSession(dataSource, admin.id)
        ActionsLogTestSupport.seedActionLog(dataSource, admin.id, "admin_login_success", base.plusSeconds(1))
        ActionsLogTestSupport.seedActionLog(dataSource, admin.id, "admin_logout", base.plusSeconds(2))

        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res =
                client.get("/admin/actions-log?admin_id=not-a-uuid&from=13th-of-never&action_type=admin_login_success") {
                    header(HttpHeaders.Cookie, cookie(token))
                }
            res.status shouldBe HttpStatusCode.OK
            val body = res.bodyAsText()
            body shouldContain "admin_login_success"
            body shouldNotContain "admin_logout"
        }
    }

    "7.7 — after_state with <script> renders escaped, not as a live tag" {
        val admin = seedAdmin()
        val token = AdminAuthTestSupport.seedSession(dataSource, admin.id)
        ActionsLogTestSupport.seedActionLog(
            dataSource,
            admin.id,
            "admin_login_success",
            base,
            afterStateJson = "{\"x\":\"<script>alert(1)</script>\"}",
        )

        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val body = client.get("/admin/actions-log") { header(HttpHeaders.Cookie, cookie(token)) }.bodyAsText()
            body shouldContain "&lt;script&gt;"
            body shouldNotContain "<script>alert(1)</script>"
        }
    }

    "7.7a — client-controlled user_agent with markup renders escaped" {
        val admin = seedAdmin()
        val token = AdminAuthTestSupport.seedSession(dataSource, admin.id)
        ActionsLogTestSupport.seedActionLog(
            dataSource,
            admin.id,
            "admin_login_success",
            base,
            userAgent = "<img src=x onerror=alert(1)>",
        )

        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val body = client.get("/admin/actions-log") { header(HttpHeaders.Cookie, cookie(token)) }.bodyAsText()
            body shouldContain "&lt;img "
            body shouldNotContain "<img src=x onerror=alert(1)>"
        }
    }

    "7.7b — NULL before_state renders as an em-dash, not the literal 'null'" {
        val admin = seedAdmin()
        val token = AdminAuthTestSupport.seedSession(dataSource, admin.id)
        ActionsLogTestSupport.seedActionLog(
            dataSource,
            admin.id,
            "admin_login_success",
            base,
            beforeStateJson = null,
            afterStateJson = "{\"ok\":1}",
            reason = "a reason",
            ip = "1.2.3.4",
            userAgent = "ua",
        )

        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val body = client.get("/admin/actions-log") { header(HttpHeaders.Cookie, cookie(token)) }.bodyAsText()
            // Scope both assertions to the before_state cell (impl-review B1):
            // a whole-document `shouldNotContain "null"` would false-fail the day
            // any unrelated "null" token (JS guard, attribute, copy) lands on the
            // page, and a bare `shouldContain "—"` also matches the target column's
            // em-dash. Anchoring on `before:</strong> …` pins the placeholder to the
            // before_state region specifically.
            body shouldContain "before:</strong> —"
            body shouldNotContain "before:</strong> null"
        }
    }

    "7.8 — POST /admin/actions-log returns 405 (only GET is wired)" {
        val admin = seedAdmin()
        val token = AdminAuthTestSupport.seedSession(dataSource, admin.id)
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res =
                client.post("/admin/actions-log") {
                    header(HttpHeaders.Cookie, cookie(token))
                    header(AdminCsrfGate.X_CSRF_TOKEN_HEADER, AdminAuthTestSupport.csrfFor(token))
                }
            res.status shouldBe HttpStatusCode.MethodNotAllowed
        }
    }

    "7.9 — serving the viewer writes no audit row" {
        val admin = seedAdmin()
        val token = AdminAuthTestSupport.seedSession(dataSource, admin.id)
        ActionsLogTestSupport.seedActionLog(dataSource, admin.id, "admin_login_success", base)
        val before = AdminAuthTestSupport.countAuditRows(dataSource, admin.id)
        val adminAppConnectionsBefore = AdminAppRole.connectionsServed.get()

        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            repeat(2) {
                client.get("/admin/actions-log") { header(HttpHeaders.Cookie, cookie(token)) }
                    .status shouldBe HttpStatusCode.OK
            }
        }
        AdminAuthTestSupport.countAuditRows(dataSource, admin.id) shouldBe before
        // admin-panel-scaffold § "Admin route suites run under the scoped grants": withAdminApp's
        // default mounts the admin module on the admin_app pool, so it drew connections from it.
        AdminAppRole.connectionsServed.get() shouldBeGreaterThan adminAppConnectionsBefore
    }

    "7.10 — read_only admin can view the audit log" {
        val admin = seedAdmin(role = "read_only")
        val token = AdminAuthTestSupport.seedSession(dataSource, admin.id)
        ActionsLogTestSupport.seedActionLog(dataSource, admin.id, "admin_login_success", base)
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res = client.get("/admin/actions-log") { header(HttpHeaders.Cookie, cookie(token)) }
            res.status shouldBe HttpStatusCode.OK
            res.bodyAsText() shouldContain "admin_login_success"
        }
    }

    "7.11 — no-match filter returns 200 with an empty-state message" {
        val admin = seedAdmin()
        val token = AdminAuthTestSupport.seedSession(dataSource, admin.id)
        ActionsLogTestSupport.seedActionLog(dataSource, admin.id, "admin_login_success", base)
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res =
                client.get("/admin/actions-log?action_type=matches_nothing_at_all") {
                    header(HttpHeaders.Cookie, cookie(token))
                }
            res.status shouldBe HttpStatusCode.OK
            res.bodyAsText() shouldContain "No audit log entries"
        }
    }

    "7.12 — malformed cursor falls back to the newest page (no error)" {
        val admin = seedAdmin()
        val token = AdminAuthTestSupport.seedSession(dataSource, admin.id)
        ActionsLogTestSupport.seedActionLog(dataSource, admin.id, "admin_login_success", base)
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res =
                client.get("/admin/actions-log?cursor=not-a-valid-cursor") {
                    header(HttpHeaders.Cookie, cookie(token))
                }
            res.status shouldBe HttpStatusCode.OK
            res.bodyAsText() shouldContain "admin_login_success"
        }
    }

    "7.13 — full page carries the CSRF meta tag; HTMX fragment does not" {
        val admin = seedAdmin()
        val token = AdminAuthTestSupport.seedSession(dataSource, admin.id)
        ActionsLogTestSupport.seedActionLog(dataSource, admin.id, "admin_login_success", base)
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val full = client.get("/admin/actions-log") { header(HttpHeaders.Cookie, cookie(token)) }.bodyAsText()
            full shouldContain "<meta name=\"csrf-token\""

            val fragment =
                client.get("/admin/actions-log") {
                    header(HttpHeaders.Cookie, cookie(token))
                    header("HX-Request", "true")
                }.bodyAsText()
            fragment shouldNotContain "<meta name=\"csrf-token\""
        }
    }

    "7.14 — following the rendered older-cursor link over HTTP returns the next-older, non-overlapping page" {
        val admin = seedAdmin()
        val token = AdminAuthTestSupport.seedSession(dataSource, admin.id)
        // 60 rows, reasons evt-00..evt-59 with strictly increasing created_at
        // (evt-59 newest). Page size 50 → page 1 = evt-59..evt-10, page 2 = evt-09..evt-00.
        repeat(60) { i ->
            ActionsLogTestSupport.seedActionLog(
                dataSource,
                admin.id,
                "admin_login_success",
                base.plusSeconds(i.toLong()),
                reason = "evt-%02d".format(i),
            )
        }
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val page1 = client.get("/admin/actions-log") { header(HttpHeaders.Cookie, cookie(token)) }.bodyAsText()
            page1 shouldContain "evt-59"
            page1 shouldContain "evt-10"
            page1 shouldNotContain "evt-09"
            page1 shouldNotContain "evt-00"

            // Extract the older-cursor link the template rendered and follow it over
            // HTTP — exercises the full encode → query-param → decode round-trip that
            // the repo-level cursor test (6.3) cannot reach.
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

    // --- admin-actions-log-restricted-state-masking (#610) ---------------------------------
    // An admin_chat_redaction row stores the redacted private chat text in before_state.
    // Only owner/admin may read it; moderator/read_only get the placeholder on the page,
    // the HTMX fragment and older pages. Synthetic text only.
    val chatText = "SINTETIS-chat-610-rahasia"
    val placeholderBefore = "before:</strong> hidden (owner/admin only)"
    val placeholderAfter = "after:</strong> hidden (owner/admin only)"

    fun seedRedaction(
        adminId: UUID,
        at: Instant = base,
    ) = ActionsLogTestSupport.seedActionLog(
        dataSource,
        adminId,
        "admin_chat_redaction",
        at,
        targetType = "chat_message",
        targetId = UUID.randomUUID().toString(),
        reason = "doxxing synthetic-reason-610",
        beforeStateJson = "{\"content\": \"$chatText\", \"had_embed\": false}",
        afterStateJson = "{\"redacted\": true}",
        ip = "203.0.113.61",
        userAgent = "SyntheticAgent/610",
    )

    suspend fun bodies(
        client: io.ktor.client.HttpClient,
        token: String,
        adminId: UUID,
    ): List<String> =
        listOf(false, true).map { htmx ->
            client.get("/admin/actions-log?admin_id=$adminId") {
                header(HttpHeaders.Cookie, cookie(token))
                if (htmx) header("HX-Request", "true")
            }.also { it.status shouldBe HttpStatusCode.OK }.bodyAsText()
        }

    "8.1 — moderator: page + HTMX fragment withhold the redacted chat text; the rest of the row renders" {
        val admin = seedAdmin(role = "moderator")
        val token = AdminAuthTestSupport.seedSession(dataSource, admin.id)
        seedRedaction(admin.id)

        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val (page, fragment) = bodies(client, token, admin.id)
            page shouldContain "<header>"
            fragment shouldNotContain "<header>"
            listOf(page, fragment).forEach { body ->
                body shouldNotContain chatText
                body shouldContain placeholderBefore
                body shouldContain placeholderAfter
                body shouldNotContain "redacted&quot;: true"
                body shouldContain "admin_chat_redaction"
                body shouldContain "doxxing synthetic-reason-610"
                body shouldContain "203.0.113.61"
                body shouldContain "SyntheticAgent/610"
            }
        }
    }

    "8.2 — read_only: page + HTMX fragment withhold the redacted chat text" {
        val admin = seedAdmin(role = "read_only")
        val token = AdminAuthTestSupport.seedSession(dataSource, admin.id)
        seedRedaction(admin.id)

        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            bodies(client, token, admin.id).forEach { body ->
                body shouldNotContain chatText
                body shouldContain placeholderBefore
                body shouldContain placeholderAfter
                body shouldContain "admin_chat_redaction"
            }
        }
    }

    "8.3 — owner and admin: page + HTMX fragment show the stored state, no placeholder" {
        listOf("owner", "admin").forEach { role ->
            val admin = seedAdmin(role = role)
            val token = AdminAuthTestSupport.seedSession(dataSource, admin.id)
            seedRedaction(admin.id)

            AdminAuthTestSupport.withAdminApp(dataSource) { client ->
                bodies(client, token, admin.id).forEach { body ->
                    body shouldContain chatText
                    body shouldContain "redacted&quot;: true"
                    body shouldNotContain "hidden (owner/admin only)"
                }
            }
        }
    }

    "8.4 — moderator: a non-restricted row keeps its state (no over-masking)" {
        val admin = seedAdmin(role = "moderator")
        val token = AdminAuthTestSupport.seedSession(dataSource, admin.id)
        ActionsLogTestSupport.seedActionLog(
            dataSource,
            admin.id,
            "user_suspended",
            base,
            targetType = "user",
            targetId = UUID.randomUUID().toString(),
            beforeStateJson = "{\"is_banned\": false}",
            afterStateJson = "{\"is_banned\": true}",
        )

        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            bodies(client, token, admin.id).forEach { body ->
                body shouldContain "before:</strong> {&quot;is_banned&quot;: false}"
                body shouldContain "after:</strong> {&quot;is_banned&quot;: true}"
                body shouldNotContain "hidden (owner/admin only)"
            }
        }
    }

    "8.6 — moderator: a restricted row with NULL state shows the placeholder, not the em-dash" {
        val admin = seedAdmin(role = "moderator")
        val token = AdminAuthTestSupport.seedSession(dataSource, admin.id)
        ActionsLogTestSupport.seedActionLog(
            dataSource,
            admin.id,
            "admin_chat_redaction",
            base,
            targetType = "chat_message",
            targetId = UUID.randomUUID().toString(),
            beforeStateJson = null,
            afterStateJson = null,
        )

        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            bodies(client, token, admin.id).forEach { body ->
                body shouldContain placeholderBefore
                body shouldContain placeholderAfter
                body shouldNotContain "before:</strong> —"
            }
        }
    }

    "8.5 — moderator: a redaction row on the older-cursor page is masked there too" {
        val admin = seedAdmin(role = "moderator")
        val token = AdminAuthTestSupport.seedSession(dataSource, admin.id)
        // Oldest row is the redaction; 50 newer rows fill page 1 (page size 50).
        seedRedaction(admin.id, at = base)
        repeat(50) { i ->
            ActionsLogTestSupport.seedActionLog(dataSource, admin.id, "admin_login_success", base.plusSeconds(i + 1L))
        }

        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val page1 =
                client.get("/admin/actions-log?admin_id=${admin.id}") { header(HttpHeaders.Cookie, cookie(token)) }
                    .bodyAsText()
            page1 shouldNotContain "admin_chat_redaction"

            val olderUrl =
                Regex("class=\"pagination-older\"\\s+href=\"([^\"]+)\"")
                    .find(page1)!!
                    .groupValues[1]
                    .replace("&amp;", "&")
            val page2 =
                client.get(olderUrl) {
                    header(HttpHeaders.Cookie, cookie(token))
                    header("HX-Request", "true")
                }.bodyAsText()
            page2 shouldContain "admin_chat_redaction"
            page2 shouldNotContain chatText
            page2 shouldNotContain "redacted&quot;: true"
            page2 shouldContain placeholderBefore
            page2 shouldContain placeholderAfter
        }
    }
})
