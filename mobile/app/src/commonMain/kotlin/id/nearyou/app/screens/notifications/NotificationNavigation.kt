package id.nearyou.app.screens.notifications

import id.nearyou.app.notifications.NotificationsFlow
import id.nearyou.app.notifications.PartnerResolution
import id.nearyou.app.post.PostTargetResolution
import id.nearyou.app.screens.home.PostDetailTarget
import id.nearyou.app.screens.home.toPostDetailTarget
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * The ONE shared notification deep-link resolver (`mobile-notifications-list`, lifted to a shared
 * commonMain surface by `mobile-push-message-handling` task 4.1 so the push-tap path feeds the SAME
 * resolution — docs/11 §2.8 anti-patchwork: no second resolver). Consumed by NotificationsViewModel
 * (the in-app list row tap) and PushTapNavigationEffect (the notification tap on both platforms).
 */

/** Pre-fetch resolution of a notification's destination (the pure [resolveNotificationNavIntent] output). */
sealed interface NotificationNavIntent {
    /** [focusReplyId] = `body_data.reply_id` (`post_replied`) — the reply post detail scrolls to, or null. */
    data class OpenPost(val postId: String, val focusReplyId: String? = null) : NotificationNavIntent

    /** `reply` target (`post_auto_hidden` on a reply) — opens the PARENT post, focused on [replyId]. */
    data class OpenReply(val replyId: String) : NotificationNavIntent

    data class OpenProfile(val userId: String) : NotificationNavIntent

    data class OpenChat(val conversationId: String, val actorUserId: String) : NotificationNavIntent

    /** Actor-less `chat_message_redacted` — the partner comes from the by-id conversation read. */
    data class OpenRedactedChat(val conversationId: String) : NotificationNavIntent

    /** `appeal_decided` → the appeal screen, which reads the caller's own status (no payload, no fetch). */
    data object OpenAppeal : NotificationNavIntent

    data object None : NotificationNavIntent
}

/**
 * Pure mapping of a notification's canonical addressing to a typed nav intent (PII-free; no fetch).
 * `post` target → post detail by [targetId] (focused on `body_data.reply_id` when present — `post_replied`);
 * `reply` target → the parent post via the by-id reply read, focused on the reply; `message` target + a
 * `conversation_id` in [bodyData] → chat thread (with an actor: `chat_message`; actor=NULL:
 * `chat_message_redacted`, partner via the by-id conversation read); `appeal` target (`appeal_decided`) →
 * the appeal screen; null target + actor = `followed` → profile; unknown/future target types → none.
 */
fun resolveNotificationNavIntent(
    targetType: String?,
    targetId: String?,
    actorUserId: String?,
    bodyData: JsonElement,
): NotificationNavIntent {
    // Every id below becomes a URL path segment (or a route key), and a push tap can carry an arbitrary
    // payload: a path-unsafe id is treated as missing, so no request is ever built from it.
    val safeTargetId = targetId.pathSafe()
    val safeActorId = actorUserId.pathSafe()
    return when (targetType) {
        "post" ->
            safeTargetId?.let { NotificationNavIntent.OpenPost(it, focusReplyId = bodyString(bodyData, "reply_id")) }
                ?: NotificationNavIntent.None
        "reply" -> safeTargetId?.let { NotificationNavIntent.OpenReply(it) } ?: NotificationNavIntent.None
        "message" -> {
            // chat_message has an actor (= the 1:1 sender = partner); chat_message_redacted has actor=NULL
            // and resolves its partner from the conversation read. A row missing conversation_id → None.
            val conversationId = bodyString(bodyData, "conversation_id")
            // Keyed on the RAW actor so a present-but-unsafe actor goes nowhere (never the redacted path).
            when {
                conversationId == null -> NotificationNavIntent.None
                actorUserId != null -> safeActorId?.let { NotificationNavIntent.OpenChat(conversationId, it) } ?: NotificationNavIntent.None
                else -> NotificationNavIntent.OpenRedactedChat(conversationId)
            }
        }
        // appeal_decided → the appeal screen; the target_id appeal UUID is NOT a route key (the screen
        // reads the caller's own latest appeal status).
        "appeal" -> NotificationNavIntent.OpenAppeal
        // null target + actor present = `followed` (the only such type in the V10 catalog) → profile.
        null -> safeActorId?.let { NotificationNavIntent.OpenProfile(it) } ?: NotificationNavIntent.None
        // Any unknown/future target_type → no destination.
        else -> NotificationNavIntent.None
    }
}

// ponytail: a path-safe charset guard, not strict UUID parsing (the server 400s / 404s any non-UUID id anyway);
// it only has to stop `..` / `/` / `%` from reaching a URL path.
private val PATH_SAFE_ID = Regex("[A-Za-z0-9_-]{1,64}")

