package id.nearyou.app.ui.components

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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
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
import id.nearyou.resources.generated.resources.post_card_action_reply
import id.nearyou.resources.generated.resources.post_card_like_state_liked
import id.nearyou.resources.generated.resources.post_card_like_state_not_liked
import id.nearyou.resources.generated.resources.post_delete_action
import id.nearyou.resources.generated.resources.post_edit_edited_label
import id.nearyou.resources.generated.resources.post_image_alt
import id.nearyou.resources.generated.resources.profile_actions_menu_description
import id.nearyou.resources.generated.resources.profile_block_action
import id.nearyou.resources.generated.resources.profile_report_action
import id.nearyou.resources.theme.locationPin
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/** Test tag on the avatar region. */
const val POST_CARD_AVATAR_TAG: String = "postCardAvatar"

/** Test tag on the identity header (avatar + name + handle) — the author-profile tap target
 *  (`mobile-profile`). Tapping it fires `onOpenProfile`, NOT the whole-card `onOpen`. */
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
    // image-attached-posts: the public, coordinate-independent delivery URL of the post's attached image
    // (null = text-only post). NOT PII (the image path carries no location). When non-null the card renders
    // a Coil AsyncImage below the content; when null the card is byte-identical to the pre-image baseline.
    val imageUrl: String? = null,
    // timeline-card-edited-badge: the ISO-8601 time of the post's most recent edit (null = never edited). When
    // non-null the card renders the post-detail "Diedit {relative time}" label; when null the card is unchanged.
    val editedAt: String? = null,
)

