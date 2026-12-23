package id.nearyou.app.screens.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Badge
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import id.nearyou.app.chat.ConversationsFlow
import id.nearyou.app.ui.components.LetterAvatar
import id.nearyou.app.ui.components.ListCenteredMessageState
import id.nearyou.app.ui.components.ListErrorState
import id.nearyou.app.ui.components.ListLoadingState
import id.nearyou.app.ui.components.LoadMoreFooter
import id.nearyou.app.ui.components.LoadMoreOnScrollEnd
import id.nearyou.app.ui.components.PinToTopOnPrepend
import id.nearyou.app.ui.components.PremiumBadgeIcon
import id.nearyou.app.ui.components.ScrollToTopOnSectionTap
import id.nearyou.app.ui.components.SearchField
import id.nearyou.app.ui.components.relativeDayTimeLabel
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.chat_account_deleted
import id.nearyou.resources.generated.resources.chat_list_empty
import id.nearyou.resources.generated.resources.chat_list_loading
import id.nearyou.resources.generated.resources.chat_list_no_matches
import id.nearyou.resources.generated.resources.chat_list_search_hint
import id.nearyou.resources.generated.resources.chat_list_title
import id.nearyou.resources.generated.resources.chat_message_redacted
import id.nearyou.resources.generated.resources.chat_new_message
import id.nearyou.resources.generated.resources.chat_preview_own
import id.nearyou.resources.generated.resources.chat_shared_post_label
import id.nearyou.resources.generated.resources.chat_unread_count_a11y
import id.nearyou.resources.generated.resources.chat_unread_count_overflow_a11y
import id.nearyou.resources.generated.resources.chat_unread_overflow
import id.nearyou.resources.generated.resources.ic_edit_square
import id.nearyou.resources.generated.resources.post_card_handle
import id.nearyou.resources.generated.resources.timeline_session_redirect
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import kotlin.time.Clock

/** Test tag on the scrollable surface (every state renders one so pull-to-refresh works from each). */
const val CONVERSATION_LIST_TAG: String = "conversationList"

/** Test tag on each conversation row — lets the screen test target the open-thread tap. */
const val CONVERSATION_ROW_TAG: String = "conversationRow"

/** Test tag on the in-body header row (its title and the nav label are both "Pesan"). */
const val CONVERSATION_LIST_HEADER_TAG: String = "conversationListHeader"

/** Test tag on a row's trailing last-message time. */
const val CONVERSATION_ROW_TIME_TAG: String = "conversationRowTime"

/** Test tag on a row's unread-count badge (present only when the row is unread). */
const val CONVERSATION_ROW_UNREAD_TAG: String = "conversationRowUnread"

/** Test tag on the new-message button. */
const val CONVERSATION_LIST_NEW_MESSAGE_TAG: String = "conversationListNewMessage"

/** Room under the last row for the new-message button: its 56dp plus the 16dp margin above and below it. */
private val NEW_MESSAGE_BUTTON_SPACE = 88.dp

/** Above this a badge reads [chat_unread_overflow] ("99+"): a row's and the Pesan nav item's. The server caps both at 100. */
internal const val UNREAD_BADGE_MAX: Int = 99

