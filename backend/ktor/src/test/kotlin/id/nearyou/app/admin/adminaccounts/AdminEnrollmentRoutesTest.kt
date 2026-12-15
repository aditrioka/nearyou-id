package id.nearyou.app.admin.adminaccounts

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.adminPage
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.adminPost
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.seedPasskey
import id.nearyou.app.admin.auth.AdminAuthProvider
import id.nearyou.app.admin.auth.AdminAuthTestSupport
import id.nearyou.app.admin.auth.AdminEnrollmentRoutes
import id.nearyou.app.admin.auth.AdminLoginRoutes
import id.nearyou.app.admin.auth.AesGcmCipher
import id.nearyou.app.admin.auth.HashUtil
import id.nearyou.app.admin.auth.PasswordHasher
import id.nearyou.app.core.domain.ratelimit.InMemoryRateLimiter
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.head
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
import kotlinx.coroutines.sync.Semaphore
import org.apache.commons.codec.binary.Base32
import org.slf4j.LoggerFactory
import java.time.Duration
import java.util.UUID

/**
 * `admin-account-management` "The enrollment link lets the new admin set their own
 * password and TOTP" + "The enrollment endpoint is throttled per client IP", the audit /
 * log no-secret rules, the `admin-login` enrollment notice and CSRF exemption. Real admin
 * wiring on the `admin_app` pool; the race lives in [AdminAccountRepositoryConcurrencyTest].
 */