/**
 * The ONE shared timeline post card (docs/11 § 2.1 `ui/components/` reuse-first; absorbs the
 * post-card half of audit 05-#11). Layout per the canonical mockup frames 1 (light) + 19 (dark):
 *
 * - Identity header: [LetterAvatar] + display name (single-line, ellipsized), with the Premium badge when
 *   [PostCardModel.authorIsPremium], + the `post_card_handle` @-handle (single-line, ellipsized) + the middot
 *   separator + the time label
 *   as plain TEXT — the clock glyph is gone (mobile-design-system § Material-icons delta). The
 *   time label is the compact relative age ("5 mnt", [relativeAgeLabel] via [PostIdentityText]).
 * - Content (bodyLarge).
 * - Location meta row: coral `locationPin` pin + `city_name` (when non-empty) + the distance via
 *   `DistanceRenderer.render` (when [PostCardModel.distanceM] is non-null). The whole row
 *   (including the pin) is omitted when there is no city AND no distance — no orphan pin.
 * - The edited label (`timeline-card-edited-badge`): "Diedit {relative time}" when
 *   [PostCardModel.editedAt] is non-null — the post-detail label mirrored (same string, sentence-form
 *   age, `bodySmall` / `primary`). Not its own tap target: the card tap opens the detail, where the
 *   label opens "Riwayat edit".
 * - The **action row** (`mobile-inline-post-actions`, frame 1): a reply affordance (icon +
 *   `reply_count` as ONE tappable unit → [onReplyShortcut]), the optional send affordance (outlined
 *   `send` → [onSendMessage], rendered iff non-null — `mobile-post-card-send-message`; the host opens the
 *   author's chat with this post pending) and a like affordance (icon only — filled + `locationPin` when
 *   liked, outlined + muted otherwise → [onToggleLike]). Real controls: ripple, ≥48dp touch targets,
 *   `stringResource` contentDescriptions, and the liked state announced via `stateDescription` (never
 *   visual-only). NO numeric like count (the timeline wire carries none — the known frame-1 divergence).
 *
 * The whole card opens the detail ([onOpen]); the identity header (avatar + name + handle) opens the
 * author's profile ([onOpenProfile], `mobile-profile`); the action-row affordances — plus the
 * optional overflow kebab (rendered iff at least one kebab action is supplied, a `DropdownMenu`
 * carrying "Hapus postingan" iff [onDelete] is non-null — mobile-post-deletion — then "Laporkan" iff
 * [onReport] is non-null — timeline-card-report-kebab — then "Blokir @{username}" iff [onBlock] is
 * non-null — timeline-card-block-kebab; hosts supply delete only for the viewer's own posts and
 * report / block only for non-authored ones) — are the other tap targets; activating any of these
 * does NOT fire [onOpen]. The card stays presentation-only: all
 * callbacks are hoisted; it holds no like state machine, no navigation reference, and no author UUID (the
 * host binds the profile target id by closure). Hosts pass their `testTag` via [modifier]. Built from
 * `NearYouTheme` tokens only; renders identically under light/dark.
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
    OutlinedCard(
        onClick = onOpen,
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            // The header row: the identity tap target (weight 1f) + the optional trailing overflow kebab
            // (timeline-card-report-kebab — mockup frame 1 `.post .head .more`). The kebab sits OUTSIDE
            // the identity clickable so activating it fires neither onOpenProfile nor the card onOpen.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // The identity header (avatar + name + handle) is a separate tap target → the author's
                // profile (mobile-profile). The inner clickable consumes the tap, so onOpenProfile fires
                // and the whole-card onOpen does NOT. The card still holds no author UUID — the host binds
                // the target id by closure.
                Row(
                    modifier =
                        Modifier
                            .weight(1f)
                            .clip(MaterialTheme.shapes.small)
                            .clickable(onClick = onOpenProfile)
                            .testTag(POST_CARD_IDENTITY_TAG)
                            .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LetterAvatar(
                        displayName = model.authorDisplayName,
                        username = model.authorUsername,
                        // The name says it already, and a screen reader joins at most five texts of the header.
                        modifier = Modifier.testTag(POST_CARD_AVATAR_TAG).clearAndSetSemantics {},
                    )
                    PostIdentityText(
                        displayName = model.authorDisplayName,
                        username = model.authorUsername,
                        createdAtIso = model.createdAt,
                        modifier = Modifier.fillMaxWidth(),
                        authorIsPremium = model.authorIsPremium,
                    )
                }
                // Rendered ONLY when the host supplies at least one kebab action (non-authored feed
                // posts) — a kebab with zero eligible items would be a dead control (no icon node, no
                // placeholder). Each menu item is gated on its own action.
                if (onDelete != null || onReport != null || onBlock != null) {
                    PostCardKebab(onDelete = onDelete, onReport = onReport, onBlock = onBlock, username = model.authorUsername)
                }
            }
            Text(
                text = model.content,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(top = 12.dp),
            )
            // image-attached-posts: the optional attached image, BELOW the content + ABOVE the location
            // meta row. Rendered ONLY when imageUrl is non-null (text-only posts stay byte-identical to
            // the pre-image baseline). Coil 3 AsyncImage loads on on-screen render (no scroll preload —
            // docs/02 §6 delivery rules) and fails gracefully to nothing (no error chrome). The accessible
            // alt text is resource-backed (post_image_alt) per the CMP-Resources-only invariant.
            if (model.imageUrl != null) {
                AsyncImage(
                    model = model.imageUrl,
                    contentDescription = stringResource(Res.string.post_image_alt),
                    contentScale = ContentScale.FillWidth,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp)
                            .clip(MaterialTheme.shapes.medium)
                            .testTag(POST_CARD_IMAGE_TAG),
                )
            }
            PostLocationMeta(
                cityName = model.cityName,
                distanceM = model.distanceM,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
            // timeline-card-edited-badge (design D6): the post-detail "Diedit {relative time}" label mirrored —
            // same string, sentence-form age and style, below the location meta row (4 dp, the post-detail gap;
            // 12 dp under the content when the meta row is omitted). No clickable of its own: a tap falls
            // through to the whole-card onOpen, which lands on the detail where the label opens the history.
            val editedAt = model.editedAt
            if (editedAt != null) {
                val hasLocationMeta = model.cityName.isNotBlank() || model.distanceM != null
                Text(
                    text = stringResource(Res.string.post_edit_edited_label, relativeAgeLabel(editedAt, form = RelativeAgeForm.SENTENCE)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = if (hasLocationMeta) 4.dp else 12.dp).testTag(POST_CARD_EDITED_LABEL_TAG),
                )
            }
            // The action row per mockup frame 1 (mobile-inline-post-actions): reply affordance FIRST
            // (icon + count, ONE tappable unit), the optional send affordance (mobile-post-card-send-message,
            // only when the host supplies onSendMessage — no dead control), then the like affordance. NO
            // numeric like count is rendered (the timeline wire carries none). 20dp glyphs are dp intent;
            // the touch targets are ≥48dp (M3 minimum).
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // The count is folded INTO the contentDescription ("Balas, N balasan") so TalkBack
                // announces it — an explicit contentDescription on the clickable otherwise replaces the
                // merged child count text in the spoken label (the visible count Text stays for sighted
                // users). minimumInteractiveComponentSize sits AFTER clickable so the ripple fills the
                // ≥48dp target, not just the 20dp glyph.
                val replyDescription = stringResource(Res.string.post_card_action_reply, model.replyCount)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier =
                        Modifier
                            .testTag(POST_CARD_REPLY_ACTION_TAG)
                            .clip(MaterialTheme.shapes.small)
                            .clickable(onClick = onReplyShortcut)
                            .minimumInteractiveComponentSize()
                            .semantics { contentDescription = replyDescription }
                            .padding(horizontal = 8.dp),
                ) {
                    Icon(
                        painter = painterResource(Res.drawable.ic_post_reply),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = model.replyCount.toString(),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (onSendMessage != null) SendAffordance(onSendMessage)
                // Like affordance: filled brand-tinted heart when liked, muted outlined otherwise. The
                // toggled state is announced via stateDescription (not visual-only); the glyph itself
                // stays decorative (the affordance node carries the accessible label + state).
                val likeDescription = stringResource(Res.string.post_card_action_like)
                val likeState =
                    stringResource(
                        if (model.likedByViewer) {
                            Res.string.post_card_like_state_liked
                        } else {
                            Res.string.post_card_like_state_not_liked
                        },
                    )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier =
                        Modifier
                            .testTag(POST_CARD_LIKE_ACTION_TAG)
                            // shapes.small (not a circle clip): the design-system guard pins the
                            // no-CircleShape-dot rule on this file; the rounded ripple matches the
                            // reply affordance's treatment anyway. minimumInteractiveComponentSize sits
                            // AFTER clickable so the ripple fills the ≥48dp target, not just the glyph.
                            .clip(MaterialTheme.shapes.small)
                            .clickable(onClick = onToggleLike)
                            .minimumInteractiveComponentSize()
                            .semantics {
                                contentDescription = likeDescription
                                stateDescription = likeState
                            },
                ) {
                    Icon(
                        painter =
                            painterResource(
                                if (model.likedByViewer) Res.drawable.ic_post_like_filled else Res.drawable.ic_post_like,
                            ),
                        contentDescription = null,
                        tint =
                            if (model.likedByViewer) {
                                MaterialTheme.colorScheme.locationPin
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        modifier =
                            Modifier.size(20.dp).testTag(
                                if (model.likedByViewer) POST_CARD_LIKE_FILLED_TAG else POST_CARD_LIKE_OUTLINED_TAG,
                            ),
                    )
                }
            }
        }
    }
}

/** The frame-1 `send` ("kirim pesan") affordance: the muted outlined glyph in the like affordance's ≥48dp,
 *  small-rounded ripple box. The glyph is decorative; the box carries the `chat_send` label. */
