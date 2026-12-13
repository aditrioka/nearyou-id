package id.nearyou.app.screens.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Badge
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import id.nearyou.app.chat.ConversationsFlow
import id.nearyou.app.ui.components.BackNavigationIcon
import id.nearyou.app.ui.components.LetterAvatar
import id.nearyou.app.ui.components.ListCenteredMessageState
import id.nearyou.app.ui.components.ListErrorState
import id.nearyou.app.ui.components.ListLoadingState
import id.nearyou.app.ui.components.PremiumBadgeIcon
import id.nearyou.app.ui.components.relativeDayTimeLabel
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.chat_account_deleted
import id.nearyou.resources.generated.resources.chat_list_empty
import id.nearyou.resources.generated.resources.chat_list_loading
import id.nearyou.resources.generated.resources.chat_list_title
import id.nearyou.resources.generated.resources.chat_unread_count_a11y
import id.nearyou.resources.generated.resources.chat_unread_count_overflow_a11y
import id.nearyou.resources.generated.resources.chat_unread_overflow
import id.nearyou.resources.generated.resources.post_card_handle
import id.nearyou.resources.generated.resources.timeline_session_redirect
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import kotlin.time.Clock

/** Test tag on the scrollable surface (every state renders one so pull-to-refresh works from each). */
const val CONVERSATION_LIST_TAG: String = "conversationList"

/** Test tag on each conversation row — lets the screen test target the open-thread tap. */
const val CONVERSATION_ROW_TAG: String = "conversationRow"

/** Test tag on the back affordance. */
const val CONVERSATION_LIST_BACK_TAG: String = "conversationListBack"

/** Test tag on a row's trailing last-message time. */
const val CONVERSATION_ROW_TIME_TAG: String = "conversationRowTime"

/** Test tag on a row's unread-count badge (present only when the row is unread). */
const val CONVERSATION_ROW_UNREAD_TAG: String = "conversationRowUnread"

/** Above this the badge reads [chat_unread_overflow] ("99+"); the server caps the count at 100. */
private const val UNREAD_BADGE_MAX: Int = 99

/**
 * The conversation-list surface ([ConversationListRoute][id.nearyou.app.screens.routing.ConversationListRoute],
 * mockup frame 2) — opened from the Home brand app-bar "Pesan" action and overlaid on the section shell
 * via the ROOT back stack (design D3/D5). Injects [ConversationsFlow] and observes a route-scoped
 * [ConversationListViewModel] (its single `uiState` projection + the separate `isRefreshing` flag,
 * mirroring the timelines). A row
 * tap pushes [ChatThreadRoute][id.nearyou.app.screens.routing.ChatThreadRoute] via the hoisted
 * [onOpenThread] (carrying the row's PII-free partner display fields + the conversation id); the screen
 * holds NO back-stack reference (navigation-free). Every string via `stringResource`.
 *
 * `chat-unread-badge` (design D4): a row tap zeroes that row's badge before navigating, and every `ON_RESUME`
 * after the first re-reads the list silently, so the server's counts replace the local edit.
 */
@Composable
fun ConversationListScreen(
    onBack: () -> Unit,
    onOpenThread: (ConversationRow) -> Unit,
    // The row times' "today". A screen test pins it so "09.12" / "Kemarin" cannot flip at local midnight.
    clock: Clock = Clock.System,
) {
    val flow = koinInject<ConversationsFlow>()
    val viewModel = viewModel { ConversationListViewModel(flow) }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.onResumed() }

    ConversationListContent(
        uiState = uiState,
        clock = clock,
        isRefreshing = isRefreshing,
        onRefresh = viewModel::reload,
        onRetry = viewModel::reload,
        onBack = onBack,
        onOpenThread = { row ->
            viewModel.onThreadOpened(row.conversationId)
            onOpenThread(row)
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConversationListContent(
    uiState: ConversationListUiState,
    clock: Clock,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    onOpenThread: (ConversationRow) -> Unit,
) {
    Scaffold(
        // Frame 2 app bar: an M3 TopAppBar (64dp, titleLarge) that applies its own status-bar inset. The list
        // overlays the shell via the root stack, so it leads with the back arrow (the frame-7 idiom).
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(Res.string.chat_list_title)) },
                navigationIcon = {
                    BackNavigationIcon(onBack = onBack, modifier = Modifier.testTag(CONVERSATION_LIST_BACK_TAG))
                },
            )
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = onRefresh,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            // The non-Content states are the shared list-state kit (docs/11 § 2.1), each scrollable so the
            // pull works from it.
            when (uiState) {
                ConversationListUiState.Loading ->
                    ListLoadingState(message = stringResource(Res.string.chat_list_loading), testTag = CONVERSATION_LIST_TAG)
                ConversationListUiState.Empty ->
                    ListCenteredMessageState(message = stringResource(Res.string.chat_list_empty), testTag = CONVERSATION_LIST_TAG)
                ConversationListUiState.Error -> ListErrorState(onRetry = onRetry, testTag = CONVERSATION_LIST_TAG)
                ConversationListUiState.SessionRedirect ->
                    ListCenteredMessageState(
                        message = stringResource(Res.string.timeline_session_redirect),
                        testTag = CONVERSATION_LIST_TAG,
                    )
                is ConversationListUiState.Content -> ConversationRows(uiState.rows, clock, onOpenThread)
            }
        }
    }
}

