package id.nearyou.app.admin.routes

import id.nearyou.app.admin.ADMIN_TS_FORMAT
import id.nearyou.app.admin.actionslog.ActionLogCursor
import id.nearyou.app.admin.moderationqueue.ModerationQueueListRepository
import id.nearyou.app.admin.moderationqueue.ModerationQueueQuery
import id.nearyou.app.admin.moderationqueue.ModerationQueueRow
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.pebble.PebbleContent
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import java.net.URLEncoder

/**
 * `GET /admin/moderation-queue` — the moderation-queue viewer (`admin-moderation-
 * queue` capability). Lists `moderation_queue` rows themselves, report or no
 * report, so system-flagged rows (Layer-3 AutoHide/FlagOnly, `uu_ite`,
 * `area_spam`, login anomaly) are reviewable (#624, #438).
 *
 * Wired INSIDE `authenticate(ADMIN_AUTH_NAME)` (302 → `/admin/login` when
 * unauthenticated); any admin role may view, like `/admin/reports`. Read-only:
 * only GET; the in-row forms post to the shared `POST /admin/moderation-queue/
 * {id}/resolve` ([adminReportResolution]) with `surface=moderation-queue`, which
 * re-renders this surface via [respondModerationQueueView]. Dual-mode render
 * (HTMX fragment vs full page) and lenient filters mirror [adminReportQueue].
 * Reads write no audit row.
 */
fun Route.adminModerationQueue(
    repo: ModerationQueueListRepository,
    layout: AdminLayout,
) {
    get("/moderation-queue") {
        val params = call.request.queryParameters
        val filters = parseModerationQueueFilters { params[it] }
        call.renderModerationQueue(repo, layout, filters, ActionLogCursor.decode(params["cursor"]), message = null)
    }
}

/**
 * The resolve route's response when the form came from this surface (design
 * D5). [message] null = success: HTMX → re-queried fragment, no-JS → 303 to the
 * filtered listing. Non-null = no-op / in-band rejection: fragment (HTMX) or
 * full page (no-JS) carrying the message.
 */
internal suspend fun ApplicationCall.respondModerationQueueView(
    repo: ModerationQueueListRepository,
    layout: AdminLayout,
    filters: ModerationQueueFilters,
    message: String?,
) {
    if (message == null && request.headers[HX_REQUEST_HEADER] != "true") {
        response.headers.append(HttpHeaders.Location, filters.url())
        respond(HttpStatusCode.SeeOther)
        return
    }
    renderModerationQueue(repo, layout, filters, cursor = null, message = message)
}

private suspend fun ApplicationCall.renderModerationQueue(
    repo: ModerationQueueListRepository,
    layout: AdminLayout,
    filters: ModerationQueueFilters,
    cursor: ActionLogCursor?,
    message: String?,
) {
    val page = repo.query(filters.toQuery(cursor))
    val isHtmx = request.headers[HX_REQUEST_HEADER] == "true"
    val model =
        buildMap<String, Any> {
            put("rows", page.rows.map { it.toViewMap() })
            put("hasRows", page.rows.isNotEmpty())
            put("filters", filters.echo.toMap())
            page.nextCursor?.let { put("olderUrl", filters.url(it.encode())) }
            message?.let { put("message", it) }
            if (!isHtmx) {
                layout.putShellModel(
                    this@renderModerationQueue,
                    this,
                    pageTitle = "Moderation queue",
                    activePath = MODERATION_QUEUE_PATH,
                )
            }
        }
    respond(
        HttpStatusCode.OK,
        PebbleContent(if (isHtmx) "moderation-queue-table.peb" else "moderation-queue.peb", model),
    )
}

/**
 * Parsed, canonical filter set, shared by the GET listing (query params) and the
 * resolve route's re-render (the form's hidden inputs) so both apply identical
 * semantics. Lenient: trimmed, blank-dropped, width-capped; out-of-enum values
 * bind as zero-match literals downstream.
 */
internal data class ModerationQueueFilters(
    val status: String?,
    val trigger: String?,
    val targetType: String?,
) {
    val echo: List<Pair<String, String>> =
        listOfNotNull(
            status?.let { "status" to it },
            trigger?.let { "trigger" to it },
            targetType?.let { "target_type" to it },
        )

    fun toQuery(cursor: ActionLogCursor?) = ModerationQueueQuery(status, trigger, targetType, cursor)

    /** The listing URL carrying these filters (+ an optional encoded cursor). */
    fun url(cursor: String? = null): String {
        val pairs = if (cursor == null) echo else echo + ("cursor" to cursor)
        if (pairs.isEmpty()) return MODERATION_QUEUE_PATH
        return MODERATION_QUEUE_PATH + "?" +
            pairs.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, Charsets.UTF_8)}" }
    }
}

internal fun parseModerationQueueFilters(get: (String) -> String?): ModerationQueueFilters {
    fun field(
        name: String,
        max: Int,
    ) = get(name)?.trim()?.takeIf { it.isNotEmpty() }?.take(max)
    return ModerationQueueFilters(
        status = field("status", STATUS_MAX),
        trigger = field("trigger", TRIGGER_MAX),
        targetType = field("target_type", TARGET_TYPE_MAX),
    )
}

/** Row → template model. Pebble autoescapes every value on output. */
private fun ModerationQueueRow.toViewMap(): Map<String, Any?> =
    mapOf(
        "id" to id.toString(),
        "createdAt" to ADMIN_TS_FORMAT.format(createdAt),
        "targetType" to targetType,
        "targetId" to targetId.toString(),
        "trigger" to trigger,
        "priority" to priority,
        "status" to status,
        "resolution" to resolution,
        "notes" to notes,
        "reportCount" to reportCount,
        "actionUserId" to actionUserId?.toString(),
        "targetState" to targetState.label,
    )

internal const val MODERATION_QUEUE_PATH = "/admin/moderation-queue"
private const val HX_REQUEST_HEADER = "HX-Request"
private const val STATUS_MAX = 16 // VARCHAR(16)
private const val TRIGGER_MAX = 32 // VARCHAR(32)
private const val TARGET_TYPE_MAX = 16 // VARCHAR(16)
