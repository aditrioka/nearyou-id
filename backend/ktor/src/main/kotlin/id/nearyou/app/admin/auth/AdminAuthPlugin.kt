package id.nearyou.app.admin.auth

import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.AuthenticationConfig
import io.ktor.server.auth.AuthenticationContext
import io.ktor.server.auth.AuthenticationFailedCause
import io.ktor.server.auth.AuthenticationProvider
import io.ktor.server.response.respondRedirect
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant
import kotlin.properties.Delegates

/**
 * Custom Ktor [AuthenticationProvider] for the admin panel's cookie-based
 * session.
 *
 * Per `admin-login-argon2-totp` spec Req "Session middleware validates the
 * cookie on every authenticated request":
 *
 *  1. Read `__Host-admin_session` cookie. Absent → 302 to `/admin/login`.
 *  2. SHA-256 the cookie value (hex). Look up `admin_sessions` row.
 *     Missing → 302.
 *  3. Validate the session: `revoked_at IS NULL`, `expires_at > NOW()`,
 *     `last_active_at > NOW() - INTERVAL '30 minutes'`. Any fail → 302
 *     (do NOT extend the session; per spec scenario "Session middleware
 *     does not extend an idle-timed-out session via last_active_at
 *     refresh").
 *  4. Look up `admin_users` by `admin_id` for the role. If the admin is
 *     no longer active, 302 (defense beyond spec — mid-session
 *     deactivation invalidates the session).
 *  4a. Where a passkey is required and the admin has none, 302 to `/admin/security`
 *     (`admin-account-security` "A passkey is required outside local and staging
 *     environments"). Only the provider of the Account security and logout routes
 *     leaves [Config.passkeyRequired] off there, so a new route is restricted unless
 *     it is mounted under that one on purpose.
 *  5. Refresh `last_active_at` to NOW().
 *  6. Populate [AdminPrincipal] with adminId + sessionId + csrfTokenHash
 *     + role + expiresAt + lastActiveAt.
 *  6a. Mark the response `Cache-Control: no-store` (#660, `admin-panel-scaffold`
 *     "Authenticated admin responses are never stored by the browser"). This
 *     path runs for exactly the routes under the two admin providers: every handler
 *     response (pages, HTMX fragments, handler 4xx/5xx, the logout redirect) and the
 *     302 to `/admin/security`, and nothing outside them, so the login page, `/admin/static/` and
 *     the JWKS keep their own caching.
 *     A route-pipeline intercept leaked across sibling routes (see `AdminModule`),
 *     and `ADMIN_SECURITY_HEADERS` is host-wide, so neither can carry it.
 *  7. **Fail closed on DB exception** (per spec scenario "Session
 *     middleware fails CLOSED on DB exception" + design.md D16). Catch
 *     and 302 + WARN log; never proceed to the route handler with a
 *     null principal.
 *
 * Install via [AuthenticationConfig.adminAuth]; wrap routes with
 * `authenticate("admin") { ... }`.
 */
