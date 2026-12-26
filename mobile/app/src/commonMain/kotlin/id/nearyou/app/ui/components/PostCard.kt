package id.nearyou.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.chat_send
import id.nearyou.resources.generated.resources.ic_more_vert
import id.nearyou.resources.generated.resources.ic_post_like
import id.nearyou.resources.generated.resources.ic_post_like_filled
import id.nearyou.resources.generated.resources.ic_post_reply
import id.nearyou.resources.generated.resources.ic_send
import id.nearyou.resources.generated.resources.post_card_action_like
import id.nearyou.resources.generated.resources.post_card_action_like_count
import id.nearyou.resources.generated.resources.post_card_action_reply
import id.nearyou.resources.generated.resources.post_card_like_state_liked
import id.nearyou.resources.generated.resources.post_card_like_state_not_liked
import id.nearyou.resources.generated.resources.post_delete_action
import id.nearyou.resources.generated.resources.post_detail_replies_header
import id.nearyou.resources.generated.resources.post_image_alt
import id.nearyou.resources.generated.resources.profile_actions_menu_description
import id.nearyou.resources.generated.resources.profile_block_action
import id.nearyou.resources.generated.resources.profile_report_action
import id.nearyou.resources.theme.locationPin
import id.nearyou.resources.theme.rowSmall
import id.nearyou.resources.theme.rowText
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/** Test tag on the avatar region. */
const val POST_CARD_AVATAR_TAG: String = "postCardAvatar"

/** Test tag on the name line — the author-profile tap target (`mobile-profile`). Tapping it, or the avatar, fires
 *  `onOpenProfile`, NOT the whole-card `onOpen`. */
const val POST_CARD_IDENTITY_TAG: String = "postCardIdentity"

/** Test tag on the location pin — lets tests assert the meta row is omitted when empty. */
const val POST_CARD_PIN_TAG: String = "postCardPin"

/** State-keyed test tags on the like icon — assert the filled/outlined treatment switch (the glyph
 *  itself stays decorative; the interactive affordance node carries the accessible state). */
const val POST_CARD_LIKE_FILLED_TAG: String = "postCardLikeFilled"
const val POST_CARD_LIKE_OUTLINED_TAG: String = "postCardLikeOutlined"

/** Test tag on the like affordance (the interactive toggle target on the action row). */
const val POST_CARD_LIKE_ACTION_TAG: String = "postCardLikeAction"

/** Test tag on the reply affordance (icon + count — the reply-shortcut target on the action row). */
const val POST_CARD_REPLY_ACTION_TAG: String = "postCardReplyAction"

/** The number beside the reply or like glyph. Its text is not in the semantics tree; the action's description says it. */
const val POST_CARD_COUNT_TAG: String = "postCardCount"

/** Test tag on the send ("Kirim pesan") affordance (`mobile-post-card-send-message`) — present only when
 *  `onSendMessage` is supplied, so a test can assert it is absent without one. */
const val POST_CARD_SEND_ACTION_TAG: String = "postCardSendAction"

/** Test tag on the attached-image node (`image-attached-posts`) — present only when `imageUrl != null`,
 *  so a test can assert the image renders when supplied and is absent when null. */
const val POST_CARD_IMAGE_TAG: String = "postCardImage"

/** Test tag on the overflow kebab (`timeline-card-report-kebab`) — present only when at least one kebab
 *  action (delete / report / block) is supplied, so a test can assert it is absent without one. */
const val POST_CARD_KEBAB_TAG: String = "postCardKebab"

/** Test tag on the kebab menu's "Hapus postingan" item (`mobile-post-deletion` — own posts only). */
const val POST_CARD_DELETE_ITEM_TAG: String = "postCardDeleteItem"

/** Test tag on the kebab menu's "Laporkan" item (`timeline-card-report-kebab`). */
const val POST_CARD_REPORT_ITEM_TAG: String = "postCardReportItem"

