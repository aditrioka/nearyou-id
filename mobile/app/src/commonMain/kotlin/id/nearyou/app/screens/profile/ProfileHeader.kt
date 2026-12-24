package id.nearyou.app.screens.profile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import id.nearyou.app.followlist.FollowListTab
import id.nearyou.app.profile.UserProfile
import id.nearyou.app.ui.components.LetterAvatar
import id.nearyou.app.ui.components.PremiumBadgeIcon
import id.nearyou.app.ui.components.groupedCount
import id.nearyou.app.ui.components.localMonthYear
import id.nearyou.app.ui.components.monthShortLabel
import id.nearyou.app.ui.components.rememberSharedLabelSize
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.ic_edit
import id.nearyou.resources.generated.resources.ic_more_vert
import id.nearyou.resources.generated.resources.ic_post_location
import id.nearyou.resources.generated.resources.post_card_handle
import id.nearyou.resources.generated.resources.post_card_meta_separator
import id.nearyou.resources.generated.resources.profile_actions_menu_description
import id.nearyou.resources.generated.resources.profile_block_action
import id.nearyou.resources.generated.resources.profile_edit_action
import id.nearyou.resources.generated.resources.profile_follow
import id.nearyou.resources.generated.resources.profile_followers_open_cd
import id.nearyou.resources.generated.resources.profile_following_open_cd
import id.nearyou.resources.generated.resources.profile_joined
import id.nearyou.resources.generated.resources.profile_premium_badge
import id.nearyou.resources.generated.resources.profile_report_action
import id.nearyou.resources.generated.resources.profile_send_message
import id.nearyou.resources.generated.resources.profile_stat_followers
import id.nearyou.resources.generated.resources.profile_stat_following
import id.nearyou.resources.generated.resources.profile_stat_posts
import id.nearyou.resources.generated.resources.profile_unfollow
import id.nearyou.resources.theme.locationPin
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/**
 * The frame-3 profile header (`mobile-profile-post-tabs` D7): the 84 dp avatar beside the name (+ the Premium
 * badge) and handle; the bio; the location · "Gabung {Mon} {yyyy}" row (the city part hidden when the server
 * omits it, the join part when `joinedAt` is absent or unparseable); the Postingan / Pengikut / Mengikuti stat
 * row (followers / following tappable → the member lists); then the self "Edit Profil" button or the other-user
 * follow / message / kebab row.
 */
