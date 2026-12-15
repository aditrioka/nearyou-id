package id.nearyou.app.admin.auth

import io.ktor.server.auth.Principal
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Authenticated admin's identity for downstream route handlers.
 *
 * Populated by [AdminAuthProvider] after validating the `__Host-admin_session`
 * cookie against `admin_sessions`. Carries:
 *
 *  - [adminId]: the matched admin's UUID (used for audit-row writes,
 *    role-aware authorization checks in future admin routes).
 *  - [sessionId]: the matched session row's UUID (used by the logout route
 *    to revoke this specific session).
 *  - [csrfTokenHash]: the session's stored `csrf_token_hash` (hex string;
 *    SHA-256 of the plaintext CSRF token). Compared constant-time against
 *    the request's `X-CSRF-Token` (or `_csrf` form field) by
 *    [AdminCsrfGate].
 *  - [role]: the admin's role (`owner`, `admin`, `moderator`, `read_only`)
 *    per V16 schema. Used by future admin routes that gate destructive
 *    actions by role; rendered as the layout identity-box role chip.
 *  - [email]: the admin's sign-in email, the account name a passkey is saved under.
 *  - [displayName]: the admin's `display_name`, rendered in the layout
 *    identity box + the index greeting (admin-mockup-parity design.md D5).
 *  - [sessionCreatedAt]: when the admin signed in; changes to how the account
 *    signs in need a recent one (`admin-account-security`).
 *  - [expiresAt]: the session's absolute 8h cap, for diagnostics + future
 *    UI surfacing.
 *  - [lastActiveAt]: the value AT request-arrival time, BEFORE the
 *    [AdminAuthProvider] refreshes it. Useful for diagnostics + future
 *    "log me out everywhere" UI.
 */
data class AdminPrincipal(
    val adminId: UUID,
    val sessionId: UUID,
    val csrfTokenHash: String,
    val role: String,
    val email: String,
    val displayName: String,
    val sessionCreatedAt: Instant,
    val expiresAt: Instant,
    val lastActiveAt: Instant,
) : Principal {
    /**
     * Whether this session is recent enough for an action that changes how an
     * account signs in or gives someone access, so a stolen or unattended session
     * cannot (`admin-account-security` "Adding or removing a passkey needs a recent
     * sign-in", `admin-account-management` "Account writes are CSRF-gated and owner-gated").
     */
    fun signedInRecently(now: Instant = Instant.now()): Boolean = sessionCreatedAt.isAfter(now.minus(RECENT_SIGN_IN))

    private companion object {
        val RECENT_SIGN_IN: Duration = Duration.ofMinutes(15)
    }
}