@Composable
private fun ConversationRows(
    rows: List<ConversationRow>,
    clock: Clock,
    onOpenThread: (ConversationRow) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag(CONVERSATION_LIST_TAG),
        contentPadding = PaddingValues(top = 8.dp),
    ) {
        items(items = rows, key = { it.conversationId }, contentType = { "conversation" }) { row ->
            ConversationRowItem(row = row, rowTag = CONVERSATION_ROW_TAG, onOpen = { onOpenThread(row) }, clock = clock)
        }
    }
}

/**
 * One frame-2 two-line row (12/16 padding, 16dp gaps): the shared [LetterAvatar] (40dp), the partner display
 * name + [PremiumBadgeIcon] over the `@username`, and the trailing last-message time ([relativeDayTimeLabel]).
 * The list wire carries `last_message_at` but not the message text, so the second line is the handle. An unread
 * row (`chat-unread-badge`, frame 2) turns the time `primary` + bold and adds the count [Badge] under it. Also the
 * share-to-chat picker's row ([ConversationPickerScreen]), so both lists show the same identity and badge
 * treatment. [clock] is the time label's "today".
 */
@Composable
internal fun ConversationRowItem(
    row: ConversationRow,
    rowTag: String,
    onOpen: () -> Unit,
    clock: Clock = Clock.System,
) {
    // The backend COALESCE-masks a shadow-banned / deleted partner to "Akun Dihapus" / akun_dihapus. The mask (or a
    // blank edge value) renders the chat_account_deleted label with no handle or badge beside it.
    val masked = isMaskedPartner(row.partnerUsername, row.partnerDisplayName)
    val name = if (masked) stringResource(Res.string.chat_account_deleted) else row.partnerDisplayName
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpen)
                .testTag(rowTag)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        LetterAvatar(displayName = name, username = row.partnerUsername)
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (row.partnerIsPremium && !masked) PremiumBadgeIcon()
            }
            if (!masked) {
                Text(
                    text = stringResource(Res.string.post_card_handle, row.partnerUsername),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val unread = row.unreadCount > 0
        if (row.lastMessageAtIso != null || unread) {
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                row.lastMessageAtIso?.let { iso ->
                    Text(
                        text = relativeDayTimeLabel(iso, clock.now()),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (unread) FontWeight.Bold else null,
                        color = if (unread) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag(CONVERSATION_ROW_TIME_TAG),
                    )
                }
                if (unread) UnreadBadge(row.unreadCount)
            }
        }
    }
}

/** Frame 2's `.count` pill: the M3 [Badge] in brand primary, announced as "N pesan belum dibaca", or "more than 99"
 *  at the cap (the PostCard count idiom: the description replaces the bare number in the spoken label). */
@Composable
private fun UnreadBadge(count: Int) {
    val overflow = count > UNREAD_BADGE_MAX
    val description =
        if (overflow) {
            stringResource(Res.string.chat_unread_count_overflow_a11y)
        } else {
            stringResource(Res.string.chat_unread_count_a11y, count)
        }
    Badge(
        containerColor = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        modifier = Modifier.testTag(CONVERSATION_ROW_UNREAD_TAG).semantics { contentDescription = description },
    ) {
        // Frame 2's .count is 11px w700; the M3 Badge's own labelSmall carries the size, the weight is the frame's.
        Text(
            text = if (overflow) stringResource(Res.string.chat_unread_overflow) else count.toString(),
            fontWeight = FontWeight.Bold,
        )
    }
}