@Composable
internal fun ProfileHeader(
    profile: UserProfile,
    followedByViewer: Boolean,
    isFollowInFlight: Boolean,
    onToggleFollow: () -> Unit,
    isOpeningChat: Boolean,
    onSendMessage: (() -> Unit)?,
    onBlock: () -> Unit,
    onReport: () -> Unit,
    onOpenFollowList: (userId: String, tab: FollowListTab) -> Unit,
    onEditProfile: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, top = 16.dp, end = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LetterAvatar(displayName = profile.displayName, username = profile.username, modifier = Modifier.size(84.dp))
            Column(modifier = Modifier.weight(1f)) {
                val spacing = Arrangement.spacedBy(6.dp)
                // With `weight`, the badge wraps below only when the longest word of the name does not fit beside it.
                FlowRow(horizontalArrangement = spacing, itemVerticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = profile.displayName,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (profile.isPremium) {
                        Row(horizontalArrangement = spacing, verticalAlignment = Alignment.CenterVertically) {
                            PremiumBadgeIcon(size = 20.dp)
                            Text(
                                text = stringResource(Res.string.profile_premium_badge),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
                Text(
                    text = stringResource(Res.string.post_card_handle, profile.username),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        if (!profile.bio.isNullOrEmpty()) {
            Text(
                text = profile.bio,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, top = 14.dp, end = 20.dp),
            )
        }
        LocationJoinedRow(
            city = profile.locationCity,
            joinedAt = profile.joinedAt,
            modifier = Modifier.padding(start = 20.dp, top = 8.dp, end = 20.dp),
        )
        // The counts are a read snapshot of public aggregates, never mutated locally; only navigation is emitted
        // (mobile-follow-lists design D3). Postingan is not tappable.
        val followersOpenCd = stringResource(Res.string.profile_followers_open_cd)
        val followingOpenCd = stringResource(Res.string.profile_following_open_cd)
        val postCount = groupedCount(profile.postCount.toLong())
        val followerCount = groupedCount(profile.followerCount.toLong())
        val followingCount = groupedCount(profile.followingCount.toLong())
        val postsLabel = stringResource(Res.string.profile_stat_posts)
        val followersLabel = stringResource(Res.string.profile_stat_followers)
        val followingLabel = stringResource(Res.string.profile_stat_following)
        // At large text the three counts shrink to one size, and so do the labels, instead of breaking inside a word.
        val countSize = rememberSharedLabelSize(listOf(postCount, followerCount, followingCount), statCountStyle)
        val labelSize =
            rememberSharedLabelSize(listOf(postsLabel, followersLabel, followingLabel), MaterialTheme.typography.labelMedium)
        Row(modifier = Modifier.fillMaxWidth().padding(start = 20.dp, top = 18.dp, end = 20.dp).roundedToThirds()) {
            ProfileStat(
                count = postCount,
                label = postsLabel,
                countSize = countSize,
                labelSize = labelSize,
                modifier = Modifier.weight(1f).testTag(PROFILE_STAT_POSTS_TAG),
            )
            ProfileStat(
                count = followerCount,
                label = followersLabel,
                countSize = countSize,
                labelSize = labelSize,
                modifier =
                    Modifier
                        .weight(1f)
                        .testTag(PROFILE_FOLLOWERS_TAG)
                        .clickable { onOpenFollowList(profile.userId, FollowListTab.Followers) }
                        .semantics(mergeDescendants = true) { contentDescription = followersOpenCd },
            )
            ProfileStat(
                count = followingCount,
                label = followingLabel,
                countSize = countSize,
                labelSize = labelSize,
                modifier =
                    Modifier
                        .weight(1f)
                        .testTag(PROFILE_FOLLOWING_TAG)
                        .clickable { onOpenFollowList(profile.userId, FollowListTab.Following) }
                        .semantics(mergeDescendants = true) { contentDescription = followingOpenCd },
            )
        }
        val actionsModifier = Modifier.fillMaxWidth().padding(start = 20.dp, top = 16.dp, end = 20.dp, bottom = 8.dp)
        // profile-edit (mockup frame 3): the self profile's full-width tonal "Edit Profil" button. Self only — the
        // endpoint's isSelf is authoritative.
        if (profile.isSelf) {
            FilledTonalButton(onClick = onEditProfile, modifier = actionsModifier.testTag(PROFILE_EDIT_TAG)) {
                Icon(
                    painter = painterResource(Res.drawable.ic_edit),
                    contentDescription = null,
                    modifier = Modifier.size(ButtonDefaults.IconSize),
                )
                Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                Text(text = stringResource(Res.string.profile_edit_action))
            }
        } else {
            // Other-user actions. A FlowRow so a large font scale wraps the row instead of squeezing the trailing
            // kebab (the Blokir/Laporkan safety entry).
            FlowRow(
                modifier = actionsModifier,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                FollowButton(followedByViewer, isFollowInFlight, onToggleFollow)
                // "Kirim pesan" (profile-send-message): null when no ChatFlow is bound (test graphs). Disabled
                // while the create-or-return is in flight.
                if (onSendMessage != null) {
                    OutlinedButton(
                        onClick = onSendMessage,
                        enabled = !isOpeningChat,
                        modifier = Modifier.testTag(PROFILE_SEND_MESSAGE_TAG),
                    ) {
                        Text(text = stringResource(Res.string.profile_send_message))
                    }
                }
                ProfileActionsMenu(username = profile.username, onBlock = onBlock, onReport = onReport)
            }
        }
    }
}

/** The pin + city · "Gabung {Mon} {yyyy}" row, which wraps between the parts; renders nothing when both are absent. */
@Composable
private fun LocationJoinedRow(
    city: String?,
    joinedAt: String?,
    modifier: Modifier = Modifier,
) {
    val joined = joinedAt?.let(::localMonthYear)
    if (city == null && joined == null) return
    val style = MaterialTheme.typography.bodySmall
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val spacing = Arrangement.spacedBy(5.dp)
    FlowRow(modifier = modifier, horizontalArrangement = spacing, itemVerticalAlignment = Alignment.CenterVertically) {
        if (city != null) {
            Row(horizontalArrangement = spacing, verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painter = painterResource(Res.drawable.ic_post_location),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.locationPin,
                    modifier = Modifier.size(15.dp).testTag(PROFILE_LOCATION_ICON_TAG),
                )
                Text(text = city, style = style, color = color)
            }
        }
        if (city != null && joined != null) {
            Text(text = stringResource(Res.string.post_card_meta_separator), style = style, color = color)
        }
        if (joined != null) {
            Text(
                text = stringResource(Res.string.profile_joined, stringResource(monthShortLabel(joined.first)), joined.second),
                style = style,
                color = color,
                modifier = Modifier.testTag(PROFILE_JOINED_TAG),
            )
        }
    }
}

/** Leaves out the last pixel or two, so three weighted columns are equally wide and arrive at one text size. */
private fun Modifier.roundedToThirds(): Modifier =
    layout { measurable, constraints ->
        val placeable = measurable.measure(Constraints.fixedWidth(constraints.maxWidth / 3 * 3))
        layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
    }

private val statCountStyle: TextStyle
    @Composable get() = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold)

/** One stat column: the grouped count ("1.204") over its label, each on one line at the size it shares with its row. */
@Composable
private fun ProfileStat(
    count: String,
    label: String,
    countSize: TextAutoSize,
    labelSize: TextAutoSize,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Text(
            text = count,
            autoSize = countSize,
            style = statCountStyle,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(end = 8.dp),
        )
        Text(
            text = label,
            autoSize = labelSize,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp, end = 8.dp),
        )
    }
}

@Composable
private fun FollowButton(
    followedByViewer: Boolean,
    isFollowInFlight: Boolean,
    onToggleFollow: () -> Unit,
) {
    if (followedByViewer) {
        OutlinedButton(
            onClick = onToggleFollow,
            enabled = !isFollowInFlight,
            modifier = Modifier.testTag(PROFILE_FOLLOW_TOGGLE_TAG),
        ) {
            Text(text = stringResource(Res.string.profile_unfollow))
        }
    } else {
        Button(
            onClick = onToggleFollow,
            enabled = !isFollowInFlight,
            modifier = Modifier.testTag(PROFILE_FOLLOW_TOGGLE_TAG),
        ) {
            Text(text = stringResource(Res.string.profile_follow))
        }
    }
}

@Composable
private fun ProfileActionsMenu(
    username: String,
    onBlock: () -> Unit,
    onReport: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.testTag(PROFILE_ACTIONS_MENU_TAG),
        ) {
            Icon(
                painter = painterResource(Res.drawable.ic_more_vert),
                contentDescription = stringResource(Res.string.profile_actions_menu_description),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.profile_block_action, username)) },
                onClick = {
                    expanded = false
                    onBlock()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.profile_report_action)) },
                onClick = {
                    expanded = false
                    onReport()
                },
            )
        }
    }
}
