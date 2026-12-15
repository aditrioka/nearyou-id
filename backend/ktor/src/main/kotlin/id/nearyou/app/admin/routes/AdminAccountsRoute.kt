package id.nearyou.app.admin.routes

import id.nearyou.app.admin.ADMIN_TS_FORMAT
import id.nearyou.app.admin.adminaccounts.Actor
import id.nearyou.app.admin.adminaccounts.AdminAccountRepository
import id.nearyou.app.admin.adminaccounts.AdminAccountRow
import id.nearyou.app.admin.adminaccounts.AdminAccountValidation
import id.nearyou.app.admin.adminaccounts.CreateOutcome
import id.nearyou.app.admin.adminaccounts.EnrollmentTokens
import id.nearyou.app.admin.adminaccounts.MutationOutcome
import id.nearyou.app.admin.auth.AdminAuditLogger
import id.nearyou.app.admin.auth.AdminCsrfGate
import id.nearyou.app.admin.auth.AdminLoginRoutes
import id.nearyou.app.admin.auth.AdminPrincipal
import id.nearyou.app.admin.auth.AdminRoleGate
import id.nearyou.app.admin.auth.PasswordHasher
import id.nearyou.app.admin.ratelimit.AdminAccountActionRateLimiter
import id.nearyou.app.common.clientIp
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.principal
import io.ktor.server.pebble.PebbleContent
import io.ktor.server.plugins.origin
import io.ktor.server.request.host
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * `/admin/admin-accounts` — owner-only admin-account management
 * (`admin-account-management`, admin mockup frame 24). Wired INSIDE
 * `authenticate(ADMIN_AUTH_NAME)`.
 *
 *  - `GET` — the account list, create form and quota chip; owner-only end to end
 *    (design D6), dual-mode HTMX fragment / full page like [adminReservedUsernames].
 *  - `POST` create / `{id}/reissue-enrollment` / `{id}/deactivate` /
 *    `{id}/reactivate` / `{id}/role` / `{id}/reset-sign-in` / `{id}/revoke-sessions` —
 *    CSRF FIRST, then [AdminRoleGate.requireOwner], then input validation (400, no
 *    write), then a recent sign-in for the writes that give access (every one but
 *    deactivate and revoke-sessions), then the repository transaction.
 *
 * Create, re-issue and reset answer with the list plus the one-time enrollment link (no
 * PRG: a redirect would lose the link, which is never retrievable again). The
 * other writes re-render the table for htmx and 303 to the list otherwise. A write
 * that revoked the acting owner's own sessions sends them to `/admin/login` with
 * the cookie cleared (design D8).
 */