/** Test tag on the kebab menu's "Blokir @{username}" item (`timeline-card-block-kebab`). */
const val POST_CARD_BLOCK_ITEM_TAG: String = "postCardBlockItem"

/** Test tag on the "Diedit {relative time}" label (`timeline-card-edited-badge`) — present only when
 *  `editedAt != null`, so a test can assert it shows on an edited post and is absent on an unedited one. */
const val POST_CARD_EDITED_LABEL_TAG: String = "postCardEditedLabel"

/**
 * The display-only model the shared post card renders (`mobile-post-card` capability). Carries
 * ONLY display fields: deliberately NO author UUID and NO raw `latitude`/`longitude`, so the card
 * STRUCTURALLY cannot leak them. [distanceM] is nullable — Nearby passes the server-computed
 * meters (rendered via the shared `DistanceRenderer`), Global passes `null` (no spatial filter,
 * no distance rendered).
 */
data class PostCardModel(
    val id: String,
    val authorUsername: String,
    val authorDisplayName: String,
    // content-author-premium: whether the author shows the Premium badge.
    val authorIsPremium: Boolean = false,
    val content: String,
    val cityName: String,
    val distanceM: Double?,
    val createdAt: String,
    val likedByViewer: Boolean,
    val replyCount: Int,
    // Null = not known (an older server): the row shows no number, as for zero.
    val likeCount: Int? = null,
    // image-attached-posts: the public, coordinate-independent delivery URL of the post's attached image
    // (null = text-only post). NOT PII (the image path carries no location). When non-null the card renders
    // a Coil AsyncImage below the content.
    val imageUrl: String? = null,
    // timeline-card-edited-badge: the ISO-8601 time of the post's most recent edit (null = never edited). When
    // non-null the location line ends with "Diedit {relative time}".
    val editedAt: String? = null,
)

/** The action glyphs are 20 dp in a 48 dp target, so a glyph on an edge needs its target 14 dp further out. */
private val ACTION_TARGET = 48.dp
private val ACTION_GLYPH = 20.dp
private val ACTION_INSET = (ACTION_TARGET - ACTION_GLYPH) / 2

/**
 * The ONE shared post (docs/11 § 2.1 `ui/components/` reuse-first), a flat row per the mockup frames 1 (light) and 19
 * (dark): the [LetterAvatar] at the left, and beside it one column with the name line ([PostIdentityText]), the text,
 * the optional image, the location line ([PostLocationMeta], which ends with "Diedit …" for an edited post), and the
 * actions. A 1 dp line closes the row.
 *
 * Tap targets: the row opens the detail ([onOpen]); the avatar and the name line open the author's profile
 * ([onOpenProfile]); reply, like and the optional DM ([onSendMessage], left out when null) have their own; the kebab
 * shows when at least one of [onDelete], [onReport], [onBlock] is supplied, with one item each. None of them also
 * fires [onOpen].
 *
 * Presentation only: every callback is hoisted, and the row holds no like state, no navigation reference and no
 * author UUID (the host binds the target by closure). Hosts pass their `testTag` via [modifier].
 */
