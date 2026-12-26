package id.nearyou.app.screens.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Badge
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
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
import id.nearyou.app.ui.components.ListStateButton
import id.nearyou.app.ui.components.LoadMoreFooter
import id.nearyou.app.ui.components.LoadMoreOnScrollEnd
import id.nearyou.app.ui.components.LocalTabletWindow
import id.nearyou.app.ui.components.NearYouTopBar
import id.nearyou.app.ui.components.PinToTopOnPrepend
import id.nearyou.app.ui.components.PremiumBadgeIcon
import id.nearyou.app.ui.components.ScrollToTopOnSectionTap
import id.nearyou.app.ui.components.SearchField
import id.nearyou.app.ui.components.TopBarTitle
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
import id.nearyou.resources.generated.resources.ic_action_search
import id.nearyou.resources.generated.resources.ic_chat_bubble
import id.nearyou.resources.generated.resources.ic_edit_square
import id.nearyou.resources.generated.resources.post_card_handle
import id.nearyou.resources.generated.resources.timeline_session_redirect
import id.nearyou.resources.theme.rowMeta
import id.nearyou.resources.theme.rowText
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import kotlin.time.Clock

/** Test tag on the scrollable surface (every state renders one so pull-to-refresh works from each). */
const val CONVERSATION_LIST_TAG: String = "conversationList"

/** Test tag on each conversation row — lets the screen test target the open-thread tap. */
const val CONVERSATION_ROW_TAG: String = "conversationRow"

/** Test tag on the top bar (its title and the nav label are both "Pesan"). */
const val CONVERSATION_LIST_HEADER_TAG: String = "conversationListHeader"

/** Test tag on a row's last-message time. */
const val CONVERSATION_ROW_TIME_TAG: String = "conversationRowTime"

/** Test tag on a row's unread-count badge (present only when the row is unread). */
const val CONVERSATION_ROW_UNREAD_TAG: String = "conversationRowUnread"

/** Test tag on the new-message button. */
const val CONVERSATION_LIST_NEW_MESSAGE_TAG: String = "conversationListNewMessage"

/** Room under the last row for the new-message button: its 56dp plus the 16dp margin above and below it. */
private val NEW_MESSAGE_BUTTON_SPACE = 88.dp

/** The tint of the row whose thread stands beside the list. */
private const val OPEN_ROW_ALPHA = 0.09f

/** Above this a badge reads [chat_unread_overflow] ("99+"): a row's and the Pesan nav item's. The server caps both at 100. */
internal const val UNREAD_BADGE_MAX: Int = 99

