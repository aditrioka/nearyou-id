package id.nearyou.app.admin.routes

import id.nearyou.app.admin.auth.AdminAuthProvider
import id.nearyou.app.admin.auth.AdminAuthTestSupport
import id.nearyou.app.admin.auth.AdminAuthTestSupport.OUTCOME_GREEN
import id.nearyou.app.admin.auth.AdminAuthTestSupport.OUTCOME_NEUTRAL
import id.nearyou.app.admin.auth.AdminCsrfGate
import id.nearyou.app.infra.remoteconfig.PublishResult
import id.nearyou.app.infra.remoteconfig.RemoteConfigPublisher
import id.nearyou.app.infra.remoteconfig.ServerTemplateSnapshot
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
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
import java.util.UUID

/**
 * What the refusal hook in `admin.js` relies on (admin-panel-scaffold "A refused or
 * failed HTMX request shows its reason in one live error area"): the live area in the
 * layout, and one refused HTMX request per kind of body. The hook itself is pinned by
 * [AdminTemplateStyleTest]; its behaviour is checked in a browser (docs/11 § 3.6).
 */
@Tags("database")
class AdminRefusalMessagesTest : StringSpec({

    val dataSource = AdminAuthTestSupport.hikari()
    val seeded = mutableListOf<UUID>()
    afterEach {
        seeded.forEach { AdminAuthTestSupport.cleanupAdmin(dataSource, it) }
        seeded.clear()
    }
    afterSpec { dataSource.close() }

    fun session(role: String = "owner"): String {
        val admin = AdminAuthTestSupport.seedAdmin(dataSource, role = role).also { seeded += it.id }
        return AdminAuthTestSupport.seedSession(dataSource, admin.id)
    }

    suspend fun HttpClient.hxPost(
        path: String,
        token: String,
        vararg form: Pair<String, String>,
        csrf: String = AdminAuthTestSupport.csrfFor(token),
    ): HttpResponse =
        post(path) {
            header(HttpHeaders.Cookie, "${AdminAuthProvider.COOKIE_NAME}=$token")
            header(AdminCsrfGate.X_CSRF_TOKEN_HEADER, csrf)
            header("HX-Request", "true")
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(form.toList().formUrlEncode())
        }

    fun HttpResponse.type() = contentType()?.withoutParameters()

    "a signed-in page has one empty, hidden live error area and the sign-in page has none" {
        val token = session()
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val page =
                client.get("/admin/") { header(HttpHeaders.Cookie, "${AdminAuthProvider.COOKIE_NAME}=$token") }.bodyAsText()
            val main = page.substringAfter("<main>").trimStart()
            main.startsWith("<div class=\"request-error\" role=\"alert\">") shouldBe true
            EMPTY_AREA.findAll(page).count() shouldBe 1
            client.get("/admin/login").bodyAsText() shouldNotContain "data-request-error"
        }
    }

    "plain-text refusal: 400 text/plain, and the body is the reason without the input" {
        val token = session()
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res = client.hxPost("/admin/reserved-usernames", token, "username" to "<b>x</b>", "reason" to "r")
            res.status shouldBe HttpStatusCode.BadRequest
            res.type() shouldBe ContentType.Text.Plain
            res.bodyAsText() shouldBe "Username must be 1-30 chars of a-z, 0-9, '.', '_' and reason must be 1-64 chars."
        }
    }

    "fragment refusal: 400 text/html with exactly one outcome message, in the neutral style" {
        val token = session()
        AdminAuthTestSupport.withAdminApp(dataSource, remoteConfigPublisher = StubPublisher()) { client ->
            val res =
                client.hxPost(FLAG_PATH, token, "value" to "maybe", "reason" to "r", "etag" to ETAG)
            res.status shouldBe HttpStatusCode.BadRequest
            res.type() shouldBe ContentType.Text.Html
            val body = res.bodyAsText()
            body.split("outcome-message").size - 1 shouldBe 1
            body shouldContain "${OUTCOME_NEUTRAL}Value must be true or false. No change made.</p>"
        }
    }

    "fragment refusal that repeats the input: HTML characters arrive escaped" {
        val token = session()
        val entry = "<img src=x onerror=a()>" + "a".repeat(400)
        AdminAuthTestSupport.withAdminApp(dataSource, remoteConfigPublisher = StubPublisher()) { client ->
            val res =
                client.hxPost(
                    "/admin/feature-flags/wordlists/profanity",
                    token,
                    "entries" to entry,
                    "reason" to "r",
                    "etag" to ETAG,
                )
            res.status shouldBe HttpStatusCode.BadRequest
            res.type() shouldBe ContentType.Text.Html
            val body = res.bodyAsText()
            body shouldContain "&lt;img src=x onerror=a()&gt;"
            body shouldNotContain "<img src=x"
        }
    }

    "empty refusal: a CSRF failure and a missing role answer the same bare 403" {
        val owner = session()
        val moderator = session(role = "moderator")
        AdminAuthTestSupport.withAdminApp(dataSource, remoteConfigPublisher = StubPublisher()) { client ->
            val csrf = client.hxPost(FLAG_PATH, owner, "value" to "true", "reason" to "r", "etag" to ETAG, csrf = "wrong")
            val role = client.hxPost(FLAG_PATH, moderator, "value" to "true", "reason" to "r", "etag" to ETAG)
            for (res in listOf(csrf, role)) {
                res.status shouldBe HttpStatusCode.Forbidden
                res.type() shouldBe null
                res.bodyAsText() shouldBe ""
            }
        }
    }

    "JSON refusal: a body over the size limit answers 413 with the JSON envelope" {
        val token = session()
        AdminAuthTestSupport.withAdminApp(dataSource, productionBodyLimit = true) { client ->
            val res = client.hxPost("/admin/reserved-usernames", token, "username" to "a", "reason" to "r".repeat(70_000))
            res.status shouldBe HttpStatusCode.PayloadTooLarge
            res.type() shouldBe ContentType.Application.Json
        }
    }

    "a redaction of a message that no longer exists answers 404 text/plain without an audit row" {
        val token = session()
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res = client.hxPost("/admin/chat-messages/${UUID.randomUUID()}/redact", token, "reason" to "doxxing")
            res.status shouldBe HttpStatusCode.NotFound
            res.type() shouldBe ContentType.Text.Plain
            res.bodyAsText() shouldBe "No matching chat message."
        }
        AdminAuthTestSupport.countAuditRows(dataSource, seeded.single()) shouldBe 0
    }

    "expired session: the gate still answers 302 to exactly the address admin.js looks for" {
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res = client.hxPost("/admin/reserved-usernames", "no-such-session", "username" to "a", "reason" to "r")
            res.status shouldBe HttpStatusCode.Found
            res.headers[HttpHeaders.Location] shouldBe "/admin/login"
        }
    }

    "outcome style: a success is green, a refusal and a failed publish are neutral" {
        val token = session()

        suspend fun publish(
            value: String,
            publisher: StubPublisher,
            path: String = FLAG_PATH,
            field: String = "value",
        ): String {
            var body = ""
            AdminAuthTestSupport.withAdminApp(dataSource, remoteConfigPublisher = publisher) { client ->
                val res = client.hxPost(path, token, field to value, "reason" to "r", "etag" to ETAG)
                res.status shouldBe HttpStatusCode.OK
                body = res.bodyAsText()
            }
            return body
        }
        publish("true", StubPublisher()) shouldContain "${OUTCOME_GREEN}Updated search_enabled."
        publish("false", StubPublisher()) shouldContain "${OUTCOME_NEUTRAL}No change"
        // The write may have reached Remote Config before the connection broke.
        val failed = StubPublisher(PublishResult.Failed("put_http_503"))
        val text = "${OUTCOME_NEUTRAL}Publish failed. Reload the page to see whether the change was made.</p>"
        publish("true", failed) shouldContain text
        publish("a\nb\nc", failed, "/admin/feature-flags/wordlists/profanity", "entries") shouldContain text
    }
})

private const val FLAG_PATH = "/admin/feature-flags/search_enabled"
private const val ETAG = "etag-1"

private val EMPTY_AREA =
    Regex(
        """<div class="request-error" role="alert">\s*<div class="banner err" data-request-error hidden>""" +
            """<svg.*?</svg>\s*<span></span></div>\s*</div>""",
    )

private class StubPublisher(private val result: PublishResult = PublishResult.Published("etag-2")) : RemoteConfigPublisher {
    override fun isConfigured() = true

    override fun fetchServerTemplate(parameterNames: Set<String>) =
        ServerTemplateSnapshot(
            etag = ETAG,
            version = "1",
            parameters = parameterNames.associateWith { if (it.endsWith("_list")) "[\"a\",\"b\"]" else "false" },
        )

    override fun publishServerParameter(
        parameterName: String,
        rawValue: String,
        expectedEtag: String,
    ) = result
}
