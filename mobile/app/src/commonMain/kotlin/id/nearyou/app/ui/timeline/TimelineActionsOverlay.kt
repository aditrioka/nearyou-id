package id.nearyou.app.ui.timeline

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import id.nearyou.app.data.report.ReportReasonCategory
import id.nearyou.app.ui.components.BlockConfirmDialog
import id.nearyou.app.ui.components.DeleteConfirmDialog
import id.nearyou.app.ui.components.NearYouSnackbarHost
import id.nearyou.app.ui.components.ReportDialog
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.chat_send_blocked
import id.nearyou.resources.generated.resources.post_delete_body
import id.nearyou.resources.generated.resources.post_delete_failed
import id.nearyou.resources.generated.resources.post_delete_title
import id.nearyou.resources.generated.resources.profile_action_failed
import id.nearyou.resources.generated.resources.profile_action_user_unavailable
import id.nearyou.resources.generated.resources.profile_block_rate_limited
import id.nearyou.resources.generated.resources.profile_block_success_toast
import id.nearyou.resources.generated.resources.profile_report_rate_limited
import id.nearyou.resources.generated.resources.profile_report_success_toast
import id.nearyou.resources.generated.resources.report_title_post
import id.nearyou.resources.generated.resources.signin_error_network
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * The shared timeline kebab-actions UI (`timeline-card-report-kebab` design D5, grown by
 * `timeline-card-block-kebab` design D6 — formerly `TimelineReportOverlay`) — mounted once inside each
 * feed screen's root `Box` (the timeline screens are inset-free with no `Scaffold` of their own, so
 * there is no existing snackbar host). Renders, off the hoisted per-feed controller state:
 *
 * - the shared [ReportDialog] (post title variant) while [reportingPostId] is non-null;
 * - the shared [BlockConfirmDialog] (canonical docs/03 copy) while [blockTarget] is non-null — both
 *   `AlertDialog`s are `Dialog` windows, so where this composable sits in the tree does not affect
 *   their z-order;
 * - the shared [DeleteConfirmDialog] (post copy) while [deleteTarget] is non-null (`mobile-post-deletion`;
 *   its params default inert, so a host without the action — Following — passes nothing);
 * - ONE [NearYouSnackbarHost] fed by the report, block AND delete-failure one-shot messages (each resolved via
 *   `stringResource`, cleared via its own shown-callback once shown — the post-detail snackbar
 *   pattern; a single host so the three actions never stack duplicate hosts in the feed Box). Hosts
 *   pass [modifier] to align the snackbar (bottom of the feed Box). Where a round button stands there, the snackbar
 *   stands above it ([LocalFeedButtonSpace]);
 * - the card send action's results (`mobile-post-card-send-message`, params default inert): [chatMessage] into
 *   the same snackbar host, and the [openChat] navigation one-shot handed to [onOpenChat] then cleared via
 *   [onChatOpened] — one effect here instead of one per host.
 */
