package id.nearyou.app.admin.routes

import id.nearyou.app.admin.ADMIN_TS_FORMAT
import id.nearyou.app.admin.accountsecurity.AccountSecurityRepository
import id.nearyou.app.admin.accountsecurity.Ceremony
import id.nearyou.app.admin.accountsecurity.PasskeyCeremonies
import id.nearyou.app.admin.accountsecurity.RemoveOutcome
import id.nearyou.app.admin.accountsecurity.SessionActor
import id.nearyou.app.admin.auth.AdminAuditLogger
import id.nearyou.app.admin.auth.AdminCsrfGate
import id.nearyou.app.admin.auth.AdminLoginRoutes
import id.nearyou.app.admin.auth.AdminPrincipal
import id.nearyou.app.common.clientIp
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.principal
import io.ktor.server.pebble.PebbleContent
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import java.time.Duration
import java.util.UUID

/**
 * `/admin/security` — the signed-in admin's own passkeys and live sessions
 * (`admin-account-security`, mockup frame 14), for every role. No request field
 * names an admin: every read and write is scoped to the session's own account.
 *
 * Both registration posts are plain forms. The first answers with the confirm
 * step, which carries the WebAuthn options; `admin.js` runs the browser prompt
 * and submits the second. [ceremonies] is null when `ADMIN_WEBAUTHN_ORIGIN` is
 * missing or invalid: the page still works, registration says it is unavailable.
 */
fun Route.accountSecurity(
    repo: AccountSecurityRepository,
    ceremonies: PasskeyCeremonies?,
    auditLogger: AdminAuditLogger,
    layout: AdminLayout,
    passkeyRequired: Boolean,
    sessionIdleTimeout: Duration,
) {
    val view = SecurityView(repo, layout, passkeyRequired, sessionIdleTimeout)

    get("/security") { view.respond(call) }

    post("/security/passkeys/challenge") {
        if (!AdminCsrfGate.validateCsrf(call, auditLogger)) return@post
        val principal = call.principal<AdminPrincipal>() ?: return@post call.respond(HttpStatusCode.Forbidden)
        val label =
            passkeyLabel(AdminCsrfGate.formParametersAfterValidation(call)[FIELD_LABEL])
                ?: return@post view.respond(call, MSG_INVALID_LABEL, status = HttpStatusCode.BadRequest)
        if (ceremonies == null) return@post view.respond(call, MSG_UNAVAILABLE)
        if (!principal.signedInRecently()) return@post view.respond(call, MSG_SIGN_IN_AGAIN)
        val challenge = PasskeyCeremonies.newChallenge()
        val challengeId = repo.issueChallenge(principal.adminId, Ceremony.REGISTRATION, challenge)
        val options =
            ceremonies.creationOptionsJson(
                principal.adminId,
                principal.email,
                principal.displayName,
                challenge,
                repo.passkeys(principal.adminId).map { it.credentialId },
            )
        view.respond(call, pending = PendingPasskey(challengeId, label, options))
    }

    post("/security/passkeys") {
        if (!AdminCsrfGate.validateCsrf(call, auditLogger)) return@post
        val actor = call.sessionActor() ?: return@post call.respond(HttpStatusCode.Forbidden)
        val body = AdminCsrfGate.formParametersAfterValidation(call)
        val label =
            passkeyLabel(body[FIELD_LABEL])
                ?: return@post view.respond(call, MSG_INVALID_LABEL, status = HttpStatusCode.BadRequest)
        if (ceremonies == null) return@post view.respond(call, MSG_UNAVAILABLE)
        val claimed =
            parseUuid(body[FIELD_CHALLENGE_ID])?.let { repo.claimChallenge(it, Ceremony.REGISTRATION, actor.adminId) }
        val passkey = claimed?.let { ceremonies.verifyRegistration(body[FIELD_CREDENTIAL].orEmpty(), it.challenge) }
        if (passkey != null && repo.addPasskey(actor, label, passkey)) {
            view.respondApplied(call, MSG_REGISTERED)
        } else {
            view.respond(call, MSG_NOT_REGISTERED)
        }
    }

    post("/security/passkeys/{id}/remove") {
        if (!AdminCsrfGate.validateCsrf(call, auditLogger)) return@post
        val principal = call.principal<AdminPrincipal>() ?: return@post call.respond(HttpStatusCode.Forbidden)
        val actor = call.sessionActor() ?: return@post call.respond(HttpStatusCode.Forbidden)
        val id = parseUuid(call.parameters["id"]) ?: return@post call.respond(HttpStatusCode.BadRequest, MSG_BAD_ID)
        if (!principal.signedInRecently()) return@post view.respond(call, MSG_SIGN_IN_AGAIN)
        when (repo.removePasskey(actor, id, passkeyRequired)) {
            RemoveOutcome.REMOVED -> view.respondApplied(call, MSG_REMOVED)
            RemoveOutcome.NOT_FOUND -> view.respond(call, MSG_PASSKEY_NOT_FOUND)
            RemoveOutcome.LAST_REQUIRED -> view.respond(call, MSG_LAST_REQUIRED)
        }
    }

    post("/security/sessions/{id}/revoke") {
        if (!AdminCsrfGate.validateCsrf(call, auditLogger)) return@post
        val actor = call.sessionActor() ?: return@post call.respond(HttpStatusCode.Forbidden)
        val id = parseUuid(call.parameters["id"]) ?: return@post call.respond(HttpStatusCode.BadRequest, MSG_BAD_ID)
        when {
            id == actor.sessionId -> view.respond(call, MSG_USE_LOGOUT)
            repo.revokeSession(actor, id, sessionIdleTimeout) -> view.respondApplied(call, MSG_SESSION_REVOKED)
            else -> view.respond(call, MSG_SESSION_NOT_FOUND)
        }
    }
}

