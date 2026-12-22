package id.nearyou.app.screens.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.nearyou.app.infra.supabaserealtime.EmbeddedPostSnapshot
import id.nearyou.app.ui.components.LetterAvatar
import id.nearyou.app.ui.components.PostIdentityText
import id.nearyou.app.ui.components.PostLocationMeta
import id.nearyou.app.ui.components.relativeAgeLabel
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.chat_shared_post_deleted
import id.nearyou.resources.generated.resources.chat_shared_post_edited_banner
import id.nearyou.resources.generated.resources.chat_shared_post_label
import id.nearyou.resources.generated.resources.post_card_handle
import org.jetbrains.compose.resources.stringResource

/** Test tag on the shared-post context card (a live, tappable card). */
const val EMBEDDED_POST_CARD_TAG: String = "embeddedPostCard"

/** Test tag on the deleted-source "Post ini sudah dihapus" state (NOT tappable). */
const val EMBEDDED_POST_DELETED_TAG: String = "embeddedPostDeleted"

/** Test tag on the "diedit sejak dibagikan" banner. */
const val EMBEDDED_POST_EDITED_BANNER_TAG: String = "embeddedPostEditedBanner"

/**
 * The in-thread shared-post **context card** (`mobile-chat-embedded-posts`). Rendered from the
 * immutable [snapshot] alone — never a live re-fetch (design D1). It shows the author handle +
 * display name, the post content, and the `cityName` label — NEVER a coordinate (the snapshot
 * carries none; the spatial-fuzzing invariant holds by construction).
 *
 * Frame 5 draws it as the compact read-only post card ("reuse kartu post timeline"): the author [LetterAvatar] +
 * the shared [PostIdentityText] (bold name over `@handle · <post age>`, frame 5's "· 18 mnt"), the content clamped to two lines, then the
 * shared [PostLocationMeta] pin + city (a tap opens the full post).
 *
 * Two non-default states:
 *  - [isDeleted] (the source post was deleted — hard, soft or in this session — so `embeddedPostId`
 *    is null but the snapshot survives): renders the "Post ini sudah dihapus" state and is NOT
 *    tappable ([onTap] is not wired).
 *  - [editedSinceShared] (the live post's `editedAt` differs from the snapshot's): shows the
 *    "diedit sejak dibagikan" banner. The card otherwise still renders the snapshot.
 *
 * Tapping a live (non-deleted) card invokes [onTap] (the thread navigates to the live post-detail,
 * where the tapping viewer's own visibility rules apply). All chrome strings come from
 * `Res.string.*` (the no-hardcoded-UI-strings invariant).
 */
@Composable
fun EmbeddedPostCard(
    snapshot: EmbeddedPostSnapshot,
    isDeleted: Boolean,
    editedSinceShared: Boolean,
    // null → no click target (the input-bar pending preview, mobile-post-card-send-message).
    onTap: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val cardModifier =
        modifier
            .fillMaxWidth()
            .testTag(EMBEDDED_POST_CARD_TAG)
            .then(if (isDeleted || onTap == null) Modifier else Modifier.clickable(onClick = onTap))
    OutlinedCard(modifier = cardModifier) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                text = stringResource(Res.string.chat_shared_post_label),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (isDeleted) {
                Text(
                    text = stringResource(Res.string.chat_shared_post_deleted),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp).testTag(EMBEDDED_POST_DELETED_TAG),
                )
            } else {
                // One spoken part: VoiceOver reads at most five texts of the card, and it has seven.
                val identity =
                    listOf(
                        snapshot.authorDisplayName,
                        stringResource(Res.string.post_card_handle, snapshot.authorUsername),
                        relativeAgeLabel(snapshot.createdAt),
                    ).joinToString()
                Row(
                    modifier = Modifier.padding(top = 8.dp).clearAndSetSemantics { contentDescription = identity },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    LetterAvatar(
                        displayName = snapshot.authorDisplayName,
                        username = snapshot.authorUsername,
                        modifier = Modifier.size(32.dp),
                    )
                    // Frame 5 `.meta`: the shared post identity ("@handle · <post date>", the PostCard meta row).
                    PostIdentityText(
                        displayName = snapshot.authorDisplayName,
                        username = snapshot.authorUsername,
                        createdAtIso = snapshot.createdAt,
                    )
                }
                Text(
                    text = snapshot.content,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp),
                )
                // The snapshot carries no coordinate, so the shared meta row shows the city only.
                PostLocationMeta(
                    cityName = snapshot.cityName,
                    distanceM = null,
                    modifier = Modifier.padding(top = 6.dp),
                    pinSize = 14.dp,
                )
                if (editedSinceShared) {
                    Text(
                        text = stringResource(Res.string.chat_shared_post_edited_banner),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 6.dp).testTag(EMBEDDED_POST_EDITED_BANNER_TAG),
                    )
                }
            }
        }
    }
}
