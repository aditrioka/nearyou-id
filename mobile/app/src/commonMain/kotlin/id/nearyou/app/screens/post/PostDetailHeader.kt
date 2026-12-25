package id.nearyou.app.screens.post

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import id.nearyou.app.ui.components.AuthorNameLine
import id.nearyou.app.ui.components.BackNavigationIcon
import id.nearyou.app.ui.components.FollowToggle
import id.nearyou.app.ui.components.LetterAvatar
import id.nearyou.app.ui.components.NearYouTopBar
import id.nearyou.app.ui.components.PostActions
import id.nearyou.app.ui.components.RelativeAgeForm
import id.nearyou.app.ui.components.TopBarTitle
import id.nearyou.app.ui.components.relativeAgeLabel
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.chat_share_to_chat_action
import id.nearyou.resources.generated.resources.cta_edit_post
import id.nearyou.resources.generated.resources.ic_more_vert
import id.nearyou.resources.generated.resources.ic_post_location
import id.nearyou.resources.generated.resources.post_card_handle
import id.nearyou.resources.generated.resources.post_delete_action
import id.nearyou.resources.generated.resources.post_detail_posted_from
import id.nearyou.resources.generated.resources.post_detail_posted_from_no_city
import id.nearyou.resources.generated.resources.post_detail_title
import id.nearyou.resources.generated.resources.post_edit_edited_label
import id.nearyou.resources.generated.resources.post_image_alt
import id.nearyou.resources.generated.resources.profile_actions_menu_description
import id.nearyou.resources.generated.resources.profile_block_action
import id.nearyou.resources.generated.resources.profile_report_action
import id.nearyou.resources.theme.locationPin
import id.nearyou.resources.theme.postText
import id.nearyou.resources.theme.rowMeta
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/*
 * The post-detail chrome ABOVE the replies (mockup frame 7 · "Detail postingan + balasan";
 * post-detail-vm-reply-delete-restyle): the top app bar + its post kebab, the post header, and the action
 * row. Presentation-only — every callback is hoisted to PostDetailScreen / PostDetailViewModel.
 */

/** The frame-7 top app bar: a back arrow (the hoisted [onBack] — the screen holds no back-stack reference),
 *  the "Postingan" title, then the Edit affordance (own post within the 30-min window — mobile-post-editing)
 *  and the post kebab. */
@Composable
internal fun PostDetailTopBar(
    onBack: () -> Unit,
    editEligible: Boolean,
    onEdit: () -> Unit,
    reportEligible: Boolean,
    onReportPost: () -> Unit,
    onBlockPost: (() -> Unit)?,
    blockUsername: String,
    onShareToChat: () -> Unit,
    onDeletePost: (() -> Unit)? = null,
) {
    NearYouTopBar(
        navigationIcon = { BackNavigationIcon(onBack = onBack, modifier = Modifier.testTag(POST_DETAIL_BACK_TAG)) },
        actions = {
            if (editEligible) {
                TextButton(onClick = onEdit, modifier = Modifier.testTag(POST_DETAIL_EDIT_TAG)) {
                    Text(text = stringResource(Res.string.cta_edit_post))
                }
            }
            PostActionsMenu(
                onDeletePost = onDeletePost,
                onShareToChat = onShareToChat,
                reportEligible = reportEligible,
                onReportPost = onReportPost,
                onBlockPost = onBlockPost,
                blockUsername = blockUsername,
            )
        },
    ) {
        TopBarTitle(stringResource(Res.string.post_detail_title))
    }
}

/** The post kebab — "Hapus postingan" first (iff [onDeletePost] is non-null: the viewer's own post —
 *  mobile-post-deletion), then "Blokir @{username}" (iff [onBlockPost] is non-null: a non-authored post whose freshness
 *  read resolved an `authorUserId` and whose payload carries a username — mobile-block-from-content), then
 *  "Bagikan ke chat" (always — chat-embedded-posts; also the action row's share icon), then "Laporkan"
 *  (non-authored post — mobile-content-report). Always present, so own posts keep their share entry point. */
@Composable
private fun PostActionsMenu(
    onDeletePost: (() -> Unit)?,
    onShareToChat: () -> Unit,
    reportEligible: Boolean,
    onReportPost: () -> Unit,
    onBlockPost: (() -> Unit)?,
    blockUsername: String,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.testTag(POST_DETAIL_REPORT_POST_TAG),
        ) {
            Icon(
                painter = painterResource(Res.drawable.ic_more_vert),
                contentDescription = stringResource(Res.string.profile_actions_menu_description),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (onDeletePost != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.post_delete_action)) },
                    onClick = {
                        expanded = false
                        onDeletePost()
                    },
                    modifier = Modifier.testTag(POST_DETAIL_DELETE_POST_TAG),
                )
            }
            if (onBlockPost != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.profile_block_action, blockUsername)) },
                    onClick = {
                        expanded = false
                        onBlockPost()
                    },
                    modifier = Modifier.testTag(POST_DETAIL_BLOCK_POST_TAG),
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.chat_share_to_chat_action)) },
                onClick = {
                    expanded = false
                    onShareToChat()
                },
                modifier = Modifier.testTag(POST_DETAIL_SHARE_TO_CHAT_TAG),
            )
            if (reportEligible) {
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.profile_report_action)) },
                    onClick = {
                        expanded = false
                        onReportPost()
                    },
                )
            }
        }
    }
}

