package id.nearyou.app.screens.notifications

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.nearyou.app.ui.components.relativeDayTimeLabel
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.ic_block
import id.nearyou.resources.generated.resources.ic_chat_bubble
import id.nearyou.resources.generated.resources.ic_mode_comment
import id.nearyou.resources.generated.resources.ic_nav_notifications_filled
import id.nearyou.resources.generated.resources.ic_person_add_filled
import id.nearyou.resources.generated.resources.ic_post_like_filled
import id.nearyou.resources.generated.resources.ic_privacy_shield
import id.nearyou.resources.generated.resources.ic_visibility_off
import id.nearyou.resources.generated.resources.ic_workspace_premium
import id.nearyou.resources.generated.resources.notifications_group_earlier
import id.nearyou.resources.generated.resources.notifications_group_new
import id.nearyou.resources.theme.locationPin
import id.nearyou.resources.theme.locationPinContainer
import id.nearyou.resources.theme.onWarningContainer
import id.nearyou.resources.theme.premiumBadge
import id.nearyou.resources.theme.premiumBadgeContainer
import id.nearyou.resources.theme.warningContainer
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Clock

/** Test tag on a row's unread indicator dot — present on unread rows, absent on read rows (the
 *  read/unread visual-distinction signal the screen test asserts). */
const val NOTIFICATION_UNREAD_DOT_TAG: String = "notificationUnreadDot"

/** Test tag on a row's per-tap resolving spinner (shown while its deep-link by-id fetch is in flight). */
const val NOTIFICATION_RESOLVING_TAG: String = "notificationResolving"

/** Test tag on a group header; the full tag is `"$NOTIFICATION_GROUP_HEADER_TAG:<kind name>"`. */
const val NOTIFICATION_GROUP_HEADER_TAG: String = "notificationGroupHeader"

/** A group header (mockup frame 4 `.subhead`): "Baru" in primary, "Sebelumnya" in onSurfaceVariant. */
@Composable
internal fun NotificationGroupHeader(kind: NotificationGroupKind) {
    Text(
        text =
            stringResource(
                when (kind) {
                    NotificationGroupKind.NEW -> Res.string.notifications_group_new
                    NotificationGroupKind.EARLIER -> Res.string.notifications_group_earlier
                },
            ),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
        color =
            when (kind) {
                NotificationGroupKind.NEW -> MaterialTheme.colorScheme.primary
                NotificationGroupKind.EARLIER -> MaterialTheme.colorScheme.onSurfaceVariant
            },
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp)
                .semantics { heading() }
                .testTag("$NOTIFICATION_GROUP_HEADER_TAG:${kind.name}"),
    )
}

/**
 * One notification row (mockup frame 4 `.nitem`): the type icon in its 40dp tinted circle ([NotificationTypeIcon]),
 * the type-keyed copy (actor-named when [NotificationRow.actorName] is set, else generic-actor), the optional
 * `body_data` excerpt, and the row's day/time label ([relativeDayTimeLabel], the conversation-row idiom). An
 * unread row carries the read/unread distinction twice: a `surfaceContainerLow` tint and a trailing primary dot,
 * both gone once read. Tapping the row invokes [onTap] (mark-read + deep-link). Renders NO
 * `actor_user_id`/`target_id` UUID (they are not on [NotificationRow]). Tolerates any `type` (unknown → generic
 * copy + generic icon) and a missing excerpt (base copy only) without crash.
 */
@Composable
internal fun NotificationRowItem(
    row: NotificationRow,
    isResolving: Boolean,
    clock: Clock,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .then(if (row.read) Modifier else Modifier.background(MaterialTheme.colorScheme.surfaceContainerLow))
                .clickable(onClick = onTap)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        NotificationTypeIcon(row.iconKind)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = notificationCopy(row),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (row.excerpt != null) {
                Text(
                    text = row.excerpt,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            Text(
                text = relativeDayTimeLabel(row.createdAt, clock.now()),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        // Per-tap resolving spinner: shown on the tapped row while its deep-link by-id fetch is in flight.
        if (isResolving) {
            CircularProgressIndicator(
                strokeWidth = 2.dp,
                modifier = Modifier.padding(top = 12.dp).size(16.dp).testTag(NOTIFICATION_RESOLVING_TAG),
            )
        }
        // Unread indicator: a primary dot centred on the icon, present only on unread rows. Decorative (the
        // read/unread state is conveyed by the dot's presence and the row tint) → no contentDescription.
        if (!row.read) {
            Box(
                modifier =
                    Modifier
                        .padding(top = 16.dp)
                        .size(8.dp)
                        .testTag(NOTIFICATION_UNREAD_DOT_TAG)
                        .background(MaterialTheme.colorScheme.primary, CircleShape),
            )
        }
    }
}

/** Test tag prefix on a row's type icon container; the full tag is `"$NOTIFICATION_TYPE_ICON_TAG:<kind name>"`. */
const val NOTIFICATION_TYPE_ICON_TAG: String = "notificationTypeIcon"

/**
 * The row's type icon (mockup frame 4 `.nicon`): a filled Material glyph (20dp) centred in a 40dp circle whose
 * container / content colours key the type family. Decorative: the row copy already names the type, so the icon
 * has no content description; the kind is exposed as a test-only tag suffix.
 */
@Composable
private fun NotificationTypeIcon(kind: NotificationIconKind) {
    val scheme = MaterialTheme.colorScheme
    val (glyph, container, content) =
        when (kind) {
            NotificationIconKind.LIKE -> Triple(Res.drawable.ic_post_like_filled, scheme.locationPinContainer, scheme.locationPin)
            NotificationIconKind.REPLY -> Triple(Res.drawable.ic_mode_comment, scheme.primaryContainer, scheme.onPrimaryContainer)
            NotificationIconKind.FOLLOW -> Triple(Res.drawable.ic_person_add_filled, scheme.secondaryContainer, scheme.onSecondaryContainer)
            NotificationIconKind.CHAT -> Triple(Res.drawable.ic_chat_bubble, scheme.tertiaryContainer, scheme.onTertiaryContainer)
            NotificationIconKind.HIDDEN -> Triple(Res.drawable.ic_visibility_off, scheme.warningContainer, scheme.onWarningContainer)
            NotificationIconKind.MODERATION -> Triple(Res.drawable.ic_block, scheme.warningContainer, scheme.onWarningContainer)
            NotificationIconKind.PRIVACY -> Triple(Res.drawable.ic_privacy_shield, scheme.warningContainer, scheme.onWarningContainer)
            NotificationIconKind.PREMIUM ->
                Triple(Res.drawable.ic_workspace_premium, scheme.premiumBadgeContainer, scheme.premiumBadge)
            NotificationIconKind.GENERIC ->
                Triple(Res.drawable.ic_nav_notifications_filled, scheme.surfaceContainerHigh, scheme.onSurfaceVariant)
        }
    Box(
        modifier =
            Modifier
                .size(40.dp)
                .background(container, CircleShape)
                .testTag("$NOTIFICATION_TYPE_ICON_TAG:${kind.name}"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painter = painterResource(glyph), contentDescription = null, tint = content, modifier = Modifier.size(20.dp))
    }
}
