package id.nearyou.app.admin.auth

import id.nearyou.app.admin.accountsecurity.AccountSecurityRepository
import id.nearyou.app.admin.accountsecurity.Ceremony
import id.nearyou.app.admin.accountsecurity.PasskeyCeremonies
import id.nearyou.app.admin.accountsecurity.SignInOutcome
import id.nearyou.app.admin.auth.AdminAuditLogger.LoginFailureReason
import id.nearyou.app.admin.auth.AdminAuditLogger.SecondFactor
import id.nearyou.app.common.clientIp
import id.nearyou.app.common.rateLimitIpHash
import id.nearyou.app.core.domain.ratelimit.RateLimiter
import io.ktor.http.Cookie
import io.ktor.http.CookieEncoding
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.pebble.PebbleContent
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.security.SecureRandom
import java.sql.Connection
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID

/**
 * Login routes — `GET /admin/login` (render form), `POST /admin/login`
 * (verify credentials + create session) and `POST /admin/login/passkey` (the second
 * step of an account that has a passkey).
 *
 * Per `admin-login-argon2-totp` spec Req "Login form GET renders the
 * unauthenticated login page" + Req "Login POST verifies Argon2id password
 * and TOTP and creates a session on success" + Req "Login POST returns
 * no-enumeration response on every failure path" + Req "Login POST writes
 * audit row when an admin actor is identified" + Req
 * "__Host-admin_session cookie format meets security invariants".
 *
 * No-enumeration discipline:
 *  - Every failure mode (wrong email, wrong password, wrong TOTP,
 *    inactive admin, missing TOTP secret) returns the SAME response —
 *    HTTP 200 with the login form re-rendered and the generic error
 *    message.
 *  - Timing equalization: ALWAYS run Argon2id verify (against the
 *    sentinel hash if email not found) + ALWAYS run TOTP verify
 *    (against the sentinel secret if password mismatched / secret
 *    missing). This keeps wall-time roughly equal across failure modes.
 *
 * Throttle (#532): at most [CREDENTIAL_CHECK_PERMITS] credential checks run at once
 * (excess shed), and before any lookup the POST passes three sliding-window tiers on
 * the shared [RateLimiter] — per client IP 10/15 min, per submitted email 5/15 min,
 * per email 20/24 h, counting failed attempts only. A throttled or shed attempt is a
 * 429 + `Retry-After` re-render that is identical for existing and phantom emails,
 * logged via [AdminAuditLogger.logLoginThrottled] (no audit row: no actor yet).
 *
 * Per design.md D14: `email_not_found` does NOT write to
 * `admin_actions_log` (the V16 schema's `admin_id NOT NULL` invariant
 * forbids it). Instead it emits a structured INFO log line via
 * [AdminAuditLogger.logEmailNotFoundAttempt].
 */
