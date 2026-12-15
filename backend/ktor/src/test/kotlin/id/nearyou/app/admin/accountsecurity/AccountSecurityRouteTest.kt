package id.nearyou.app.admin.accountsecurity

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.account.awaitWaiterOn
import id.nearyou.app.account.backendPid
import id.nearyou.app.account.inBackground
import id.nearyou.app.account.otherSession
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.PAGE
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.adminPage
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.adminPost
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.challenges
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.enrolled
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.finishRegistration
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.id64
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.passkey
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.password
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.pendingIn
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.register
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.run
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.seedPasskey
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.single
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.startRegistration
import id.nearyou.app.admin.accountsecurity.AccountSecurityTestSupport.storedPasskeys
import id.nearyou.app.admin.accountsecurity.SoftwarePasskey.Companion.b64
import id.nearyou.app.admin.adminaccounts.Actor
import id.nearyou.app.admin.adminaccounts.AdminAccountTestSupport
import id.nearyou.app.admin.auth.AdminAppRole
import id.nearyou.app.admin.auth.AdminAuditLogger
import id.nearyou.app.admin.auth.AdminAuthTestSupport
import id.nearyou.app.admin.auth.AesGcmCipher
import id.nearyou.app.admin.routes.agentLabel
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * `admin-account-security`: `/admin/security` end to end through the real admin
 * wiring on the scoped `admin_app` pool, with [SoftwarePasskey] as the device.
 * Signing in with a passkey is [id.nearyou.app.admin.auth.AdminPasskeyLoginTest].
 */
