package id.nearyou.app.screens.profile

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.nearyou.app.followlist.FollowListTab
import id.nearyou.app.profile.UserProfile
import id.nearyou.app.ui.components.FollowToggle
import id.nearyou.app.ui.components.LetterAvatar
import id.nearyou.app.ui.components.PillButton
import id.nearyou.app.ui.components.PremiumBadgeIcon
import id.nearyou.app.ui.components.groupedCount
import id.nearyou.app.ui.components.localMonthYear
import id.nearyou.app.ui.components.monthShortLabel
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.ic_action_settings
import id.nearyou.resources.generated.resources.ic_more_vert
import id.nearyou.resources.generated.resources.ic_post_location
import id.nearyou.resources.generated.resources.ic_send
import id.nearyou.resources.generated.resources.post_card_handle
import id.nearyou.resources.generated.resources.post_card_meta_separator
import id.nearyou.resources.generated.resources.profile_actions_menu_description
import id.nearyou.resources.generated.resources.profile_block_action
import id.nearyou.resources.generated.resources.profile_edit_action
import id.nearyou.resources.generated.resources.profile_followers_open_cd
import id.nearyou.resources.generated.resources.profile_following_open_cd
import id.nearyou.resources.generated.resources.profile_joined
import id.nearyou.resources.generated.resources.profile_report_action
import id.nearyou.resources.generated.resources.profile_send_message
import id.nearyou.resources.generated.resources.profile_settings_action
import id.nearyou.resources.generated.resources.profile_stat_followers
import id.nearyou.resources.generated.resources.profile_stat_following
import id.nearyou.resources.generated.resources.profile_stat_posts
import id.nearyou.resources.theme.locationPin
import id.nearyou.resources.theme.rowMeta
import id.nearyou.resources.theme.rowText
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/**
 * The first part of the frame-3 header: the avatar with [actions] on its right (below it when they do not fit), then
 * the name with the Premium star. A list item of its own: once it is scrolled away the bar shows the name.
 */
@Composable
internal fun ProfileIdentity(
    profile: UserProfile,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit,
) {
    Column(modifier = modifier.padding(horizontal = 16.dp)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            LetterAvatar(
                displayName = profile.displayName,
                username = profile.username,
                modifier = Modifier.size(PROFILE_AVATAR_SIZE),
                initialsStyle = MaterialTheme.typography.headlineSmall,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = actions,
            )
        }
        Row(
            modifier = Modifier.padding(top = 8.dp).semantics(mergeDescendants = true) { heading() },
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = profile.displayName,
                style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.ExtraBold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (profile.isPremium) PremiumBadgeIcon(size = 18.dp)
        }
    }
}

/** The avatar of the profile header and of the editor. */
internal val PROFILE_AVATAR_SIZE = 68.dp

/**
 * The second part: handle, bio, the city · "Gabung {Mon} {yyyy}" line (the city hidden when the server omits it, the
 * join part when `joinedAt` is absent or unparseable) and the counts. Followers and following open the member lists.
 */