/** Trimmed, 1–60 characters, no control characters; null when refused. */
private fun passkeyLabel(raw: String?): String? =
    raw?.trim()?.takeIf { it.codePointCount(0, it.length) in 1..LABEL_MAX && it.none(Char::isISOControl) }

private fun parseUuid(raw: String?): UUID? = raw?.let { runCatching { UUID.fromString(it) }.getOrNull() }

private fun ApplicationCall.isHtmx(): Boolean = request.headers[AdminLoginRoutes.HX_REQUEST_HEADER] == "true"

private fun ApplicationCall.sessionActor(): SessionActor? =
    principal<AdminPrincipal>()?.let { SessionActor(it.adminId, it.sessionId, clientIp, request.headers[HttpHeaders.UserAgent]) }

/** The confirm step of a registration: what the browser needs for its prompt. */
private class PendingPasskey(val challengeId: UUID, val label: String, val optionsJson: String)

/** Renders the page (full) or its `#account-security` fragment (htmx). */
private class SecurityView(
    private val repo: AccountSecurityRepository,
    private val layout: AdminLayout,
    private val passkeyRequired: Boolean,
    private val sessionIdleTimeout: Duration,
) {
    /** PRG for a plain form post; the refreshed fragment for htmx. */
    suspend fun respondApplied(
        call: ApplicationCall,
        message: String,
    ) {
        if (call.isHtmx()) return respond(call, message, applied = true)
        call.response.header(HttpHeaders.Location, PAGE_PATH)
        call.respond(HttpStatusCode.SeeOther)
    }

    suspend fun respond(
        call: ApplicationCall,
        message: String? = null,
        applied: Boolean = false,
        pending: PendingPasskey? = null,
        status: HttpStatusCode = HttpStatusCode.OK,
    ) {
        val principal = call.principal<AdminPrincipal>() ?: return call.respond(HttpStatusCode.Forbidden)
        val passkeys = repo.passkeys(principal.adminId)
        val model =
            buildMap<String, Any> {
                put(
                    "passkeys",
                    passkeys.map {
                        mapOf(
                            "label" to it.label,
                            "addedAt" to ADMIN_TS_FORMAT.format(it.createdAt),
                            "lastUsedAt" to (it.lastUsedAt?.let(ADMIN_TS_FORMAT::format) ?: "—"),
                            "removeAction" to "$PAGE_PATH/passkeys/${it.id}/remove",
                        )
                    },
                )
                put(
                    "sessions",
                    repo.liveSessions(principal.adminId, sessionIdleTimeout).map {
                        mapOf(
                            "startedAt" to ADMIN_TS_FORMAT.format(it.startedAt),
                            "ip" to it.ip,
                            "agent" to agentLabel(it.userAgent),
                            "agentFull" to it.userAgent.orEmpty(),
                            "current" to (it.id == principal.sessionId),
                            "revokeAction" to "$PAGE_PATH/sessions/${it.id}/revoke",
                        )
                    },
                )
                put("restricted", passkeyRequired && passkeys.isEmpty())
                put("idleMinutes", sessionIdleTimeout.toMinutes())
                put("labelMax", LABEL_MAX)
                put("applied", applied)
                message?.let { put("message", it) }
                pending?.let {
                    put("pending", mapOf("challengeId" to it.challengeId.toString(), "label" to it.label, "options" to it.optionsJson))
                }
                if (!call.isHtmx()) layout.putShellModel(call, this, pageTitle = "Account security", activePath = PAGE_PATH)
            }
        call.respond(status, PebbleContent(if (call.isHtmx()) "account-security-content.peb" else "account-security.peb", model))
    }
}

