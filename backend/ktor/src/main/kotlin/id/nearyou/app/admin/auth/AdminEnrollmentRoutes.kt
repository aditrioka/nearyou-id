package id.nearyou.app.admin.auth

import id.nearyou.app.admin.adminaccounts.AdminAccountRepository
import id.nearyou.app.admin.adminaccounts.AdminAccountValidation
import id.nearyou.app.admin.adminaccounts.EnrollmentTokens
import id.nearyou.app.admin.adminaccounts.PendingEnrollment
import id.nearyou.app.common.clientIp
import id.nearyou.app.common.rateLimitIpHash
import id.nearyou.app.core.domain.ratelimit.RateLimiter
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.pebble.PebbleContent
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull
import org.apache.commons.codec.binary.Base32
import java.net.URLEncoder
import java.time.Duration
import java.util.Base64

/**
 * `GET`/`POST /admin/enroll/{token}` — a new admin sets their own password and
 * TOTP from the single-use link an owner issued (`admin-account-management`
 * design D1–D5). Mounted OUTSIDE the session gate and CSRF-exempt, like
 * `/admin/login`: there is no session, and the 256-bit path token is the
 * capability.
 *
 *  - Throttled per client IP BEFORE any DB access (`{scope:rate_admin_enroll}`,
 *    [IP_CAP] per [WINDOW], fail-open with the shared limiter).
 *  - Every response is `Cache-Control: no-store` (the page shows a TOTP secret);
 *    the page sets a no-referrer policy so the token path never leaves in a
 *    `Referer`.
 *  - Any unusable token (unknown, malformed, expired, consumed, re-issued,
 *    deactivated) gets the same 404 page with no account detail.
 *  - `GET` writes nothing: it mints a TOTP secret, shows it, and round-trips it
 *    AES-GCM-encrypted (AAD = account UUID) in a hidden field (design D3).
 *  - `POST` re-checks everything, hashes the password inside the login
 *    credential gate (the 2-permit Argon2id memory budget), and completes with
 *    one conditional UPDATE + audit row (design D4).
 *
 * The token, its hash, the password and the TOTP secret are never logged.
 */