@Composable
fun PostCard(
    model: PostCardModel,
    onOpen: () -> Unit,
    onToggleLike: () -> Unit,
    onReplyShortcut: () -> Unit,
    onOpenProfile: () -> Unit,
    modifier: Modifier = Modifier,
    onReport: (() -> Unit)? = null,
    onBlock: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    onSendMessage: (() -> Unit)? = null,
) {
    val hasMenu = onDelete != null || onReport != null || onBlock != null
    Column(modifier = modifier.fillMaxWidth().clickable(onClick = onOpen)) {
        Box {
            Row(modifier = Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LetterAvatar(
                    displayName = model.authorDisplayName,
                    username = model.authorUsername,
                    // Out of the accessibility tree: the name line beside it says the name and opens the same profile.
                    modifier =
                        Modifier
                            .padding(top = 10.dp)
                            .testTag(POST_CARD_AVATAR_TAG)
                            .clearAndSetSemantics {}
                            .clip(MaterialTheme.shapes.extraLarge)
                            .clickable(onClick = onOpenProfile),
                )
                Column(modifier = Modifier.weight(1f)) {
                    // The top padding is part of the target, so that it reaches less far into the text below.
                    PostIdentityText(
                        displayName = model.authorDisplayName,
                        username = model.authorUsername,
                        createdAtIso = model.createdAt,
                        modifier =
                            Modifier
                                .padding(end = if (hasMenu) 24.dp else 0.dp)
                                .clickable(onClick = onOpenProfile)
                                .testTag(POST_CARD_IDENTITY_TAG)
                                .padding(top = 10.dp),
                        authorIsPremium = model.authorIsPremium,
                    )
                    Text(
                        text = model.content,
                        style = MaterialTheme.typography.rowText,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(top = 1.dp),
                    )
                    // Coil loads it when it comes on screen (no scroll preload, docs/02 § 6) and draws nothing on failure.
                    if (model.imageUrl != null) {
                        AsyncImage(
                            model = model.imageUrl,
                            contentDescription = stringResource(Res.string.post_image_alt),
                            contentScale = ContentScale.FillWidth,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp)
                                    .clip(MaterialTheme.shapes.medium)
                                    .testTag(POST_CARD_IMAGE_TAG),
                        )
                    }
                    PostLocationMeta(
                        cityName = model.cityName,
                        distanceM = model.distanceM,
                        modifier = Modifier.padding(top = 4.dp),
                        editedAt = model.editedAt,
                    )
                    PostActions(
                        replyCount = model.replyCount,
                        onReply = onReplyShortcut,
                        liked = model.likedByViewer,
                        likeCount = model.likeCount,
                        onToggleLike = onToggleLike,
                        sendLabel = Res.string.chat_send,
                        onSend = onSendMessage,
                        // The 48 dp targets reach 7 dp up into the line above, which has none.
                        modifier = Modifier.height(ACTION_TARGET - 7.dp).wrapContentHeight(Alignment.Bottom, unbounded = true),
                    )
                }
            }
            if (hasMenu) {
                PostCardKebab(
                    onDelete = onDelete,
                    onReport = onReport,
                    onBlock = onBlock,
                    username = model.authorUsername,
                    modifier = Modifier.align(Alignment.TopEnd),
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest)
    }
}

/**
 * Reply at the left edge, like in the middle, send at the right edge: fixed places, so the glyphs stay evenly spaced
 * when a count appears or [onSend] is missing. Shared by [PostCard] and post detail, where the reply part is no button
 * ([onReply] is null). A [likeCount] that is not known shows no number, as zero does.
 */
@Composable
internal fun PostActions(
    replyCount: Int,
    onReply: (() -> Unit)?,
    liked: Boolean,
    likeCount: Int?,
    onToggleLike: () -> Unit,
    sendLabel: StringResource,
    onSend: (() -> Unit)?,
    modifier: Modifier = Modifier,
    countStyle: TextStyle = MaterialTheme.typography.rowSmall,
) {
    Box(modifier = modifier.fillMaxWidth()) {
        PostAction(
            icon = Res.drawable.ic_post_reply,
            description =
                stringResource(
                    if (onReply != null) Res.string.post_card_action_reply else Res.string.post_detail_replies_header,
                    replyCount,
                ),
            count = replyCount,
            countStyle = countStyle,
            onClick = onReply,
            modifier = Modifier.offset(x = -ACTION_INSET).testTag(POST_CARD_REPLY_ACTION_TAG),
        )
        val likes = likeCount ?: 0
        val likeState = stringResource(if (liked) Res.string.post_card_like_state_liked else Res.string.post_card_like_state_not_liked)
        Box(modifier = Modifier.align(Alignment.CenterEnd).fillMaxWidth(0.5f)) {
            PostAction(
                icon = if (liked) Res.drawable.ic_post_like_filled else Res.drawable.ic_post_like,
                description =
                    if (likes > 0) {
                        stringResource(Res.string.post_card_action_like_count, likes)
                    } else {
                        stringResource(Res.string.post_card_action_like)
                    },
                count = likes,
                countStyle = countStyle,
                onClick = onToggleLike,
                // Never by color alone: the filled glyph shows the state, stateDescription says it.
                modifier =
                    Modifier
                        .offset(x = -ACTION_TARGET / 2)
                        .testTag(POST_CARD_LIKE_ACTION_TAG)
                        .semantics { stateDescription = likeState },
                color = if (liked) MaterialTheme.colorScheme.locationPin else MaterialTheme.colorScheme.onSurfaceVariant,
                iconTag = if (liked) POST_CARD_LIKE_FILLED_TAG else POST_CARD_LIKE_OUTLINED_TAG,
            )
        }
        if (onSend != null) {
            PostAction(
                icon = Res.drawable.ic_send,
                description = stringResource(sendLabel),
                countStyle = countStyle,
                onClick = onSend,
                modifier = Modifier.align(Alignment.CenterEnd).offset(x = ACTION_INSET).testTag(POST_CARD_SEND_ACTION_TAG),
            )
        }
    }
}

/** One action: a decorative glyph and, above zero, its count. [description] carries the count for screen readers. */
@Composable
private fun PostAction(
    icon: DrawableResource,
    description: String,
    countStyle: TextStyle,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    count: Int = 0,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    iconTag: String = "",
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            modifier
                .clip(MaterialTheme.shapes.extraLarge)
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .semantics { contentDescription = description }
                .sizeIn(minWidth = ACTION_TARGET, minHeight = ACTION_TARGET)
                .padding(horizontal = ACTION_INSET),
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(ACTION_GLYPH).testTag(iconTag),
        )
        if (count > 0) {
            Text(
                text = groupedCount(count.toLong()),
                style = countStyle,
                color = color,
                maxLines = 1,
                // VoiceOver would read the number a second time, after the description.
                modifier = Modifier.clearAndSetSemantics { testTag = POST_CARD_COUNT_TAG },
            )
        }
    }
}