fun Route.adminAccounts(
    repo: AdminAccountRepository,
    rateLimiter: AdminAccountActionRateLimiter,
    auditLogger: AdminAuditLogger,
    layout: AdminLayout,
    sessionIdleTimeout: Duration,
) {
    val view = AccountsView(repo, rateLimiter, layout, sessionIdleTimeout)

    get("/admin-accounts") {
        if (!AdminRoleGate.requireOwner(call)) return@get
        view.respond(call)
    }

    post("/admin-accounts") {
        val actor = gatedActor(auditLogger) ?: return@post
        val body = AdminCsrfGate.formParametersAfterValidation(call)
        val email = AdminAccountValidation.normalizeEmail(body[FIELD_EMAIL])
        val displayName = AdminAccountValidation.normalizeDisplayName(body[FIELD_DISPLAY_NAME])
        val role = AdminAccountValidation.validRole(body[FIELD_ROLE])
        if (email == null || displayName == null || role == null) {
            return@post call.respond(HttpStatusCode.BadRequest, MSG_INVALID_CREATE)
        }
        if (refusedAsStale(view)) return@post
        val minted = EnrollmentTokens.mint()
        when (val outcome = repo.create(email, displayName, role, PLACEHOLDER_PASSWORD_HASH, minted.hash, actor)) {
            is CreateOutcome.Created ->
                view.respond(call, MSG_CREATED, OneTimeLink(call.enrollmentUrl(minted.token), email, outcome.expiresAt))
            CreateOutcome.DuplicateEmail -> view.respond(call, MSG_DUPLICATE_EMAIL)
            CreateOutcome.RateLimited -> view.respond(call, MSG_QUOTA)
            CreateOutcome.ActorNotOwner -> call.respond(HttpStatusCode.Forbidden)
        }
    }

    post("/admin-accounts/{id}/reissue-enrollment") {
        val actor = gatedActor(auditLogger) ?: return@post
        AdminCsrfGate.formParametersAfterValidation(call)
        val id = call.pathId() ?: return@post call.respond(HttpStatusCode.BadRequest, MSG_BAD_ID)
        if (refusedAsStale(view)) return@post
        val minted = EnrollmentTokens.mint()
        respondMutation(view, actor, id, repo.reissueEnrollment(id, minted.hash, actor), MSG_REISSUED, MSG_NOT_PENDING, minted.token)
    }

    post("/admin-accounts/{id}/deactivate") {
        val actor = gatedActor(auditLogger) ?: return@post
        AdminCsrfGate.formParametersAfterValidation(call)
        val id = call.pathId() ?: return@post call.respond(HttpStatusCode.BadRequest, MSG_BAD_ID)
        respondMutation(view, actor, id, repo.deactivate(id, actor), MSG_DEACTIVATED, MSG_ALREADY_INACTIVE)
    }

    post("/admin-accounts/{id}/reactivate") {
        val actor = gatedActor(auditLogger) ?: return@post
        AdminCsrfGate.formParametersAfterValidation(call)
        val id = call.pathId() ?: return@post call.respond(HttpStatusCode.BadRequest, MSG_BAD_ID)
        if (refusedAsStale(view)) return@post
        respondMutation(view, actor, id, repo.reactivate(id, actor), MSG_REACTIVATED, MSG_ALREADY_ACTIVE)
    }

    post("/admin-accounts/{id}/role") {
        val actor = gatedActor(auditLogger) ?: return@post
        val body = AdminCsrfGate.formParametersAfterValidation(call)
        val id = call.pathId() ?: return@post call.respond(HttpStatusCode.BadRequest, MSG_BAD_ID)
        val role =
            AdminAccountValidation.validRole(body[FIELD_ROLE])
                ?: return@post call.respond(HttpStatusCode.BadRequest, MSG_INVALID_ROLE)
        if (refusedAsStale(view)) return@post
        respondMutation(view, actor, id, repo.changeRole(id, role, actor), MSG_ROLE_CHANGED, MSG_SAME_ROLE)
    }

    post("/admin-accounts/{id}/reset-sign-in") {
        val actor = gatedActor(auditLogger) ?: return@post
        AdminCsrfGate.formParametersAfterValidation(call)
        val id = call.pathId() ?: return@post call.respond(HttpStatusCode.BadRequest, MSG_BAD_ID)
        if (id == actor.id) return@post view.respond(call, MSG_OWN_SIGN_IN)
        if (refusedAsStale(view)) return@post
        val minted = EnrollmentTokens.mint()
        val outcome = repo.resetSignIn(id, PLACEHOLDER_PASSWORD_HASH, minted.hash, actor)
        respondMutation(view, actor, id, outcome, MSG_RESET, MSG_NOT_RESETTABLE, minted.token)
    }

    post("/admin-accounts/{id}/revoke-sessions") {
        val actor = gatedActor(auditLogger) ?: return@post
        AdminCsrfGate.formParametersAfterValidation(call)
        val id = call.pathId() ?: return@post call.respond(HttpStatusCode.BadRequest, MSG_BAD_ID)
        if (id == actor.id) return@post view.respond(call, MSG_OWN_SESSIONS)
        respondMutation(view, actor, id, repo.signOutEverywhere(id, actor), MSG_SIGNED_OUT, MSG_NO_SESSIONS)
    }
}

/**
 * Argon2id of a random secret nobody keeps: a well-formed PHC string (so a login
 * verify returns false instead of throwing) that no password matches. Hashed once
 * per process, so a create request does no 19 MiB Argon2id work outside the login
 * credential gate.
 */
private val PLACEHOLDER_PASSWORD_HASH: String by lazy { PasswordHasher.hash(AdminLoginRoutes.generateOpaqueToken()) }

/** CSRF → owner gate; the acting owner with the request's audit context, or null
 *  once a 403 has been sent. */
private suspend fun RoutingContext.gatedActor(auditLogger: AdminAuditLogger): Actor? {
    if (!AdminCsrfGate.validateCsrf(call, auditLogger)) return null
    if (!AdminRoleGate.requireOwner(call)) return null
    // requireOwner already answered 403 for a missing principal.
    val principal = call.principal<AdminPrincipal>() ?: return null
    return Actor(principal.adminId, principal.sessionId, call.clientIp, call.request.headers[HttpHeaders.UserAgent])
}

