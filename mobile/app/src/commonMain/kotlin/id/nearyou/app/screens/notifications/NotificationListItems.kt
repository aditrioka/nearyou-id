package id.nearyou.app.screens.notifications

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.nearyou.app.ui.components.LetterAvatar
import id.nearyou.app.ui.components.relativeAgeLabel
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
import id.nearyou.resources.theme.onWarningContainer
import id.nearyou.resources.theme.premiumBadge
import id.nearyou.resources.theme.rowMeta
import id.nearyou.resources.theme.rowSmall
import id.nearyou.resources.theme.rowText
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Clock

/** Test tag on an unread row's tinted background, absent on read rows. */
const val NOTIFICATION_UNREAD_TAG: String = "notificationUnread"

/** Test tag on the avatar of the person a row names. */
const val NOTIFICATION_AVATAR_TAG: String = "notificationAvatar"

/** Test tag on a row's per-tap resolving spinner (in place of the type icon while its by-id fetch is in flight). */
const val NOTIFICATION_RESOLVING_TAG: String = "notificationResolving"

/** Test tag on a group header; the full tag is `"$NOTIFICATION_GROUP_HEADER_TAG:<kind name>"`. */
const val NOTIFICATION_GROUP_HEADER_TAG: String = "notificationGroupHeader"

/** A group header (mockup frame 4 `.subhead`): "Baru" in primary, "Sebelumnya" in onSurfaceVariant. */
@Composable
internal fun NotificationGroupHeader(
    kind: NotificationGroupKind,
    modifier: Modifier = Modifier,
) {
    Text(
        text =
            stringResource(
                when (kind) {
                    NotificationGroupKind.NEW -> Res.string.notifications_group_new
                    NotificationGroupKind.EARLIER -> Res.string.notifications_group_earlier
                },
            ),
        style = MaterialTheme.typography.rowSmall,
        fontWeight = FontWeight.Bold,
        color =
            when (kind) {
                NotificationGroupKind.NEW -> MaterialTheme.colorScheme.primary
                NotificationGroupKind.EARLIER -> MaterialTheme.colorScheme.onSurfaceVariant
            },
        modifier =
            modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 6.dp)
                .semantics { heading() }
                .testTag("$NOTIFICATION_GROUP_HEADER_TAG:${kind.name}"),
    )
}

/**
 * One notification row (mockup frame 4): the type icon ([NotificationTypeIcon]), then the type-keyed copy (actor-named
 * when [NotificationRow.actorName] is set, else generic-actor), the optional `body_data` excerpt and the row's age (the
 * compact [relativeAgeLabel]). A row whose copy names someone ([namedActor]) shows that person's avatar on a line above
 * the copy, with the age at its end; otherwise the age stands beside the copy. An unread row has a tinted background,
 * which the "Baru" heading above it says in words. Tapping the row invokes [onTap] (mark-read + deep-link). Renders NO
 * `actor_user_id`/`target_id` UUID (they are not on [NotificationRow]). Tolerates any `type` (unknown → generic copy +
 * generic icon) and a missing excerpt (base copy only) without crash.
 */
@Composable
internal fun NotificationRowItem(
    row: NotificationRow,
    isResolving: Boolean,
    clock: Clock,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val unread =
        if (row.read) {
            Modifier
        } else {
            Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = 0.07f)).testTag(NOTIFICATION_UNREAD_TAG)
        }
    Column(modifier = modifier.fillMaxWidth().then(unread).clickable(onClick = onTap)) {
        Row(
            modifier = Modifier.heightIn(min = 48.dp).padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(modifier = Modifier.padding(top = 2.dp).size(width = 28.dp, height = 24.dp), contentAlignment = Alignment.Center) {
                if (isResolving) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(20.dp).testTag(NOTIFICATION_RESOLVING_TAG))
                } else {
                    NotificationTypeIcon(row.iconKind)
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                val actor = namedActor(row)
                if (actor != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // Decorative: the copy names the person, and VoiceOver reads only five text parts of a row.
                        LetterAvatar(
                            displayName = actor,
                            username = row.actorUsername ?: actor,
                            modifier = Modifier.size(30.dp).testTag(NOTIFICATION_AVATAR_TAG).clearAndSetSemantics {},
                        )
                        Spacer(Modifier.weight(1f))
                        RowAge(row, clock)
                    }
                    RowCopy(row, Modifier.padding(top = 4.dp))
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        RowCopy(row, Modifier.weight(1f))
                        RowAge(row, clock)
                    }
                }
                if (row.excerpt != null) {
                    Text(
                        text = row.excerpt,
                        style = MaterialTheme.typography.rowMeta,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest)
    }
}

@Composable
private fun RowCopy(
    row: NotificationRow,
    modifier: Modifier,
) {
    Text(
        text = notificationCopy(row),
        style = MaterialTheme.typography.rowText,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = modifier,
    )
}

@Composable
private fun RowAge(
    row: NotificationRow,
    clock: Clock,
) {
    Text(
        text = relativeAgeLabel(row.createdAt, clock),
        style = MaterialTheme.typography.rowSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
    )
}

/** Test tag prefix on a row's type icon; the full tag is `"$NOTIFICATION_TYPE_ICON_TAG:<kind name>"`. */
const val NOTIFICATION_TYPE_ICON_TAG: String = "notificationTypeIcon"

/**
 * The row's 24 dp type icon, colored by its family. Decorative: the row copy already names the type, so the icon has no
 * content description; the kind is exposed as a test-only tag suffix.
 */
@Composable
private fun NotificationTypeIcon(kind: NotificationIconKind) {
    val scheme = MaterialTheme.colorScheme
    val (glyph, color) =
        when (kind) {
            NotificationIconKind.LIKE -> Res.drawable.ic_post_like_filled to scheme.locationPin
            NotificationIconKind.REPLY -> Res.drawable.ic_mode_comment to scheme.primary
            NotificationIconKind.FOLLOW -> Res.drawable.ic_person_add_filled to scheme.onSurfaceVariant
            NotificationIconKind.CHAT -> Res.drawable.ic_chat_bubble to scheme.onTertiaryContainer
            NotificationIconKind.HIDDEN -> Res.drawable.ic_visibility_off to scheme.onWarningContainer
            NotificationIconKind.MODERATION -> Res.drawable.ic_block to scheme.onWarningContainer
            NotificationIconKind.PRIVACY -> Res.drawable.ic_privacy_shield to scheme.onWarningContainer
            NotificationIconKind.PREMIUM -> Res.drawable.ic_workspace_premium to scheme.premiumBadge
            NotificationIconKind.GENERIC -> Res.drawable.ic_nav_notifications_filled to scheme.onSurfaceVariant
        }
    Icon(
        painter = painterResource(glyph),
        contentDescription = null,
        tint = color,
        modifier = Modifier.size(24.dp).testTag("$NOTIFICATION_TYPE_ICON_TAG:${kind.name}"),
    )
}