private fun String?.pathSafe(): String? = this?.takeIf { PATH_SAFE_ID.matches(it) }

/** A path-safe string field of the wire `body_data` object, or null (missing / non-string / unsafe). */
private fun bodyString(
    bodyData: JsonElement,
    key: String,
): String? {
    val obj = bodyData as? JsonObject ?: return null
    val primitive = obj[key] as? JsonPrimitive ?: return null
    if (!primitive.isString) return null
    return primitive.content.pathSafe()
}

/**
 * The consumed-once deep-link target the consumers forward to the matching nav push. Carries display
 * payload only — [Profile.userId] / [ChatThread.conversationId] are route keys (never rendered), and
 * the chat partner fields are display strings (no UUID).
 */
sealed interface NotificationNavTarget {
    data class Post(val target: PostDetailTarget) : NotificationNavTarget

    data class Profile(val userId: String) : NotificationNavTarget

    data class ChatThread(
        val conversationId: String,
        val partnerUsername: String,
        val partnerDisplayName: String,
        val partnerIsPremium: Boolean = false,
    ) : NotificationNavTarget

    /** The appeal screen (`AppealRoute`) — no payload. */
    data object Appeal : NotificationNavTarget
}

/**
 * The fetch-following half of the shared resolution: [NotificationNavIntent] → [NotificationNavTarget]
 * via [NotificationsFlow] (`mobile-notifications-deep-link-targets` behavior inherited verbatim —
 * `post` → full-projection fetch (Unavailable → [Resolution.Unavailable], no nav); chat → partner
 * display-identity fetch whose failure still opens the thread with blank partner fields). Reply targets and
 * the actor-less redacted chat resolve through their by-id reads (`notification-reply-and-redaction-deep-link`).
 */
class NotificationNavTargetResolver(
    private val flow: NotificationsFlow,
) {
    sealed interface Resolution {
        data class Target(val target: NotificationNavTarget) : Resolution

        /** A by-id read failed (gone / hidden / blocked / no longer a participant / IO): no navigation; the
         *  list shows the [kind]'s "tidak tersedia" copy, a push tap only opens the app. */
        data class Unavailable(val kind: UnavailableTarget) : Resolution

        data object None : Resolution
    }

    suspend fun resolve(intent: NotificationNavIntent): Resolution =
        when (intent) {
            is NotificationNavIntent.OpenProfile ->
                Resolution.Target(NotificationNavTarget.Profile(intent.userId))
            NotificationNavIntent.OpenAppeal -> Resolution.Target(NotificationNavTarget.Appeal)
            is NotificationNavIntent.OpenPost -> flow.resolvePostTarget(intent.postId).toPostResolution(intent.focusReplyId)
            is NotificationNavIntent.OpenReply -> flow.resolveReplyParent(intent.replyId).toPostResolution(intent.replyId)
            is NotificationNavIntent.OpenRedactedChat ->
                when (val partner = flow.resolveConversationPartner(intent.conversationId)) {
                    is PartnerResolution.Resolved ->
                        Resolution.Target(
                            NotificationNavTarget.ChatThread(
                                intent.conversationId,
                                partner.username,
                                partner.displayName,
                                partner.isPremium,
                            ),
                        )
                    // Unlike chat_message, NO blank-partner fallback: a failed conversation read means the
                    // caller can no longer load the thread (unknown / left / IO).
                    PartnerResolution.Unavailable -> Resolution.Unavailable(UnavailableTarget.CONVERSATION)
                }
            is NotificationNavIntent.OpenChat ->
                Resolution.Target(
                    when (val partner = flow.resolvePartner(intent.actorUserId)) {
                        is PartnerResolution.Resolved ->
                            NotificationNavTarget.ChatThread(
                                intent.conversationId,
                                partner.username,
                                partner.displayName,
                                partner.isPremium,
                            )
                        // A failed partner lookup does NOT block the (valid) conversation — open
                        // the thread with blank partner fields (top bar degrades to placeholder).
                        PartnerResolution.Unavailable -> NotificationNavTarget.ChatThread(intent.conversationId, "", "")
                    },
                )
            NotificationNavIntent.None -> Resolution.None
        }

    private fun PostTargetResolution.toPostResolution(focusReplyId: String?): Resolution =
        when (this) {
            is PostTargetResolution.Resolved ->
                Resolution.Target(NotificationNavTarget.Post(toPostDetailTarget().copy(focusReplyId = focusReplyId)))
            PostTargetResolution.Unavailable -> Resolution.Unavailable(UnavailableTarget.POST)
        }
}

/** Which "tidak tersedia" affordance a failed by-id resolution shows (post / reply → POST; redacted chat →
 *  CONVERSATION). */
enum class UnavailableTarget { POST, CONVERSATION }