/**
 * The conversation-list surface (mockup frame 2): the body of the shell's Pesan section (chat-bottom-nav-section), so it
 * declares no Scaffold and takes no back callback. It leads with the shared [NearYouTopBar] and overlays the new-message
 * button at its bottom end, as Home does its composer button. Injects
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
 *
 * `tablet-layout`: [openConversation] is the thread that stands beside this list; its row is marked and a change of it
 * re-reads the list. On a tablet the new-message button is the side bar's.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationListScreen(
    onOpenThread: (ConversationRow) -> Unit,
    onNewMessage: () -> Unit = {},
    unreadConversationCount: Int = 0,
    openConversation: OpenConversation? = null,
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
    LaunchedEffect(viewModel, openConversation) { viewModel.onOpenConversation(openConversation) }

    // The shell consumed its padding (bottom bar included), so imePadding lifts the body by the keyboard less that bar.
    Box(modifier = Modifier.fillMaxSize().imePadding()) {
        Column(modifier = Modifier.fillMaxSize()) {
            NearYouTopBar(modifier = Modifier.testTag(CONVERSATION_LIST_HEADER_TAG)) {
                TopBarTitle(stringResource(Res.string.chat_list_title))
            }
            SearchField(
                value = searchText,
                onValueChange = viewModel::onSearchTextChange,
                onSubmit = viewModel::onSearchSubmit,
                onClear = { viewModel.onSearchTextChange("") },
                placeholder = stringResource(Res.string.chat_list_search_hint),
                // The field is 4 dp higher than its pill on both sides: 4 dp above the pill and 6 dp below it.
                modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 2.dp),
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
                        ListCenteredMessageState(
                            message = stringResource(Res.string.chat_list_empty),
                            testTag = CONVERSATION_LIST_TAG,
                            icon = Res.drawable.ic_chat_bubble,
                        ) { ListStateButton(text = stringResource(Res.string.chat_new_message), onClick = onNewMessage) }
                    is ConversationListUiState.NoMatches ->
                        ListCenteredMessageState(
                            message = stringResource(Res.string.chat_list_no_matches, state.query),
                            testTag = CONVERSATION_LIST_TAG,
                            icon = Res.drawable.ic_action_search,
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
                            openConversationId = openConversation?.conversationId,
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
        // On a tablet the side bar has this button.
        if (!LocalTabletWindow.current) {
            FloatingActionButton(
                onClick = onNewMessage,
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp).testTag(CONVERSATION_LIST_NEW_MESSAGE_TAG),
                // A circle, like the composer button on Beranda.
                shape = MaterialTheme.shapes.extraLarge,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                Icon(
                    painter = painterResource(Res.drawable.ic_edit_square),
                    contentDescription = stringResource(Res.string.chat_new_message),
                )
            }
        }
    }
}

@Composable
private fun ConversationRows(
    rows: List<ConversationRow>,
    openConversationId: String?,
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
            ConversationRowItem(
                row = row,
                rowTag = CONVERSATION_ROW_TAG,
                onOpen = { onOpenThread(row) },
                clock = clock,
                isOpen = row.conversationId == openConversationId,
            )
        }
        item(key = "loadMoreFooter", contentType = "footer") {
            LoadMoreFooter(isLoadingMore = isLoadingMore, loadMoreError = loadMoreError, onRetry = onRetryLoadMore)
        }
    }
}

/**
 * One frame-2 row: the 44 dp [LetterAvatar], then two lines. The first has the partner's name, the [PremiumBadgeIcon] and
 * at its end the last message's time ([relativeDayTimeLabel]); the second has the last-message preview (the `@username`
 * while there is no message) and at its end the count [Badge]. An unread row (`chat-unread-badge`) turns the time
 * `primary` and the preview `onSurface` + semibold. Also the share-to-chat picker's row ([ConversationPickerScreen]), so
 * both lists show the same identity and badge treatment. [clock] is the time label's "today". [isOpen]: its thread stands
 * beside the list.
 */
@Composable
internal fun ConversationRowItem(
    row: ConversationRow,
    rowTag: String,
    onOpen: () -> Unit,
    clock: Clock = Clock.System,
    isOpen: Boolean = false,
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
                .then(
                    if (isOpen) {
                        Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = OPEN_ROW_ALPHA)).semantics { selected = true }
                    } else {
                        Modifier
                    },
                ).clickable(onClick = onOpen)
                .testTag(rowTag)
                .padding(start = 12.dp, end = 14.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Decorative, and kept out of the spoken row: VoiceOver gets only the first five text parts of a clickable node
        // (Compose for iOS), and the initials pushed the unread count of a Premium partner to the sixth place.
        LetterAvatar(displayName = name, username = row.partnerUsername, modifier = Modifier.size(44.dp).clearAndSetSemantics {})
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = name,
                        style = MaterialTheme.typography.rowText,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (row.partnerIsPremium && !masked) PremiumBadgeIcon()
                }
                row.lastMessageAtIso?.let { iso ->
                    Text(
                        text = relativeDayTimeLabel(iso, clock.now()),
                        style = MaterialTheme.typography.rowMeta,
                        color = if (unread) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.testTag(CONVERSATION_ROW_TIME_TAG),
                    )
                }
            }
            if (secondLine != null || unread) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = secondLine.orEmpty(),
                        style = MaterialTheme.typography.rowMeta,
                        fontWeight = if (unread) FontWeight.SemiBold else null,
                        color = if (unread) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (unread) UnreadBadge(row.unreadCount)
                }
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
        modifier =
            Modifier
                .testTag(CONVERSATION_ROW_UNREAD_TAG)
                .defaultMinSize(minWidth = 20.dp, minHeight = 20.dp)
                .clearAndSetSemantics { contentDescription = description },
    ) {
        Text(
            text = if (overflow) stringResource(Res.string.chat_unread_overflow) else count.toString(),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Bold,
        )
    }
}
