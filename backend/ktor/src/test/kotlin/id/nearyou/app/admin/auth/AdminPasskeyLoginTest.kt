package id.nearyou.app.admin.auth

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.account.awaitWaiterOn
import id.nearyou.app.account.backendPid
import id.nearyou.app.account.inBackground
import id.nearyou.app.account.otherSession
import id.nearyou.app.admin.accountsecurity.AccountSecurityRepository
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.Pending
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.challenges
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.id64
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.passkey
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.password
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.pendingIn
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.register
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.run
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.seedPasskey
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.single
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.storedPasskeys
import id.nearyou.app.admin.accountsecurity.Ceremony
import id.nearyou.app.admin.accountsecurity.PasskeyCeremonies
import id.nearyou.app.admin.accountsecurity.RelyingParty
import id.nearyou.app.admin.accountsecurity.SignInOutcome
import id.nearyou.app.admin.accountsecurity.SoftwarePasskey
import id.nearyou.app.admin.accountsecurity.SoftwarePasskey.Companion.b64
import id.nearyou.app.admin.adminaccounts.Actor
import id.nearyou.app.admin.adminaccounts.AdminAccountRepository
import id.nearyou.app.admin.adminaccounts.EnrollmentTokens
import id.nearyou.app.admin.adminaccounts.MutationOutcome
import id.nearyou.app.admin.auth.AdminAuditLogger.LoginFailureReason
import id.nearyou.app.admin.auth.AdminLoginThrottleTest.Companion.emailKey
import id.nearyou.app.admin.auth.AdminLoginThrottleTest.Companion.exhaust
import id.nearyou.app.admin.auth.AdminLoginThrottleTest.Companion.ipKey
import id.nearyou.app.admin.auth.AdminLoginThrottleTest.Companion.lockoutKey
import id.nearyou.app.admin.ratelimit.AdminAccountActionRateLimiter
import id.nearyou.app.core.domain.ratelimit.InMemoryRateLimiter
import id.nearyou.app.core.domain.ratelimit.RateLimiter
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import java.sql.Connection
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import kotlin.reflect.KClass

/**
 * `admin-login` "The passkey step completes the sign-in" and the passkey scenarios of the
 * password step, its audit rows and its throttle. [SoftwarePasskey] is the device. The
 * races run on [AccountSecurityRepository] directly. DB-backed.
 */
