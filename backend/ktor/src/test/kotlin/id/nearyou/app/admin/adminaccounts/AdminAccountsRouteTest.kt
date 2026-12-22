package id.nearyou.app.admin.adminaccounts

import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.admin.ADMIN_TS_FORMAT
import id.nearyou.app.admin.SuspensionUnbanWorker
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.enrolled
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.run
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.seedPasskey
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.storedPasskeys
import id.nearyou.app.admin.accountsecurity.SoftwarePasskey
import id.nearyou.app.admin.adminaccounts.AdminAccountTestSupport.ENROLL_LINK
import id.nearyou.app.admin.adminaccounts.AdminAccountTestSupport.withOnlyOwners
import id.nearyou.app.admin.auth.AdminAuthProvider
import id.nearyou.app.admin.auth.AdminAuthTestSupport
import id.nearyou.app.admin.auth.AdminLoginRoutes
import id.nearyou.app.admin.auth.HashUtil
import id.nearyou.app.admin.auth.PasswordHasher
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.longs.shouldBeInRange
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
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
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * `admin-account-management`: the owner surface `/admin/admin-accounts` end to end through
 * the real admin wiring on the scoped `admin_app` pool. Last-owner scenarios run inside
 * [withOnlyOwners], because the guard counts owners database-wide and the shared test DB
 * holds other suites' owners. Enrollment itself is [AdminEnrollmentRoutesTest]; the races
 * are [AdminAccountRepositoryConcurrencyTest].
 */
