package id.nearyou.app.admin.auth

import ch.qos.logback.classic.Level
import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.admin.ADMIN_SECURITY_HEADERS
import id.nearyou.app.admin.toEndpoint
import id.nearyou.app.common.ClientIpAttributeKey
import id.nearyou.app.common.ClientIpExtractorPlugin
import id.nearyou.app.common.ORIGIN_VERIFY_HEADER
import id.nearyou.app.common.UNKNOWN_CLIENT_IP
import id.nearyou.app.core.domain.ratelimit.RateLimiter
import id.nearyou.app.infra.redis.NoOpRateLimiter
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.encodedPath
import io.ktor.http.formUrlEncode
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.hooks.CallSetup
import io.ktor.server.application.install
import io.ktor.server.application.plugin
import io.ktor.server.response.respondText
import io.ktor.server.routing.RoutingRoot
import io.ktor.server.routing.get
import io.ktor.server.routing.getAllRoutes
import io.ktor.server.routing.routing
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * `admin-ip-allowlist` "While on, the allowlist refuses other addresses before any admin code
 * runs": the real `admin(...)` wiring with the allowlist on. DB-backed (sessions, audit rows).
 *
 * Requests without a `CF-Connecting-IP` header come from 127.0.0.1 (`withAdminApp`).
 */