/**
 * The post header (frame 7 `.post`): the author identity row — the shared [LetterAvatar] + bold display name
 * (with the Premium badge when [authorIsPremium]) over the @handle (omitted gracefully for an empty legacy payload).
 * Post-detail stays distance-free (`hide-distance` § "Scope is Nearby only" — spec over mockup). Then the content in
 * a larger text than a reply's, the optional attached image, the pin-led "Diposting dari
 * {city}, {age}" line (sentence-form age; empty `cityName` → the no-city variant), and the "Diedit" label (opens the history
 * sheet). Built solely from the route payload + the freshness read — no `author_id`, no coordinate. The
 * identity row is a tap target iff [onOpenProfile] is non-null (the freshness read resolved the author). A
 * non-null [followToggle] adds frame 7's "Ikuti" / "Mengikuti" (the shared [FollowToggle]) after the identity,
 * as a separate tap target (post-detail-follow-and-self-avatar).
 */
@Composable
internal fun PostHeader(
    content: String,
    cityName: String,
    createdAtIso: String,
    editedAtIso: String?,
    onEditedLabelClick: () -> Unit,
    authorUsername: String,
    authorDisplayName: String,
    authorIsPremium: Boolean,
    imageUrl: String?,
    onOpenProfile: (() -> Unit)?,
    followToggle: FollowToggleUi?,
    onToggleFollow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp)) {
        if (authorUsername.isNotEmpty() || authorDisplayName.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier =
                        Modifier
                            .weight(1f)
                            .then(
                                if (onOpenProfile != null) {
                                    Modifier
                                        .clip(MaterialTheme.shapes.small)
                                        .clickable(onClick = onOpenProfile)
                                        .testTag(POST_DETAIL_HEADER_PROFILE_TAG)
                                } else {
                                    Modifier
                                },
                            ),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LetterAvatar(displayName = authorDisplayName, username = authorUsername)
                    Column {
                        if (authorDisplayName.isNotEmpty()) {
                            AuthorNameLine(displayName = authorDisplayName, isPremium = authorIsPremium)
                        }
                        if (authorUsername.isNotEmpty()) {
                            Text(
                                text = stringResource(Res.string.post_card_handle, authorUsername),
                                style = MaterialTheme.typography.rowMeta,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                if (followToggle != null) {
                    FollowToggle(
                        followed = followToggle.followed,
                        enabled = !followToggle.inFlight,
                        onClick = onToggleFollow,
                        modifier = Modifier.testTag(POST_DETAIL_FOLLOW_TOGGLE_TAG),
                    )
                }
            }
        }
        Text(
            text = content,
            style = MaterialTheme.typography.postText,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(top = 10.dp),
        )
        // image-attached-posts: the attached image BELOW the content (the shared card's Coil pattern), only for
        // a non-null imageUrl (from the tapped card or the freshness read); loads on render and fails gracefully
        // to nothing.
        if (imageUrl != null) {
            AsyncImage(
                model = imageUrl,
                contentDescription = stringResource(Res.string.post_image_alt),
                contentScale = ContentScale.FillWidth,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .testTag(POST_DETAIL_IMAGE_TAG),
            )
        }
        // docs/03 "Diposting dari {city_name}, {relative_time}": the sentence-form age ("2 jam lalu").
        val postedAge = relativeAgeLabel(createdAtIso, form = RelativeAgeForm.SENTENCE)
        val postedFrom =
            if (cityName.isEmpty()) {
                stringResource(Res.string.post_detail_posted_from_no_city, postedAge)
            } else {
                stringResource(Res.string.post_detail_posted_from, cityName, postedAge)
            }
        // Frame 7's coral `.loc` meta line; the spec'd copy is a place sentence, so the glyph is the pin.
        Row(
            modifier = Modifier.padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(Res.drawable.ic_post_location),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.locationPin,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = postedFrom,
                style = MaterialTheme.typography.rowMeta,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // mobile-post-editing: "Diedit [relative time]" iff the freshness read reports an edit; opens the history.
        if (editedAtIso != null) {
            Text(
                text = stringResource(Res.string.post_edit_edited_label, relativeAgeLabel(editedAtIso, form = RelativeAgeForm.SENTENCE)),
                style = MaterialTheme.typography.rowMeta,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                modifier =
                    Modifier
                        .clickable(onClick = onEditedLabelClick)
                        .testTag(POST_DETAIL_EDITED_LABEL_TAG)
                        .minimumInteractiveComponentSize(),
            )
        }
    }
}

/**
 * The frame-7 action row between two dividers: the feed card's [PostActions] with larger numbers. The reply part only
 * shows the count, and the share part opens the kebab's "Bagikan ke chat". A like banner (post gone, network) stands
 * below it.
 */
@Composable
internal fun PostActionRow(
    liked: Boolean,
    likeCount: Int?,
    replyCount: Int,
    banner: PostDetailBanner?,
    onToggleLike: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        HorizontalDivider(
            modifier = Modifier.padding(start = 12.dp, top = 8.dp, end = 12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
        )
        PostActions(
            replyCount = replyCount,
            onReply = null,
            liked = liked,
            likeCount = likeCount,
            onToggleLike = onToggleLike,
            sendLabel = Res.string.chat_share_to_chat_action,
            onSend = onShare,
            modifier = Modifier.padding(horizontal = 12.dp),
            countStyle = MaterialTheme.typography.rowMeta,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest)
        if (banner != null) {
            BannerText(banner = banner, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
        }
    }
}