/**
 * The conversation-list surface (mockup frame 2): the body of the shell's Pesan section (chat-bottom-nav-section), so it
 * declares no Scaffold or app bar and takes no back callback. It leads with an in-body title (the Notifikasi header
 * idiom) and overlays the new-message button at its bottom end, as Home does its composer button. Injects
 * [ConversationsFlow] and observes a `HomeRoute`-scoped [ConversationListViewModel] (its single `uiState` projection +
 * the separate `isRefreshing` flag, mirroring the timelines), so the list and the search survive section switches. A row
 * tap pushes [ChatThreadRoute][id.nearyou.app.screens.routing.ChatThreadRoute] via the hoisted
 * [onOpenThread] (carrying the row's PII-free partner display fields + the conversation id); the screen
 * holds NO back-stack reference (navigation-free). Every string via `stringResource`.
 *
 * `chat-unread-badge` (design D4): a row tap zeroes that row's badge before navigating, and every `ON_RESUME`
 * after the first re-reads the list silently, so the server's counts replace the local edit.
 *
 * `chat-list-preview-search`: a person search over the list, further pages on scroll, and the new-message button
 * ([onNewMessage]). [unreadConversationCount] is the shell's Pesan badge count, forwarded to the ViewModel so a rise
 * re-reads the list (docs/11 §2.3).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationListScreen(
    onOpenThread: (ConversationRow) -> Unit,
    onNewMessage: () -> Unit = {},
    unreadConversationCount: Int = 0,
    // The row times' "today". A screen test pins it so "09.12" / "Kemarin" cannot flip at local midnight.
    clock: Clock = Clock.System,
) {
    val flow = koinInject<ConversationsFlow>()
    val viewModel = viewModel { ConversationListViewModel(flow) }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    val searchText by viewModel.searchText.collectAsStateWithLifecycle()
    val isLoadingMore by viewModel.isLoadingMore.collectAsStateWithLifecycle()
    val loadMoreError by viewModel.loadMoreError.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.onResumed() }
    LaunchedEffect(viewModel, unreadConversationCount) { viewModel.onUnreadConversationCount(unreadConversationCount) }

    // The shell consumed its padding (bottom bar included), so imePadding lifts the body by the keyboard less that bar.
    Box(modifier = Modifier.fillMaxSize().imePadding()) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Frame 2's title without its bell (design D8): the Notifikasi in-body header, title only.
            Row(
                // The Notifikasi header's height with its 48dp button, so the title holds still across a section switch.
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .heightIn(min = 48.dp)
                        .testTag(CONVERSATION_LIST_HEADER_TAG),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = stringResource(Res.string.chat_list_title), style = MaterialTheme.typography.titleLarge)
            }
            SearchField(
                value = searchText,
                onValueChange = viewModel::onSearchTextChange,
                onSubmit = viewModel::onSearchSubmit,
                onClear = { viewModel.onSearchTextChange("") },
                placeholder = stringResource(Res.string.chat_list_search_hint),
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
                // Frame 2's search bar: a pill on surfaceContainerHigh, without the text field's underline.
                shape = MaterialTheme.shapes.extraLarge,
                colors =
                    TextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
            )
            PullToRefreshBox(
                isRefreshing = isRefreshing,
                onRefresh = viewModel::reload,
                modifier = Modifier.fillMaxSize(),
            ) {
                // The non-Content states are the shared list-state kit (docs/11 § 2.1), each scrollable so the
                // pull works from it.
                when (val state = uiState) {
                    ConversationListUiState.Loading ->
                        ListLoadingState(message = stringResource(Res.string.chat_list_loading), testTag = CONVERSATION_LIST_TAG)
                    ConversationListUiState.Empty ->
                        ListCenteredMessageState(message = stringResource(Res.string.chat_list_empty), testTag = CONVERSATION_LIST_TAG)
                    is ConversationListUiState.NoMatches ->
                        ListCenteredMessageState(
                            message = stringResource(Res.string.chat_list_no_matches, state.query),
                            testTag = CONVERSATION_LIST_TAG,
                        )
                    ConversationListUiState.Error -> ListErrorState(onRetry = viewModel::reload, testTag = CONVERSATION_LIST_TAG)
                    ConversationListUiState.SessionRedirect ->
                        ListCenteredMessageState(
                            message = stringResource(Res.string.timeline_session_redirect),
                            testTag = CONVERSATION_LIST_TAG,
                        )
                    is ConversationListUiState.Content ->
                        ConversationRows(
                            rows = state.rows,
                            clock = clock,
                            isLoadingMore = isLoadingMore,
                            loadMoreError = loadMoreError,
                            onLoadMore = viewModel::onLoadMore,
                            onRetryLoadMore = viewModel::onRetryLoadMore,
                            onOpenThread = { row ->
                                viewModel.onThreadOpened(row.conversationId)
                                onOpenThread(row)
                            },
                        )
                }
            }
        }
        FloatingActionButton(
            onClick = onNewMessage,
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp).testTag(CONVERSATION_LIST_NEW_MESSAGE_TAG),
        ) {
            Icon(
                painter = painterResource(Res.drawable.ic_edit_square),
                contentDescription = stringResource(Res.string.chat_new_message),
            )
        }
    }
}

@Composable
private fun ConversationRows(
    rows: List<ConversationRow>,
    clock: Clock,
    isLoadingMore: Boolean,
    loadMoreError: Boolean,
    onLoadMore: () -> Unit,
    onRetryLoadMore: () -> Unit,
    onOpenThread: (ConversationRow) -> Unit,
) {
    val listState = rememberLazyListState()
    LoadMoreOnScrollEnd(listState = listState, onLoadMore = onLoadMore)
    // A return re-read moves a conversation with a new message to the top: keep it in view.
    PinToTopOnPrepend(listState = listState, firstKey = rows.firstOrNull()?.conversationId)
    ScrollToTopOnSectionTap(listState)
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().testTag(CONVERSATION_LIST_TAG),
        contentPadding = PaddingValues(bottom = NEW_MESSAGE_BUTTON_SPACE),
    ) {
        items(items = rows, key = { it.conversationId }, contentType = { "conversation" }) { row ->
            ConversationRowItem(row = row, rowTag = CONVERSATION_ROW_TAG, onOpen = { onOpenThread(row) }, clock = clock)
        }
        item(key = "loadMoreFooter", contentType = "footer") {
            LoadMoreFooter(isLoadingMore = isLoadingMore, loadMoreError = loadMoreError, onRetry = onRetryLoadMore)
        }
    }
}

/**
 * One frame-2 two-line row (12/16 padding, 16dp gaps): the shared [LetterAvatar] (40dp), the partner display
 * name + [PremiumBadgeIcon] over the last-message preview (the `@username` while there is no message), and the
 * trailing last-message time ([relativeDayTimeLabel]). An unread row (`chat-unread-badge`, frame 2) turns the time
 * `primary` + bold, the preview `onSurface` + bold, and adds the count [Badge] under the time. Also the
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
    val unread = row.unreadCount > 0
    val preview = row.preview
    val secondLine =
        when {
            preview != null -> previewText(preview)
            masked -> null
            else -> stringResource(Res.string.post_card_handle, row.partnerUsername)
        }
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
        // Decorative, and kept out of the spoken row: VoiceOver gets only the first five text parts of a clickable node
        // (Compose for iOS), and the initials pushed the unread count of a Premium partner to the sixth place.
        LetterAvatar(displayName = name, username = row.partnerUsername, modifier = Modifier.clearAndSetSemantics {})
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
            if (secondLine != null) {
                Text(
                    text = secondLine,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (unread) FontWeight.Bold else null,
                    color = if (unread) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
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

@Composable
private fun previewText(preview: ConversationPreview): String =
    when (preview) {
        is ConversationPreview.Text -> ownPrefixed(preview.text, preview.isOwn)
        is ConversationPreview.SharedPost -> ownPrefixed(stringResource(Res.string.chat_shared_post_label), preview.isOwn)
        ConversationPreview.Redacted -> stringResource(Res.string.chat_message_redacted)
    }

@Composable
private fun ownPrefixed(
    text: String,
    isOwn: Boolean,
): String = if (isOwn) stringResource(Res.string.chat_preview_own, text) else text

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
        modifier = Modifier.testTag(CONVERSATION_ROW_UNREAD_TAG).clearAndSetSemantics { contentDescription = description },
    ) {
        // Frame 2's .count is 11px w700; the M3 Badge's own labelSmall carries the size, the weight is the frame's.
        Text(
            text = if (overflow) stringResource(Res.string.chat_unread_overflow) else count.toString(),
            fontWeight = FontWeight.Bold,
        )
    }
}