/**
 * "Chrome · macOS" for the sessions list (frame 14). Display only: the first
 * match wins, so browsers that also claim to be Chrome or Safari come first. An
 * agent we do not recognise is shown as it was sent.
 */
internal fun agentLabel(userAgent: String?): String {
    if (userAgent.isNullOrBlank()) return "Unknown"
    val browser = BROWSERS.firstOrNull { it.first in userAgent }?.second ?: return userAgent
    val system = SYSTEMS.firstOrNull { it.first in userAgent }?.second ?: return browser
    return "$browser · $system"
}

private val BROWSERS =
    listOf(
        "Edg" to "Edge",
        "OPR/" to "Opera",
        "Firefox/" to "Firefox",
        "FxiOS/" to "Firefox",
        "CriOS/" to "Chrome",
        "Chrome/" to "Chrome",
        "Safari/" to "Safari",
    )
private val SYSTEMS =
    listOf(
        "iPhone" to "iOS",
        "iPad" to "iPadOS",
        "Android" to "Android",
        "Windows" to "Windows",
        "CrOS" to "ChromeOS",
        "Mac OS X" to "macOS",
        "Linux" to "Linux",
    )

private const val PAGE_PATH = "/admin/security"
private const val FIELD_LABEL = "label"
private const val FIELD_CHALLENGE_ID = "challenge_id"
private const val FIELD_CREDENTIAL = "credential"
private const val LABEL_MAX = 60

private const val MSG_REGISTERED = "Passkey registered. Your other sessions were signed out."
private const val MSG_REMOVED = "Passkey removed. Your other sessions were signed out."
private const val MSG_SESSION_REVOKED = "Session revoked."
private const val MSG_INVALID_LABEL = "Name the passkey with 1 to 60 characters. No change made."
private const val MSG_UNAVAILABLE = "Passkeys are unavailable: the panel's address is not configured. No change made."
private const val MSG_SIGN_IN_AGAIN =
    "Sign out and sign in again to change passkeys (a sign-in from the last 15 minutes is needed). No change made."
private const val MSG_NOT_REGISTERED = "The passkey could not be registered. Start again. No change made."
private const val MSG_PASSKEY_NOT_FOUND = "No matching passkey. No change made."
private const val MSG_LAST_REQUIRED = "You need at least one passkey here. Register another before you remove this one. No change made."
private const val MSG_SESSION_NOT_FOUND = "No matching live session. No change made."
private const val MSG_USE_LOGOUT = "This is your current session. Use Logout to end it. No change made."
private const val MSG_BAD_ID = "Malformed id."
