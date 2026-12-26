package id.nearyou.app.screens.notifications

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import id.nearyou.app.ui.components.localDateLabel
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.notif_account_action_applied
import id.nearyou.resources.generated.resources.notif_appeal_approved
import id.nearyou.resources.generated.resources.notif_appeal_decided
import id.nearyou.resources.generated.resources.notif_appeal_rejected
import id.nearyou.resources.generated.resources.notif_apple_relay_email_changed
import id.nearyou.resources.generated.resources.notif_chat_message
import id.nearyou.resources.generated.resources.notif_chat_message_actor
import id.nearyou.resources.generated.resources.notif_chat_message_redacted
import id.nearyou.resources.generated.resources.notif_data_export_ready
import id.nearyou.resources.generated.resources.notif_followed
import id.nearyou.resources.generated.resources.notif_followed_actor
import id.nearyou.resources.generated.resources.notif_generic
import id.nearyou.resources.generated.resources.notif_post_auto_hidden
import id.nearyou.resources.generated.resources.notif_post_liked
import id.nearyou.resources.generated.resources.notif_post_liked_actor
import id.nearyou.resources.generated.resources.notif_post_replied
import id.nearyou.resources.generated.resources.notif_post_replied_actor
import id.nearyou.resources.generated.resources.notif_privacy_flip_warning
import id.nearyou.resources.generated.resources.notif_privacy_flip_warning_soon
import id.nearyou.resources.generated.resources.notif_subscription_billing_issue
import id.nearyou.resources.generated.resources.notif_subscription_expired
import id.nearyou.resources.generated.resources.notif_username_release_scheduled
import id.nearyou.resources.generated.resources.notif_username_release_scheduled_soon
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * Maps a notification row's `type` wire string to its Bahasa Indonesia copy. The five original types
 * (`post_liked` / `post_replied` / `followed` / `post_auto_hidden` / `chat_message`) plus the six
 * now-emitted types (follow-up #343: `privacy_flip_warning` / `subscription_billing_issue` /
 * `subscription_expired` / `chat_message_redacted` / `account_action_applied` / `data_export_ready`)
 * plus `apple_relay_email_changed` (follow-up #433, the Apple S2S email-relay writer) and
 * `username_release_scheduled` (sent when a Premium user changes their username) get specific copy;
 * `appeal_decided` (#390) is keyed by [NotificationRow.appealDecision] — approved / rejected, or the neutral
 * appeal copy when the decision is absent/unknown; any unknown/future `type` falls back to the generic copy
 * (no crash). `privacy_flip_warning` and `username_release_scheduled` render a date ([NotificationRow.copyDateIso])
 * into their copy, degrading to the dateless `_soon` variant when `body_data` carries none. These are
 * wire-protocol keys matched against `row.type`, NOT rendered UI literals — the rendered text is always a
 * `stringResource`. The four
 * actor-bearing types (`post_liked` / `post_replied` / `followed` / `chat_message`) name the actor via
 * their `*_actor` strings when [NotificationRow.actorName] is set (notification-actor-identity); a null
 * name (system row, or an actor the backend masked) keeps the generic-actor copy.
 */
@Composable
internal fun notificationCopy(row: NotificationRow): AnnotatedString {
    val actorCopy = actorCopy(row.type)
    val name = row.actorName
    return if (actorCopy != null && name != null) actorNamedCopy(actorCopy, name) else AnnotatedString(typeCopy(row))
}

/** The person [notificationCopy] names, or null when it names nobody: the row shows an avatar for this person only. */
internal fun namedActor(row: NotificationRow): String? = row.actorName.takeIf { actorCopy(row.type) != null }

private fun actorCopy(type: String): StringResource? =
    when (type) {
        "post_liked" -> Res.string.notif_post_liked_actor
        "post_replied" -> Res.string.notif_post_replied_actor
        "followed" -> Res.string.notif_followed_actor
        "chat_message" -> Res.string.notif_chat_message_actor
        else -> null
    }

/**
 * The actor-named copy with the name bold at the `%1$s` slot (mockup frame 4). The template is formatted
 * with [NAME_SLOT] to find the slot, so the bold span lands on the placeholder even when the name also
 * occurs in the surrounding copy (e.g. a user named "Pesan").
 */
@Composable
private fun actorNamedCopy(
    res: StringResource,
    name: String,
): AnnotatedString {
    val template = stringResource(res, NAME_SLOT)
    val at = template.indexOf(NAME_SLOT)
    if (at < 0) return AnnotatedString(template)
    return buildAnnotatedString {
        append(template, 0, at)
        // Isolate the name so a right-to-left name (e.g. Jawi script) can't flip the whole line's direction.
        append(FIRST_STRONG_ISOLATE)
        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(name) }
        append(POP_DIRECTIONAL_ISOLATE)
        append(template, at + NAME_SLOT.length, template.length)
    }
}

private const val NAME_SLOT = "\uFFFC"
internal const val FIRST_STRONG_ISOLATE = "\u2068"
internal const val POP_DIRECTIONAL_ISOLATE = "\u2069"

/** The type-keyed copy without an actor name: generic-actor for the social types ("Seseorang …"). */
@Composable
private fun typeCopy(row: NotificationRow): String =
    when (row.type) {
        "post_liked" -> stringResource(Res.string.notif_post_liked)
        "post_replied" -> stringResource(Res.string.notif_post_replied)
        "followed" -> stringResource(Res.string.notif_followed)
        "post_auto_hidden" -> stringResource(Res.string.notif_post_auto_hidden)
        "chat_message" -> stringResource(Res.string.notif_chat_message)
        "privacy_flip_warning" ->
            row.copyDateIso?.let { stringResource(Res.string.notif_privacy_flip_warning, localDateLabel(it)) }
                ?: stringResource(Res.string.notif_privacy_flip_warning_soon)
        "subscription_billing_issue" -> stringResource(Res.string.notif_subscription_billing_issue)
        "subscription_expired" -> stringResource(Res.string.notif_subscription_expired)
        "chat_message_redacted" -> stringResource(Res.string.notif_chat_message_redacted)
        "account_action_applied" -> stringResource(Res.string.notif_account_action_applied)
        "data_export_ready" -> stringResource(Res.string.notif_data_export_ready)
        "apple_relay_email_changed" -> stringResource(Res.string.notif_apple_relay_email_changed)
        "username_release_scheduled" ->
            row.copyDateIso?.let { stringResource(Res.string.notif_username_release_scheduled, localDateLabel(it)) }
                ?: stringResource(Res.string.notif_username_release_scheduled_soon)
        "appeal_decided" ->
            when (row.appealDecision) {
                "approved" -> stringResource(Res.string.notif_appeal_approved)
                "rejected" -> stringResource(Res.string.notif_appeal_rejected)
                else -> stringResource(Res.string.notif_appeal_decided)
            }
        else -> stringResource(Res.string.notif_generic)
    }