class AdminAuthProvider(
    config: Config,
) : AuthenticationProvider(config) {
    private val sessionRepository = config.sessionRepository
    private val adminUserRepository = config.adminUserRepository
    private val idleTimeout = config.idleTimeout
    private val clockSource = config.clockSource
    private val passkeyRequired = config.passkeyRequired

    override suspend fun onAuthenticate(context: AuthenticationContext) {
        val call = context.call
        val cookieValue = call.request.cookies[COOKIE_NAME]

        if (cookieValue.isNullOrBlank()) {
            redirectToLogin(call, context, AuthenticationFailedCause.NoCredentials, clearCookie = false)
            return
        }

        try {
            val sessionTokenHash = HashUtil.sha256Hex(cookieValue)
            val session = sessionRepository.findBySessionHash(sessionTokenHash)
            if (session == null) {
                redirectToLogin(call, context, AuthenticationFailedCause.InvalidCredentials, clearCookie = true)
                return
            }
            if (!session.isActive(now = clockSource(), idleTimeout = idleTimeout)) {
                redirectToLogin(call, context, AuthenticationFailedCause.InvalidCredentials, clearCookie = true)
                return
            }
            val admin = adminUserRepository.findById(session.adminId)
            if (admin == null || !admin.isActive) {
                // Defense beyond spec: mid-session deactivation or row
                // hard-delete invalidates the session.
                redirectToLogin(call, context, AuthenticationFailedCause.InvalidCredentials, clearCookie = true)
                return
            }

            // Without it, Back after logout replays the previous admin's page from the
            // browser's back/forward or HTTP cache, bypassing every role gate (#660).
            call.response.headers.append(HttpHeaders.CacheControl, NO_STORE)

            if (passkeyRequired && !admin.hasPasskey) {
                redirect(call, context, AuthenticationFailedCause.InvalidCredentials, SECURITY_PATH)
                return
            }

            sessionRepository.refreshLastActive(session.id)

            context.principal(
                AdminPrincipal(
                    adminId = admin.id,
                    sessionId = session.id,
                    csrfTokenHash = session.csrfTokenHash,
                    role = admin.role,
                    email = admin.email,
                    displayName = admin.displayName,
                    sessionCreatedAt = session.createdAt,
                    expiresAt = session.expiresAt,
                    lastActiveAt = session.lastActiveAt,
                ),
            )
        } catch (ex: Exception) {
            // Per spec scenario "Session middleware fails CLOSED on DB
            // exception" + design.md D16: any thrown exception → redirect
            // to login, log WARN. NEVER proceed without a valid principal.
            log.warn(
                "event=admin_session_middleware_db_failure path=\"{}\" exception=\"{}\"",
                call.request.local.uri,
                ex::class.simpleName,
                ex,
            )
            // Transient failure: do NOT clear the cookie — the session row may be
            // perfectly valid once the DB recovers.
            redirectToLogin(call, context, AuthenticationFailedCause.Error("session validation failed"), clearCookie = false)
        }
    }

    private fun redirectToLogin(
        call: ApplicationCall,
        context: AuthenticationContext,
        cause: AuthenticationFailedCause,
        clearCookie: Boolean,
    ) {
        // Spec § "Session middleware validates the cookie on every authenticated
        // request": a presented-but-invalid cookie (forged / expired / idle /
        // deactivated admin) SHALL be cleared alongside the redirect.
        if (clearCookie) {
            call.response.cookies.append(AdminLoginRoutes.buildClearSessionCookie())
        }
        redirect(call, context, cause, LOGIN_PATH)
    }

    private fun redirect(
        call: ApplicationCall,
        context: AuthenticationContext,
        cause: AuthenticationFailedCause,
        path: String,
    ) {
        context.challenge(COOKIE_NAME, cause) { challenge, _ ->
            call.respondRedirect(path, permanent = false)
            challenge.complete()
        }
    }

    class Config(
        name: String,
    ) : AuthenticationProvider.Config(name) {
        lateinit var sessionRepository: SessionRepository
        lateinit var adminUserRepository: AdminUserRepository
        var idleTimeout: Duration = DEFAULT_IDLE_TIMEOUT
        var clockSource: () -> Instant = Instant::now

        /** Admit only admins who have a passkey. Deliberately no default: see step 4a above. */
        var passkeyRequired: Boolean by Delegates.notNull()
    }

    companion object {
        const val COOKIE_NAME = "__Host-admin_session"
        const val LOGIN_PATH = "/admin/login"
        const val SECURITY_PATH = "/admin/security"
        const val NO_STORE = "no-store"
        val DEFAULT_IDLE_TIMEOUT: Duration = Duration.ofMinutes(30)

        private val log = LoggerFactory.getLogger("id.nearyou.app.admin.auth.AdminAuthProvider")
    }
}

/**
 * Returns true iff this session is currently usable.
 *
 *  - `revoked_at IS NULL`
 *  - `expires_at > now`
 *  - `last_active_at > now - idleTimeout`
 *
 * Per spec Req "Session middleware validates the cookie on every
 * authenticated request" — the active predicate.
 */
fun SessionRow.isActive(
    now: Instant,
    idleTimeout: Duration,
): Boolean {
    if (revokedAt != null) return false
    if (!expiresAt.isAfter(now)) return false
    val idleThreshold = now.minus(idleTimeout)
    if (!lastActiveAt.isAfter(idleThreshold)) return false
    return true
}

/**
 * DSL builder for installing [AdminAuthProvider] into the Authentication
 * plugin. Usage:
 *
 * ```kotlin
 * install(Authentication) {
 *     adminAuth("admin") {
 *         sessionRepository = sessionRepo
 *         adminUserRepository = adminUserRepo
 *     }
 * }
 * ```
 */
fun AuthenticationConfig.adminAuth(
    name: String,
    configure: AdminAuthProvider.Config.() -> Unit,
) {
    val config = AdminAuthProvider.Config(name).apply(configure)
    register(AdminAuthProvider(config))
}