class AdminLoginRoutes(
    private val adminUserRepository: AdminUserRepository,
    private val sessionRepository: SessionRepository,
    private val accountSecurity: AccountSecurityRepository,
    // Null when ADMIN_WEBAUTHN_ORIGIN is unusable: passkey accounts then cannot sign in.
    private val passkeys: PasskeyCeremonies?,
    private val auditLogger: AdminAuditLogger,
    private val aesKeyProvider: () -> ByteArray,
    private val csrfHmacKeyProvider: () -> ByteArray,
    private val rateLimiter: RateLimiter,
    // Process-wide: one AdminLoginRoutes per application. Injectable so a test can
    // hold every permit and observe the shed path.
    private val credentialGate: Semaphore = Semaphore(CREDENTIAL_CHECK_PERMITS),
    private val sessionLifetime: Duration = DEFAULT_SESSION_LIFETIME,
    private val clockSource: () -> Instant = Instant::now,
    private val tokenGenerator: () -> String = ::generateOpaqueToken,
) {
    fun install(route: Route) {
        route.get("/login") { handleGet() }
        route.post("/login") { handlePost() }
        route.post("/login/passkey") { handlePasskeyPost() }
    }

    private suspend fun io.ktor.server.routing.RoutingContext.handleGet() {
        if (hasValidSession(call.request.cookies[AdminAuthProvider.COOKIE_NAME])) {
            call.respondRedirect("/admin/", permanent = false)
            return
        }
        // admin-account-management: a completed enrollment lands here with ?enrolled=1.
        val enrolled = call.request.queryParameters["enrolled"] == "1"
        call.respond(PebbleContent("login.peb", model = mapOf<String, Any>("enrolled" to enrolled)))
    }

    private suspend fun io.ktor.server.routing.RoutingContext.handlePost() {
        if (refusedAsCrossSite()) return
        val params = call.receiveParameters()
        val email = params[FORM_EMAIL].orEmpty()
        val password = params[FORM_PASSWORD].orEmpty()
        val totp = params[FORM_TOTP].orEmpty()
        val ip = call.clientIp
        val userAgent = call.request.headers[HttpHeaders.UserAgent]

        // Oversized-input guard (spec Req "Login input handling tolerates
        // Unicode and rejects malformed shapes safely" scenario "Oversized
        // email field is rejected without reaching auth handler"): reject
        // absurd field lengths with 400 BEFORE any admin_users SELECT or
        // audit-row write. MAX_FIELD_LENGTH is generous enough for any real
        // Unicode email/password (RFC 5321 caps email at 320 chars). A
        // malformed-request 400 is distinct from the 200 no-enumeration
        // error, which is correct — no-enumeration governs credential
        // failure modes, not malformed requests.
        if (email.length > MAX_FIELD_LENGTH || password.length > MAX_FIELD_LENGTH || totp.length > MAX_FIELD_LENGTH) {
            call.respond(HttpStatusCode.BadRequest)
            return
        }

        // Credential-check concurrency gate (#532, design D11): at most
        // CREDENTIAL_CHECK_PERMITS Argon2id verifies in flight per instance; a request
        // that cannot get a permit within CREDENTIAL_GATE_WAIT_MS is shed with a 429
        // before it costs any Redis, DB or hash work. The IP tier cannot bound
        // concurrency: a sprayer with many real addresses (an IPv6 range wider than a
        // /64, a proxy pool) gets a fresh bucket per /64 or IPv4 address, and while
        // the cloudflare-origin-secret slot is unset `CF-Connecting-IP` is still
        // client-chosen (#530). So this — not
        // the rate tiers — keeps a spray from exhausting the ~128 MiB heap (19 MiB per
        // verify) or the vCPUs. `admitted` is set right after acquire() returns (no
        // suspension point between them), NOT derived from withTimeoutOrNull's result:
        // a timeout that fires after acquire() returned still makes withTimeoutOrNull
        // return null, and reading that as "no permit" would leak the permit for good.
        var admitted = false
        withTimeoutOrNull(CREDENTIAL_GATE_WAIT_MS) {
            credentialGate.acquire()
            admitted = true
        }
        if (!admitted) {
            return respondThrottled(Throttle(AXIS_CONCURRENCY, SHED_RETRY_AFTER_SECONDS), email, ip, userAgent)
        }
        try {
            checkCredentials(email, password, totp, ip, userAgent)
        } finally {
            credentialGate.release()
        }
    }

    private suspend fun io.ktor.server.routing.RoutingContext.checkCredentials(
        email: String,
        password: String,
        totp: String,
        ip: String,
        userAgent: String?,
    ) {
        // Throttle (#532) BEFORE any admin_users lookup or Argon2id/TOTP work, so a
        // spray costs neither CPU nor DB, and a 429 depends only on counters keyed by
        // the client IP + the submitted string — never on whether it is an admin
        // (no-enumeration). Fail-open rides the limiter's own fail-soft contract.
        val tiers = throttleTiers(ip, email)
        val throttle = firstExhausted(tiers)
        if (throttle != null) return respondThrottled(throttle, email, ip, userAgent)

        val admin = adminUserRepository.findActiveByEmail(email)

        // Primary auth lookup returned null → the email is either missing OR
        // belongs to a deactivated admin (the `is_active = TRUE` filter on
        // findActiveByEmail excludes both from the happy path). Run sentinel
        // verifies FIRST for timing equalization, then a secondary audit-only
        // lookup distinguishes inactive-admin (→ audit row) from truly-missing
        // (→ INFO log) per spec reconciliation + design.md D14.
        if (admin == null) {
            PasswordHasher.verifyAgainstSentinel(password)
            TotpVerifier.verifyAgainstSentinel(totp)
            val inactiveAdmin = adminUserRepository.findByEmailAnyStatus(email)
            if (inactiveAdmin != null) {
                // Exists but is_active = FALSE.
                auditLogger.logFailure(
                    adminId = inactiveAdmin.id,
                    reason = AdminAuditLogger.LoginFailureReason.INACTIVE_ADMIN,
                    ip = ip,
                    userAgent = userAgent,
                )
            } else {
                // Truly missing — no admin actor, so no admin_actions_log row.
                auditLogger.logEmailNotFoundAttempt(email, ip, userAgent)
            }
            return renderError()
        }

        // totp_secret_missing path: a panel-created account that has not
        // completed its enrollment link (admin-account-management) has no TOTP
        // secret yet, so it lands here until it enrolls.
        if (admin.totpSecretEncrypted == null) {
            PasswordHasher.verifyAgainstSentinel(password)
            TotpVerifier.verifyAgainstSentinel(totp)
            auditLogger.logFailure(
                adminId = admin.id,
                reason = AdminAuditLogger.LoginFailureReason.TOTP_SECRET_MISSING,
                ip = ip,
                userAgent = userAgent,
            )
            return renderError()
        }

        // Verify password.
        val passwordOk = PasswordHasher.verify(password, admin.passwordHash)
        if (!passwordOk) {
            // Run sentinel TOTP verify so the wall-time of a wrong-password
            // attempt matches a wrong-TOTP attempt.
            TotpVerifier.verifyAgainstSentinel(totp)
            auditLogger.logFailure(
                adminId = admin.id,
                reason = AdminAuditLogger.LoginFailureReason.PASSWORD_MISMATCH,
                ip = ip,
                userAgent = userAgent,
            )
            return renderError()
        }

        // An account with a passkey signs in with that; its TOTP code no longer counts.
        if (admin.hasPasskey) {
            if (passkeys != null) return respondPasskeyStep(passkeys, admin.id, ip, userAgent)
            // Never fall back to TOTP. Same response and timing as a wrong password.
            TotpVerifier.verifyAgainstSentinel(totp)
            auditLogger.logFailure(
                adminId = admin.id,
                reason = AdminAuditLogger.LoginFailureReason.PASSKEY_UNAVAILABLE,
                ip = ip,
                userAgent = userAgent,
            )
            return renderError()
        }

        // Verify TOTP.
        val totpSecret =
            try {
                AesGcmCipher.decrypt(
                    ciphertext = admin.totpSecretEncrypted,
                    key = aesKeyProvider(),
                    aad = AesGcmCipher.adminUuidAsBytes(admin.id),
                )
            } catch (ex: Exception) {
                // Decryption failure — treat as totp_secret_missing (the
                // bootstrap procedure produces valid ciphertext; an
                // AEADBadTagException here signals storage corruption or
                // row-swap, not a normal login flow).
                log.warn(
                    "event=admin_totp_decrypt_failed admin_id={} exception=\"{}\"",
                    admin.id,
                    ex::class.simpleName,
                    ex,
                )
                TotpVerifier.verifyAgainstSentinel(totp)
                auditLogger.logFailure(
                    adminId = admin.id,
                    reason = AdminAuditLogger.LoginFailureReason.TOTP_SECRET_MISSING,
                    ip = ip,
                    userAgent = userAgent,
                )
                return renderError()
            }

        val totpOk = TotpVerifier.verify(totpSecret, totp)
        if (!totpOk) {
            auditLogger.logFailure(
                adminId = admin.id,
                reason = AdminAuditLogger.LoginFailureReason.TOTP_MISMATCH,
                ip = ip,
                userAgent = userAgent,
            )
            return renderError()
        }

        val signedIn =
            openSession(admin.id, SecondFactor.TOTP, ip, userAgent) { insertSession ->
                accountSecurity.signInWithTotp(admin.id, admin.passwordHash, insertSession)
            }
        if (!signedIn) return renderError()

        // Only FAILED attempts count (design D5): a successful login hands back the
        // slot it took in every tier, so the operator's own logins and the staging
        // smoke scripts never burn throttle budget, and the counters reveal nothing
        // about legitimate activity on an address.
        tiers.forEach { rateLimiter.releaseMostRecent(admin.id, it.key) }
        respondSignedIn()
    }

    /**
     * The password was right and the account has a passkey: ask for it
     * (`admin-login` "The passkey step completes the sign-in"). No session yet, and
     * the throttle slots stay taken until the passkey step hands them back.
     */
    private suspend fun io.ktor.server.routing.RoutingContext.respondPasskeyStep(
        passkeys: PasskeyCeremonies,
        adminId: UUID,
        ip: String,
        userAgent: String?,
    ) {
        val challenge = PasskeyCeremonies.newChallenge()
        val challengeId = accountSecurity.issueChallenge(adminId, Ceremony.AUTHENTICATION, challenge)
        val options = passkeys.requestOptionsJson(challenge, accountSecurity.passkeys(adminId).map { it.credentialId })
        auditLogger.logPasskeyPending(adminId, ip, userAgent)
        val step = mapOf("challengeId" to challengeId.toString(), "options" to options)
        call.respond(PebbleContent("login.peb", model = mapOf<String, Any>("passkeyStep" to step)))
    }

    /**
     * `POST /admin/login/passkey`. Pre-session and CSRF-exempt like the password step:
     * the single-use challenge names the admin, and the authenticator's signature over
     * it is the credential. Every refusal renders the same page.
     */
    private suspend fun io.ktor.server.routing.RoutingContext.handlePasskeyPost() {
        if (refusedAsCrossSite()) return
        val params = call.receiveParameters()
        val ip = call.clientIp
        val userAgent = call.request.headers[HttpHeaders.UserAgent]
        firstExhausted(listOf(ipTier(ip)))?.let { return respondThrottled(it, email = null, ip, userAgent) }

        val challenge =
            params[FORM_CHALLENGE_ID]
                ?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                ?.let { accountSecurity.claimChallenge(it, Ceremony.AUTHENTICATION) }
        if (challenge == null) {
            auditLogger.logPasskeyChallengeInvalid(ip, userAgent)
            return renderError(PASSKEY_ERROR_MESSAGE)
        }
        val credential = params[FORM_CREDENTIAL].orEmpty()
        val credentialId = passkeys?.credentialIdOf(credential)
        val signedIn =
            openSession(challenge.adminId, SecondFactor.PASSKEY, ip, userAgent) { insertSession ->
                when {
                    passkeys == null -> SignInOutcome.Refused(LoginFailureReason.PASSKEY_UNAVAILABLE)
                    credentialId == null -> SignInOutcome.Refused(LoginFailureReason.PASSKEY_FAILED)
                    else ->
                        accountSecurity.signInWithPasskey(
                            challenge.adminId,
                            credentialId,
                            verify = { passkeys.verifyAssertion(credential, challenge.challenge, challenge.adminId, it) },
                            insertSession,
                        )
                }
            }
        if (!signedIn) return renderError(PASSKEY_ERROR_MESSAGE)

        // This step's own IP slot and the password step's two email slots. The password
        // step's IP slot stays: the address can change in between, and popping the new
        // address's bucket twice would erase someone else's failed attempt.
        adminUserRepository.findById(challenge.adminId)?.let { admin ->
            throttleTiers(ip, admin.email).forEach { rateLimiter.releaseMostRecent(admin.id, it.key) }
        }
        respondSignedIn()
    }

    /**
     * The end both second factors share: [signIn] opens the session in its own
     * transaction with the INSERT it is handed, then the cookie and the audit row
     * follow. False = refused, with the reason audited.
     *
     * Fresh session token; CSRF derived deterministically from it (per
     * HashUtil.deriveCsrfFromSessionToken — see design.md D6 + HashUtil rationale).
     */
    private fun io.ktor.server.routing.RoutingContext.openSession(
        adminId: UUID,
        method: SecondFactor,
        ip: String,
        userAgent: String?,
        signIn: (insertSession: (Connection) -> UUID) -> SignInOutcome,
    ): Boolean {
        val now = clockSource()
        val expiresAt = now.plus(sessionLifetime)
        val sessionToken = tokenGenerator()
        val csrfToken = HashUtil.deriveCsrfFromSessionToken(sessionToken, csrfHmacKeyProvider())
        val outcome =
            signIn { conn ->
                sessionRepository.insert(
                    conn,
                    adminId = adminId,
                    sessionTokenHash = HashUtil.sha256Hex(sessionToken),
                    csrfTokenHash = HashUtil.sha256Hex(csrfToken),
                    ip = ip,
                    userAgent = userAgent,
                    expiresAt = expiresAt,
                )
            }
        return when (outcome) {
            is SignInOutcome.Refused -> {
                auditLogger.logFailure(adminId, outcome.reason, ip, userAgent)
                false
            }
            is SignInOutcome.SignedIn -> {
                call.response.cookies.append(
                    buildSessionCookie(
                        value = sessionToken,
                        maxAgeSeconds = sessionLifetime.seconds.toInt(),
                    ),
                )
                auditLogger.logSuccess(
                    adminId = adminId,
                    sessionId = outcome.sessionId,
                    method = method,
                    expiresAt = expiresAt,
                    lastActiveAt = now,
                    ip = ip,
                    userAgent = userAgent,
                )
                true
            }
        }
    }

    /**
     * Dual-mode navigation on success:
     *  - HTMX-driven submit (HX-Request: true) → 200 + HX-Redirect, the
     *    canonical HTMX redirect (HTMX reads the header + full-reloads).
     *  - Plain browser form POST (no HX-Request) → 303 See Other +
     *    Location, the standard POST-redirect-GET. HX-Redirect is an
     *    HTMX-only header a plain browser ignores, so without this a
     *    real browser login would land on a blank 200 body despite the
     *    cookie being set. login.peb is a plain form (progressive
     *    enhancement: login works without JS), so the 303 path is the
     *    normal one; the HX-Redirect path serves any future hx-post.
     */
    private suspend fun io.ktor.server.routing.RoutingContext.respondSignedIn() {
        if (call.request.headers[HX_REQUEST_HEADER] == "true") {
            call.response.header(HX_REDIRECT_HEADER, "/admin/")
            call.respond(HttpStatusCode.OK)
        } else {
            call.response.header(HttpHeaders.Location, "/admin/")
            call.respond(HttpStatusCode.SeeOther)
        }
    }

    /**
     * 403 when the browser says another site sent this POST, so a page elsewhere cannot
     * sign a visitor into an account of its choosing. These two POSTs have no CSRF token
     * to check, since no session exists yet. Clients without the header are served.
     */
    private suspend fun io.ktor.server.routing.RoutingContext.refusedAsCrossSite(): Boolean {
        val crossSite = call.request.headers[SEC_FETCH_SITE_HEADER] in OTHER_SITES
        if (crossSite) call.respond(HttpStatusCode.Forbidden)
        return crossSite
    }

    private suspend fun io.ktor.server.routing.RoutingContext.renderError(message: String = GENERIC_ERROR_MESSAGE) {
        call.respond(
            HttpStatusCode.OK,
            PebbleContent(
                "login.peb",
                model = mapOf<String, Any>("errorMessage" to message),
            ),
        )
    }

    /**
     * The three throttle tiers in evaluation order (IP → email burst → email lockout).
     * All keys are rolling windows (no `_day` scope), so no computeTTLToNextReset; the
     * IP value is the [rateLimitIpHash] hash (IPv6 by /64), the email value the same `email_hash` the D14
     * log line carries.
     */
    private fun throttleTiers(
        ip: String,
        email: String,
    ): List<Tier> {
        val emailHash = AdminAuditLogger.sha256Base64Url(email)
        return listOf(
            ipTier(ip),
            Tier(AXIS_EMAIL, "{scope:rate_admin_login}:{email:$emailHash}", EMAIL_CAP, BURST_WINDOW),
            Tier(AXIS_EMAIL_LOCKOUT, "{scope:rate_admin_login_lockout}:{email:$emailHash}", LOCKOUT_CAP, LOCKOUT_WINDOW),
        )
    }

    private fun ipTier(ip: String): Tier {
        val hashedIp = rateLimitIpHash(ip)
        return Tier(AXIS_IP, "{scope:rate_admin_login}:{ip:$hashedIp}", IP_CAP, BURST_WINDOW)
    }

    /**
     * The first exhausted tier, or null when all admit. Later tiers are not consulted
     * once one rejects, so an IP-throttled flood spends none of the target email's
     * slots (design D5); a throttled attempt has used one slot in each EARLIER tier.
     */
    private fun firstExhausted(tiers: List<Tier>): Throttle? {
        for (tier in tiers) {
            val outcome = rateLimiter.tryAcquireByKey(tier.key, tier.capacity, tier.window)
            if (outcome is RateLimiter.Outcome.RateLimited) return Throttle(tier.axis, outcome.retryAfterSeconds)
        }
        return null
    }

    /** 429 + `Retry-After` + the login page with the throttle banner; WARN-logged, no audit row. */
    private suspend fun io.ktor.server.routing.RoutingContext.respondThrottled(
        throttle: Throttle,
        email: String?,
        ip: String,
        userAgent: String?,
    ) {
        auditLogger.logLoginThrottled(throttle.axis, email, ip, userAgent, throttle.retryAfterSeconds)
        call.response.header(HttpHeaders.RetryAfter, throttle.retryAfterSeconds.toString())
        val minutes = (throttle.retryAfterSeconds + SECONDS_PER_MINUTE - 1) / SECONDS_PER_MINUTE
        call.respond(
            HttpStatusCode.TooManyRequests,
            PebbleContent("login.peb", model = mapOf<String, Any>("errorMessage" to throttledMessage(minutes))),
        )
    }

    private class Tier(val axis: String, val key: String, val capacity: Int, val window: Duration)

    private class Throttle(val axis: String, val retryAfterSeconds: Long)

    private fun hasValidSession(cookieValue: String?): Boolean {
        if (cookieValue.isNullOrBlank()) return false
        return try {
            val sessionTokenHash = HashUtil.sha256Hex(cookieValue)
            val session = sessionRepository.findBySessionHash(sessionTokenHash) ?: return false
            session.isActive(now = clockSource(), idleTimeout = AdminAuthProvider.DEFAULT_IDLE_TIMEOUT)
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        const val FORM_EMAIL = "email"
        const val FORM_PASSWORD = "password"
        const val FORM_TOTP = "totp"
        const val FORM_CHALLENGE_ID = "challenge_id"
        const val FORM_CREDENTIAL = "credential"
        const val HX_REQUEST_HEADER = "HX-Request"
        const val HX_REDIRECT_HEADER = "HX-Redirect"
        const val GENERIC_ERROR_MESSAGE = "Email, password, or code is incorrect."
        const val PASSKEY_ERROR_MESSAGE = "Passkey sign-in failed or expired. Sign in again."
        private const val SEC_FETCH_SITE_HEADER = "Sec-Fetch-Site"
        private val OTHER_SITES = setOf("cross-site", "same-site")

        /** Max accepted length for a login form field (generous vs RFC 5321's
         *  320-char email cap); oversized fields are 400-rejected pre-DB. */
        const val MAX_FIELD_LENGTH = 1024

        // Login throttle tiers (#532, design D6): per IP, per submitted email (burst),
        // and the sustained per-email lockout ("progressive lockout": a burst recovers
        // in 15 min, a sustained attack on one account stays locked up to a day).
        const val IP_CAP = 10
        const val EMAIL_CAP = 5
        const val LOCKOUT_CAP = 20
        val BURST_WINDOW: Duration = Duration.ofMinutes(15)
        val LOCKOUT_WINDOW: Duration = Duration.ofHours(24)
        const val AXIS_IP = "ip"
        const val AXIS_EMAIL = "email"
        const val AXIS_EMAIL_LOCKOUT = "email_lockout"

        // Credential-check concurrency gate (design D11): 2 permits = production's 2 vCPUs
        // (staging runs 1) and 2 × 19 MiB of Argon2 memory, well inside the ~128 MiB heap.
        // A request waits at most CREDENTIAL_GATE_WAIT_MS (a few verifies' worth) before
        // it is shed.
        const val CREDENTIAL_CHECK_PERMITS = 2
        const val CREDENTIAL_GATE_WAIT_MS = 2_000L
        const val SHED_RETRY_AFTER_SECONDS = 60L
        const val AXIS_CONCURRENCY = "concurrency"
        private const val SECONDS_PER_MINUTE = 60L

        fun throttledMessage(minutes: Long): String = "Too many login attempts. Try again in $minutes min."

        val DEFAULT_SESSION_LIFETIME: Duration = Duration.ofHours(8)

        private val log = LoggerFactory.getLogger("id.nearyou.app.admin.auth.AdminLoginRoutes")

        private val secureRandom = SecureRandom()

        /**
         * Generate a 256-bit base64url-encoded opaque token (43 chars,
         * no padding) per spec Req "__Host-admin_session cookie format
         * meets security invariants" scenario "Cookie value is a 43-
         * character base64url string (256 bits of entropy)".
         */
        fun generateOpaqueToken(): String {
            val bytes = ByteArray(32) // 256 bits
            secureRandom.nextBytes(bytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }

        /**
         * Build the `__Host-admin_session` cookie per spec Req
         * "__Host-admin_session cookie format meets security invariants":
         * Secure, HttpOnly, SameSite=Strict, Path=/, NO Domain attribute
         * (required by the `__Host-` prefix).
         */
        fun buildSessionCookie(
            value: String,
            maxAgeSeconds: Int,
        ): Cookie =
            Cookie(
                name = AdminAuthProvider.COOKIE_NAME,
                value = value,
                encoding = CookieEncoding.RAW,
                maxAge = maxAgeSeconds,
                expires = null,
                domain = null,
                path = "/",
                secure = true,
                httpOnly = true,
                extensions = mapOf("SameSite" to "Strict"),
            )

        /**
         * Build a clear-cookie variant of the session cookie (same shape
         * but empty value + Max-Age=0). Used by the logout handler to
         * tell the browser to drop the cookie.
         */
        fun buildClearSessionCookie(): Cookie =
            Cookie(
                name = AdminAuthProvider.COOKIE_NAME,
                value = "",
                encoding = CookieEncoding.RAW,
                maxAge = 0,
                expires = null,
                domain = null,
                path = "/",
                secure = true,
                httpOnly = true,
                extensions = mapOf("SameSite" to "Strict"),
            )
    }
}