@Tags("database")
class AdminIpAllowlistGuardTest : StringSpec({

    val dataSource: HikariDataSource = AdminAuthTestSupport.hikari()
    afterSpec { dataSource.close() }

    val seeded = mutableListOf<UUID>()
    afterEach {
        seeded.forEach { AdminAuthTestSupport.cleanupAdmin(dataSource, it) }
        seeded.clear()
    }

    fun seedAdmin() = AdminAuthTestSupport.seedAdmin(dataSource).also { seeded += it.id }

    fun allow(raw: String) = AdminIpAllowlist.load(raw, "test")

    fun HttpRequestBuilder.session(token: String) = header(HttpHeaders.Cookie, "${AdminAuthProvider.COOKIE_NAME}=$token")

    suspend fun HttpResponse.shouldBeRefused() {
        status shouldBe HttpStatusCode.Forbidden
        bodyAsText() shouldBe REFUSAL
        contentType()?.withoutParameters() shouldBe ContentType.Text.Plain
        headers.getAll(HttpHeaders.CacheControl) shouldBe listOf("no-store")
        ADMIN_SECURITY_HEADERS.forEach { (name, value) -> headers.getAll(name) shouldBe listOf(value) }
    }

    "every registered admin route refuses an address outside the list, even with a valid session" {
        val token = AdminAuthTestSupport.seedSession(dataSource, seedAdmin().id)
        AdminAuthTestSupport.withAdminApp(dataSource, ipAllowlist = allow("203.0.113.0/24")) { client ->
            startApplication()
            val endpoints =
                application.plugin(RoutingRoot).getAllRoutes()
                    .map { it.toEndpoint() }
                    .filter { it.template == "/admin" || it.template.startsWith("/admin/") }
            endpoints.map { it.key } shouldContainAll
                listOf(
                    "GET /admin",
                    "GET /admin/login",
                    "POST /admin/login",
                    "GET /admin/enroll/{token}",
                    "GET /admin/static/{...}",
                    "GET /admin/",
                    "POST /admin/logout",
                )
            // No assertSoftly here: its mode is per thread, and a suspending client call can resume
            // on another one, leaving the first thread swallowing every later assertion.
            for (endpoint in endpoints) {
                val res =
                    client.request(endpoint.requestPath) {
                        method = endpoint.method
                        session(token)
                    }
                withClue(endpoint.key) { res.shouldBeRefused() }
            }
        }
    }

    "a refused request does not refresh the session" {
        val lastActive = Instant.now().minusSeconds(600).truncatedTo(ChronoUnit.MICROS)
        val token = AdminAuthTestSupport.seedSession(dataSource, seedAdmin().id, lastActiveAt = lastActive)
        AdminAuthTestSupport.withAdminApp(dataSource, ipAllowlist = allow("203.0.113.0/24")) { client ->
            client.get("/admin/") { session(token) }.shouldBeRefused()
            AdminAuthTestSupport.sessionByTokenHash(dataSource, token)!!.lastActiveAt shouldBe lastActive

            // Control: the same request from an allowed address does refresh it.
            client.get("/admin/") {
                session(token)
                header("CF-Connecting-IP", "203.0.113.9")
            }.status shouldBe HttpStatusCode.OK
            (AdminAuthTestSupport.sessionByTokenHash(dataSource, token)!!.lastActiveAt > lastActive) shouldBe true
        }
    }

    "a refused login spends no throttle budget and writes no audit row" {
        val admin = seedAdmin()
        var limiterCalls = 0
        val limiter =
            object : RateLimiter by NoOpRateLimiter() {
                override fun tryAcquireByKey(
                    key: String,
                    capacity: Int,
                    ttl: Duration,
                ) = RateLimiter.Outcome.Allowed(remaining = 1).also { limiterCalls++ }
            }

        suspend fun HttpClient.wrongPassword(ip: String) =
            post("/admin/login") {
                header("CF-Connecting-IP", ip)
                contentType(ContentType.Application.FormUrlEncoded)
                setBody(listOf("email" to admin.email, "password" to "wrong-password", "totp" to "000000").formUrlEncode())
            }

        AdminAuthTestSupport.withAdminApp(dataSource, ipAllowlist = allow("203.0.113.0/24"), loginRateLimiter = limiter) { client ->
            client.wrongPassword("198.51.100.1").shouldBeRefused()
            limiterCalls shouldBe 0
            AdminAuthTestSupport.countAuditRows(dataSource, admin.id) shouldBe 0

            // Control: from an allowed address the same login reaches both.
            client.wrongPassword("203.0.113.9").status shouldBe HttpStatusCode.OK
            (limiterCalls > 0) shouldBe true
            AdminAuthTestSupport.countAuditRows(dataSource, admin.id) shouldBe 1
        }
    }

    "an allowed address uses the panel as before" {
        val token = AdminAuthTestSupport.seedSession(dataSource, seedAdmin().id)
        AdminAuthTestSupport.withAdminApp(dataSource, ipAllowlist = allow("198.51.100.0/24,127.0.0.0/8")) { client ->
            val login = client.get("/admin/login")
            login.status shouldBe HttpStatusCode.OK
            login.bodyAsText() shouldContain "action=\"/admin/login\""
            val dashboard = client.get("/admin/") { session(token) }
            dashboard.status shouldBe HttpStatusCode.OK
            dashboard.bodyAsText() shouldContain "<title>Dashboard — NearYouID Admin</title>"

            val anonymous = client.get("/admin/")
            anonymous.status shouldBe HttpStatusCode.Found
            anonymous.headers[HttpHeaders.Location] shouldBe "/admin/login"
        }
    }

    "router-normalised admin paths are refused too" {
        AdminAuthTestSupport.withAdminApp(dataSource, ipAllowlist = allow("203.0.113.0/24")) { client ->
            client.get { url { encodedPath = "//admin/users" } }.shouldBeRefused()
            client.get("/%61dmin/login").shouldBeRefused()
        }
    }

    "an unresolvable client address is refused even by the widest ranges" {
        AdminAuthTestSupport.withAdminApp(dataSource, ipAllowlist = allow("0.0.0.0/0,::/0")) { client ->
            application {
                install(
                    createApplicationPlugin("UnknownClientIp") {
                        on(CallSetup) { call -> call.attributes.put(ClientIpAttributeKey, UNKNOWN_CLIENT_IP) }
                    },
                )
            }
            client.get("/admin/login").shouldBeRefused()
        }
    }

    "a spoofed forwarding header does not open the panel" {
        AdminAuthTestSupport.withAdminApp(dataSource, ipAllowlist = allow("203.0.113.9")) { client ->
            application { install(ClientIpExtractorPlugin) { originSecret = ORIGIN_SECRET } }
            client.get("/admin/login") { header("CF-Connecting-IP", "203.0.113.9") }.shouldBeRefused()
            client.get("/admin/login") {
                header("CF-Connecting-IP", "203.0.113.9")
                header(ORIGIN_VERIFY_HEADER, "wrong")
            }.shouldBeRefused()
            client.get("/admin/login") { header("X-Forwarded-For", "203.0.113.9, 198.51.100.77") }.shouldBeRefused()

            // Controls: the same address through either trusted path is allowed.
            client.get("/admin/login") {
                header("CF-Connecting-IP", "203.0.113.9")
                header(ORIGIN_VERIFY_HEADER, ORIGIN_SECRET)
            }.status shouldBe HttpStatusCode.OK
            client.get("/admin/login") { header("X-Forwarded-For", "198.51.100.77, 203.0.113.9") }.status shouldBe HttpStatusCode.OK
        }
    }

    "a value with no valid entry refuses everyone in the panel and leaves other routes alone" {
        AdminAuthTestSupport.withAdminApp(dataSource, ipAllowlist = allow("not-an-address")) { client ->
            application { routing { get("/outside") { call.respondText("ok") } } }
            client.get("/admin/login").shouldBeRefused()
            client.get("/admin/login") { header("CF-Connecting-IP", "203.0.113.9") }.shouldBeRefused()

            val outside = client.get("/outside")
            outside.status shouldBe HttpStatusCode.OK
            outside.bodyAsText() shouldBe "ok"
            client.get("/administrator").status shouldBe HttpStatusCode.NotFound
        }
    }

    "unmapped admin paths and methods keep the routing answer" {
        AdminAuthTestSupport.withAdminApp(dataSource, ipAllowlist = allow("203.0.113.0/24")) { client ->
            client.get("/admin/nonexistent-page").status shouldBe HttpStatusCode.NotFound
            client.put("/admin/login").status shouldBe HttpStatusCode.MethodNotAllowed
        }
    }

    "a restart with any off value reopens the panel for a refused address" {
        AdminAuthTestSupport.withAdminApp(dataSource, ipAllowlist = allow("203.0.113.0/24")) { client ->
            client.get("/admin/login").shouldBeRefused()
        }
        for (raw in listOf("off", " OFF\n", "", ",")) {
            AdminAuthTestSupport.withAdminApp(dataSource, ipAllowlist = allow(raw)) { client ->
                val login = client.get("/admin/login")
                val body = login.bodyAsText()
                withClue("raw=[$raw]") {
                    login.status shouldBe HttpStatusCode.OK
                    body shouldContain "action=\"/admin/login\""
                }
            }
        }
    }

    "a refusal logs the client address and neither the path nor the query" {
        val token = "T".repeat(43)
        AdminAuthTestSupport.withAdminApp(dataSource, ipAllowlist = allow("203.0.113.0/24")) { client ->
            val (_, lines) =
                capturingAllowlistLogs {
                    client.get("/admin/enroll/$token?next=x") { header("CF-Connecting-IP", "2001:db8::5") }.shouldBeRefused()
                }
            val line = lines.single()
            line.level shouldBe Level.WARN
            line.formattedMessage shouldBe "event=admin_ip_allowlist_denied client_ip=2001:db8::5"
            for (leak in listOf(token, "enroll", "next")) line.formattedMessage shouldNotContain leak
        }
    }
})

private const val REFUSAL = "Access to the admin panel is restricted to approved networks."
private const val ORIGIN_SECRET = "test-origin-secret"