/** True once "sign in again" has been sent: a write that gives access needs a recent sign-in. */
private suspend fun RoutingContext.refusedAsStale(view: AccountsView): Boolean {
    if (call.principal<AdminPrincipal>()?.signedInRecently() == true) return false
    view.respond(call, MSG_SIGN_IN_AGAIN)
    return true
}

/** [linkToken] is the plain token of the link an applied re-issue or reset stored. */
private suspend fun RoutingContext.respondMutation(
    view: AccountsView,
    actor: Actor,
    targetId: UUID,
    outcome: MutationOutcome,
    appliedMessage: String,
    noOpMessage: String,
    linkToken: String? = null,
) {
    when (outcome) {
        is MutationOutcome.Applied -> {
            val link = outcome.link
            if (link != null && linkToken != null) {
                // No PRG: a redirect would lose the link.
                view.respond(call, appliedMessage, OneTimeLink(call.enrollmentUrl(linkToken), link.email, link.expiresAt))
            } else if (targetId == actor.id && outcome.sessionsRevoked > 0) {
                // The action revoked the acting owner's own session (design D8).
                call.response.cookies.append(AdminLoginRoutes.buildClearSessionCookie())
                if (call.isHtmx()) {
                    call.response.header(AdminLoginRoutes.HX_REDIRECT_HEADER, LOGIN_PATH)
                    call.respond(HttpStatusCode.OK)
                } else {
                    call.response.header(HttpHeaders.Location, LOGIN_PATH)
                    call.respond(HttpStatusCode.SeeOther)
                }
            } else if (call.isHtmx()) {
                view.respond(call, appliedMessage)
            } else {
                call.response.header(HttpHeaders.Location, LIST_PATH)
                call.respond(HttpStatusCode.SeeOther)
            }
        }
        MutationOutcome.NoOp -> view.respond(call, noOpMessage)
        MutationOutcome.NotFound -> view.respond(call, MSG_NOT_FOUND)
        MutationOutcome.LastOwner -> view.respond(call, MSG_LAST_OWNER)
        MutationOutcome.RateLimited -> view.respond(call, MSG_QUOTA)
        MutationOutcome.ActorNotOwner -> call.respond(HttpStatusCode.Forbidden)
    }
}

/** The one-time link panel (create / re-issue / reset success only). */
private class OneTimeLink(val url: String, val email: String, val expiresAt: Instant)

/** Renders the list page (full) or its `#admin-accounts-table` fragment (htmx). */
private class AccountsView(
    private val repo: AdminAccountRepository,
    private val rateLimiter: AdminAccountActionRateLimiter,
    private val layout: AdminLayout,
    private val sessionIdleTimeout: Duration,
) {
    suspend fun respond(
        call: ApplicationCall,
        message: String? = null,
        link: OneTimeLink? = null,
    ) {
        val principal = call.principal<AdminPrincipal>()
        val rows = repo.list(sessionIdleTimeout)
        val signInOwners = rows.count { it.isActive && it.enrolled && it.role == AdminRoleGate.OWNER_ROLE }
        val model =
            buildMap<String, Any> {
                put("rows", rows.map { it.toViewMap(lastOwner = signInOwners <= 1, actorId = principal?.adminId) })
                put("roles", AdminAccountValidation.ROLES)
                put("quotaUsed", principal?.let { rateLimiter.countInTrailingHour(it.adminId) } ?: 0)
                put("quotaCap", AdminAccountActionRateLimiter.ADMIN_ACCOUNT_ACTION_CAP)
                message?.let {
                    put("message", it)
                    // ponytail: every refusal constant below ends with the same sentence; a
                    // refusal renders in the neutral style, not the success one.
                    put("refused", it.endsWith(NO_CHANGE))
                }
                link?.let {
                    put(
                        "link",
                        mapOf("url" to it.url, "email" to it.email, "expiresAt" to ADMIN_TS_FORMAT.format(it.expiresAt)),
                    )
                }
                if (!call.isHtmx()) {
                    layout.putShellModel(call, this, pageTitle = "Admin accounts", activePath = LIST_PATH)
                }
            }
        val template = if (call.isHtmx()) "admin-accounts-table.peb" else "admin-accounts.peb"
        call.respond(PebbleContent(template, model))
    }

    private fun AdminAccountRow.toViewMap(
        lastOwner: Boolean,
        actorId: UUID?,
    ): Map<String, Any> {
        val pending = isActive && !enrolled
        val isLastOwner = lastOwner && isActive && enrolled && role == AdminRoleGate.OWNER_ROLE
        val (status, statusClass) =
            when {
                !isActive -> "Deactivated" to "neut"
                pending && linkLive -> "Pending enrollment" to "pend"
                pending -> "Enrollment link expired" to "err"
                else -> "Active" to "ok"
            }
        val base = "$LIST_PATH/$id"
        return buildMap {
            put("id", id.toString())
            put("email", email)
            put("displayName", displayName)
            put("role", role)
            put("status", status)
            put("statusClass", statusClass)
            put("createdAt", ADMIN_TS_FORMAT.format(createdAt))
            put("lastSignInAt", lastSignInAt?.let(ADMIN_TS_FORMAT::format) ?: "—")
            put("liveSessions", liveSessions)
            put("isActive", isActive)
            put("isLastOwner", isLastOwner)
            put("canReissue", pending)
            put("canReset", isActive && enrolled && id != actorId)
            put("canSignOut", liveSessions > 0 && id != actorId)
            put("passkeys", passkeys)
            put("roleAction", "$base/role")
            put("deactivateAction", "$base/deactivate")
            put("reactivateAction", "$base/reactivate")
            put("reissueAction", "$base/reissue-enrollment")
            put("resetAction", "$base/reset-sign-in")
            put("signOutAction", "$base/revoke-sessions")
        }
    }
}