@Tags("database")
class AccountSecurityRouteTest : StringSpec({

    val ds: HikariDataSource = AdminAuthTestSupport.hikari()
    afterSpec { ds.close() }

    val seeded = mutableListOf<UUID>()
    afterEach {
        seeded.forEach { AdminAuthTestSupport.cleanupAdmin(ds, it) }
        seeded.clear()
    }

    fun admin(role: String = "admin"): UUID = AdminAuthTestSupport.seedAdmin(ds, role = role).id.also { seeded += it }

    fun session(
        adminId: UUID,
        createdAt: Instant? = null,
        ip: String = "127.0.0.1",
        userAgent: String? = null,
    ): String = AdminAuthTestSupport.seedSession(ds, adminId, createdAt = createdAt, ip = ip, userAgent = userAgent)

    fun sessionId(token: String): UUID = AdminAuthTestSupport.sessionByTokenHash(ds, token)!!.id

    fun revoked(token: String): Boolean = AdminAuthTestSupport.sessionByTokenHash(ds, token)!!.revokedAt != null

    fun actions(adminId: UUID): List<String> = AdminAuthTestSupport.latestAuditRows(ds, adminId).map { it.actionType }.reversed()

    fun sessionRows(body: String): Int = body.substringAfter("Active sessions").split("<tr>").size - 2

    // ---- The page ----------------------------------------------------------

    "an admin sees their own passkeys and sessions only" {
        val a = admin()
        val b = admin()
        seedPasskey(ds, a, "Laptop")
        seedPasskey(ds, b, "B-key")
        val token = session(a, ip = "203.0.113.41")
        session(a, ip = "203.0.113.87")
        session(b, ip = "198.51.100.9")
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val res = client.adminPage(token)
            res.status shouldBe HttpStatusCode.OK
            val body = res.bodyAsText()
            listOf("Laptop", "203.0.113.41", "203.0.113.87", "<nav>").forEach { body shouldContain it }
            body shouldNotContain "B-key"
            body shouldNotContain "198.51.100.9"
        }
    }

    "every role can open the page, as a full page or as the fragment" {
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            for (role in listOf("owner", "admin", "moderator", "read_only")) {
                val token = session(admin(role))
                withClue(role) {
                    client.adminPage(token).status shouldBe HttpStatusCode.OK
                    val fragment = client.adminPage(token, htmx = true)
                    fragment.status shouldBe HttpStatusCode.OK
                    fragment.bodyAsText() shouldContain "id=\"account-security\""
                    fragment.bodyAsText() shouldNotContain "<nav>"
                }
            }
            val anonymous = client.adminPage(token = null)
            anonymous.status shouldBe HttpStatusCode.Found
            anonymous.headers[HttpHeaders.Location] shouldBe "/admin/login"
        }
    }

    "the current session is marked and cannot be revoked; ended sessions are not listed" {
        val a = admin()
        val token = session(a)
        val other = session(a)
        AdminAuthTestSupport.seedSession(ds, a, revokedAt = Instant.now())
        AdminAuthTestSupport.seedSession(ds, a, expiresAt = Instant.now().minusSeconds(1))
        AdminAuthTestSupport.seedSession(ds, a, lastActiveAt = Instant.now().minus(31, ChronoUnit.MINUTES))
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val body = client.adminPage(token).bodyAsText()
            sessionRows(body) shouldBe 2
            Regex(">current<").findAll(body).count() shouldBe 1
            body shouldContain "$PAGE/sessions/${sessionId(other)}/revoke"
            body shouldNotContain "$PAGE/sessions/${sessionId(token)}/revoke"

            client.adminPost("$PAGE/sessions/${sessionId(token)}/revoke", token).bodyAsText() shouldContain "Use Logout"
            revoked(token) shouldBe false
        }
        actions(a).shouldBeEmpty()
    }

    "the page names the sign-in method and advises a second passkey only while there is one" {
        val a = admin()
        val token = session(a)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            client.adminPage(token).bodyAsText().let {
                it shouldContain "password + TOTP code"
                it shouldNotContain "Register a second passkey"
            }
            client.register(token)
            client.adminPage(token).bodyAsText().let {
                it shouldContain "password + passkey"
                it shouldContain "Register a second passkey"
            }
            client.register(token, label = "Phone")
            client.adminPage(token).bodyAsText() shouldNotContain "Register a second passkey"
        }
    }

    "markup in a label or a user agent is escaped" {
        val a = admin()
        seedPasskey(ds, a, "<script>x</script>")
        val token = session(a, userAgent = "<img src=x>")
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val body = client.adminPage(token).bodyAsText()
            body shouldContain "&lt;script&gt;x&lt;/script&gt;"
            body shouldContain "&lt;img src=x&gt;"
            body shouldNotContain "<script>x"
            body shouldNotContain "<img src=x>"
        }
    }

    // ---- Registration ------------------------------------------------------

    "a passkey is registered, the other sessions end and one audit row records it" {
        val a = admin()
        val token = session(a)
        val others = listOf(session(a), session(a))
        val passkey = SoftwarePasskey()
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val pending = client.startRegistration(token)
            val res =
                client.adminPost(
                    "$PAGE/passkeys",
                    token,
                    "challenge_id" to pending.challengeId,
                    "label" to "  Laptop ",
                    "credential" to passkey.registrationJson(pending.challenge, counter = 7),
                    clientIp = "203.0.113.5",
                    userAgent = "Test/1",
                )
            res.status shouldBe HttpStatusCode.OK
            res.bodyAsText() shouldContain "Passkey registered"
            others.forEach { client.adminPage(it).headers[HttpHeaders.Location] shouldBe "/admin/login" }
            client.adminPage(token).bodyAsText() shouldContain "Laptop"
        }
        val row = storedPasskeys(ds, a).single()
        row.credentialId.toList() shouldBe passkey.credentialId.toList()
        row.publicKey.size shouldBeGreaterThan 60
        row.signCount shouldBe 7
        row.label shouldBe "Laptop"
        enrolled(ds, a) shouldBe true
        val audit = AdminAccountTestSupport.auditRowsFor(ds, row.id).single()
        audit.actionType shouldBe "admin_passkey_registered"
        audit.targetType shouldBe "admin_passkey"
        audit.adminId shouldBe a
        audit.ip shouldBe "203.0.113.5"
        audit.userAgent shouldBe "Test/1"
        audit.afterState.shouldNotBeNull() shouldContain "\"sessions_revoked\": 2"
        audit.afterState shouldContain "\"label\": \"Laptop\""
    }

    "the options carry the relying party, the stored challenge and the existing passkey" {
        val seededAdmin = AdminAuthTestSupport.seedAdmin(ds).also { seeded += it.id }
        val token = session(seededAdmin.id)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val existing = client.register(token)
            val page = client.adminPost("$PAGE/passkeys/challenge", token, "label" to "Phone").bodyAsText()
            // What admin.js finds the button, its status line and the answer field by.
            listOf("data-passkey=\"create\"", "data-passkey-status", "name=\"credential\"").forEach { page shouldContain it }
            val pending = pendingIn(page)
            val options = pending.options
            options["rp"]!!.jsonObject["id"]!!.jsonPrimitive.content shouldBe "localhost"
            options["user"]!!.jsonObject["id"]!!.jsonPrimitive.content shouldBe AesGcmCipher.adminUuidAsBytes(seededAdmin.id).b64()
            options["user"]!!.jsonObject["name"]!!.jsonPrimitive.content shouldBe seededAdmin.email
            options["attestation"]!!.jsonPrimitive.content shouldBe "none"
            options["authenticatorSelection"]!!.jsonObject["userVerification"]!!.jsonPrimitive.content shouldBe "required"
            options["pubKeyCredParams"]!!.jsonArray.map { it.jsonObject["alg"]!!.jsonPrimitive.content } shouldContainExactly
                listOf("-7", "-257")
            options["excludeCredentials"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content } shouldContainExactly
                listOf(existing.id64)
            pending.challenge.size shouldBe 32
            ds.single<ByteArray>(
                "SELECT challenge FROM admin_webauthn_challenges WHERE id = ?",
                UUID.fromString(pending.challengeId),
            ).toList() shouldBe pending.challenge.toList()
        }
    }

    "a forged, phished, unverified or malformed response registers nothing" {
        val a = admin()
        val token = session(a)
        val passkey = SoftwarePasskey()
        val forgeries: Map<String, (ByteArray) -> String> =
            mapOf(
                "another origin" to { passkey.registrationJson(it, origin = "https://evil.example") },
                "another RP ID" to { passkey.registrationJson(it, rpId = "evil.example") },
                "another challenge" to { passkey.registrationJson(PasskeyCeremonies.newChallenge()) },
                "no user verification" to { passkey.registrationJson(it, userVerified = false) },
                "an assertion" to { passkey.assertionJson(it) },
                "empty" to { "" },
                "not JSON" to { "{" },
                "JSON of another shape" to { """{"id":1,"response":[]}""" },
                "a JSON null" to { "null" },
            )
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            for ((name, forge) in forgeries) {
                val pending = client.startRegistration(token)
                withClue(name) {
                    val res = client.finishRegistration(token, pending.challengeId, forge(pending.challenge))
                    res.status shouldBe HttpStatusCode.OK
                    res.bodyAsText() shouldContain "could not be registered"
                    // A failed attempt used the challenge up: the genuine answer is refused now.
                    val retry = client.finishRegistration(token, pending.challengeId, passkey.registrationJson(pending.challenge))
                    retry.bodyAsText() shouldContain "could not be registered"
                }
            }
            client.finishRegistration(token, "not-a-uuid", passkey.registrationJson(ByteArray(32))).bodyAsText() shouldContain
                "could not be registered"
        }
        storedPasskeys(ds, a).shouldBeEmpty()
        enrolled(ds, a) shouldBe false
        actions(a).shouldBeEmpty()
    }

    "a challenge works once, not after it expires, and not for another admin or ceremony" {
        val a = admin()
        val b = admin()
        val tokenA = session(a)
        val tokenB = session(b)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val used = client.startRegistration(tokenA)
            client.finishRegistration(tokenA, used.challengeId, SoftwarePasskey().registrationJson(used.challenge))
            client.finishRegistration(tokenA, used.challengeId, SoftwarePasskey().registrationJson(used.challenge))
            storedPasskeys(ds, a) shouldHaveSize 1

            val expired = client.startRegistration(tokenA)
            ds.run(
                "UPDATE admin_webauthn_challenges SET expires_at = NOW() - INTERVAL '1 second' WHERE id = ?",
                UUID.fromString(expired.challengeId),
            )
            client.finishRegistration(tokenA, expired.challengeId, SoftwarePasskey().registrationJson(expired.challenge))
            storedPasskeys(ds, a) shouldHaveSize 1

            // B's challenge: useless to A, and still usable by B afterwards.
            val ofB = client.startRegistration(tokenB)
            client.finishRegistration(tokenA, ofB.challengeId, SoftwarePasskey().registrationJson(ofB.challenge))
            storedPasskeys(ds, a) shouldHaveSize 1
            storedPasskeys(ds, b).shouldBeEmpty()
            client.finishRegistration(tokenB, ofB.challengeId, SoftwarePasskey().registrationJson(ofB.challenge))
            storedPasskeys(ds, b) shouldHaveSize 1

            val signIn = PasskeyCeremonies.newChallenge()
            val repo = AccountSecurityRepository(AdminAppRole.dataSource, AdminAuditLogger(AdminAppRole.dataSource))
            val signInId = repo.issueChallenge(a, Ceremony.AUTHENTICATION, signIn)
            client.finishRegistration(tokenA, signInId.toString(), SoftwarePasskey().registrationJson(signIn))
            storedPasskeys(ds, a) shouldHaveSize 1
        }
    }

    "a credential id that is already registered is refused in-band" {
        val a = admin()
        val b = admin()
        val passkey = SoftwarePasskey()
        val existing = seedPasskey(ds, b, "B-key", passkey.credentialId)
        val token = session(a)
        val other = session(a)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val pending = client.startRegistration(token)
            val res = client.finishRegistration(token, pending.challengeId, passkey.registrationJson(pending.challenge))
            res.status shouldBe HttpStatusCode.OK
            res.bodyAsText() shouldContain "could not be registered"
        }
        storedPasskeys(ds, a).shouldBeEmpty()
        storedPasskeys(ds, b).single().let {
            it.id shouldBe existing
            it.label shouldBe "B-key"
        }
        revoked(other) shouldBe false
        actions(a).shouldBeEmpty()
    }

    "an invalid label is refused at both steps" {
        val a = admin()
        val token = session(a)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val pending = client.startRegistration(token)
            val credential = SoftwarePasskey().registrationJson(pending.challenge)
            for (label in listOf("", "   ", "x".repeat(61), "a\u0007b")) {
                withClue("\"$label\"") {
                    client.adminPost("$PAGE/passkeys/challenge", token, "label" to label).status shouldBe HttpStatusCode.BadRequest
                    client.finishRegistration(token, pending.challengeId, credential, label).status shouldBe HttpStatusCode.BadRequest
                }
            }
            challenges(ds, a) shouldBe 1L
            // 60 code points pass, and the challenge the bad labels named is still unused.
            client.finishRegistration(token, pending.challengeId, credential, "😀".repeat(60)).status shouldBe HttpStatusCode.OK
        }
        storedPasskeys(ds, a).single().label shouldBe "😀".repeat(60)
    }

    // ---- Recent sign-in ----------------------------------------------------

    "an older session cannot change passkeys but can revoke a session" {
        val a = admin()
        val keyId = seedPasskey(ds, a)
        val old = session(a, createdAt = Instant.now().minus(16, ChronoUnit.MINUTES))
        val fresh = session(a, createdAt = Instant.now().minus(14, ChronoUnit.MINUTES))
        val target = session(a)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            client.adminPost("$PAGE/passkeys/challenge", old, "label" to "Laptop").bodyAsText() shouldContain "sign in again"
            client.adminPost("$PAGE/passkeys/$keyId/remove", old).bodyAsText() shouldContain "sign in again"
            challenges(ds, a) shouldBe 0L
            storedPasskeys(ds, a) shouldHaveSize 1

            client.adminPost("$PAGE/sessions/${sessionId(target)}/revoke", old).bodyAsText() shouldContain "Session revoked"
            revoked(target) shouldBe true
            client.adminPost("$PAGE/passkeys/challenge", fresh, "label" to "Laptop").bodyAsText() shouldContain "data-options"
            client.adminPost("$PAGE/passkeys/$keyId/remove", fresh).bodyAsText() shouldContain "Passkey removed"
        }
    }

    // ---- Removal -----------------------------------------------------------

    "removing one of two passkeys ends the other sessions and keeps this one" {
        val a = admin()
        val first = seedPasskey(ds, a, "First")
        val second = seedPasskey(ds, a, "Second")
        val token = session(a)
        val other = session(a)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            client.adminPost("$PAGE/passkeys/$first/remove", token, clientIp = "203.0.113.5", userAgent = "Test/1")
                .bodyAsText() shouldContain "Passkey removed"
            client.adminPage(token).status shouldBe HttpStatusCode.OK
        }
        storedPasskeys(ds, a).map { it.id } shouldContainExactly listOf(second)
        enrolled(ds, a) shouldBe true
        revoked(other) shouldBe true
        val audit = AdminAccountTestSupport.auditRowsFor(ds, first).single()
        audit.actionType shouldBe "admin_passkey_removed"
        audit.ip shouldBe "203.0.113.5"
        audit.userAgent shouldBe "Test/1"
        audit.beforeState.shouldNotBeNull() shouldContain "First"
        audit.afterState.shouldNotBeNull() shouldContain "\"sessions_revoked\": 1"
    }

    "removing the last passkey returns the account to password + TOTP where passkeys are optional" {
        val account = AdminAuthTestSupport.seedAdmin(ds).also { seeded += it.id }
        val a = account.id
        val key = seedPasskey(ds, a)
        val token = session(a)
        AdminAuthTestSupport.withAdminApp(ds, environmentName = "staging", webauthnOrigin = "https://api-staging.nearyou.id") { client ->
            client.adminPost("$PAGE/passkeys/$key/remove", token).bodyAsText() shouldContain "Passkey removed"
            val signIn = client.password(account, totp = AdminAuthTestSupport.currentTotpCode(account.totpSecret!!))
            signIn.status shouldBe HttpStatusCode.SeeOther
            AdminAuthTestSupport.parseSessionCookieValue(signIn.headers.getAll(HttpHeaders.SetCookie).orEmpty()).shouldNotBeNull()
        }
        storedPasskeys(ds, a).shouldBeEmpty()
        enrolled(ds, a) shouldBe false
    }

    "the last passkey stays where one is required" {
        val a = admin()
        val first = seedPasskey(ds, a)
        val second = seedPasskey(ds, a)
        val token = session(a)
        AdminAuthTestSupport.withAdminApp(ds, environmentName = "production", webauthnOrigin = "https://admin.nearyou.id") { client ->
            client.adminPost("$PAGE/passkeys/$first/remove", token).bodyAsText() shouldContain "Passkey removed"
            client.adminPost("$PAGE/passkeys/$second/remove", token).bodyAsText() shouldContain "at least one passkey"
        }
        storedPasskeys(ds, a).map { it.id } shouldContainExactly listOf(second)
        enrolled(ds, a) shouldBe true
        actions(a) shouldContainExactly listOf("admin_passkey_removed")
    }

    "two removals at once from one session keep the last required passkey" {
        val repo = AccountSecurityRepository(ds, AdminAuditLogger(ds))
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(10) {
                val a = admin()
                val keys = listOf(seedPasskey(ds, a), seedPasskey(ds, a))
                val actor = Actor(a, sessionId(session(a)), "127.0.0.1", null)
                val barrier = CyclicBarrier(2)
                val outcomes =
                    keys.map { key ->
                        pool.submit<RemoveOutcome> {
                            barrier.await(10, TimeUnit.SECONDS)
                            repo.removePasskey(actor, key, passkeyRequired = true)
                        }
                    }.map { it.get(30, TimeUnit.SECONDS) }
                outcomes shouldContainExactlyInAnyOrder listOf(RemoveOutcome.REMOVED, RemoveOutcome.LAST_REQUIRED)
                storedPasskeys(ds, a) shouldHaveSize 1
                actions(a) shouldContainExactly listOf("admin_passkey_removed")
            }
        } finally {
            pool.shutdownNow()
        }
    }

    "another admin's passkey or session behaves like an unknown id" {
        val a = admin()
        val b = admin()
        val keyOfB = seedPasskey(ds, b)
        val token = session(a)
        val tokenB = session(b)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val unknownKey = client.adminPost("$PAGE/passkeys/${UUID.randomUUID()}/remove", token).bodyAsText()
            client.adminPost("$PAGE/passkeys/$keyOfB/remove", token).bodyAsText() shouldBe unknownKey
            unknownKey shouldContain "No matching passkey"

            val unknownSession = client.adminPost("$PAGE/sessions/${UUID.randomUUID()}/revoke", token).bodyAsText()
            client.adminPost("$PAGE/sessions/${sessionId(tokenB)}/revoke", token).bodyAsText() shouldBe unknownSession
            unknownSession shouldContain "No matching live session"

            client.adminPost("$PAGE/passkeys/nope/remove", token).status shouldBe HttpStatusCode.BadRequest
            client.adminPost("$PAGE/sessions/nope/revoke", token).status shouldBe HttpStatusCode.BadRequest
        }
        storedPasskeys(ds, b) shouldHaveSize 1
        revoked(tokenB) shouldBe false
        actions(a).shouldBeEmpty()
    }

    // ---- Sessions ----------------------------------------------------------

    "a revoked session is signed out, once, with one audit row" {
        val a = admin()
        val token = session(a)
        val other = session(a)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            // A plain form post redirects back to the page; repeating it finds nothing live.
            val res =
                client.adminPost(
                    "$PAGE/sessions/${sessionId(other)}/revoke",
                    token,
                    htmx = false,
                    clientIp = "203.0.113.5",
                    userAgent = "Test/1",
                )
            res.status shouldBe HttpStatusCode.SeeOther
            res.headers[HttpHeaders.Location] shouldBe PAGE
            client.adminPage(other).headers[HttpHeaders.Location] shouldBe "/admin/login"
            client.adminPage(token).status shouldBe HttpStatusCode.OK
            client.adminPost("$PAGE/sessions/${sessionId(other)}/revoke", token).bodyAsText() shouldContain "No matching live session"
        }
        val audit = AdminAccountTestSupport.auditRowsFor(ds, sessionId(other)).single()
        audit.actionType shouldBe "admin_session_revoked"
        audit.targetType shouldBe "admin_session"
        audit.adminId shouldBe a
        audit.ip shouldBe "203.0.113.5"
        audit.userAgent shouldBe "Test/1"
    }

    // ---- The request outlives its session ----------------------------------

    "a session revoked or an admin deactivated after the gate writes nothing" {
        val repo = AccountSecurityRepository(AdminAppRole.dataSource, AdminAuditLogger(AdminAppRole.dataSource))
        for (ending in listOf(
            "UPDATE admin_sessions SET revoked_at = NOW() WHERE id = ?",
            "UPDATE admin_users SET is_active = FALSE WHERE id = (SELECT admin_id FROM admin_sessions WHERE id = ?)",
        )) {
            val a = admin()
            val key = seedPasskey(ds, a)
            val actor = Actor(a, sessionId(session(a)), "127.0.0.1", null)
            val otherToken = session(a)
            val other = sessionId(otherToken)
            ds.run(ending, actor.sessionId)
            withClue(ending) {
                repo.addPasskey(actor, "Late", NewPasskey(byteArrayOf(1, 2, 3), byteArrayOf(0), 0)) shouldBe false
                repo.removePasskey(actor, key, passkeyRequired = false) shouldBe RemoveOutcome.NOT_FOUND
                repo.revokeSession(actor, other, java.time.Duration.ofMinutes(30)) shouldBe false
                revoked(otherToken) shouldBe false
                storedPasskeys(ds, a).map { it.id } shouldContainExactly listOf(key)
                actions(a).shouldBeEmpty()
            }
        }
    }

    "a registration that waits for a reset to commit sees its session revoked" {
        val repo = AccountSecurityRepository(ds, AdminAuditLogger(ds))
        val a = admin()
        val actor = Actor(a, sessionId(session(a)), "127.0.0.1", null)
        ds.otherSession().use { writer ->
            for (sql in listOf(
                "SELECT 1 FROM admin_users WHERE id = ? FOR NO KEY UPDATE",
                "UPDATE admin_sessions SET revoked_at = NOW() WHERE admin_id = ?",
            )) {
                writer.prepareStatement(sql).use {
                    it.setObject(1, a)
                    it.execute()
                }
            }
            val added = inBackground { repo.addPasskey(actor, "Late", NewPasskey(byteArrayOf(1, 2, 3), byteArrayOf(0), 0)) }
            writer.awaitWaiterOn(writer.backendPid())
            writer.commit()
            added.get(10, TimeUnit.SECONDS) shouldBe false
        }
        storedPasskeys(ds, a).shouldBeEmpty()
        actions(a).shouldBeEmpty()
    }

    // ---- Relying party -----------------------------------------------------

    "the RP ID comes from the setting, never from the Host header" {
        val token = session(admin())
        AdminAuthTestSupport.withAdminApp(ds, environmentName = "staging", webauthnOrigin = "https://api-staging.nearyou.id") { client ->
            client.startRegistration(token).options["rp"]!!.jsonObject["id"]!!.jsonPrimitive.content shouldBe "api-staging.nearyou.id"
        }
    }

    "without a usable origin the page works and registration is refused" {
        val a = admin()
        val token = session(a)
        for (origin in listOf(null, "http://api-staging.nearyou.id")) {
            AdminAuthTestSupport.withAdminApp(ds, environmentName = "staging", webauthnOrigin = origin) { client ->
                client.adminPage(token).status shouldBe HttpStatusCode.OK
                client.adminPost("$PAGE/passkeys/challenge", token, "label" to "Laptop").bodyAsText() shouldContain "unavailable"
                client.finishRegistration(token, UUID.randomUUID().toString(), "{}").bodyAsText() shouldContain "unavailable"
            }
        }
        challenges(ds, a) shouldBe 0L
    }

    // ---- CSRF and leaks ----------------------------------------------------

    "a write without a CSRF token changes nothing" {
        val a = admin()
        val key = seedPasskey(ds, a)
        val token = session(a)
        val other = session(a)
        AdminAuthTestSupport.withAdminApp(ds) { client ->
            val paths =
                listOf(
                    "$PAGE/passkeys/challenge",
                    "$PAGE/passkeys",
                    "$PAGE/passkeys/$key/remove",
                    "$PAGE/sessions/${sessionId(other)}/revoke",
                )
            for (path in paths) {
                withClue(path) {
                    client.adminPost(path, token, "label" to "Laptop", csrf = false).status shouldBe HttpStatusCode.Forbidden
                }
            }
            actions(a) shouldContainExactly paths.map { "admin_csrf_violation" }
        }
        storedPasskeys(ds, a) shouldHaveSize 1
        challenges(ds, a) shouldBe 0L
        revoked(other) shouldBe false
    }

    "nothing from a registration or a sign-in reaches the logs or the audit log" {
        val account = AdminAuthTestSupport.seedAdmin(ds).also { seeded += it.id }
        val a = account.id
        val token = session(a)
        val passkey = SoftwarePasskey()
        val rootLogger = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as ch.qos.logback.classic.Logger
        // Every logger at TRACE, the libraries' own included (a driver or parser may quote its input).
        val loggers = rootLogger.loggerContext.loggerList
        val previous = loggers.associateWith { it.level }
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        val secrets = mutableListOf(passkey.id64, passkey.credentialId.toHexString())
        loggers.forEach { it.level = Level.TRACE }
        rootLogger.addAppender(appender)
        try {
            AdminAuthTestSupport.withAdminApp(ds, callLogging = true) { client ->
                val refused = client.startRegistration(token)
                val bad = passkey.registrationJson(refused.challenge, origin = "https://evil.example")
                client.finishRegistration(token, refused.challengeId, bad)
                val accepted = client.startRegistration(token)
                val good = passkey.registrationJson(accepted.challenge)
                client.finishRegistration(token, accepted.challengeId, good)
                // The same credential id again: the unique index refuses it, and its error names the key.
                val repeated = client.startRegistration(token)
                val again = passkey.registrationJson(repeated.challenge)
                client.finishRegistration(token, repeated.challengeId, again).bodyAsText() shouldContain "could not be registered"
                val failed = pendingIn(client.password(account).bodyAsText())
                val badSignIn = passkey.assertionJson(failed.challenge, breakSignature = true)
                client.passkey(failed.challengeId, badSignIn).status shouldBe HttpStatusCode.OK
                val signedIn = pendingIn(client.password(account).bodyAsText())
                val goodSignIn = passkey.assertionJson(signedIn.challenge)
                client.passkey(signedIn.challengeId, goodSignIn).status shouldBe HttpStatusCode.SeeOther
                secrets += listOf(bad, good, again, badSignIn, goodSignIn)
                secrets +=
                    listOf(refused, accepted, repeated, failed, signedIn)
                        .flatMap { listOf(it.challenge.b64(), it.challenge.toHexString()) }
            }
        } finally {
            rootLogger.detachAppender(appender)
            previous.forEach { (logger, level) -> logger.level = level }
        }
        secrets += storedPasskeys(ds, a).single().publicKey.let { listOf(it.b64(), it.toHexString()) }
        val lines = appender.list.map { "${it.formattedMessage} ${it.throwableProxy?.message.orEmpty()}" }
        // The refusal was logged, so the capture was live.
        lines.any { "event=admin_passkey_rejected" in it } shouldBe true
        // Registered, two password steps, one failed and one completed sign-in.
        val audit = AdminAuthTestSupport.latestAuditRows(ds, a).map { it.toString() }
        audit shouldHaveSize 5
        for (secret in secrets) (lines + audit).firstOrNull { secret in it }.shouldBeNull()
    }

    // ---- Display -----------------------------------------------------------

    "the browser column names the browser and system, and falls back to the raw agent" {
        agentLabel(
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/137.0.0.0 Safari/537.36",
        ) shouldBe "Chrome · macOS"
        agentLabel(
            "Mozilla/5.0 (iPhone; CPU iPhone OS 19_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/19.0 Safari/604.1",
        ) shouldBe "Safari · iOS"
        agentLabel(
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/137.0.0.0 Safari/537.36 Edg/137.0.0.0",
        ) shouldBe "Edge · Windows"
        agentLabel("curl/8.7.1") shouldBe "curl/8.7.1"
        agentLabel(null) shouldBe "Unknown"
    }
})
