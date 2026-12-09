package id.nearyou.app.admin.routes

import id.nearyou.app.admin.ADMIN_TS_FORMAT
import id.nearyou.app.admin.actionslog.ActionLogCursor
import id.nearyou.app.admin.appealreview.AppealDecisionOutcome
import id.nearyou.app.admin.appealreview.AppealQueueRow
import id.nearyou.app.admin.appealreview.AppealReviewRepository
import id.nearyou.app.admin.auth.AdminAuditLogger
import id.nearyou.app.admin.auth.AdminCsrfGate
import id.nearyou.app.admin.auth.AdminPrincipal
import id.nearyou.app.admin.auth.AdminRoleGate
import id.nearyou.app.common.clientIp
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.auth.principal
import io.ktor.server.pebble.PebbleContent
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import java.util.UUID

/**
 * `GET /admin/appeals` (pending review queue) + `POST /admin/appeals/{id}/approve`
 * + `POST /admin/appeals/{id}/reject` — the admin appeals-review surface
 * (`admin-appeal-review`). All wired INSIDE `authenticate(ADMIN_AUTH_NAME)`, so the
 * `admin-login` session middleware gates them (302 → `/admin/login` when
 * unauthenticated).
 *
 * The WHOLE surface is owner/admin-only ([AdminRoleGate.requireOwnerOrAdmin] — spec
 * `admin-appeal-review` § "Admin appeals-review queue"): approving an appeal lifts a
 * permanent ban, the tier `admin-user-moderation` restricts to owner/admin, so a
 * `moderator` / `read_only` session is 403'd at the GET queue and both POSTs
 * (mirrors `admin-chat-message-redaction`).
 *
 * The two POSTs are state-changing, so they follow the established admin gate order
 * (mirrors [adminReportResolution], design D6): CSRF FIRST
 * ([AdminCsrfGate.validateCsrf] — 403 + `admin_csrf_violation` on miss), THEN the
 * owner/admin role gate, THEN the path UUID (malformed → 400, no write), THEN the
 * repository transaction. Approve/reject are NOT counted by the destructive-action
 * cap (design D6 — approve is restorative, reject alters no user state).
 *
 * Post-Redirect-Get (no-JS path): every decision outcome 303-redirects back to
 * `/admin/appeals`, so the re-queried queue reflects the result (a no-op /
 * not-found simply shows the current pending set). The surface mirrors admin mockup
 * frame 23 (Appeal Review, `dev/mockups/nearyou-admin-mockup.html`, docs/11 §3.6) with
 * plain forms in the report-queue card idiom; HTMX follows the redirect identically.
 *
 * CSAM origin (#632): a row whose appellant's live ban is CSAM-origin carries a "CSAM"
 * chip, and approving it is OWNER-only — enforced in the approve transaction
 * ([AppealDecisionOutcome.ForbiddenCsamOrigin] → 403); the template only mirrors it by
 * swapping the approve form for a hint for any non-owner. Reject stays owner/admin.
 */
fun Route.adminAppealReview(
    repository: AppealReviewRepository,
    auditLogger: AdminAuditLogger,
    layout: AdminLayout,
) {
    get("/appeals") {
        if (!AdminRoleGate.requireOwnerOrAdmin(call)) return@get
        // A malformed/tampered cursor decodes to null → first page (never throws).
        val cursor = ActionLogCursor.decode(call.request.queryParameters["cursor"])
        val page = repository.listPending(pageSize = PAGE_SIZE, cursor = cursor)
        val model =
            buildMap<String, Any> {
                put("rows", page.rows.map { it.toViewMap() })
                put("hasRows", page.rows.isNotEmpty())
                // base64url (no padding) is URL-safe as-is.
                page.nextCursor?.let { put("newerUrl", "/admin/appeals?cursor=${it.encode()}") }
                layout.putShellModel(call, this, pageTitle = "Appeals", activePath = "/admin/appeals")
            }
        call.respond(HttpStatusCode.OK, PebbleContent("appeals.peb", model))
    }

    post("/appeals/{id}/approve") {
        if (!AdminCsrfGate.validateCsrf(call, auditLogger)) return@post
        if (!AdminRoleGate.requireOwnerOrAdmin(call)) return@post
        val appealId =
            call.parseAppealId() ?: run {
                call.respond(HttpStatusCode.BadRequest, MSG_INVALID_ID)
                return@post
            }
        val principal =
            call.principal<AdminPrincipal>() ?: run {
                call.respond(HttpStatusCode.Forbidden)
                return@post
            }
        val outcome =
            repository.approve(
                appealId = appealId,
                actingAdminId = principal.adminId,
                actingAdminRole = principal.role,
                ip = call.clientIp,
                userAgent = call.request.headers[HttpHeaders.UserAgent],
            )
        // A CSAM-origin ban is owner-only to lift (#632): 403, nothing written. Every other
        // outcome (applied, superseded, no-op, not-found) re-renders the queue (PRG).
        if (outcome == AppealDecisionOutcome.ForbiddenCsamOrigin) {
            call.respond(HttpStatusCode.Forbidden, MSG_CSAM_OWNER_ONLY)
            return@post
        }
        call.redirectToQueue()
    }

    post("/appeals/{id}/reject") {
        if (!AdminCsrfGate.validateCsrf(call, auditLogger)) return@post
        if (!AdminRoleGate.requireOwnerOrAdmin(call)) return@post
        val body = AdminCsrfGate.formParametersAfterValidation(call)
        val appealId =
            call.parseAppealId() ?: run {
                call.respond(HttpStatusCode.BadRequest, MSG_INVALID_ID)
                return@post
            }
        val reason = body["reason"]?.trim()?.takeIf { it.isNotEmpty() }
        if (reason != null && reason.length > MAX_REASON) {
            call.respond(HttpStatusCode.BadRequest, MSG_REASON_TOO_LONG)
            return@post
        }
        val principal =
            call.principal<AdminPrincipal>() ?: run {
                call.respond(HttpStatusCode.Forbidden)
                return@post
            }
        repository.reject(
            appealId = appealId,
            actingAdminId = principal.adminId,
            decisionReason = reason,
            ip = call.clientIp,
            userAgent = call.request.headers[HttpHeaders.UserAgent],
        )
        call.redirectToQueue()
    }
}

private fun AppealQueueRow.toViewMap(): Map<String, Any> =
    mapOf(
        "id" to id.toString(),
        "userId" to userId.toString(),
        "actionType" to actionType,
        "appealText" to appealText,
        "createdAt" to ADMIN_TS_FORMAT.format(createdAt),
        "csamOrigin" to csamOrigin,
    )

/** Parse the `{id}` path segment as a UUID; null when malformed (→ 400, no write). */
private fun ApplicationCall.parseAppealId(): UUID? = parameters["id"]?.let { runCatching { UUID.fromString(it) }.getOrNull() }

/** Post-Redirect-Get back to the pending queue (303 SeeOther). */
private suspend fun ApplicationCall.redirectToQueue() {
    response.headers.append(HttpHeaders.Location, "/admin/appeals")
    respond(HttpStatusCode.SeeOther)
}

private const val PAGE_SIZE = 50
private const val MAX_REASON = 1000

private const val MSG_INVALID_ID = "Invalid id."
private const val MSG_REASON_TOO_LONG = "Decision reason must be 1000 characters or fewer."
private const val MSG_CSAM_OWNER_ONLY = "Approving an appeal against a CSAM-origin ban requires the owner role."