private fun ApplicationCall.isHtmx(): Boolean = request.headers[AdminLoginRoutes.HX_REQUEST_HEADER] == "true"

private fun ApplicationCall.pathId(): UUID? = parameters["id"]?.let { runCatching { UUID.fromString(it) }.getOrNull() }

/**
 * `https://<host>/admin/enroll/<token>` (design D1). TLS ends before Ktor on Cloud
 * Run, so the scheme is fixed; a loopback dev host (local verify, tests) is plain
 * HTTP on its own port.
 */
private fun ApplicationCall.enrollmentUrl(token: String): String {
    val host = request.host()
    return if (host == "localhost" || host == "127.0.0.1") {
        "http://$host:${request.origin.serverPort}/admin/enroll/$token"
    } else {
        "https://$host/admin/enroll/$token"
    }
}

private const val LIST_PATH = "/admin/admin-accounts"
private const val LOGIN_PATH = "/admin/login"
private const val FIELD_EMAIL = "email"
private const val FIELD_DISPLAY_NAME = "display_name"
private const val FIELD_ROLE = "role"

private const val NO_CHANGE = "No change made."
private const val MSG_CREATED = "Admin created. Send the enrollment link below; it is shown only once."
private const val MSG_REISSUED = "New enrollment link issued; the previous link no longer works."
private const val MSG_DEACTIVATED = "Admin deactivated; their sessions were revoked."
private const val MSG_REACTIVATED = "Admin reactivated. They sign in again with their own credentials."
private const val MSG_ROLE_CHANGED = "Role changed; the admin's sessions were revoked."
private const val MSG_ALREADY_INACTIVE = "That admin is already deactivated. No change made."
private const val MSG_ALREADY_ACTIVE = "That admin is already active. No change made."
private const val MSG_SAME_ROLE = "That admin already has this role. No change made."
private const val MSG_NOT_FOUND = "No matching admin account. No change made."
private const val MSG_NOT_PENDING = "Only an active admin who has not enrolled yet can get a new link. No change made."
private const val MSG_DUPLICATE_EMAIL = "That email is already in use by another admin account. No change made."
private const val MSG_LAST_OWNER = "The last active owner cannot be removed or demoted. Promote another owner first. No change made."
private const val MSG_QUOTA = "Account-action quota used up (10/hour). Try again later. No change made."
private const val MSG_BAD_ID = "Invalid admin id."
private const val MSG_INVALID_ROLE = "Role must be owner, admin, moderator or read_only."
private const val MSG_INVALID_CREATE =
    "Email must be a single address (max 320 chars), display name 1-100 characters, role one of owner/admin/moderator/read_only."
private const val MSG_RESET =
    "Sign-in reset; their passkeys, password, TOTP and sessions no longer work. Send the link below; it is shown only once."
private const val MSG_NOT_RESETTABLE = "Only an active admin who has enrolled can have their sign-in reset. No change made."
private const val MSG_OWN_SIGN_IN = "Change your own sign-in on Account security. No change made."
private const val MSG_SIGN_IN_AGAIN =
    "Sign out and sign in again to give an admin access (a sign-in from the last 15 minutes is needed). No change made."
private const val MSG_SIGNED_OUT = "Every session of that admin was signed out."
private const val MSG_NO_SESSIONS = "That admin has no session to sign out. No change made."
private const val MSG_OWN_SESSIONS = "Manage your own sessions on Account security. No change made."
