package id.nearyou.app.admin.accountsecurity

import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.admin.ADMIN_AUTH_NAME
import id.nearyou.app.admin.ADMIN_ENROLLING_AUTH_NAME
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.PAGE
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.adminPage
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.adminPost
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.register
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.run
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.seedPasskey
import id.nearyou.app.admin.adminEndpoints
import id.nearyou.app.admin.adminaccounts.AdminAccountTestSupport
import id.nearyou.app.admin.auth.AdminAuthProvider
import id.nearyou.app.admin.auth.AdminAuthTestSupport
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import java.util.UUID

/**
 * `admin-account-security` "A passkey is required outside local and staging environments",
 * through the real admin wiring. DB-backed.
 */
@Tags("database")
class AdminPasskeyRequiredTest : StringSpec({

    val ds: HikariDataSource = AdminAuthTestSupport.hikari()
    afterSpec { ds.close() }

    val seeded = mutableListOf<UUID>()
    afterEach {
        seeded.forEach { AdminAuthTestSupport.cleanupAdmin(ds, it) }
        seeded.clear()
    }

    fun owner(): UUID = AdminAuthTestSupport.seedAdmin(ds, role = "owner").id.also { seeded += it }

    fun session(adminId: UUID): String = AdminAuthTestSupport.seedSession(ds, adminId)

    fun HttpResponse.shouldLeadToAccountSecurity() {
        status shouldBe HttpStatusCode.Found
        headers[HttpHeaders.Location] shouldBe PAGE
        headers.getAll(HttpHeaders.CacheControl) shouldBe listOf(AdminAuthProvider.NO_STORE)
    }

    "production without a passkey reaches only Account security and logout" {
        val owner = owner()
        val token = session(owner)
        val accounts = AdminAccountTestSupport.adminCount(ds)
        AdminAuthTestSupport.withAdminApp(ds, environmentName = "production", webauthnOrigin = ORIGIN) { client ->
            client.adminPage(token, "/admin/").shouldLeadToAccountSecurity()
            client.adminPage(token, "/admin/admin-accounts").shouldLeadToAccountSecurity()
            client.adminPost(
                "/admin/admin-accounts",
                token,
                "email" to "never@nearyou.id",
                "display_name" to "Never",
                "role" to "moderator",
            ).shouldLeadToAccountSecurity()
            val page = client.adminPage(token)
            page.status shouldBe HttpStatusCode.OK
            page.bodyAsText() shouldContain REQUIRED_NOTE
            client.adminPost("/admin/logout", token, htmx = false).headers[HttpHeaders.Location] shouldBe "/admin/login"
        }
        AdminAccountTestSupport.adminCount(ds) shouldBe accounts
        AdminAuthTestSupport.latestAuditRows(ds, owner).map { it.actionType } shouldBe listOf("admin_logout")
    }

    "every gated route is restricted, except the reviewed ones" {
        val token = session(owner())
        AdminAuthTestSupport.withAdminApp(ds, environmentName = "production", webauthnOrigin = ORIGIN) { client ->
            startApplication()
            val byGate = application.adminEndpoints().groupBy { it.gate }
            byGate.getValue(ADMIN_ENROLLING_AUTH_NAME).map { it.key }.toSet() shouldBe OPEN_WITHOUT_A_PASSKEY
            val restricted = byGate.getValue(ADMIN_AUTH_NAME)
            restricted.map { it.key } shouldContainAll listOf("GET /admin/", "POST /admin/admin-accounts", "GET /admin/users/{id}")
            for (endpoint in restricted) {
                val res =
                    client.request(endpoint.requestPath) {
                        method = endpoint.method
                        header(HttpHeaders.Cookie, "${AdminAuthProvider.COOKIE_NAME}=$token")
                    }
                withClue(endpoint.key) { res.shouldLeadToAccountSecurity() }
            }
        }
    }

    "registering a passkey lifts the restriction in the same session" {
        val token = session(owner())
        AdminAuthTestSupport.withAdminApp(ds, environmentName = "production", webauthnOrigin = ORIGIN) { client ->
            client.adminPage(token, "/admin/").shouldLeadToAccountSecurity()
            client.register(token, origin = ORIGIN, rpId = "api.nearyou.id")
            client.adminPage(token, "/admin/").status shouldBe HttpStatusCode.OK
            client.adminPage(token).bodyAsText() shouldNotContain REQUIRED_NOTE
        }
    }

    "a hand-edited flag changes nothing" {
        val flagged = owner()
        val unflagged = owner()
        seedPasskey(ds, unflagged)
        ds.run("UPDATE admin_users SET webauthn_enrolled = TRUE WHERE id = ?", flagged)
        ds.run("UPDATE admin_users SET webauthn_enrolled = FALSE WHERE id = ?", unflagged)
        AdminAuthTestSupport.withAdminApp(ds, environmentName = "production", webauthnOrigin = ORIGIN) { client ->
            client.adminPage(session(flagged), "/admin/").shouldLeadToAccountSecurity()
            client.adminPage(session(unflagged), "/admin/").status shouldBe HttpStatusCode.OK
        }
    }

    "a misnamed environment is treated as production; the named ones restrict nobody" {
        val token = session(owner())
        for (environment in listOf("prod", "Staging", "")) {
            AdminAuthTestSupport.withAdminApp(ds, environmentName = environment) { client ->
                withClue(environment) { client.adminPage(token, "/admin/").shouldLeadToAccountSecurity() }
            }
        }
        for (environment in listOf("staging", "test", "dev", "development")) {
            AdminAuthTestSupport.withAdminApp(ds, environmentName = environment) { client ->
                withClue(environment) {
                    client.adminPage(token, "/admin/").status shouldBe HttpStatusCode.OK
                    client.adminPage(token).bodyAsText() shouldNotContain REQUIRED_NOTE
                }
            }
        }
    }
})

private const val ORIGIN = "https://api.nearyou.id"
private const val REQUIRED_NOTE = "Register a passkey to use the panel."

/** The routes mounted under [ADMIN_ENROLLING_AUTH_NAME]: what an admin can do before registering a required passkey. */
private val OPEN_WITHOUT_A_PASSKEY =
    setOf(
        "POST /admin/logout",
        "GET /admin/security",
        "POST /admin/security/passkeys/challenge",
        "POST /admin/security/passkeys",
        "POST /admin/security/passkeys/{id}/remove",
        "POST /admin/security/sessions/{id}/revoke",
    )