class AdminEnrollmentRoutes(
    private val repo: AdminAccountRepository,
    private val aesKeyProvider: () -> ByteArray,
    private val rateLimiter: RateLimiter,
    private val credentialGate: Semaphore,
) {
    fun install(route: Route) {
        route.get("/enroll/{token}") { handleGet() }
        route.post("/enroll/{token}") { handlePost() }
    }

    private suspend fun RoutingContext.handleGet() {
        call.response.header(HttpHeaders.CacheControl, AdminAuthProvider.NO_STORE)
        if (throttled()) return
        val tokenHash = EnrollmentTokens.hashOf(call.parameters["token"]) ?: return respondInvalid()
        val pending = repo.findPendingEnrollment(tokenHash) ?: return respondInvalid()
        val secret = EnrollmentTokens.newTotpSecret()
        respondForm(pending, secret, seal(secret, pending), error = false)
    }

    private suspend fun RoutingContext.handlePost() {
        call.response.header(HttpHeaders.CacheControl, AdminAuthProvider.NO_STORE)
        if (throttled()) return
        val tokenHash = EnrollmentTokens.hashOf(call.parameters["token"]) ?: return respondInvalid()
        val params = call.receiveParameters()
        val pending = repo.findPendingEnrollment(tokenHash) ?: return respondInvalid()

        val sealed = params[FIELD_SECRET].orEmpty()
        val secret = unseal(sealed, pending)
        if (secret == null) {
            // Tampered, foreign or missing ciphertext: nothing the user set up can
            // match it, so show a fresh secret.
            val fresh = EnrollmentTokens.newTotpSecret()
            return respondForm(pending, fresh, seal(fresh, pending), error = true)
        }
        val password = params[FIELD_PASSWORD].orEmpty()
        val confirmation = params[FIELD_PASSWORD_CONFIRM].orEmpty()
        val code = params[FIELD_CODE].orEmpty()
        if (!AdminAccountValidation.passwordAcceptable(password, confirmation) || !TotpVerifier.verify(secret, code)) {
            // Same secret again: an authenticator already set up from it keeps working.
            return respondForm(pending, secret, sealed, error = true)
        }

        // Argon2id (19 MiB) shares the login's concurrency budget (#532 D11).
        var admitted = false
        withTimeoutOrNull(AdminLoginRoutes.CREDENTIAL_GATE_WAIT_MS) {
            credentialGate.acquire()
            admitted = true
        }
        if (!admitted) return respondThrottled(AdminLoginRoutes.SHED_RETRY_AFTER_SECONDS)
        val passwordHash =
            try {
                PasswordHasher.hash(password)
            } finally {
                credentialGate.release()
            }

        val completed =
            repo.completeEnrollment(
                accountId = pending.id,
                tokenHash = tokenHash,
                passwordHash = passwordHash,
                totpSecretEncrypted = Base64.getUrlDecoder().decode(sealed),
                email = pending.email,
                ip = call.clientIp,
                userAgent = call.request.headers[HttpHeaders.UserAgent],
            )
        if (!completed) return respondInvalid()
        call.response.header(HttpHeaders.Location, "/admin/login?enrolled=1")
        call.respond(HttpStatusCode.SeeOther)
    }

    /** True (and a 429 sent) when this client IP has used its enrollment budget. */
    private suspend fun RoutingContext.throttled(): Boolean {
        val hashedIp = rateLimitIpHash(call.clientIp)
        val key = "{scope:rate_admin_enroll}:{ip:$hashedIp}"
        val outcome = rateLimiter.tryAcquireByKey(key, IP_CAP, WINDOW)
        if (outcome !is RateLimiter.Outcome.RateLimited) return false
        respondThrottled(outcome.retryAfterSeconds)
        return true
    }

    private suspend fun RoutingContext.respondThrottled(retryAfterSeconds: Long) {
        call.response.header(HttpHeaders.RetryAfter, retryAfterSeconds.toString())
        call.respond(HttpStatusCode.TooManyRequests, PebbleContent(TEMPLATE, mapOf<String, Any>("throttled" to true)))
    }

    private suspend fun RoutingContext.respondInvalid() {
        call.respond(HttpStatusCode.NotFound, PebbleContent(TEMPLATE, mapOf<String, Any>("invalid" to true)))
    }

    private suspend fun RoutingContext.respondForm(
        pending: PendingEnrollment,
        secret: ByteArray,
        sealed: String,
        error: Boolean,
    ) {
        val base32 = Base32().encodeAsString(secret)
        // Key URI format: label `issuer:account`, each part percent-encoded, the colon literal.
        val issuer = URLEncoder.encode(ISSUER, Charsets.UTF_8).replace("+", "%20")
        val label = "$issuer:" + URLEncoder.encode(pending.email, Charsets.UTF_8).replace("+", "%20")
        val model =
            mapOf<String, Any>(
                "email" to pending.email,
                "secret" to base32,
                "otpauthUri" to
                    "otpauth://totp/$label?secret=$base32&issuer=$issuer&algorithm=SHA1&digits=${TotpVerifier.DIGITS}" +
                    "&period=${TotpVerifier.TIME_PERIOD_SECONDS}",
                "sealed" to sealed,
                "action" to "/admin/enroll/${call.parameters["token"]}",
                "passwordMin" to AdminAccountValidation.PASSWORD_MIN,
                "passwordMax" to AdminAccountValidation.PASSWORD_MAX,
                "error" to error,
            )
        call.respond(HttpStatusCode.OK, PebbleContent(TEMPLATE, model))
    }

    private fun seal(
        secret: ByteArray,
        pending: PendingEnrollment,
    ): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(
            AesGcmCipher.encrypt(secret, aesKeyProvider(), AesGcmCipher.adminUuidAsBytes(pending.id)),
        )

    /** The secret sealed for THIS account, or null for anything else (GCM tag + AAD). */
    private fun unseal(
        sealed: String,
        pending: PendingEnrollment,
    ): ByteArray? {
        if (sealed.isEmpty() || sealed.length > MAX_SEALED_LENGTH) return null
        return runCatching {
            AesGcmCipher.decrypt(Base64.getUrlDecoder().decode(sealed), aesKeyProvider(), AesGcmCipher.adminUuidAsBytes(pending.id))
        }.getOrNull()
    }

    companion object {
        const val IP_CAP = 10
        val WINDOW: Duration = Duration.ofMinutes(15)
        const val ISSUER = "NearYou Admin"
        const val FIELD_PASSWORD = "password"
        const val FIELD_PASSWORD_CONFIRM = "password_confirm"
        const val FIELD_CODE = "code"
        const val FIELD_SECRET = "secret_sealed"
        private const val TEMPLATE = "enroll.peb"

        // 12-byte nonce + 20-byte secret + 16-byte tag = 48 bytes = 64 base64url chars.
        private const val MAX_SEALED_LENGTH = 128
    }
}