@Tags("database")
class AdminPasskeyLoginTest : StringSpec({

    val ds: HikariDataSource = AdminAuthTestSupport.hikari()
    afterSpec { ds.close() }

    val seeded = mutableListOf<UUID>()
    afterEach {
        seeded.forEach { AdminAuthTestSupport.cleanupAdmin(ds, it) }
        seeded.clear()
    }

    fun admin(isActive: Boolean = true): AdminAuthTestSupport.SeededAdmin =
        AdminAuthTestSupport.seedAdmin(ds, isActive = isActive).also { seeded += it.id }

    /** An admin who signs in with [passkey]. */
    fun passkeyAdmin(
        passkey: SoftwarePasskey,
        signCount: Long = 0,
    ): AdminAuthTestSupport.SeededAdmin = admin().also { seedPasskey(ds, it.id, passkey, signCount) }

    val accounts = AdminAccountRepository(ds, AdminAuditLogger(ds), AdminAccountActionRateLimiter(ds))

    /** A fresh owner acting on another account. */
    fun owner(): Actor {
        val id = AdminAuthTestSupport.seedAdmin(ds, role = "owner").id.also { seeded += it }
        val session = AdminAuthTestSupport.sessionByTokenHash(ds, AdminAuthTestSupport.seedSession(ds, id))!!.id
        return Actor(id, session, IP, AGENT)
    }

    /** The correct password, and the challenge its response carries. */
    suspend fun HttpClient.begin(admin: AdminAuthTestSupport.SeededAdmin): Pending = pendingIn(password(admin).bodyAsText())

    fun sessions(admin: AdminAuthTestSupport.SeededAdmin): Int = AdminAuthTestSupport.countSessions(ds, admin.id)

    fun audit(admin: AdminAuthTestSupport.SeededAdmin) = AdminAuthTestSupport.latestAuditRows(ds, admin.id)

    /** The fixed answer of every refused passkey step. */
    suspend fun HttpResponse.shouldBeRefused() {
        status shouldBe HttpStatusCode.OK
        bodyAsText() shouldContain AdminLoginRoutes.PASSKEY_ERROR_MESSAGE
        sessionCookie().shouldBeNull()
    }

    suspend fun HttpResponse.snapshot() = Triple(status, headers.entries().associate { it.key to it.value }, bodyAsText())

    // ---- The two steps -------------------------------------------------------

    "a registered passkey signs its admin in after the password, as a browser form and as HTMX" {
        val admin = admin()
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val device = client.register(AdminAuthTestSupport.seedSession(ds, admin.id))

            val first = client.begin(admin)
            val form = client.passkey(first.challengeId, device.assertionJson(first.challenge, counter = 1))
            form.status shouldBe HttpStatusCode.SeeOther
            form.headers[HttpHeaders.Location] shouldBe "/admin/"
            val session = AdminAuthTestSupport.sessionByTokenHash(ds, form.sessionCookie().shouldNotBeNull()).shouldNotBeNull()
            session.adminId shouldBe admin.id
            storedPasskeys(ds, admin.id).single().signCount shouldBe 1L
            ds.single<Boolean>("SELECT last_used_at IS NOT NULL FROM admin_webauthn_credentials WHERE admin_id = ?", admin.id) shouldBe true

            val second = client.begin(admin)
            val htmx = client.passkey(second.challengeId, device.assertionJson(second.challenge, counter = 2), htmx = true)
            htmx.status shouldBe HttpStatusCode.OK
            htmx.headers["HX-Redirect"] shouldBe "/admin/"
            htmx.sessionCookie().shouldNotBeNull()
        }
        // The registering session and the two sign-ins; no CSRF token was sent, and none was asked for.
        sessions(admin) shouldBe 3
        audit(admin).none { it.actionType == "admin_csrf_violation" } shouldBe true
    }

    "password and TOTP lead a passkey account to the passkey page, with only its own credentials" {
        val a = admin()
        val b = admin()
        val (a1, a2, b1) = List(3) { SoftwarePasskey() }
        seedPasskey(ds, a.id, a1)
        seedPasskey(ds, a.id, a2)
        seedPasskey(ds, b.id, b1)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val res = client.password(a, totp = AdminAuthTestSupport.currentTotpCode(a.totpSecret!!))
            res.status shouldBe HttpStatusCode.OK
            res.sessionCookie().shouldBeNull()
            val body = res.bodyAsText()
            body shouldContain "action=\"/admin/login/passkey\""
            Regex("/admin/static/[^\"]*").findAll(body).map { it.value }.toSet() shouldBe AdminAuthTestSupport.ASSET_URLS.values.toSet()
            // The button and its status line, and the admin.js hooks that drive both passkey pages.
            body shouldContain "data-passkey=\"get\""
            body shouldContain "data-passkey-status"
            val js = client.get("/admin/static/admin.js").bodyAsText()
            js shouldContain "closest('[data-passkey]')"
            js shouldContain "dataset.passkey === 'create'"
            js shouldContain "querySelector('[data-passkey-status]')"
            AdminAuthTestSupport.INLINE_SCRIPT_TAG.containsMatchIn(body) shouldBe false
            body shouldNotContain " style="
            val options = pendingIn(body).options
            options["rpId"]!!.jsonPrimitive.content shouldBe SoftwarePasskey.RP_ID
            options["userVerification"]!!.jsonPrimitive.content shouldBe "required"
            options["allowCredentials"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content } shouldContainExactlyInAnyOrder
                listOf(a1.id64, a2.id64)
        }
        sessions(a) shouldBe 0
        ds.single<Long>(
            "SELECT count(*) FROM admin_webauthn_challenges WHERE admin_id = ? AND ceremony = 'authentication' AND consumed_at IS NULL",
            a.id,
        ) shouldBe 1L
        val row = audit(a).single()
        row.actionType shouldBe "admin_login_passkey_pending"
        row.ip shouldBe IP
        row.userAgent shouldBe AGENT
    }

    "an empty TOTP code fails for an account without a passkey" {
        val admin = admin()
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            client.password(admin).bodyAsText() shouldContain AdminLoginRoutes.GENERIC_ERROR_MESSAGE
        }
        sessions(admin) shouldBe 0
        challenges(ds, admin.id) shouldBe 0L
    }

    "a wrong password does not reveal that an account has a passkey" {
        val accounts = listOf(admin(), passkeyAdmin(SoftwarePasskey()))
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val answers =
                accounts.flatMap { account ->
                    listOf("", "123456").map { client.password(account, password = "wrong", totp = it).snapshot() }
                }
            answers.distinct() shouldHaveSize 1
            answers.first().third shouldContain AdminLoginRoutes.GENERIC_ERROR_MESSAGE
        }
    }

    // ---- What the passkey step refuses ---------------------------------------

    "another admin's passkey is refused" {
        val device = SoftwarePasskey()
        val a = passkeyAdmin(SoftwarePasskey())
        val b = passkeyAdmin(device)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val pending = client.begin(a)
            client.passkey(pending.challengeId, device.assertionJson(pending.challenge)).shouldBeRefused()
        }
        sessions(a) shouldBe 0
        sessions(b) shouldBe 0
    }

    "a phished or altered response is refused" {
        val device = SoftwarePasskey()
        val admin = passkeyAdmin(device)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val good = client.begin(admin)
            client.passkey(good.challengeId, device.assertionJson(good.challenge, counter = 1)).status shouldBe HttpStatusCode.SeeOther
            val altered =
                mapOf<String, (ByteArray) -> String>(
                    "another origin" to { device.assertionJson(it, origin = "https://evil.example", counter = 2) },
                    "another RP ID" to { device.assertionJson(it, rpId = "evil.example", counter = 2) },
                    "another challenge" to { device.assertionJson(ByteArray(32), counter = 2) },
                    "a broken signature" to { device.assertionJson(it, breakSignature = true, counter = 2) },
                    "no user verification" to { device.assertionJson(it, userVerified = false, counter = 2) },
                )
            for ((clue, respond) in altered) {
                val pending = client.begin(admin)
                withClue(clue) {
                    client.passkey(pending.challengeId, respond(pending.challenge)).shouldBeRefused()
                    // The failed attempt used the challenge up: the genuine response comes too late.
                    client.passkey(pending.challengeId, device.assertionJson(pending.challenge, counter = 2)).shouldBeRefused()
                }
            }
        }
        sessions(admin) shouldBe 1
    }

    "a challenge issued for a registration does not sign in" {
        val device = SoftwarePasskey()
        val admin = passkeyAdmin(device)
        val challenge = PasskeyCeremonies.newChallenge()
        val id = AccountSecurityRepository(ds, AdminAuditLogger(ds)).issueChallenge(admin.id, Ceremony.REGISTRATION, challenge)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            client.passkey(id.toString(), device.assertionJson(challenge)).shouldBeRefused()
        }
        sessions(admin) shouldBe 0
    }

    "a user handle must name the admin when there is one" {
        val device = SoftwarePasskey()
        val admin = passkeyAdmin(device)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            suspend fun signIn(
                counter: Int,
                handle: ByteArray?,
            ): HttpResponse {
                val pending = client.begin(admin)
                return client.passkey(pending.challengeId, device.assertionJson(pending.challenge, counter = counter, userHandle = handle))
            }
            signIn(1, AesGcmCipher.adminUuidAsBytes(UUID.randomUUID())).shouldBeRefused()
            signIn(2, handle = null).status shouldBe HttpStatusCode.SeeOther
            signIn(3, AesGcmCipher.adminUuidAsBytes(admin.id)).status shouldBe HttpStatusCode.SeeOther
        }
    }

    "a counter that does not increase is refused and warns; a passkey that never counts signs in" {
        val device = SoftwarePasskey()
        val admin = passkeyAdmin(device, signCount = 10)
        val synced = SoftwarePasskey()
        val syncedAdmin = passkeyAdmin(synced)
        val warnings =
            captured(PasskeyCeremonies::class, Level.WARN) {
                AdminAuthTestSupport.withAdminApp(ds) { client ->
                    for (counter in listOf(10, 9, 0)) {
                        val pending = client.begin(admin)
                        val res = client.passkey(pending.challengeId, device.assertionJson(pending.challenge, counter = counter))
                        withClue("counter $counter") { res.shouldBeRefused() }
                    }
                    repeat(2) {
                        val pending = client.begin(syncedAdmin)
                        client.passkey(pending.challengeId, synced.assertionJson(pending.challenge, synced = true, counter = 0))
                            .status shouldBe HttpStatusCode.SeeOther
                    }
                }
            }
        warnings shouldContainExactly List(3) { "event=admin_passkey_counter_regression admin_id=${admin.id}" }
        sessions(admin) shouldBe 0
        storedPasskeys(ds, admin.id).single().signCount shouldBe 10L
    }

    "an admin deactivated, or a passkey removed, after the passkey page is refused" {
        val device = SoftwarePasskey()
        val gone = passkeyAdmin(device)
        val otherDevice = SoftwarePasskey()
        val stripped = passkeyAdmin(otherDevice)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val first = client.begin(gone)
            ds.run("UPDATE admin_users SET is_active = FALSE WHERE id = ?", gone.id)
            client.passkey(first.challengeId, device.assertionJson(first.challenge)).shouldBeRefused()

            val second = client.begin(stripped)
            ds.run("DELETE FROM admin_webauthn_credentials WHERE admin_id = ?", stripped.id)
            client.passkey(second.challengeId, otherDevice.assertionJson(second.challenge)).shouldBeRefused()
        }
        audit(gone).first().reason shouldBe "inactive_admin"
        audit(stripped).first().reason shouldBe "passkey_failed"
        sessions(gone) + sessions(stripped) shouldBe 0
    }

    "an owner's reset after the passkey page stops the sign-in" {
        val device = SoftwarePasskey()
        val admin = passkeyAdmin(device)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val pending = client.begin(admin)
            val reset = accounts.resetSignIn(admin.id, "placeholder", EnrollmentTokens.mint().hash, owner())
            reset.shouldBeInstanceOf<MutationOutcome.Applied>()
            client.passkey(pending.challengeId, device.assertionJson(pending.challenge)).shouldBeRefused()
        }
        sessions(admin) shouldBe 0
    }

    "every refused passkey step looks the same, and a challenge nobody owns is only logged" {
        val device = SoftwarePasskey()
        val admin = passkeyAdmin(device, signCount = 10)
        val removed = SoftwarePasskey()
        val stripped = passkeyAdmin(removed)
        val off = SoftwarePasskey()
        val gone = passkeyAdmin(off)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val used = client.begin(admin)
            client.passkey(used.challengeId, device.assertionJson(used.challenge, counter = 11)).status shouldBe HttpStatusCode.SeeOther
            val expired = client.begin(admin)
            ds.run(
                "UPDATE admin_webauthn_challenges SET expires_at = NOW() - INTERVAL '1 second' WHERE id = ?",
                UUID.fromString(expired.challengeId),
            )
            val unowned = listOf(UUID.randomUUID().toString(), "not-a-uuid", used.challengeId, expired.challengeId)
            val rowsBefore = audit(admin).size
            val answers = mutableListOf<Triple<HttpStatusCode, Map<String, List<String>>, String>>()
            val lines =
                captured(AdminAuditLogger::class, Level.INFO) {
                    for (id in unowned) {
                        answers += client.passkey(id, device.assertionJson(used.challenge, counter = 12)).snapshot()
                    }
                }
            lines shouldContainExactly
                List(unowned.size) { "event=admin_login_passkey_challenge_invalid ip=\"$IP\" user_agent=\"$AGENT\"" }
            audit(admin) shouldHaveSize rowsBefore

            val invalid = client.begin(admin)
            answers += client.passkey(invalid.challengeId, device.assertionJson(ByteArray(32), counter = 12)).snapshot()
            val regressed = client.begin(admin)
            answers += client.passkey(regressed.challengeId, device.assertionJson(regressed.challenge, counter = 3)).snapshot()
            answers += client.passkey(client.begin(admin).challengeId, "not json").snapshot()
            val late = client.begin(stripped)
            ds.run("DELETE FROM admin_webauthn_credentials WHERE admin_id = ?", stripped.id)
            answers += client.passkey(late.challengeId, removed.assertionJson(late.challenge)).snapshot()
            val inactive = client.begin(gone)
            ds.run("UPDATE admin_users SET is_active = FALSE WHERE id = ?", gone.id)
            answers += client.passkey(inactive.challengeId, off.assertionJson(inactive.challenge)).snapshot()

            answers shouldHaveSize 9
            answers.distinct() shouldHaveSize 1
            answers.first().third shouldContain AdminLoginRoutes.PASSKEY_ERROR_MESSAGE
        }
    }

    "another site can post neither step" {
        val device = SoftwarePasskey()
        val admin = passkeyAdmin(device)
        val limiter = InMemoryRateLimiter()
        AdminAuthTestSupport.withAdminApp(ds, loginRateLimiter = limiter) { client ->
            val pending = client.begin(admin)
            val assertion = device.assertionJson(pending.challenge)
            for (site in listOf("cross-site", "same-site")) {
                withClue(site) {
                    client.password(admin, fetchSite = site).status shouldBe HttpStatusCode.Forbidden
                    client.passkey(pending.challengeId, assertion, fetchSite = site).status shouldBe HttpStatusCode.Forbidden
                }
            }
            challenges(ds, admin.id) shouldBe 1L
            sessions(admin) shouldBe 0
            // Only the first password step took a slot.
            limiter.used(ipKey(IP), AdminLoginRoutes.IP_CAP) shouldBe 1
            client.passkey(pending.challengeId, assertion, fetchSite = "same-origin").status shouldBe HttpStatusCode.SeeOther
            pendingIn(client.password(admin, fetchSite = "same-origin").bodyAsText())
        }
        sessions(admin) shouldBe 1
    }

    // ---- Audit ---------------------------------------------------------------

    "the success row names the second factor" {
        val device = SoftwarePasskey()
        val withPasskey = passkeyAdmin(device)
        val withTotp = admin()
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val code = AdminAuthTestSupport.currentTotpCode(withTotp.totpSecret!!)
            client.password(withTotp, totp = code).status shouldBe HttpStatusCode.SeeOther
            val pending = client.begin(withPasskey)
            client.passkey(pending.challengeId, device.assertionJson(pending.challenge)).status shouldBe HttpStatusCode.SeeOther
        }
        for ((admin, method) in listOf(withTotp to "totp", withPasskey to "passkey")) {
            val row = audit(admin).single { it.actionType == "admin_login_success" }
            row.afterState.shouldNotBeNull() shouldContain "\"method\": \"$method\""
        }
    }

    "a failed passkey step is audited without the challenge or the response" {
        val device = SoftwarePasskey()
        val admin = passkeyAdmin(device)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val pending = client.begin(admin)
            client.passkey(pending.challengeId, device.assertionJson(pending.challenge, breakSignature = true)).shouldBeRefused()
            val row = audit(admin).single { it.actionType == "admin_login_failure" }
            row.reason shouldBe "passkey_failed"
            for (secret in listOf(pending.challengeId, pending.challenge.b64(), device.id64)) row.toString() shouldNotContain secret
        }
    }

    "without a usable origin a passkey account cannot sign in, and looks like a wrong password" {
        val admin = passkeyAdmin(SoftwarePasskey())
        val startup =
            captured(RelyingParty::class, Level.ERROR) {
                AdminAuthTestSupport.withAdminApp(ds, environmentName = "production") { client ->
                    val totp = AdminAuthTestSupport.currentTotpCode(admin.totpSecret!!)
                    val right = client.password(admin, totp = totp).snapshot()
                    right shouldBe client.password(admin, password = "wrong", totp = totp).snapshot()
                }
            }
        startup.single() shouldContain "ADMIN_WEBAUTHN_ORIGIN"
        audit(admin).map { it.reason } shouldContainExactlyInAnyOrder listOf("passkey_unavailable", "password_mismatch")
        sessions(admin) shouldBe 0
        challenges(ds, admin.id) shouldBe 0L
    }

    // ---- Throttle ------------------------------------------------------------

    "a completed passkey sign-in costs one IP slot and no email slot" {
        val device = SoftwarePasskey()
        val admin = passkeyAdmin(device)
        val limiter = InMemoryRateLimiter()
        AdminAuthTestSupport.withAdminApp(ds, loginRateLimiter = limiter) { client ->
            val pending = client.begin(admin)
            client.passkey(pending.challengeId, device.assertionJson(pending.challenge)).status shouldBe HttpStatusCode.SeeOther
        }
        limiter.used(ipKey(IP), AdminLoginRoutes.IP_CAP) shouldBe 1
        limiter.used(emailKey(admin.email), AdminLoginRoutes.EMAIL_CAP) shouldBe 0
        limiter.used(lockoutKey(admin.email), AdminLoginRoutes.LOCKOUT_CAP) shouldBe 0
    }

    "a failed passkey step keeps every slot" {
        val device = SoftwarePasskey()
        val admin = passkeyAdmin(device)
        val limiter = InMemoryRateLimiter()
        AdminAuthTestSupport.withAdminApp(ds, loginRateLimiter = limiter) { client ->
            val pending = client.begin(admin)
            client.passkey(pending.challengeId, device.assertionJson(pending.challenge, breakSignature = true)).shouldBeRefused()
        }
        limiter.used(ipKey(IP), AdminLoginRoutes.IP_CAP) shouldBe 2
        limiter.used(emailKey(admin.email), AdminLoginRoutes.EMAIL_CAP) shouldBe 1
        limiter.used(lockoutKey(admin.email), AdminLoginRoutes.LOCKOUT_CAP) shouldBe 1
    }

    "abandoned passkey steps stay counted: the sixth password post is throttled" {
        val admin = passkeyAdmin(SoftwarePasskey())
        AdminAuthTestSupport.withAdminApp(ds, loginRateLimiter = InMemoryRateLimiter()) { client ->
            repeat(AdminLoginRoutes.EMAIL_CAP) { client.password(admin).status shouldBe HttpStatusCode.OK }
            client.password(admin).status shouldBe HttpStatusCode.TooManyRequests
        }
    }

    "an address change between the steps erases nobody's entry" {
        val device = SoftwarePasskey()
        val admin = passkeyAdmin(device)
        val limiter = InMemoryRateLimiter().also { it.exhaust(ipKey(OTHER_IP), 1) }
        AdminAuthTestSupport.withAdminApp(ds, loginRateLimiter = limiter) { client ->
            val pending = client.begin(admin)
            val res = client.passkey(pending.challengeId, device.assertionJson(pending.challenge), ip = OTHER_IP)
            res.status shouldBe HttpStatusCode.SeeOther
        }
        limiter.used(ipKey(IP), AdminLoginRoutes.IP_CAP) shouldBe 1
        limiter.used(ipKey(OTHER_IP), AdminLoginRoutes.IP_CAP) shouldBe 1
    }

    "the passkey step is throttled per IP before the database" {
        val device = SoftwarePasskey()
        val admin = passkeyAdmin(device)
        val limiter = InMemoryRateLimiter().also { it.exhaust(ipKey(OTHER_IP), AdminLoginRoutes.IP_CAP) }
        val warnings =
            captured(AdminAuditLogger::class, Level.WARN) {
                AdminAuthTestSupport.withAdminApp(ds, loginRateLimiter = limiter) { client ->
                    val pending = client.begin(admin)
                    val res = client.passkey(pending.challengeId, device.assertionJson(pending.challenge), ip = OTHER_IP)
                    res.status shouldBe HttpStatusCode.TooManyRequests
                    res.headers[HttpHeaders.RetryAfter].shouldNotBeNull()
                    // The challenge was not consumed: it still works from an address with room.
                    sessions(admin) shouldBe 0
                    client.passkey(pending.challengeId, device.assertionJson(pending.challenge)).status shouldBe HttpStatusCode.SeeOther
                }
            }
        warnings.single() shouldContain "event=admin_login_throttled axis=ip email_hash= ip=\"$OTHER_IP\""
    }

    // ---- Races (repository level) --------------------------------------------

    val repo = AccountSecurityRepository(ds, AdminAuditLogger(ds))
    val sessionRepository = SessionRepository(ds)

    fun insertSession(adminId: UUID): (Connection) -> UUID =
        { conn ->
            val token = UUID.randomUUID().toString()
            sessionRepository.insert(
                conn,
                adminId = adminId,
                sessionTokenHash = HashUtil.sha256Hex(token),
                csrfTokenHash = HashUtil.sha256Hex("csrf-$token"),
                ip = IP,
                userAgent = AGENT,
                expiresAt = Instant.now().plusSeconds(60),
            )
        }

    "a change that commits while a password + TOTP sign-in waits for the account stops it" {
        val firstPasskey =
            "INSERT INTO admin_webauthn_credentials (admin_id, credential_id, public_key) VALUES (?, uuid_send(gen_random_uuid()), '\\x00')"
        val changes =
            mapOf(
                firstPasskey to LoginFailureReason.TOTP_MISMATCH,
                "UPDATE admin_users SET is_active = FALSE WHERE id = ?" to LoginFailureReason.INACTIVE_ADMIN,
                "UPDATE admin_users SET password_hash = 'another' WHERE id = ?" to LoginFailureReason.PASSWORD_MISMATCH,
            )
        for ((change, reason) in changes) {
            withClue(change) {
                val admin = admin()
                val verifiedHash = ds.single<String>("SELECT password_hash FROM admin_users WHERE id = ?", admin.id)
                ds.otherSession().use { writer ->
                    writer.prepareStatement("SELECT 1 FROM admin_users WHERE id = ? FOR NO KEY UPDATE").use {
                        it.setObject(1, admin.id)
                        it.executeQuery().close()
                    }
                    writer.prepareStatement(change).use {
                        it.setObject(1, admin.id)
                        it.executeUpdate()
                    }
                    val signIn = inBackground { repo.signInWithTotp(admin.id, verifiedHash, insertSession(admin.id)) }
                    writer.awaitWaiterOn(writer.backendPid())
                    writer.commit()
                    signIn.get(10, TimeUnit.SECONDS).shouldBeInstanceOf<SignInOutcome.Refused>().reason shouldBe reason
                }
                sessions(admin) shouldBe 0
            }
        }
    }

    "a sign-in whose account changed under it answers the generic error" {
        val admin = admin()
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            ds.otherSession().use { writer ->
                writer.prepareStatement("UPDATE admin_users SET password_hash = 'another' WHERE id = ?").use {
                    it.setObject(1, admin.id)
                    it.executeUpdate()
                }
                // The route reads and verifies the old hash, then waits for the row.
                val response = inBackground { client.password(admin, totp = AdminAuthTestSupport.currentTotpCode(admin.totpSecret!!)) }
                writer.awaitWaiterOn(writer.backendPid())
                writer.commit()
                with(response.get(10, TimeUnit.SECONDS)) {
                    status shouldBe HttpStatusCode.OK
                    bodyAsText() shouldContain AdminLoginRoutes.GENERIC_ERROR_MESSAGE
                    sessionCookie().shouldBeNull()
                }
            }
        }
        sessions(admin) shouldBe 0
    }

    val ceremonies = PasskeyCeremonies(RelyingParty(SoftwarePasskey.ORIGIN, SoftwarePasskey.RP_ID))

    val withPasskey = { admin: UUID, device: SoftwarePasskey ->
        val challenge = PasskeyCeremonies.newChallenge()
        val assertion = device.assertionJson(challenge)
        repo.signInWithPasskey(
            admin,
            device.credentialId,
            verify = { ceremonies.verifyAssertion(assertion, challenge, admin, it) },
            insertSession(admin),
        )
    }

    "a passkey sign-in waiting for the account sees the passkey removed or the admin deactivated" {
        val changes =
            mapOf(
                "DELETE FROM admin_webauthn_credentials WHERE admin_id = ?" to LoginFailureReason.PASSKEY_FAILED,
                "UPDATE admin_users SET is_active = FALSE WHERE id = ?" to LoginFailureReason.INACTIVE_ADMIN,
            )
        for ((change, reason) in changes) {
            withClue(change) {
                val device = SoftwarePasskey()
                val admin = passkeyAdmin(device)
                ds.otherSession().use { writer ->
                    for (sql in listOf("SELECT 1 FROM admin_users WHERE id = ? FOR NO KEY UPDATE", change)) {
                        writer.prepareStatement(sql).use {
                            it.setObject(1, admin.id)
                            it.execute()
                        }
                    }
                    val signIn = inBackground { withPasskey(admin.id, device) }
                    writer.awaitWaiterOn(writer.backendPid())
                    writer.commit()
                    signIn.get(10, TimeUnit.SECONDS).shouldBeInstanceOf<SignInOutcome.Refused>().reason shouldBe reason
                }
                sessions(admin) shouldBe 0
            }
        }
    }

    "one challenge can be claimed once, also by two requests at the same time" {
        val admin = admin()
        repeat(RACE_RUNS) { run ->
            val id = repo.issueChallenge(admin.id, Ceremony.AUTHENTICATION, PasskeyCeremonies.newChallenge())
            val barrier = CyclicBarrier(2)
            val claims =
                List(2) {
                    inBackground {
                        barrier.await(10, TimeUnit.SECONDS)
                        repo.claimChallenge(id, Ceremony.AUTHENTICATION)
                    }
                }.map { it.get(10, TimeUnit.SECONDS) }
            withClue("run $run") { claims.count { it != null } shouldBe 1 }
        }
    }

    "a sign-in racing an owner's reset leaves no live session" {
        for (method in listOf("passkey", "totp")) {
            repeat(RACE_RUNS) { run ->
                val device = SoftwarePasskey()
                val admin = if (method == "passkey") passkeyAdmin(device) else admin()
                // The route verifies the password before the race and passes on the hash it verified. Read after the
                // barrier, the hash could already be the reset's placeholder, which the sign-in would then accept.
                val verifiedHash = ds.single<String>("SELECT password_hash FROM admin_users WHERE id = ?", admin.id)
                val actor = owner()
                val barrier = CyclicBarrier(2)
                val signedIn =
                    inBackground {
                        barrier.await(10, TimeUnit.SECONDS)
                        if (method == "passkey") {
                            withPasskey(admin.id, device)
                        } else {
                            repo.signInWithTotp(admin.id, verifiedHash, insertSession(admin.id))
                        }
                    }
                val reset =
                    inBackground {
                        barrier.await(10, TimeUnit.SECONDS)
                        accounts.resetSignIn(admin.id, "placeholder", EnrollmentTokens.mint().hash, actor)
                    }
                withClue("$method run $run: ${signedIn.get(10, TimeUnit.SECONDS)}") {
                    reset.get(10, TimeUnit.SECONDS).shouldBeInstanceOf<MutationOutcome.Applied>()
                    val live = "SELECT COUNT(*) FROM admin_sessions WHERE admin_id = ? AND revoked_at IS NULL"
                    ds.single<Long>(live, admin.id) shouldBe 0L
                }
            }
        }
    }

    "two assertions cannot both pass against one counter value" {
        repeat(RACE_RUNS) { run ->
            val device = SoftwarePasskey()
            val admin = passkeyAdmin(device, signCount = 10)
            val barrier = CyclicBarrier(2)
            val outcomes =
                List(2) {
                    val challenge = PasskeyCeremonies.newChallenge()
                    val assertion = device.assertionJson(challenge, counter = 11)
                    inBackground {
                        barrier.await(10, TimeUnit.SECONDS)
                        repo.signInWithPasskey(
                            admin.id,
                            device.credentialId,
                            verify = { ceremonies.verifyAssertion(assertion, challenge, admin.id, it) },
                            insertSession(admin.id),
                        )
                    }
                }.map { it.get(10, TimeUnit.SECONDS) }
            withClue("run $run") {
                outcomes.count { it is SignInOutcome.SignedIn } shouldBe 1
                sessions(admin) shouldBe 1
            }
        }
    }
}) {
    private companion object {
        const val IP = AccountSecurityTestSupport.LOGIN_IP
        const val OTHER_IP = "198.51.100.25"
        const val AGENT = AccountSecurityTestSupport.LOGIN_AGENT
        const val RACE_RUNS = 5

        fun HttpResponse.sessionCookie(): String? =
            AdminAuthTestSupport.parseSessionCookieValue(headers.getAll(HttpHeaders.SetCookie).orEmpty())

        /** Entries in a throttle bucket; asking takes one more, so ask once per bucket and last. */
        fun RateLimiter.used(
            key: String,
            capacity: Int,
        ): Int {
            val window = if (capacity == AdminLoginRoutes.LOCKOUT_CAP) AdminLoginRoutes.LOCKOUT_WINDOW else AdminLoginRoutes.BURST_WINDOW
            return when (val outcome = tryAcquireByKey(key, capacity, window)) {
                is RateLimiter.Outcome.Allowed -> capacity - outcome.remaining - 1
                is RateLimiter.Outcome.RateLimited -> capacity
            }
        }

        /** Lines at [level] or above that [source]'s logger emitted while [block] ran. */
        suspend fun captured(
            source: KClass<*>,
            level: Level,
            block: suspend () -> Unit,
        ): List<String> {
            val logger = LoggerFactory.getLogger(source.java) as Logger
            val appender = ListAppender<ILoggingEvent>().apply { start() }
            logger.addAppender(appender)
            try {
                block()
            } finally {
                logger.detachAppender(appender)
            }
            return appender.list.filter { it.level.isGreaterOrEqual(level) }.map { it.formattedMessage }
        }
    }
}