@Composable
fun TimelineActionsOverlay(
    reportingPostId: String?,
    reportMessage: TimelineReportMessage?,
    onSubmit: (ReportReasonCategory, String?) -> Unit,
    onDismiss: () -> Unit,
    onMessageShown: () -> Unit,
    dialogTestTag: String,
    blockTarget: TimelineBlockTarget?,
    blockMessage: TimelineBlockMessage?,
    onBlockConfirm: () -> Unit,
    onBlockDismiss: () -> Unit,
    onBlockMessageShown: () -> Unit,
    blockDialogTestTag: String,
    modifier: Modifier = Modifier,
    deleteTarget: String? = null,
    deleteFailed: Boolean = false,
    onDeleteConfirm: () -> Unit = {},
    onDeleteDismiss: () -> Unit = {},
    onDeleteMessageShown: () -> Unit = {},
    deleteDialogTestTag: String = "",
    chatMessage: TimelineChatMessage? = null,
    onChatMessageShown: () -> Unit = {},
    openChat: PostChatTarget? = null,
    onOpenChat: (PostChatTarget) -> Unit = {},
    onChatOpened: () -> Unit = {},
) {
    if (reportingPostId != null) {
        ReportDialog(
            title = Res.string.report_title_post,
            testTag = dialogTestTag,
            onSubmit = onSubmit,
            onDismiss = onDismiss,
        )
    }
    if (blockTarget != null) {
        BlockConfirmDialog(
            username = blockTarget.authorUsername,
            onConfirm = onBlockConfirm,
            onDismiss = onBlockDismiss,
            testTag = blockDialogTestTag,
        )
    }
    if (deleteTarget != null) {
        DeleteConfirmDialog(
            title = Res.string.post_delete_title,
            body = Res.string.post_delete_body,
            testTag = deleteDialogTestTag,
            onConfirm = onDeleteConfirm,
            onDismiss = onDeleteDismiss,
        )
    }
    val snackbarHostState = remember { SnackbarHostState() }
    val reportText = reportMessage?.let { stringResource(it.resource()) }
    LaunchedEffect(reportMessage) {
        if (reportText != null) {
            snackbarHostState.showSnackbar(reportText)
            onMessageShown()
        }
    }
    val blockText = blockMessage?.let { stringResource(it.resource()) }
    LaunchedEffect(blockMessage) {
        if (blockText != null) {
            snackbarHostState.showSnackbar(blockText)
            onBlockMessageShown()
        }
    }
    val deleteFailedText = stringResource(Res.string.post_delete_failed)
    LaunchedEffect(deleteFailed) {
        if (deleteFailed) {
            snackbarHostState.showSnackbar(deleteFailedText)
            onDeleteMessageShown()
        }
    }
    val chatText = chatMessage?.let { stringResource(it.resource()) }
    LaunchedEffect(chatMessage) {
        if (chatText != null) {
            snackbarHostState.showSnackbar(chatText)
            onChatMessageShown()
        }
    }
    LaunchedEffect(openChat) {
        if (openChat != null) {
            onOpenChat(openChat)
            onChatOpened()
        }
    }
    NearYouSnackbarHost(hostState = snackbarHostState, modifier = modifier.padding(bottom = LocalFeedButtonSpace.current))
}

/**
 * How much of the feed's bottom end a round button takes, its margin included, above the system navigation area. The
 * host that draws the button provides it, and the snackbar stands on top of it. 0 without a button.
 */
val LocalFeedButtonSpace: ProvidableCompositionLocal<Dp> = compositionLocalOf { 0.dp }

/** Maps the one-shot [TimelineChatMessage] to the SAME copy the profile "Kirim pesan" action uses. */
internal fun TimelineChatMessage.resource(): StringResource =
    when (this) {
        TimelineChatMessage.BLOCKED -> Res.string.chat_send_blocked
        TimelineChatMessage.UNAVAILABLE -> Res.string.profile_action_user_unavailable
        TimelineChatMessage.FAILED -> Res.string.profile_action_failed
    }

/** Maps the one-shot [TimelineReportMessage] to its `:shared:resources` string — the SAME copy the
 *  post-detail report surface uses (success toast / rate-limit / network retry). */
private fun TimelineReportMessage.resource(): StringResource =
    when (this) {
        TimelineReportMessage.SUCCESS -> Res.string.profile_report_success_toast
        TimelineReportMessage.RATE_LIMITED -> Res.string.profile_report_rate_limited
        TimelineReportMessage.FAILED -> Res.string.signin_error_network
    }

/** Maps the one-shot [TimelineBlockMessage] to its `:shared:resources` string — the SAME canonical
 *  block copy the profile + post-detail surfaces use (docs/03 §Block User UX). */
private fun TimelineBlockMessage.resource(): StringResource =
    when (this) {
        TimelineBlockMessage.SUCCESS -> Res.string.profile_block_success_toast
        TimelineBlockMessage.RATE_LIMITED -> Res.string.profile_block_rate_limited
        TimelineBlockMessage.FAILED -> Res.string.signin_error_network
    }