@Composable
private fun SendAffordance(onSendMessage: () -> Unit) {
    val description = stringResource(Res.string.chat_send)
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            Modifier
                .testTag(POST_CARD_SEND_ACTION_TAG)
                .clip(MaterialTheme.shapes.small)
                .clickable(onClick = onSendMessage)
                .minimumInteractiveComponentSize()
                .semantics { contentDescription = description },
    ) {
        Icon(
            painter = painterResource(Res.drawable.ic_send),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** The overflow kebab trailing the identity header (timeline-card-report-kebab +
 *  timeline-card-block-kebab — mockup frame 1 `.post .head .more`: 20dp `more_vert` glyph, muted
 *  `onSurfaceVariant`; the M3 [IconButton] owns the ≥48dp touch target). Its menu carries, in this
 *  order: "Hapus postingan" invoking [onDelete] (iff non-null — the own-content
 *  destructive item leads, as in the reply kebab), "Laporkan" invoking [onReport] (iff non-null) and
 *  "Blokir @[username]" invoking [onBlock] (iff non-null); the mockup's always-present kebab renders
 *  here only when at least one action applies (see the spec's null-gated divergence note). */
@Composable
private fun PostCardKebab(
    onDelete: (() -> Unit)?,
    onReport: (() -> Unit)?,
    onBlock: (() -> Unit)?,
    username: String,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.testTag(POST_CARD_KEBAB_TAG),
        ) {
            Icon(
                painter = painterResource(Res.drawable.ic_more_vert),
                contentDescription = stringResource(Res.string.profile_actions_menu_description),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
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