@Tags("database")
class AdminEnrollmentRoutesTest : StringSpec({

    val ds: HikariDataSource = AdminAuthTestSupport.hikari()
    afterSpec { ds.close() }

    val seeded = mutableListOf<UUID>()
    afterEach {
        seeded.forEach { AdminAuthTestSupport.cleanupAdmin(ds, it) }
        seeded.clear()
    }

    fun pending(expiresIn: Duration = Duration.ofHours(24)): AdminAccountTestSupport.Pending =
        AdminAccountTestSupport.seedPending(ds, expiresIn = expiresIn).also { seeded += it.admin.id }

    /** The rendered form: the shown base32 secret and the sealed hidden field. */
    class Form(val secret: String, val sealed: String) {
        val secretBytes: ByteArray get() = Base32().decode(secret)
    }

    fun form(body: String): Form =
        Form(
            secret = SECRET.find(body).shouldNotBeNull().groupValues[1],
            sealed = SEALED.find(body).shouldNotBeNull().groupValues[1],
        )

    suspend fun HttpClient.submit(
        token: String,
        password: String,
        confirm: String = password,
        sealed: String,
        code: String,
    ): HttpResponse =
        post("/admin/enroll/$token") {
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(
                listOf(
                    AdminEnrollmentRoutes.FIELD_PASSWORD to password,
                    AdminEnrollmentRoutes.FIELD_PASSWORD_CONFIRM to confirm,
                    AdminEnrollmentRoutes.FIELD_SECRET to sealed,
                    AdminEnrollmentRoutes.FIELD_CODE to code,
                ).formUrlEncode(),
            )
        }

    fun csrfViolations(): Int =
        ds.connection.use { conn ->
            conn.createStatement().use { st ->
                st.executeQuery("SELECT COUNT(*) FROM admin_actions_log WHERE action_type = 'admin_csrf_violation'").use { rs ->
                    rs.next()
                    rs.getInt(1)
                }
            }
        }

    fun unchanged(p: AdminAccountTestSupport.Pending) {
        val row = AdminAccountTestSupport.account(ds, p.admin.id)!!
        row.totpSecretEncrypted.shouldBeNull()
        row.enrollmentTokenHash shouldBe HashUtil.sha256Hex(p.token)
        AdminAccountTestSupport.auditRowsFor(ds, p.admin.id).shouldBeEmpty()
    }

    "a valid link renders the TOTP secret, no-store and no-referrer, and writes nothing" {
        val p = pending()
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val res = client.get("/admin/enroll/${p.token}")
            res.status shouldBe HttpStatusCode.OK
            res.headers.getAll(HttpHeaders.CacheControl) shouldBe listOf(AdminAuthProvider.NO_STORE)
            val body = res.bodyAsText()
            body shouldContain p.admin.email
            val secret = form(body).secret
            secret.length shouldBe 32
            // The seeded email is `oka+<8 hex>@nearyou.id`: `+` and `@` must be percent-encoded
            // in the label, and the issuer/account colon stays literal.
            p.admin.email shouldContain "+"
            val account = p.admin.email.replace("+", "%2B").replace("@", "%40")
            // Pebble autoescapes `&` in the displayed URI.
            body shouldContain
                "otpauth://totp/NearYou%20Admin:$account?secret=$secret&amp;issuer=NearYou%20Admin" +
                "&amp;algorithm=SHA1&amp;digits=6&amp;period=30"
            body shouldContain "<meta name=\"referrer\" content=\"no-referrer\">"
        }
        unchanged(p)
    }

    "completing enrollment stores the credentials, consumes the link, audits once without a secret, and needs no CSRF token" {
        val p = pending()
        val password = "a long passphrase"
        val csrfViolationsBefore = csrfViolations()
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val f = form(client.get("/admin/enroll/${p.token}").bodyAsText())
            val res = client.submit(p.token, password, sealed = f.sealed, code = AdminAuthTestSupport.currentTotpCode(f.secretBytes))
            res.status shouldBe HttpStatusCode.SeeOther
            res.headers[HttpHeaders.Location] shouldBe "/admin/login?enrolled=1"
            res.headers.getAll(HttpHeaders.CacheControl) shouldBe listOf(AdminAuthProvider.NO_STORE)

            val row = AdminAccountTestSupport.account(ds, p.admin.id)!!
            AesGcmCipher.decrypt(
                row.totpSecretEncrypted.shouldNotBeNull(),
                AdminAuthTestSupport.FIXED_AES_KEY,
                AesGcmCipher.adminUuidAsBytes(p.admin.id),
            ) shouldBe f.secretBytes
            PasswordHasher.verify(password, row.passwordHash) shouldBe true
            row.enrollmentTokenHash.shouldBeNull()
            row.enrollmentExpiresAt.shouldBeNull()

            val audit = AdminAccountTestSupport.auditRowsFor(ds, p.admin.id)
            audit.map { it.actionType } shouldBe listOf("admin_account_enrolled")
            with(audit.single()) {
                adminId shouldBe p.admin.id
                targetId shouldBe p.admin.id.toString()
                for (secret in listOf(password, row.passwordHash, f.secret, f.sealed, p.token, HashUtil.sha256Hex(p.token))) {
                    allColumns shouldNotContain secret
                }
            }
            // No CSRF token was sent and the CSRF gate logged nothing, whoever it would attribute it to.
            csrfViolations() shouldBe csrfViolationsBefore

            val login =
                client.post("/admin/login") {
                    contentType(ContentType.Application.FormUrlEncoded)
                    setBody(
                        listOf(
                            AdminLoginRoutes.FORM_EMAIL to p.admin.email,
                            AdminLoginRoutes.FORM_PASSWORD to password,
                            AdminLoginRoutes.FORM_TOTP to AdminAuthTestSupport.currentTotpCode(f.secretBytes),
                        ).formUrlEncode(),
                    )
                }
            login.status shouldBe HttpStatusCode.SeeOther
            login.headers[HttpHeaders.Location] shouldBe "/admin/"
        }
    }

    "a consumed link cannot be reused" {
        val p = pending()
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val f = form(client.get("/admin/enroll/${p.token}").bodyAsText())
            val code = AdminAuthTestSupport.currentTotpCode(f.secretBytes)
            client.submit(p.token, "first passphrase!", sealed = f.sealed, code = code).status shouldBe HttpStatusCode.SeeOther
            val hashAfter = AdminAccountTestSupport.account(ds, p.admin.id)!!.passwordHash

            client.get("/admin/enroll/${p.token}").status shouldBe HttpStatusCode.NotFound
            client.submit(p.token, "second passphrase", sealed = f.sealed, code = code).status shouldBe HttpStatusCode.NotFound
            AdminAccountTestSupport.account(ds, p.admin.id)!!.passwordHash shouldBe hashAfter
            AdminAccountTestSupport.auditRowsFor(ds, p.admin.id).size shouldBe 1
        }
    }

    "expired, unknown, malformed and deactivated links get the same 404 with no email" {
        val expired = pending(expiresIn = Duration.ofMinutes(-1))
        val deactivated = pending()
        ds.connection.use { conn ->
            conn.prepareStatement("UPDATE admin_users SET is_active = FALSE WHERE id = ?").use { ps ->
                ps.setObject(1, deactivated.admin.id)
                ps.executeUpdate()
            }
        }
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val responses =
                listOf(expired.token, deactivated.token, "A".repeat(43), "not-a-token").map { client.get("/admin/enroll/$it") }
            responses.forEach { it.status shouldBe HttpStatusCode.NotFound }
            val bodies = responses.map { it.bodyAsText() }
            bodies.distinct().size shouldBe 1
            bodies[0] shouldNotContain expired.admin.email
            bodies[0] shouldNotContain deactivated.admin.email
            bodies[0] shouldContain "invalid or has expired"
        }
    }

    "a wrong code, a mismatched confirmation or a short password writes nothing and re-renders the same secret" {
        val p = pending()
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val f = form(client.get("/admin/enroll/${p.token}").bodyAsText())
            val good = AdminAuthTestSupport.currentTotpCode(f.secretBytes)
            val wrong = if (good == "000000") "111111" else "000000"
            val attempts =
                listOf(
                    client.submit(p.token, "a long passphrase", sealed = f.sealed, code = wrong),
                    client.submit(p.token, "a long passphrase", confirm = "a long passphrasE", sealed = f.sealed, code = good),
                    client.submit(p.token, "x".repeat(11), sealed = f.sealed, code = good),
                )
            for (res in attempts) {
                res.status shouldBe HttpStatusCode.OK
                res.headers.getAll(HttpHeaders.CacheControl) shouldBe listOf(AdminAuthProvider.NO_STORE)
                val body = res.bodyAsText()
                body shouldContain "Password or code is not valid"
                form(body).secret shouldBe f.secret
                form(body).sealed shouldBe f.sealed
            }
        }
        unchanged(p)
    }

    "a tampered or foreign secret field is rejected" {
        val p = pending()
        val other = pending()
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val f = form(client.get("/admin/enroll/${p.token}").bodyAsText())
            val foreign = form(client.get("/admin/enroll/${other.token}").bodyAsText())
            val code = AdminAuthTestSupport.currentTotpCode(f.secretBytes)
            val tampered = f.sealed.dropLast(1) + (if (f.sealed.last() == 'A') 'B' else 'A')
            for (sealed in listOf(tampered, foreign.sealed, "")) {
                withClue(sealed) {
                    val res = client.submit(p.token, "a long passphrase", sealed = sealed, code = code)
                    res.status shouldBe HttpStatusCode.OK
                    val body = res.bodyAsText()
                    body shouldContain "Password or code is not valid"
                    // An unreadable secret field cannot be re-shown: a fresh secret replaces it.
                    form(body).secret shouldNotBe f.secret
                }
            }
            // The foreign secret's own code does not help either.
            client.submit(
                p.token,
                "a long passphrase",
                sealed = foreign.sealed,
                code = AdminAuthTestSupport.currentTotpCode(foreign.secretBytes),
            ).bodyAsText() shouldContain "Password or code is not valid"
        }
        unchanged(p)
        unchanged(other)
    }

    "the eleventh enrollment request in 15 minutes is throttled without revealing the token's validity" {
        val p = pending()
        AdminAuthTestSupport.withAdminApp(ds, loginRateLimiter = InMemoryRateLimiter()) { client ->
            // The spec's cap: 10 requests per IP per 15 minutes, GET and POST alike.
            repeat(10) { client.get("/admin/enroll/${p.token}").status shouldBe HttpStatusCode.OK }
            val valid = client.get("/admin/enroll/${p.token}")
            val unknown = client.get("/admin/enroll/${"B".repeat(43)}")
            val posted = client.submit(p.token, "a long passphrase", sealed = "", code = "000000")
            for (res in listOf(valid, unknown, posted)) {
                res.status shouldBe HttpStatusCode.TooManyRequests
                res.headers[HttpHeaders.RetryAfter].shouldNotBeNull()
                res.headers.getAll(HttpHeaders.CacheControl) shouldBe listOf(AdminAuthProvider.NO_STORE)
            }
            valid.bodyAsText() shouldBe unknown.bodyAsText()
            valid.bodyAsText() shouldNotContain p.admin.email
        }
        unchanged(p)
    }

    "a saturated credential gate sheds the completion with Retry-After 60 and writes nothing" {
        val p = pending()
        AdminAuthTestSupport.withAdminApp(ds, loginCredentialGate = Semaphore(permits = 1, acquiredPermits = 1)) { client ->
            val f = form(client.get("/admin/enroll/${p.token}").bodyAsText())
            val res =
                client.submit(p.token, "a long passphrase", sealed = f.sealed, code = AdminAuthTestSupport.currentTotpCode(f.secretBytes))
            res.status shouldBe HttpStatusCode.TooManyRequests
            res.headers[HttpHeaders.RetryAfter] shouldBe "60"
        }
        unchanged(p)
    }

    "the login page shows the enrollment-complete notice only for enrolled=1" {
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            client.get("/admin/login?enrolled=1").bodyAsText() shouldContain "Enrollment complete — sign in."
            client.get("/admin/login").bodyAsText() shouldNotContain "Enrollment complete"
            client.get("/admin/login?enrolled=true").bodyAsText() shouldNotContain "Enrollment complete"
        }
    }

    "application logs carry no secret through create and enrollment" {
        val owner = AdminAuthTestSupport.seedAdmin(ds).also { seeded += it.id }
        val ownerToken = AdminAuthTestSupport.seedSession(ds, owner.id)
        val email = "logs+${UUID.randomUUID().toString().take(8)}@nearyou.id"
        val password = "a long passphrase"
        // The appender sits on ROOT so it sees every emitted line (Ktor, Hikari, ours); the
        // app's own loggers are opened to every level for the duration.
        val rootLogger = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as ch.qos.logback.classic.Logger
        val appLogger = LoggerFactory.getLogger("id.nearyou") as ch.qos.logback.classic.Logger
        val previous = appLogger.level
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        appLogger.level = Level.TRACE
        rootLogger.addAppender(appender)
        val secrets = mutableListOf(password)
        try {
            AdminAuthTestSupport.withAdminApp(ds, callLogging = true) { client ->
                val created =
                    client.post("/admin/admin-accounts") {
                        header(HttpHeaders.Cookie, "${AdminAuthProvider.COOKIE_NAME}=$ownerToken")
                        header("HX-Request", "true")
                        contentType(ContentType.Application.FormUrlEncoded)
                        setBody(
                            listOf(
                                "email" to email,
                                "display_name" to "Log Check",
                                "role" to "read_only",
                                "_csrf" to AdminAuthTestSupport.csrfFor(ownerToken),
                            ).formUrlEncode(),
                        )
                    }.bodyAsText()
                seeded += AdminAccountTestSupport.idByEmail(ds, email)!!
                val token = AdminAccountTestSupport.ENROLL_LINK.find(created).shouldNotBeNull().groupValues[1]
                secrets += listOf(token, HashUtil.sha256Hex(token))
                val f = form(client.get("/admin/enroll/$token").bodyAsText())
                secrets += listOf(f.secret, f.sealed)
                client.submit(token, password, sealed = f.sealed, code = AdminAuthTestSupport.currentTotpCode(f.secretBytes))
                    .status shouldBe HttpStatusCode.SeeOther
                // A link unfurler's HEAD matches no route: the fallback path must mask the token too.
                client.head("/admin/enroll/$token")
            }
        } finally {
            rootLogger.detachAppender(appender)
            appLogger.level = previous
        }
        val lines = appender.list.map { it.formattedMessage + (it.throwableProxy?.message ?: "") }
        // Positive control: the request log line for the real enrollment route was captured.
        lines.any { "GET /admin/enroll/{token} in " in it } shouldBe true
        lines.any { "HEAD /admin/enroll/{opaque} in " in it } shouldBe true
        secrets.size shouldBe 5
        for (secret in secrets) {
            withClue("a log line carries a secret") { lines.none { secret in it } shouldBe true }
        }
    }

    "a reset admin sets new credentials through the link and signs in to the same account" {
        val owner = AdminAuthTestSupport.seedAdmin(ds, role = "owner").also { seeded += it.id }
        val ownerToken = AdminAuthTestSupport.seedSession(ds, owner.id)
        val admin = AdminAuthTestSupport.seedAdmin(ds, role = "admin").also { seeded += it.id }
        seedPasskey(ds, admin.id)
        val password = "another long passphrase"
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val reset = client.adminPost("/admin/admin-accounts/${admin.id}/reset-sign-in", ownerToken).bodyAsText()
            val token = AdminAccountTestSupport.ENROLL_LINK.find(reset).shouldNotBeNull().groupValues[1]
            val f = form(client.get("/admin/enroll/$token").bodyAsText())
            val code = AdminAuthTestSupport.currentTotpCode(f.secretBytes)
            client.submit(token, password, sealed = f.sealed, code = code).status shouldBe HttpStatusCode.SeeOther
            val signedIn =
                client.post("/admin/login") {
                    contentType(ContentType.Application.FormUrlEncoded)
                    setBody(listOf("email" to admin.email, "password" to password, "totp" to code).formUrlEncode())
                }
            signedIn.headers[HttpHeaders.Location] shouldBe "/admin/"
        }
        AdminAuthTestSupport.countSessions(ds, admin.id) shouldBe 1
        with(AdminAccountTestSupport.account(ds, admin.id)!!) {
            role shouldBe "admin"
            enrollmentTokenHash.shouldBeNull()
        }
    }

    "an admin created in production enrolls, signs in with TOTP and reaches only Account security" {
        val owner = AdminAuthTestSupport.seedAdmin(ds, role = "owner").also { seeded += it.id }
        seedPasskey(ds, owner.id)
        val ownerToken = AdminAuthTestSupport.seedSession(ds, owner.id)
        val email = "prod+${UUID.randomUUID().toString().take(8)}@nearyou.id"
        val password = "a long enough passphrase"
        AdminAuthTestSupport.withAdminApp(ds, environmentName = "production", webauthnOrigin = "https://api.nearyou.id") { client ->
            val created =
                client.adminPost(
                    "/admin/admin-accounts",
                    ownerToken,
                    "email" to email,
                    "display_name" to "Prod Mod",
                    "role" to "moderator",
                ).bodyAsText()
            seeded += AdminAccountTestSupport.idByEmail(ds, email).shouldNotBeNull()
            val token = AdminAccountTestSupport.ENROLL_LINK.find(created).shouldNotBeNull().groupValues[1]
            val f = form(client.get("/admin/enroll/$token").bodyAsText())
            val code = AdminAuthTestSupport.currentTotpCode(f.secretBytes)
            client.submit(token, password, sealed = f.sealed, code = code).status shouldBe HttpStatusCode.SeeOther
            val signedIn =
                client.post("/admin/login") {
                    contentType(ContentType.Application.FormUrlEncoded)
                    setBody(listOf("email" to email, "password" to password, "totp" to code).formUrlEncode())
                }
            signedIn.status shouldBe HttpStatusCode.SeeOther
            val cookie =
                AdminAuthTestSupport.parseSessionCookieValue(signedIn.headers.getAll(HttpHeaders.SetCookie).orEmpty()).shouldNotBeNull()
            client.adminPage(cookie, "/admin/").headers[HttpHeaders.Location] shouldBe "/admin/security"
            client.adminPage(cookie).status shouldBe HttpStatusCode.OK
        }
    }
})

private val SECRET = Regex("""data-testid="totp-secret">([A-Z2-7]+)<""")
private val SEALED = Regex("""name="secret_sealed" value="([A-Za-z0-9_-]*)"""")
