package id.nearyou.app.screens.notifications

import id.nearyou.app.notifications.NotificationDto
import id.nearyou.app.notifications.NotificationsOutcome
import id.nearyou.app.ui.components.localDateLabel
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The display-only projection of one notification — the PII-stripped model the rows render. It carries
 * ONLY what a row shows: the notification's own [id] (its UUID, NOT actor PII — kept as a stable
 * `LazyColumn` key + the mark-read target), the raw [type] wire string (the row composable maps it to
 * type-keyed `stringResource` copy), a [read] flag derived from `read_at`, and an optional non-PII
 * [excerpt] pulled from `body_data`. There is deliberately NO `actorUserId` and NO `targetId`, so the
 * rendered state STRUCTURALLY cannot leak either UUID (design D4). [flipDeadlineDate] is set ONLY for
 * `privacy_flip_warning` rows (follow-up #343): the device-local date of `body_data.privacy_flip_scheduled_at`,
 * rendered into the type copy so the 72h privacy-downgrade deadline is explicit. [appealDecision] is set ONLY
 * for `appeal_decided` rows (#390): the raw `body_data.decision` string (`approved` / `rejected`), keying the
 * row copy; null when absent or non-string (→ the neutral appeal copy). [actorName] is the actor's
 * display string (notification-actor-identity): the display name, else the username, else null (system row
 * or an actor the backend masked) → the generic "Seseorang …" copy. A display string, never the UUID.
 * [createdAt] is the raw ISO instant, rendered as the row's relative-age time label; [iconKind] keys the row's type icon
 * container (mockup frame 4).
 */
data class NotificationRow(
    val id: String,
    val type: String,
    val read: Boolean,
    val createdAt: String,
    val excerpt: String?,
    val flipDeadlineDate: String? = null,
    val appealDecision: String? = null,
    val actorName: String? = null,
    val iconKind: NotificationIconKind = NotificationIconKind.GENERIC,
)

/**
 * The type icon family of a notification row (mockup frame 4 `.nicon`): the glyph + container colour the row
 * renders. Frame 4 fixes the five social / moderation families (like → coral, reply → primary, follow →
 * secondary, chat → tertiary, auto-hide → warning) plus the amber premium one; the remaining emitted system
 * types join the nearest family, and anything else (incl. unknown future types) is [GENERIC].
 */
enum class NotificationIconKind { LIKE, REPLY, FOLLOW, CHAT, HIDDEN, MODERATION, PRIVACY, PREMIUM, GENERIC }

/** Maps a `type` wire string to its [NotificationIconKind]; never throws (unknown → [NotificationIconKind.GENERIC]). */
fun notificationIconKind(type: String): NotificationIconKind =
    when (type) {
        "post_liked" -> NotificationIconKind.LIKE
        "post_replied" -> NotificationIconKind.REPLY
        "followed" -> NotificationIconKind.FOLLOW
        "chat_message", "chat_message_redacted" -> NotificationIconKind.CHAT
        "post_auto_hidden" -> NotificationIconKind.HIDDEN
        "account_action_applied" -> NotificationIconKind.MODERATION
        "privacy_flip_warning" -> NotificationIconKind.PRIVACY
        "subscription_billing_issue", "subscription_expired" -> NotificationIconKind.PREMIUM
        else -> NotificationIconKind.GENERIC
    }

/** The `body_data` keys that carry a human-readable excerpt (content, never PII). The first present
 *  string value is shown under the type copy; an absent/empty key yields no excerpt (base copy only). */
private val EXCERPT_KEYS = listOf("post_excerpt", "reply_excerpt", "preview")

private fun extractExcerpt(bodyData: JsonElement): String? {
    val obj = bodyData as? JsonObject ?: return null
    for (key in EXCERPT_KEYS) {
        val primitive = obj[key] as? JsonPrimitive ?: continue
        if (!primitive.isString) continue
        val content = primitive.content
        if (content.isNotBlank()) return content
    }
    return null
}

/** `privacy_flip_warning` only: the device-local date of `body_data.privacy_flip_scheduled_at`, via the
 *  shared [localDateLabel]. Null for every other type and for an absent/non-string/blank value, in which
 *  case the row falls back to the dateless `notif_privacy_flip_warning_soon` copy (no crash). */
private fun extractFlipDeadlineDate(
    type: String,
    bodyData: JsonElement,
): String? {
    if (type != "privacy_flip_warning") return null
    val primitive = (bodyData as? JsonObject)?.get("privacy_flip_scheduled_at") as? JsonPrimitive ?: return null
    if (!primitive.isString) return null
    return localDateLabel(primitive.content).takeIf { it.isNotBlank() }
}

/** `appeal_decided` only: the string `body_data.decision`, else null. */
private fun extractAppealDecision(
    type: String,
    bodyData: JsonElement,
): String? {
    if (type != "appeal_decided") return null
    val primitive = (bodyData as? JsonObject)?.get("decision") as? JsonPrimitive ?: return null
    return primitive.content.takeIf { primitive.isString }
}

private fun NotificationDto.toRow(): NotificationRow =
    NotificationRow(
        id = id,
        type = type,
        read = readAt != null,
        createdAt = createdAt,
        // body_data excerpt only (post/reply text or chat preview) — NEVER actor_user_id / target_id.
        excerpt = extractExcerpt(bodyData),
        flipDeadlineDate = extractFlipDeadlineDate(type, bodyData),
        appealDecision = extractAppealDecision(type, bodyData),
        actorName = actorDisplayName?.takeIf { it.isNotBlank() } ?: actorUsername?.takeIf { it.isNotBlank() },
        iconKind = notificationIconKind(type),
    )

/** The list's group headers (mockup frame 4 `.subhead`): [NEW] "Baru" = the unread rows, [EARLIER] "Sebelumnya" = read. */
enum class NotificationGroupKind { NEW, EARLIER }

/** One headed group of rows, in the server's newest-first order. */
data class NotificationGroup(
    val kind: NotificationGroupKind,
    val rows: List<NotificationRow>,
)

/**
 * Splits [rows] into the frame-4 groups: the unread rows under [NotificationGroupKind.NEW], then the read rows under
 * [NotificationGroupKind.EARLIER], each keeping the server's newest-first order. An empty group is omitted (no
 * header without rows), so an all-read inbox shows only "Sebelumnya" and an all-unread one only "Baru". A row
 * marked read moves to "Sebelumnya" on the next projection.
 */
fun groupNotificationRows(rows: List<NotificationRow>): List<NotificationGroup> {
    val (unread, read) = rows.partition { !it.read }
    return listOfNotNull(
        unread.takeIf { it.isNotEmpty() }?.let { NotificationGroup(NotificationGroupKind.NEW, it) },
        read.takeIf { it.isNotEmpty() }?.let { NotificationGroup(NotificationGroupKind.EARLIER, it) },
    )
}

/**
 * Pure, Compose-free projection of the notifications screen UI state, mirroring `globalTimelineUiState`.
 * The four states are deterministic functions of the [NotificationsOutcome] + in-flight flag (no
 * wall-clock / platform dependency), and carry NO PII — [Content] rows are [NotificationRow] (actor /
 * target UUIDs already dropped). There are NO rate-limit states (the notifications read endpoint carries
 * no per-endpoint rate limit / `upsell`).
 */
sealed interface NotificationsUiState {
    /** Fetch in-flight (incl. the pre-first-load window) → skeleton + loading copy. */
    data object Loading : NotificationsUiState

    /** `Loaded`, non-empty items → the notification-row list, rendered as [groups] (built once, here in the
     *  projection, never re-derived in the composable). */
    data class Content(val rows: List<NotificationRow>) : NotificationsUiState {
        val groups: List<NotificationGroup> = groupNotificationRows(rows)
    }

    /** `Loaded`, empty items → the "Belum ada notifikasi" empty copy. */
    data object Empty : NotificationsUiState

    /** `NetworkError` or retryable `Error` → network copy + a retry control. */
    data object Error : NotificationsUiState

    /** `SessionExpired` (terminal 401) → a neutral redirect placeholder (NO retry, NOT the connectivity
     *  copy) for the sub-second window before the `SessionInvalidator` re-route reaches `SignInScreen`. */
    data object SessionRedirect : NotificationsUiState
}

/**
 * Maps the current [outcome] (null = not yet loaded) + [isInitialLoad] to the screen state. Exhaustive
 * over [NotificationsOutcome] — no generic fallthrough (design D8):
 *
 * - initial load (or not-yet-loaded) ⇒ [Loading] (the skeleton).
 * - `Loaded` empty ⇒ [Empty]; `Loaded` non-empty ⇒ [Content].
 * - `NetworkError` / `Error` ⇒ [Error].
 *
 * A REFRESH deliberately does NOT map to [Loading]: the prior outcome stays mounted (the list keeps
 * rendering) and only the pull-to-refresh indicator spins — the canonical mobile-design-system
 * "list loading and refresh" split the timelines use (2026-06-10 audit, finding 05-#2; previously the
 * single `inFlight` flag collapsed Content back to the skeleton mid-refresh).
 */
fun notificationsUiState(
    outcome: NotificationsOutcome?,
    isInitialLoad: Boolean,
): NotificationsUiState {
    if (isInitialLoad) return NotificationsUiState.Loading
    return when (outcome) {
        null -> NotificationsUiState.Loading
        is NotificationsOutcome.Loaded -> {
            val rows = outcome.items.map { it.toRow() }
            if (rows.isEmpty()) NotificationsUiState.Empty else NotificationsUiState.Content(rows)
        }
        NotificationsOutcome.NetworkError, NotificationsOutcome.Error -> NotificationsUiState.Error
        NotificationsOutcome.SessionExpired -> NotificationsUiState.SessionRedirect
    }
}