@Tags("database")
class AdminAccountsRouteTest : StringSpec({

    val ds: HikariDataSource = AdminAuthTestSupport.hikari()
    afterSpec { ds.close() }

    val seeded = mutableListOf<UUID>()
    afterEach {
        seeded.forEach { AdminAuthTestSupport.cleanupAdmin(ds, it) }
        seeded.clear()
    }

    fun seed(
        role: String = "moderator",
        isActive: Boolean = true,
        enrolled: Boolean = true,
    ): AdminAuthTestSupport.SeededAdmin =
        AdminAuthTestSupport.seedAdmin(
            ds,
            role = role,
            isActive = isActive,
            totpSecret = if (enrolled) AdminAuthTestSupport.randomTotpSecret() else null,
        ).also { seeded += it.id }

    fun pending(
        role: String = "moderator",
        expiresIn: Duration = Duration.ofHours(24),
    ): AdminAccountTestSupport.Pending = AdminAccountTestSupport.seedPending(ds, role, expiresIn).also { seeded += it.admin.id }

    fun session(adminId: UUID): String = AdminAuthTestSupport.seedSession(ds, adminId)

    /** A sign-in-capable owner and a live session token for them. */
    fun ownerSession(): Pair<AdminAuthTestSupport.SeededAdmin, String> = seed(role = "owner").let { it to session(it.id) }

    fun track(email: String): UUID = AdminAccountTestSupport.idByEmail(ds, email)!!.also { seeded += it }

    suspend fun HttpClient.page(
        token: String?,
        htmx: Boolean = false,
    ): HttpResponse =
        get(PATH) {
            token?.let { header(HttpHeaders.Cookie, "${AdminAuthProvider.COOKIE_NAME}=$it") }
            if (htmx) header("HX-Request", "true")
        }

    suspend fun HttpClient.form(
        path: String,
        token: String,
        fields: List<Pair<String, String>> = emptyList(),
        htmx: Boolean = true,
        csrf: Boolean = true,
        clientIp: String? = null,
        userAgent: String? = null,
        host: String? = null,
    ): HttpResponse =
        post(path) {
            header(HttpHeaders.Cookie, "${AdminAuthProvider.COOKIE_NAME}=$token")
            host?.let { header(HttpHeaders.Host, it) }
            if (htmx) header("HX-Request", "true")
            clientIp?.let { header("CF-Connecting-IP", it) }
            userAgent?.let { header(HttpHeaders.UserAgent, it) }
            contentType(ContentType.Application.FormUrlEncoded)
            setBody((if (csrf) fields + ("_csrf" to AdminAuthTestSupport.csrfFor(token)) else fields).formUrlEncode())
        }

    suspend fun HttpClient.signIn(admin: AdminAuthTestSupport.SeededAdmin): HttpResponse =
        post("/admin/login") {
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(
                listOf(
                    AdminLoginRoutes.FORM_EMAIL to admin.email,
                    AdminLoginRoutes.FORM_PASSWORD to admin.password,
                    AdminLoginRoutes.FORM_TOTP to AdminAuthTestSupport.currentTotpCode(admin.totpSecret!!),
                ).formUrlEncode(),
            )
        }

    fun create(
        email: String,
        role: String = "moderator",
        displayName: String = "New Mod",
    ) = listOf("email" to email, "display_name" to displayName, "role" to role)

    fun uniqueEmail(prefix: String) = "$prefix+${UUID.randomUUID().toString().take(8)}@Example.com"

    fun accountActions(adminId: UUID) = AdminAccountTestSupport.accountActionCount(ds, adminId)

    // ---- Listing ---------------------------------------------------------------------

    "owner sees every account except the system actor, each with its status" {
        val (owner, token) = ownerSession()
        val mod = seed()
        val gone = seed(isActive = false)
        val waiting = pending()
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val res = client.page(token)
            res.status shouldBe HttpStatusCode.OK
            val body = res.bodyAsText()
            rowOf(body, owner.email) shouldContain ">Active<"
            rowOf(body, mod.email) shouldContain ">Active<"
            rowOf(body, gone.email) shouldContain ">Deactivated<"
            rowOf(body, waiting.admin.email) shouldContain ">Pending enrollment<"
            body shouldNotContain SYSTEM_EMAIL
            body shouldContain "<nav>"
        }
    }

    "non-owner roles are refused the page" {
        val owner = seed(role = "owner")
        for (role in listOf("admin", "moderator", "read_only")) {
            val token = session(seed(role = role).id)
            AdminAuthTestSupport.withAdminApp(ds) { client ->
                val res = client.page(token)
                withClue(role) {
                    res.status shouldBe HttpStatusCode.Forbidden
                    res.bodyAsText() shouldNotContain owner.email
                }
            }
        }
    }

    "an unauthenticated request redirects to login" {
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val res = client.page(token = null)
            res.status shouldBe HttpStatusCode.Found
            res.headers[HttpHeaders.Location] shouldBe "/admin/login"
        }
    }

    "last sign-in comes from the newest session; an account without one shows an em dash" {
        val (_, token) = ownerSession()
        val a = seed()
        val b = seed()
        val t1 = Instant.now().minus(2, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MICROS)
        val t2 = Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MICROS)
        AdminAuthTestSupport.seedSession(ds, a.id, createdAt = t1)
        AdminAuthTestSupport.seedSession(ds, a.id, createdAt = t2)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val body = client.page(token).bodyAsText()
            rowOf(body, a.email) shouldContain "<td>${ADMIN_TS_FORMAT.format(t2)}</td>"
            rowOf(body, a.email) shouldNotContain ADMIN_TS_FORMAT.format(t1)
            rowOf(body, b.email) shouldContain "<td>—</td>"
        }
    }

    "the live-session count counts only live sessions" {
        val (_, token) = ownerSession()
        val a = seed()
        AdminAuthTestSupport.seedSession(ds, a.id)
        AdminAuthTestSupport.seedSession(ds, a.id, revokedAt = Instant.now())
        AdminAuthTestSupport.seedSession(ds, a.id, lastActiveAt = Instant.now().minus(31, ChronoUnit.MINUTES))
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            rowOf(client.page(token).bodyAsText(), a.email) shouldContain "<td>1</td>"
        }
    }

    "the passkey count shows, and each sign-in control only where it applies" {
        val (owner, token) = ownerSession()
        seedPasskey(ds, owner.id)
        val a = seed()
        repeat(2) { seedPasskey(ds, a.id) }
        session(a.id)
        val signedOut = seed()
        val gone = seed(isActive = false)
        val waiting = pending()
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val body = client.page(token).bodyAsText()
            val row = rowOf(body, a.email)
            row shouldContain Regex("<td>2</td>\\s*<td>1</td>")
            row shouldContain "$PATH/${a.id}/revoke-sessions"
            row shouldContain "Sign out everywhere"
            for (other in listOf(owner, signedOut, waiting.admin)) {
                withClue(other.email) { rowOf(body, other.email) shouldNotContain "revoke-sessions" }
            }
            for (other in listOf(a, signedOut)) {
                withClue(other.email) { rowOf(body, other.email) shouldContain "$PATH/${other.id}/reset-sign-in" }
            }
            for (other in listOf(owner, waiting.admin, gone)) {
                withClue(other.email) { rowOf(body, other.email) shouldNotContain "reset-sign-in" }
            }
        }
    }

    "an expired or voided link shows as expired and offers re-issue" {
        val (_, token) = ownerSession()
        val stale = pending(expiresIn = Duration.ofHours(-1))
        // A pending account deactivated (link voided) and reactivated has no link at all.
        val voided = pending()
        ds.connection.use { conn ->
            conn.prepareStatement("UPDATE admin_users SET enrollment_token_hash = NULL, enrollment_expires_at = NULL WHERE id = ?").use {
                it.setObject(1, voided.admin.id)
                it.executeUpdate()
            }
        }
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val body = client.page(token).bodyAsText()
            for (p in listOf(stale, voided)) {
                withClue(p.admin.email) {
                    val row = rowOf(body, p.admin.email)
                    row shouldContain ">Enrollment link expired<"
                    row shouldContain "$PATH/${p.admin.id}/reissue-enrollment"
                }
            }
        }
    }

    "a non-last owner's row has its controls; a deactivated row offers Reactivate only" {
        val (o1, token) = ownerSession()
        val o2 = seed(role = "owner")
        val gone = seed(isActive = false)
        withOnlyOwners(ds, setOf(o1.id, o2.id)) {
            AdminAuthTestSupport.withAdminApp(ds) { client ->
                val body = client.page(token).bodyAsText()
                for (o in listOf(o1, o2)) {
                    withClue(o.email) {
                        val row = rowOf(body, o.email)
                        row shouldContain "$PATH/${o.id}/deactivate"
                        row shouldContain "$PATH/${o.id}/role"
                        row shouldNotContain "Last active owner"
                    }
                }
                val row = rowOf(body, gone.email)
                row shouldContain "$PATH/${gone.id}/reactivate"
                row shouldNotContain "/deactivate"
                row shouldNotContain "/role"
            }
        }
    }

    "viewing writes nothing and leaks no secret" {
        val (owner, token) = ownerSession()
        val waiting = pending()
        val hash = AdminAccountTestSupport.account(ds, waiting.admin.id)!!.enrollmentTokenHash!!
        val before = auditTotal(ds)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val body = client.page(token).bodyAsText()
            body shouldNotContain "\$argon2"
            body shouldNotContain hash
            body shouldNotContain waiting.token
            body shouldContain owner.email
        }
        auditTotal(ds) shouldBe before
    }

    "markup in a display name is escaped" {
        val (_, token) = ownerSession()
        val a = seed()
        ds.connection.use { conn ->
            conn.prepareStatement("UPDATE admin_users SET display_name = '<script>x</script>' WHERE id = ?").use { ps ->
                ps.setObject(1, a.id)
                ps.executeUpdate()
            }
        }
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val body = client.page(token).bodyAsText()
            body shouldContain "&lt;script&gt;x&lt;/script&gt;"
            body shouldNotContain "<script>x</script>"
        }
    }

    "the quota chip counts the owner's account actions; the last owner's row has the note and no controls" {
        val (owner, token) = ownerSession()
        AdminAccountTestSupport.insertAuditRows(ds, owner.id, "admin_account_reactivated", 3)
        withOnlyOwners(ds, setOf(owner.id)) {
            AdminAuthTestSupport.withAdminApp(ds) { client ->
                val body = client.page(token).bodyAsText()
                body shouldContain "<b>3/10</b>"
                val row = rowOf(body, owner.email)
                row shouldContain "Last active owner — cannot be removed"
                row shouldNotContain "/deactivate"
                row shouldNotContain "/role"
            }
        }
    }

    "an HTMX request gets the table fragment alone" {
        val (_, token) = ownerSession()
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val body = client.page(token, htmx = true).bodyAsText()
            body shouldContain "id=\"admin-accounts-table\""
            body shouldNotContain "<nav>"
        }
    }

    // ---- Gates -----------------------------------------------------------------------

    "a missing CSRF token is rejected before the role gate" {
        val mod = seed()
        val token = session(mod.id)
        val target = seed()
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            client.form("$PATH/${target.id}/deactivate", token, csrf = false).status shouldBe HttpStatusCode.Forbidden
        }
        AdminAccountTestSupport.account(ds, target.id)!!.isActive shouldBe true
        AdminAuthTestSupport.latestAuditRows(ds, mod.id).map { it.actionType } shouldBe listOf("admin_csrf_violation")
    }

    "a non-owner write is refused on every POST with no audit row" {
        val admin = seed(role = "admin")
        val token = session(admin.id)
        val target = seed()
        val waiting = pending()
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val posts =
                listOf(
                    PATH to create(uniqueEmail("nope")),
                    "$PATH/${waiting.admin.id}/reissue-enrollment" to emptyList(),
                    "$PATH/${target.id}/deactivate" to emptyList(),
                    "$PATH/${target.id}/reactivate" to emptyList(),
                    "$PATH/${target.id}/role" to listOf("role" to "admin"),
                    "$PATH/${target.id}/reset-sign-in" to emptyList(),
                    "$PATH/${target.id}/revoke-sessions" to emptyList(),
                )
            for ((path, fields) in posts) {
                withClue(path) { client.form(path, token, fields).status shouldBe HttpStatusCode.Forbidden }
            }
        }
        with(AdminAccountTestSupport.account(ds, target.id)!!) {
            role shouldBe "moderator"
            isActive shouldBe true
            totpSecretEncrypted.shouldNotBeNull()
        }
        accountActions(admin.id) shouldBe 0
    }

    "the system actor cannot be targeted" {
        val (owner, token) = ownerSession()
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val res = client.form("$PATH/${SuspensionUnbanWorker.SYSTEM_ACTOR_ID}/reactivate", token)
            res.status shouldBe HttpStatusCode.OK
            res.bodyAsText() shouldContain "No matching admin account"
        }
        AdminAccountTestSupport.account(ds, SuspensionUnbanWorker.SYSTEM_ACTOR_ID)!!.isActive shouldBe false
        accountActions(owner.id) shouldBe 0
    }

    "a malformed id is a 400" {
        val (owner, token) = ownerSession()
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            for (action in listOf("deactivate", "reactivate", "reissue-enrollment", "reset-sign-in", "revoke-sessions")) {
                client.form("$PATH/not-a-uuid/$action", token).status shouldBe HttpStatusCode.BadRequest
            }
            client.form("$PATH/not-a-uuid/role", token, listOf("role" to "admin")).status shouldBe HttpStatusCode.BadRequest
        }
        accountActions(owner.id) shouldBe 0
    }

    // ---- Create ----------------------------------------------------------------------

    "create inserts a pending account, shows the link once and audits it without a secret" {
        val (owner, token) = ownerSession()
        val email = uniqueEmail("New.Mod")
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val res = client.form(PATH, token, create(email), clientIp = "203.0.113.7", userAgent = "account-test/1")
            res.status shouldBe HttpStatusCode.OK
            val body = res.bodyAsText()
            val id = track(email.lowercase())
            val link = ENROLL_LINK.find(body).shouldNotBeNull().groupValues[1]
            // The shared admin timestamp format already ends in " UTC".
            body shouldNotContain "UTC UTC"
            val row = AdminAccountTestSupport.account(ds, id)!!
            row.email shouldBe email.lowercase()
            row.role shouldBe "moderator"
            row.isActive shouldBe true
            row.totpSecretEncrypted.shouldBeNull()
            // D1 placeholder: a well-formed Argon2id hash that no password matches.
            row.passwordHash shouldStartWith "\$argon2id\$"
            PasswordHasher.verify("a long passphrase", row.passwordHash) shouldBe false
            row.enrollmentTokenHash shouldBe HashUtil.sha256Hex(link)
            body shouldContain "http://localhost:80/admin/enroll/$link"
            Duration.between(Instant.now(), row.enrollmentExpiresAt).toMinutes() shouldBeInRange 1435L..1440L

            client.page(token).bodyAsText() shouldNotContain link

            val audit = AdminAccountTestSupport.auditRowsFor(ds, id)
            audit shouldHaveSize 1
            with(audit.single()) {
                adminId shouldBe owner.id
                actionType shouldBe "admin_account_created"
                targetType shouldBe "admin_user"
                afterState!! shouldContain email.lowercase()
                afterState shouldContain "New Mod"
                afterState shouldContain "moderator"
                ip shouldBe "203.0.113.7"
                userAgent shouldBe "account-test/1"
                allColumns shouldNotContain link
                allColumns shouldNotContain row.enrollmentTokenHash!!
                allColumns shouldNotContain row.passwordHash
            }
        }
    }

    "a create without HTMX answers the full page with the link" {
        val (_, token) = ownerSession()
        val email = uniqueEmail("plain")
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val res = client.form(PATH, token, create(email), htmx = false)
            track(email.lowercase())
            res.status shouldBe HttpStatusCode.OK
            val body = res.bodyAsText()
            body shouldContain "<nav>"
            ENROLL_LINK.find(body).shouldNotBeNull()
        }
    }

    "a duplicate email is refused case-insensitively" {
        val (owner, token) = ownerSession()
        val existing = "Oka+${UUID.randomUUID().toString().take(8)}@Example.com"
        AdminAuthTestSupport.seedAdmin(ds, email = existing).also { seeded += it.id }
        val count = AdminAccountTestSupport.adminCount(ds)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            client.form(PATH, token, create(existing.lowercase())).bodyAsText() shouldContain "already in use"
        }
        AdminAccountTestSupport.adminCount(ds) shouldBe count
        accountActions(owner.id) shouldBe 0
    }

    "invalid create input is refused with no write" {
        val (owner, token) = ownerSession()
        val count = AdminAccountTestSupport.adminCount(ds)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val bad =
                listOf(
                    create(uniqueEmail("role"), role = "superuser"),
                    create("no-at-sign.example.com"),
                    create(uniqueEmail("name"), displayName = "x".repeat(101)),
                )
            for (fields in bad) withClue(fields) { client.form(PATH, token, fields).status shouldBe HttpStatusCode.BadRequest }
        }
        AdminAccountTestSupport.adminCount(ds) shouldBe count
        accountActions(owner.id) shouldBe 0
    }

    "the created account cannot sign in before enrollment" {
        val (_, token) = ownerSession()
        val email = uniqueEmail("early")
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            client.form(PATH, token, create(email))
            val id = track(email.lowercase())
            val res =
                client.post("/admin/login") {
                    contentType(ContentType.Application.FormUrlEncoded)
                    setBody(
                        listOf(
                            AdminLoginRoutes.FORM_EMAIL to email.lowercase(),
                            AdminLoginRoutes.FORM_PASSWORD to "any password at all",
                            AdminLoginRoutes.FORM_TOTP to "000000",
                        ).formUrlEncode(),
                    )
                }
            res.status shouldBe HttpStatusCode.OK
            res.bodyAsText() shouldContain AdminLoginRoutes.GENERIC_ERROR_MESSAGE
            AdminAuthTestSupport.countSessions(ds, id) shouldBe 0
        }
    }

    // ---- Re-issue --------------------------------------------------------------------

    "re-issue replaces the link" {
        val (owner, token) = ownerSession()
        val waiting = pending()
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val body = client.form("$PATH/${waiting.admin.id}/reissue-enrollment", token).bodyAsText()
            val fresh = ENROLL_LINK.find(body).shouldNotBeNull().groupValues[1]
            fresh shouldNotBe waiting.token
            body shouldContain AdminAuthTestSupport.OUTCOME_GREEN
            client.get("/admin/enroll/${waiting.token}").status shouldBe HttpStatusCode.NotFound
            client.get("/admin/enroll/$fresh").status shouldBe HttpStatusCode.OK
            val audit = AdminAccountTestSupport.auditRowsFor(ds, waiting.admin.id).single()
            audit.adminId shouldBe owner.id
            audit.actionType shouldBe "admin_account_enrollment_reissued"
            audit.allColumns shouldNotContain fresh
            audit.allColumns shouldNotContain HashUtil.sha256Hex(fresh)
        }
    }

    "re-issue is refused for an enrolled account and for a deactivated one" {
        val (owner, token) = ownerSession()
        val enrolled = seed()
        val gone = seed(isActive = false, enrolled = false)
        val before = AdminAccountTestSupport.account(ds, enrolled.id)!!
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            for (id in listOf(enrolled.id, gone.id)) {
                client.form("$PATH/$id/reissue-enrollment", token).bodyAsText() shouldContain "has not enrolled yet"
                AdminAccountTestSupport.account(ds, id)!!.enrollmentTokenHash.shouldBeNull()
            }
        }
        val after = AdminAccountTestSupport.account(ds, enrolled.id)!!
        after.passwordHash shouldBe before.passwordHash
        after.totpSecretEncrypted shouldBe before.totpSecretEncrypted
        accountActions(owner.id) shouldBe 0
    }

    // ---- Deactivate / reactivate -----------------------------------------------------

    "deactivation kills a live session at once; reactivation keeps it dead but a fresh login works" {
        val (owner, token) = ownerSession()
        val mod = seed()
        val cookie = session(mod.id)
        val count = AdminAccountTestSupport.adminCount(ds)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            client.form("$PATH/${mod.id}/deactivate", token).status shouldBe HttpStatusCode.OK
            AdminAccountTestSupport.revokedAt(ds, cookie).shouldNotBeNull()
            AdminAccountTestSupport.account(ds, mod.id)!!.isActive shouldBe false
            val kicked = client.get("/admin/") { header(HttpHeaders.Cookie, "${AdminAuthProvider.COOKIE_NAME}=$cookie") }
            kicked.status shouldBe HttpStatusCode.Found
            kicked.headers[HttpHeaders.Location] shouldBe "/admin/login"

            client.form("$PATH/${mod.id}/reactivate", token).status shouldBe HttpStatusCode.OK
            AdminAccountTestSupport.account(ds, mod.id)!!.isActive shouldBe true
            client.get("/admin/") { header(HttpHeaders.Cookie, "${AdminAuthProvider.COOKIE_NAME}=$cookie") }.status shouldBe
                HttpStatusCode.Found

            val login = client.signIn(mod)
            login.status shouldBe HttpStatusCode.SeeOther
            login.headers[HttpHeaders.Location] shouldBe "/admin/"
        }
        val audit = AdminAccountTestSupport.auditRowsFor(ds, mod.id)
        audit.map { it.actionType } shouldBe listOf("admin_account_deactivated", "admin_account_reactivated")
        audit.forEach { it.adminId shouldBe owner.id }
        audit[0].beforeState!! shouldContain "\"is_active\": true"
        audit[0].afterState!! shouldContain "\"is_active\": false"
        audit[0].afterState!! shouldContain "\"sessions_revoked\": 1"
        AdminAccountTestSupport.adminCount(ds) shouldBe count
    }

    "signing out everywhere ends every session and changes nothing else" {
        val (owner, token) = ownerSession()
        val mod = seed()
        seedPasskey(ds, mod.id)
        val before = AdminAccountTestSupport.account(ds, mod.id)!!
        val cookies = List(3) { session(mod.id) }
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val res = client.form("$PATH/${mod.id}/revoke-sessions", token)
            res.status shouldBe HttpStatusCode.OK
            res.bodyAsText() shouldContain "Every session of that admin was signed out"
            for (cookie in cookies) {
                val kicked = client.get("/admin/") { header(HttpHeaders.Cookie, "${AdminAuthProvider.COOKIE_NAME}=$cookie") }
                kicked.status shouldBe HttpStatusCode.Found
                kicked.headers[HttpHeaders.Location] shouldBe "/admin/login"
            }
            // A second click finds nothing to revoke.
            client.form("$PATH/${mod.id}/revoke-sessions", token).bodyAsText() shouldContain "no session to sign out"
        }
        with(AdminAccountTestSupport.account(ds, mod.id)!!) {
            isActive shouldBe true
            role shouldBe before.role
            totpSecretEncrypted.shouldNotBeNull().toList() shouldBe before.totpSecretEncrypted.shouldNotBeNull().toList()
        }
        storedPasskeys(ds, mod.id) shouldHaveSize 1
        val audit = AdminAccountTestSupport.auditRowsFor(ds, mod.id).single()
        audit.actionType shouldBe "admin_account_sessions_revoked"
        audit.adminId shouldBe owner.id
        audit.afterState!! shouldContain "\"sessions_revoked\": 3"
    }

    "an admin signed out everywhere can sign in again" {
        val (_, token) = ownerSession()
        val mod = seed()
        session(mod.id)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            client.form("$PATH/${mod.id}/revoke-sessions", token).status shouldBe HttpStatusCode.OK
            client.signIn(mod).headers[HttpHeaders.Location] shouldBe "/admin/"
        }
    }

    "an owner cannot sign themselves out everywhere here" {
        val (owner, token) = ownerSession()
        val other = session(owner.id)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            client.form("$PATH/${owner.id}/revoke-sessions", token).bodyAsText() shouldContain "Account security"
        }
        AdminAccountTestSupport.revokedAt(ds, token).shouldBeNull()
        AdminAccountTestSupport.revokedAt(ds, other).shouldBeNull()
        accountActions(owner.id) shouldBe 0
    }

    "resetting a sign-in ends the old credentials and shows one link" {
        val (owner, token) = ownerSession()
        val mod = seed()
        val device = SoftwarePasskey()
        seedPasskey(ds, mod.id, device)
        seedPasskey(ds, mod.id)
        ds.run("UPDATE admin_users SET webauthn_enrolled = TRUE WHERE id = ?", mod.id)
        val cookies = List(2) { session(mod.id) }
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val body = client.form("$PATH/${mod.id}/reset-sign-in", token).bodyAsText()
            body shouldContain "Sign-in reset"
            val link = ENROLL_LINK.findAll(body).single().groupValues[1]
            rowOf(body.substringAfter("<table"), mod.email) shouldContain ">Pending enrollment<"

            for (cookie in cookies) {
                val kicked = client.get("/admin/") { header(HttpHeaders.Cookie, "${AdminAuthProvider.COOKIE_NAME}=$cookie") }
                kicked.headers[HttpHeaders.Location] shouldBe "/admin/login"
            }
            // The old password gets the answer of a wrong one, not the passkey page.
            val old = client.signIn(mod)
            old.headers.getAll(HttpHeaders.SetCookie).orEmpty().shouldBeEmpty()
            old.bodyAsText() shouldBe client.signIn(mod.copy(password = "wrong")).bodyAsText()

            val audit = AdminAccountTestSupport.auditRowsFor(ds, mod.id).single { it.actionType == "admin_account_sign_in_reset" }
            audit.adminId shouldBe owner.id
            audit.afterState!! shouldContain "\"passkeys_removed\": 2"
            audit.afterState shouldContain "\"sessions_revoked\": 2"
            for (secret in listOf(link, HashUtil.sha256Hex(link))) audit.allColumns shouldNotContain secret
        }
        storedPasskeys(ds, mod.id).shouldBeEmpty()
        enrolled(ds, mod.id) shouldBe false
        with(AdminAccountTestSupport.account(ds, mod.id)!!) {
            isActive shouldBe true
            role shouldBe "moderator"
            totpSecretEncrypted.shouldBeNull()
            PasswordHasher.verify(mod.password, passwordHash) shouldBe false
            Duration.between(Instant.now(), enrollmentExpiresAt).toMinutes() shouldBeInRange 1438L..1440L
        }
    }

    "a reset without HTMX answers the full page with the link" {
        val (_, token) = ownerSession()
        val mod = seed()
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val res = client.form("$PATH/${mod.id}/reset-sign-in", token, htmx = false)
            res.status shouldBe HttpStatusCode.OK
            res.bodyAsText() shouldContain "<nav>"
            ENROLL_LINK.find(res.bodyAsText()).shouldNotBeNull()
        }
    }

    "an owner cannot reset their own sign-in here" {
        val (owner, token) = ownerSession()
        seedPasskey(ds, owner.id)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val body = client.form("$PATH/${owner.id}/reset-sign-in", token).bodyAsText()
            body shouldContain "Account security"
            ENROLL_LINK.find(body).shouldBeNull()
        }
        AdminAccountTestSupport.account(ds, owner.id)!!.totpSecretEncrypted.shouldNotBeNull()
        storedPasskeys(ds, owner.id) shouldHaveSize 1
        AdminAccountTestSupport.revokedAt(ds, token).shouldBeNull()
        accountActions(owner.id) shouldBe 0
    }

    "a reset is refused for a pending, a deactivated and an unknown account" {
        val (owner, token) = ownerSession()
        val waiting = pending()
        val gone = seed(isActive = false)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            for (id in listOf(waiting.admin.id, gone.id, UUID.randomUUID(), SuspensionUnbanWorker.SYSTEM_ACTOR_ID)) {
                withClue(id) {
                    val body = client.form("$PATH/$id/reset-sign-in", token).bodyAsText()
                    body shouldContain "No change made."
                    ENROLL_LINK.find(body).shouldBeNull()
                }
            }
        }
        AdminAccountTestSupport.account(ds, waiting.admin.id)!!.enrollmentTokenHash shouldBe HashUtil.sha256Hex(waiting.token)
        with(AdminAccountTestSupport.account(ds, gone.id)!!) {
            totpSecretEncrypted.shouldNotBeNull()
            enrollmentTokenHash.shouldBeNull()
        }
        accountActions(owner.id) shouldBe 0
    }

    "a reset link that expires unused leaves the account out until a re-issue" {
        val (_, token) = ownerSession()
        val mod = seed()
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val body = client.form("$PATH/${mod.id}/reset-sign-in", token).bodyAsText()
            val link = ENROLL_LINK.find(body).shouldNotBeNull().groupValues[1]
            ds.run("UPDATE admin_users SET enrollment_expires_at = NOW() - INTERVAL '1 minute' WHERE id = ?", mod.id)
            client.get("/admin/enroll/$link").bodyAsText() shouldContain "invalid or has expired"
            client.signIn(mod).headers.getAll(HttpHeaders.SetCookie).orEmpty().shouldBeEmpty()
            val row = rowOf(client.page(token).bodyAsText(), mod.email)
            row shouldContain ">Enrollment link expired<"
            row shouldContain "$PATH/${mod.id}/reissue-enrollment"
            ENROLL_LINK.find(client.form("$PATH/${mod.id}/reissue-enrollment", token).bodyAsText()).shouldNotBeNull()
        }
    }

    "an older owner session can take access away but not give it" {
        val owner = seed(role = "owner")
        val old = AdminAuthTestSupport.seedSession(ds, owner.id, createdAt = Instant.now().minus(16, ChronoUnit.MINUTES))
        val a = seed()
        val b = seed()
        val cookie = session(b.id)
        val gone = seed(isActive = false)
        val waiting = pending()
        val email = uniqueEmail("stale")
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val giving =
                listOf(
                    PATH to create(email),
                    "$PATH/${waiting.admin.id}/reissue-enrollment" to emptyList(),
                    "$PATH/${gone.id}/reactivate" to emptyList(),
                    "$PATH/${a.id}/role" to listOf("role" to "owner"),
                    "$PATH/${a.id}/reset-sign-in" to emptyList(),
                )
            for ((path, fields) in giving) {
                withClue(path) {
                    val body = client.form(path, old, fields).bodyAsText()
                    body shouldContain "Sign out and sign in again to give an admin access"
                    ENROLL_LINK.find(body).shouldBeNull()
                }
            }
            accountActions(owner.id) shouldBe 0
            AdminAccountTestSupport.idByEmail(ds, email.lowercase()).shouldBeNull()
            AdminAccountTestSupport.account(ds, waiting.admin.id)!!.enrollmentTokenHash shouldBe HashUtil.sha256Hex(waiting.token)
            AdminAccountTestSupport.account(ds, gone.id)!!.isActive shouldBe false
            with(AdminAccountTestSupport.account(ds, a.id)!!) {
                role shouldBe "moderator"
                totpSecretEncrypted.shouldNotBeNull()
            }

            client.form("$PATH/${b.id}/revoke-sessions", old).bodyAsText() shouldContain "was signed out"
            client.form("$PATH/${a.id}/deactivate", old).status shouldBe HttpStatusCode.OK
        }
        AdminAccountTestSupport.revokedAt(ds, cookie).shouldNotBeNull()
        AdminAccountTestSupport.account(ds, a.id)!!.isActive shouldBe false
        accountActions(owner.id) shouldBe 2
    }

    "deactivation voids a pending enrollment link" {
        val (_, token) = ownerSession()
        val waiting = pending()
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            client.form("$PATH/${waiting.admin.id}/deactivate", token).status shouldBe HttpStatusCode.OK
            client.get("/admin/enroll/${waiting.token}").status shouldBe HttpStatusCode.NotFound
        }
        val row = AdminAccountTestSupport.account(ds, waiting.admin.id)!!
        row.enrollmentTokenHash.shouldBeNull()
        row.enrollmentExpiresAt.shouldBeNull()
    }

    "deactivating an inactive account or reactivating an active one is a no-op" {
        val (owner, token) = ownerSession()
        val gone = seed(isActive = false)
        val live = seed()
        val cookie = session(live.id)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            client.form("$PATH/${gone.id}/deactivate", token).bodyAsText() shouldContain "already deactivated"
            client.form("$PATH/${live.id}/reactivate", token).bodyAsText() shouldContain "already active"
        }
        AdminAccountTestSupport.revokedAt(ds, cookie).shouldBeNull()
        accountActions(owner.id) shouldBe 0
    }

    "a non-HTMX deactivation of another account redirects 303 to the list" {
        val (_, token) = ownerSession()
        val mod = seed()
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val res = client.form("$PATH/${mod.id}/deactivate", token, htmx = false)
            res.status shouldBe HttpStatusCode.SeeOther
            res.headers[HttpHeaders.Location] shouldBe PATH
        }
    }

    // ---- Role change -----------------------------------------------------------------

    "promotion revokes the target's sessions and records the change" {
        val (owner, token) = ownerSession()
        val mod = seed()
        val cookie = session(mod.id)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            client.form("$PATH/${mod.id}/role", token, listOf("role" to "admin")).status shouldBe HttpStatusCode.OK
        }
        AdminAccountTestSupport.account(ds, mod.id)!!.role shouldBe "admin"
        AdminAccountTestSupport.revokedAt(ds, cookie).shouldNotBeNull()
        val audit = AdminAccountTestSupport.auditRowsFor(ds, mod.id).single()
        audit.adminId shouldBe owner.id
        audit.actionType shouldBe "admin_account_role_changed"
        audit.beforeState!! shouldContain "\"role\": \"moderator\""
        audit.afterState!! shouldContain "\"role\": \"admin\""
        audit.afterState shouldContain "\"sessions_revoked\": 1"
    }

    "the same role is a no-op and an invalid role is a 400" {
        val (owner, token) = ownerSession()
        val mod = seed()
        val cookie = session(mod.id)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            client.form("$PATH/${mod.id}/role", token, listOf("role" to "moderator")).bodyAsText() shouldContain "already has this role"
            client.form("$PATH/${mod.id}/role", token, listOf("role" to "superuser")).status shouldBe HttpStatusCode.BadRequest
        }
        AdminAccountTestSupport.revokedAt(ds, cookie).shouldBeNull()
        AdminAccountTestSupport.account(ds, mod.id)!!.role shouldBe "moderator"
        accountActions(owner.id) shouldBe 0
    }

    "a deactivated account's role can change" {
        val (_, token) = ownerSession()
        val gone = seed(isActive = false)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            client.form("$PATH/${gone.id}/role", token, listOf("role" to "read_only")).status shouldBe HttpStatusCode.OK
        }
        val row = AdminAccountTestSupport.account(ds, gone.id)!!
        row.role shouldBe "read_only"
        row.isActive shouldBe false
        AdminAccountTestSupport.auditRowsFor(ds, gone.id).map { it.actionType } shouldBe listOf("admin_account_role_changed")
    }

    // ---- Last owner ------------------------------------------------------------------

    "the last owner can neither deactivate nor demote themselves" {
        val (owner, token) = ownerSession()
        withOnlyOwners(ds, setOf(owner.id)) {
            AdminAuthTestSupport.withAdminApp(ds) { client ->
                val refused = client.form("$PATH/${owner.id}/deactivate", token).bodyAsText()
                refused shouldContain "last active owner"
                // A refusal is not a success: it renders in the neutral outcome style.
                refused shouldContain AdminAuthTestSupport.OUTCOME_NEUTRAL
                client.form("$PATH/${owner.id}/role", token, listOf("role" to "admin")).bodyAsText() shouldContain "last active owner"
            }
        }
        val row = AdminAccountTestSupport.account(ds, owner.id)!!
        row.isActive shouldBe true
        row.role shouldBe "owner"
        AdminAccountTestSupport.revokedAt(ds, token).shouldBeNull()
        accountActions(owner.id) shouldBe 0
    }

    "with two owners one may step down, and the HTMX response ends their session" {
        val (o1, token) = ownerSession()
        val o2 = seed(role = "owner")
        withOnlyOwners(ds, setOf(o1.id, o2.id)) {
            AdminAuthTestSupport.withAdminApp(ds) { client ->
                val res = client.form("$PATH/${o1.id}/role", token, listOf("role" to "moderator"))
                res.status shouldBe HttpStatusCode.OK
                res.headers[AdminLoginRoutes.HX_REDIRECT_HEADER] shouldBe "/admin/login"
                res.clearsSessionCookie() shouldBe true
            }
        }
        AdminAccountTestSupport.account(ds, o1.id)!!.role shouldBe "moderator"
        AdminAccountTestSupport.revokedAt(ds, token).shouldNotBeNull()
    }

    "self-deactivation without HTMX redirects 303 to login and clears the cookie" {
        val (o1, token) = ownerSession()
        val o2 = seed(role = "owner")
        withOnlyOwners(ds, setOf(o1.id, o2.id)) {
            AdminAuthTestSupport.withAdminApp(ds) { client ->
                val res = client.form("$PATH/${o1.id}/deactivate", token, htmx = false)
                res.status shouldBe HttpStatusCode.SeeOther
                res.headers[HttpHeaders.Location] shouldBe "/admin/login"
                res.clearsSessionCookie() shouldBe true
            }
        }
        AdminAccountTestSupport.account(ds, o1.id)!!.isActive shouldBe false
    }

    "a deactivated owner and a pending owner do not count" {
        val (o1, token) = ownerSession()
        val deactivatedOwner = seed(role = "owner", isActive = false)
        val pendingOwner = pending(role = "owner")
        withOnlyOwners(ds, setOf(o1.id)) {
            AdminAuthTestSupport.withAdminApp(ds) { client ->
                client.form("$PATH/${o1.id}/deactivate", token).bodyAsText() shouldContain "last active owner"
                client.form("$PATH/${o1.id}/role", token, listOf("role" to "admin")).bodyAsText() shouldContain "last active owner"
            }
        }
        AdminAccountTestSupport.account(ds, o1.id)!!.let {
            it.isActive shouldBe true
            it.role shouldBe "owner"
        }
        AdminAccountTestSupport.account(ds, deactivatedOwner.id)!!.isActive shouldBe false
        AdminAccountTestSupport.account(ds, pendingOwner.admin.id)!!.isActive shouldBe true
    }

    // ---- Quota -----------------------------------------------------------------------

    "the eleventh account action in an hour is refused, whichever action it is" {
        val (owner, token) = ownerSession()
        val mod = seed()
        val gone = seed(isActive = false)
        val waiting = pending()
        val email = uniqueEmail("over.quota")
        session(mod.id)
        AdminAccountTestSupport.insertAuditRows(ds, owner.id, "admin_account_deactivated", 8)
        AdminAccountTestSupport.insertAuditRows(ds, owner.id, "admin_account_sign_in_reset", 2)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            listOf(
                client.form(PATH, token, create(email)),
                client.form("$PATH/${waiting.admin.id}/reissue-enrollment", token),
                client.form("$PATH/${mod.id}/deactivate", token),
                client.form("$PATH/${gone.id}/reactivate", token),
                client.form("$PATH/${mod.id}/role", token, listOf("role" to "read_only")),
                client.form("$PATH/${mod.id}/reset-sign-in", token),
                client.form("$PATH/${mod.id}/revoke-sessions", token),
            ).forEachIndexed { i, res -> withClue("action $i") { res.bodyAsText() shouldContain "quota used up" } }
        }
        AdminAccountTestSupport.idByEmail(ds, email.lowercase()).shouldBeNull()
        AdminAccountTestSupport.account(ds, waiting.admin.id)!!.enrollmentTokenHash shouldBe HashUtil.sha256Hex(waiting.token)
        with(AdminAccountTestSupport.account(ds, mod.id)!!) {
            isActive shouldBe true
            role shouldBe "moderator"
            totpSecretEncrypted.shouldNotBeNull()
        }
        AdminAccountTestSupport.account(ds, gone.id)!!.isActive shouldBe false
        accountActions(owner.id) shouldBe 10
    }

    "the tenth account action in an hour applies and fills the quota chip" {
        val (owner, token) = ownerSession()
        val mod = seed()
        AdminAccountTestSupport.insertAuditRows(ds, owner.id, "admin_account_role_changed", 9)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            client.form("$PATH/${mod.id}/deactivate", token).status shouldBe HttpStatusCode.OK
            client.page(token).bodyAsText() shouldContain "<b>10/10</b>"
        }
        AdminAccountTestSupport.account(ds, mod.id)!!.isActive shouldBe false
    }

    "enrollments and actions older than an hour do not count toward the cap" {
        val (owner, token) = ownerSession()
        val mod = seed()
        AdminAccountTestSupport.insertAuditRows(ds, owner.id, "admin_account_enrolled", 10)
        AdminAccountTestSupport.insertAuditRows(ds, owner.id, "admin_account_deactivated", 10, ageMinutes = 61)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            client.form("$PATH/${mod.id}/deactivate", token).bodyAsText() shouldNotContain "quota used up"
        }
        AdminAccountTestSupport.account(ds, mod.id)!!.isActive shouldBe false
    }

    "the destructive-action budget is independent" {
        val (owner, token) = ownerSession()
        val mod = seed()
        AdminAccountTestSupport.insertAuditRows(ds, owner.id, "user_suspended", 20)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            client.form("$PATH/${mod.id}/role", token, listOf("role" to "read_only")).status shouldBe HttpStatusCode.OK
        }
        AdminAccountTestSupport.account(ds, mod.id)!!.role shouldBe "read_only"
    }

    "the enrollment link is https on a public host" {
        val (_, token) = ownerSession()
        val email = uniqueEmail("public.host")
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val body = client.form(PATH, token, create(email), host = "admin-staging.nearyou.id").bodyAsText()
            track(email.lowercase())
            val link = ENROLL_LINK.find(body).shouldNotBeNull().groupValues[1]
            body shouldContain "https://admin-staging.nearyou.id/admin/enroll/$link"
        }
    }

    // ---- Environments ----------------------------------------------------------------

    "an owner with a passkey manages accounts in production as anywhere else" {
        val (owner, token) = ownerSession()
        seedPasskey(ds, owner.id)
        val waiting = pending()
        val a = seed()
        val b = seed()
        val email = uniqueEmail("prod")
        AdminAuthTestSupport.withAdminApp(ds, environmentName = "production", webauthnOrigin = "https://api.nearyou.id") { client ->
            client.page(token).bodyAsText() shouldContain "name=\"display_name\""
            ENROLL_LINK.find(client.form(PATH, token, create(email)).bodyAsText()).shouldNotBeNull()
            track(email.lowercase())
            ENROLL_LINK.find(client.form("$PATH/${waiting.admin.id}/reissue-enrollment", token).bodyAsText()).shouldNotBeNull()
            client.form("$PATH/${a.id}/deactivate", token).status shouldBe HttpStatusCode.OK
            client.form("$PATH/${b.id}/role", token, listOf("role" to "admin")).status shouldBe HttpStatusCode.OK
        }
        AdminAccountTestSupport.account(ds, a.id)!!.isActive shouldBe false
        AdminAccountTestSupport.account(ds, b.id)!!.role shouldBe "admin"
    }

    "staging allows create" {
        val (_, token) = ownerSession()
        val email = uniqueEmail("stg")
        AdminAuthTestSupport.withAdminApp(ds, environmentName = "staging") { client ->
            val body = client.form(PATH, token, create(email)).bodyAsText()
            track(email.lowercase())
            ENROLL_LINK.find(body).shouldNotBeNull()
        }
    }
})

private const val PATH = "/admin/admin-accounts"
private const val SYSTEM_EMAIL = "system@system.nearyou.invalid"

/** The `<tr>` holding [email]. */
private fun rowOf(
    body: String,
    email: String,
): String {
    val at = body.indexOf(email)
    check(at >= 0) { "no row for $email" }
    return body.substring(body.lastIndexOf("<tr>", at), body.indexOf("</tr>", at))
}

private fun HttpResponse.clearsSessionCookie(): Boolean =
    headers.getAll(HttpHeaders.SetCookie).orEmpty().any {
        it.startsWith("${AdminAuthProvider.COOKIE_NAME}=") && ("Max-Age=0" in it || "Expires=" in it)
    }

private fun auditTotal(ds: javax.sql.DataSource): Int =
    ds.connection.use { conn ->
        conn.createStatement().use { st ->
            st.executeQuery("SELECT COUNT(*) FROM admin_actions_log").use { rs ->
                rs.next()
                rs.getInt(1)
            }
        }
    }