/** The menu in the row's top right corner: a 48 dp target with an 18 dp glyph on the name line. Items, in this order:
 *  "Hapus postingan" ([onDelete]; the own-content item leads, as in the reply kebab), "Laporkan" ([onReport]) and
 *  "Blokir @[username]" ([onBlock]), each only when its action is supplied. */
@Composable
private fun PostCardKebab(
    onDelete: (() -> Unit)?,
    onReport: (() -> Unit)?,
    onBlock: (() -> Unit)?,
    username: String,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.testTag(POST_CARD_KEBAB_TAG),
        ) {
            RowKebabIcon()
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (onDelete != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.post_delete_action)) },
                    onClick = {
                        expanded = false
                        onDelete()
                    },
                    modifier = Modifier.testTag(POST_CARD_DELETE_ITEM_TAG),
                )
            }
            if (onReport != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.profile_report_action)) },
                    onClick = {
                        expanded = false
                        onReport()
                    },
                    modifier = Modifier.testTag(POST_CARD_REPORT_ITEM_TAG),
                )
            }
            if (onBlock != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.profile_block_action, username)) },
                    onClick = {
                        expanded = false
                        onBlock()
                    },
                    modifier = Modifier.testTag(POST_CARD_BLOCK_ITEM_TAG),
                )
            }
        }
    }
}

/** The kebab of a row (post, reply): not in the middle of its 48 dp target but level with the name, and in line with the
 *  row's right edge when the target stands in the row's top right corner. */
@Composable
internal fun RowKebabIcon() {
    Icon(
        painter = painterResource(Res.drawable.ic_more_vert),
        contentDescription = stringResource(Res.string.profile_actions_menu_description),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.offset(x = 5.dp, y = (-4).dp).size(18.dp),
    )
}