@Composable
internal fun ProfileDetails(
    profile: UserProfile,
    onOpenFollowList: (userId: String, tab: FollowListTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.padding(horizontal = 16.dp)) {
        Text(
            text = stringResource(Res.string.post_card_handle, profile.username),
            style = MaterialTheme.typography.rowText,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!profile.bio.isNullOrEmpty()) {
            Text(
                text = profile.bio,
                style = MaterialTheme.typography.rowText,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        LocationJoinedRow(city = profile.locationCity, joinedAt = profile.joinedAt, modifier = Modifier.padding(top = 6.dp))
        // The counts are a read snapshot of public aggregates, never mutated locally; only navigation is emitted
        // (mobile-follow-lists design D3). Postingan is not tappable. At large text a whole pair moves to the next line.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ProfileCount(profile.postCount, stringResource(Res.string.profile_stat_posts), Modifier.testTag(PROFILE_STAT_POSTS_TAG))
            ProfileCount(
                count = profile.followingCount,
                label = stringResource(Res.string.profile_stat_following),
                modifier =
                    Modifier
                        .testTag(PROFILE_FOLLOWING_TAG)
                        .opens(stringResource(Res.string.profile_following_open_cd)) {
                            onOpenFollowList(profile.userId, FollowListTab.Following)
                        },
            )
            ProfileCount(
                count = profile.followerCount,
                label = stringResource(Res.string.profile_stat_followers),
                modifier =
                    Modifier
                        .testTag(PROFILE_FOLLOWERS_TAG)
                        .opens(stringResource(Res.string.profile_followers_open_cd)) {
                            onOpenFollowList(profile.userId, FollowListTab.Followers)
                        },
            )
        }
    }
}

/** [label] says what a tap does. It is no content description: that would keep a screen reader from saying the count. */
@Composable
private fun Modifier.opens(
    label: String,
    onClick: () -> Unit,
): Modifier = clip(MaterialTheme.shapes.extraSmall).clickable(onClickLabel = label, onClick = onClick)

/** One grouped count ("1.204") with its label behind it. */
@Composable
private fun ProfileCount(
    count: Int,
    label: String,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Text(
        text =
            buildAnnotatedString {
                withStyle(SpanStyle(color = colors.onSurface, fontWeight = FontWeight.Bold)) { append(groupedCount(count.toLong())) }
                append(" $label")
            },
        style = MaterialTheme.typography.rowMeta,
        color = colors.onSurfaceVariant,
        // Inside the tap area, so that Compose's 48 dp target reaches up over the place line and not into the tabs below.
        modifier = modifier.padding(top = 8.dp),
    )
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
    val style = MaterialTheme.typography.rowMeta
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val spacing = Arrangement.spacedBy(4.dp)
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

/** The own profile's actions: "Edit Profil" and, in the Profil section, the settings gear ([onSettings] non-null). */
@Composable
internal fun SelfProfileActions(
    onEditProfile: () -> Unit,
    onSettings: (() -> Unit)?,
) {
    PillButton(
        text = stringResource(Res.string.profile_edit_action),
        onClick = onEditProfile,
        modifier = Modifier.testTag(PROFILE_EDIT_TAG),
    )
    // The glyph, not its touch target, ends at the header's side padding.
    if (onSettings != null) SettingsButton(onSettings, Modifier.offset(x = 12.dp))
}

/** Settings' only entry point (#288). */
@Composable
internal fun SettingsButton(
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    IconButton(onClick = onSettings, modifier = modifier.testTag(PROFILE_SETTINGS_TAG)) {
        Icon(
            painter = painterResource(Res.drawable.ic_action_settings),
            contentDescription = stringResource(Res.string.profile_settings_action),
        )
    }
}

/**
 * Another user's actions: "Kirim pesan" (profile-send-message; [onSendMessage] is null when no ChatFlow is bound, in
 * test graphs) and the follow toggle, each disabled while its own request is in flight.
 */
@Composable
internal fun OtherProfileActions(
    uiState: ProfileUiState,
    onToggleFollow: () -> Unit,
    onSendMessage: (() -> Unit)?,
) {
    if (onSendMessage != null) {
        OutlinedIconButton(
            onClick = onSendMessage,
            enabled = !uiState.isOpeningChat,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.size(36.dp).testTag(PROFILE_SEND_MESSAGE_TAG),
        ) {
            Icon(
                painter = painterResource(Res.drawable.ic_send),
                contentDescription = stringResource(Res.string.profile_send_message),
                modifier = Modifier.size(18.dp),
            )
        }
    }
    FollowToggle(
        followed = uiState.followedByViewer,
        enabled = !uiState.isFollowInFlight,
        onClick = onToggleFollow,
        modifier = Modifier.testTag(PROFILE_FOLLOW_TOGGLE_TAG),
    )
}

/** The kebab in the bar of another user's profile: Blokir and Laporkan. */
@Composable
internal fun ProfileActionsMenu(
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
