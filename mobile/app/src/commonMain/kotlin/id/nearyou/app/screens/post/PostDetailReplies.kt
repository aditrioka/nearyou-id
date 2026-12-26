package id.nearyou.app.screens.post

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import id.nearyou.app.ui.components.LetterAvatar
import id.nearyou.app.ui.components.ListErrorContent
import id.nearyou.app.ui.components.ListLoadingContent
import id.nearyou.app.ui.components.ListMessageContent
import id.nearyou.app.ui.components.PostIdentityText
import id.nearyou.app.ui.components.RowKebabIcon
import id.nearyou.app.ui.components.relativeAgeLabel
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.loading
import id.nearyou.resources.generated.resources.post_card_handle
import id.nearyou.resources.generated.resources.post_detail_replies_empty
import id.nearyou.resources.generated.resources.post_detail_replies_header
import id.nearyou.resources.generated.resources.post_detail_reply_delete_action
import id.nearyou.resources.generated.resources.profile_block_action
import id.nearyou.resources.generated.resources.profile_report_action
import id.nearyou.resources.theme.rowMeta
import id.nearyou.resources.theme.rowText
import org.jetbrains.compose.resources.stringResource

/*
 * The post-detail replies section (mockup frame 7 · "Detail postingan + balasan";
 * post-detail-vm-reply-delete-restyle): the "N balasan" subhead, the flat reply rows with their
 * overflow kebab (own-reply delete / block / report), the replies loading / empty / error states, and the
 * own-reply delete confirmation. Presentation-only — every action is hoisted to PostDetailViewModel.
 */

/** The frame-7 `.subhead` — "N balasan" over the reply list, keyed off the live (VM) reply count. */
@Composable
internal fun RepliesSubhead(
    replyCount: Int,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Text(
            text = stringResource(Res.string.post_detail_replies_header, replyCount),
            style = MaterialTheme.typography.rowMeta,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest)
    }
}

/**
 * One reply as a flat row like the feed's posts (frame 7): the leading shared [LetterAvatar], beside it one column with
 * the name line ([PostIdentityText], without a handle) over the text, the kebab in the top right corner, and a 1 dp
 * line below. A blank display name shows the @handle instead. Without a wire identity (an older-backend body) the
 * avatar + name are omitted gracefully and only the age + content render. The `author_id` UUID is NEVER rendered. The
 * avatar and the name both open the reply author's profile ([onOpenProfile]); the name line carries the stable tag.
 * Menu actions: [onDelete] (non-null iff the reply is the viewer's own), [onBlock] (non-null iff another user's reply
 * with a wire username and a resolved session), and [onReport] (every reply).
 */
@Composable
internal fun ReplyRow(
    reply: ReplyUi,
    onReport: () -> Unit,
    onBlock: (() -> Unit)?,
    onDelete: (() -> Unit)?,
    onOpenProfile: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val displayName = reply.authorDisplayName.orEmpty()
    val username = reply.authorUsername.orEmpty()
    val hasIdentity = displayName.isNotEmpty() || username.isNotEmpty()
    Column(modifier = modifier.fillMaxWidth()) {
        Box {
            Row(
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (hasIdentity) {
                    LetterAvatar(
                        displayName = displayName,
                        username = username,
                        // The name line is the accessible profile target; the avatar is a touch-only alias (one focus stop).
                        // Clearing covers what follows it in the chain, so it stands before the click.
                        modifier =
                            Modifier.padding(top = 10.dp).clip(CircleShape).clearAndSetSemantics {}.clickable(onClick = onOpenProfile),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    if (hasIdentity) {
                        PostIdentityText(
                            displayName = displayName.ifEmpty { stringResource(Res.string.post_card_handle, username) },
                            username = null,
                            createdAtIso = reply.createdAt,
                            modifier =
                                Modifier
                                    .padding(end = 24.dp)
                                    .clickable(onClick = onOpenProfile)
                                    .testTag(POST_DETAIL_REPLY_PROFILE_TAG)
                                    .padding(top = 10.dp),
                            authorIsPremium = reply.authorIsPremium,
                        )
                    } else {
                        Text(
                            text = relativeAgeLabel(reply.createdAt),
                            style = MaterialTheme.typography.rowMeta,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 10.dp),
                        )
                    }
                    Text(
                        text = reply.content,
                        style = MaterialTheme.typography.rowText,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(top = 1.dp),
                    )
                }
            }
            ReplyActionsMenu(
                onReport = onReport,
                onBlock = onBlock,
                onDelete = onDelete,
                blockUsername = username,
                modifier = Modifier.align(Alignment.TopEnd),
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest)
    }
}

/** A reply row's kebab: "Hapus balasan" first (iff [onDelete] — the viewer's own reply), then
 *  "Blokir @{username}" (iff [onBlock] — mobile-block-from-content), then "Laporkan" (every reply, ungated by
 *  authorship — mobile-content-report). Mirrors the post kebab's block-above-report order. */
@Composable
private fun ReplyActionsMenu(
    onReport: () -> Unit,
    onBlock: (() -> Unit)?,
    onDelete: (() -> Unit)?,
    blockUsername: String,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.testTag(POST_DETAIL_REPORT_REPLY_TAG),
        ) {
            RowKebabIcon()
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (onDelete != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.post_detail_reply_delete_action)) },
                    onClick = {
                        expanded = false
                        onDelete()
                    },
                    modifier = Modifier.testTag(POST_DETAIL_DELETE_REPLY_TAG),
                )
            }
            if (onBlock != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.profile_block_action, blockUsername)) },
                    onClick = {
                        expanded = false
                        onBlock()
                    },
                    modifier = Modifier.testTag(POST_DETAIL_BLOCK_REPLY_TAG),
                )
            }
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

@Composable
internal fun RepliesLoading() {
    ListLoadingContent(message = stringResource(Res.string.loading), modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp))
}

@Composable
internal fun RepliesEmpty() {
    ListMessageContent(message = stringResource(Res.string.post_detail_replies_empty), modifier = Modifier.fillMaxWidth())
}

@Composable
internal fun RepliesError(onRetry: () -> Unit) {
    ListErrorContent(onRetry = onRetry, modifier = Modifier.fillMaxWidth())
}
