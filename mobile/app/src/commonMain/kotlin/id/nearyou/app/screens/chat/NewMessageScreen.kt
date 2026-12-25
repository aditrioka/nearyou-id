package id.nearyou.app.screens.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.chat.ChatFlow
import id.nearyou.app.followlist.FollowListFlow
import id.nearyou.app.ui.components.BackNavigationIcon
import id.nearyou.app.ui.components.ListCenteredMessageState
import id.nearyou.app.ui.components.ListErrorState
import id.nearyou.app.ui.components.ListLoadingState
import id.nearyou.app.ui.components.LoadMoreFooter
import id.nearyou.app.ui.components.LoadMoreOnScrollEnd
import id.nearyou.app.ui.components.NearYouSnackbarHost
import id.nearyou.app.ui.components.NearYouTopBar
import id.nearyou.app.ui.components.TopBarTitle
import id.nearyou.app.ui.components.UserRow
import id.nearyou.app.ui.timeline.resource
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.chat_new_message
import id.nearyou.resources.generated.resources.chat_new_message_empty
import id.nearyou.resources.generated.resources.ic_person_add_filled
import id.nearyou.resources.generated.resources.loading
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

/** Test tag on the scrollable surface (every state renders one so pull-to-refresh works from each). */
const val NEW_MESSAGE_LIST_TAG: String = "newMessageList"

/** Test tag on each person row. */
const val NEW_MESSAGE_ROW_TAG: String = "newMessageRow"

/** Test tag on the back affordance. */
const val NEW_MESSAGE_BACK_TAG: String = "newMessageBack"

/**
 * The "Pesan baru" surface ([NewMessageRoute][id.nearyou.app.screens.routing.NewMessageRoute]), opened by the Pesan
 * list's new-message button: the people the caller follows, newest follow first. A tap opens or resumes the 1:1
 * conversation and hands the thread to [onOpenThread]; a refusal shows the post card's "kirim pesan" copy. Finding
 * people the caller does not follow stays with the search screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewMessageScreen(
    onBack: () -> Unit,
    onOpenThread: (NewMessageTarget) -> Unit,
) {
    val selfUserIdProvider = koinInject<SelfUserIdProvider>()
    val followListFlow = koinInject<FollowListFlow>()
    val chatFlow = koinInject<ChatFlow>()
    val viewModel = viewModel { NewMessageViewModel(selfUserIdProvider, followListFlow, chatFlow) }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    val isLoadingMore by viewModel.isLoadingMore.collectAsStateWithLifecycle()
    val loadMoreError by viewModel.loadMoreError.collectAsStateWithLifecycle()
    val openThread by viewModel.openThread.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val messageText = message?.let { stringResource(it.resource()) }
    LaunchedEffect(message) {
        if (messageText != null) {
            snackbarHostState.showSnackbar(messageText)
            viewModel.onMessageShown()
        }
    }
    LaunchedEffect(openThread) {
        openThread?.let {
            onOpenThread(it)
            viewModel.onThreadOpened()
        }
    }

    Scaffold(
        topBar = {
            Column {
                NearYouTopBar(
                    navigationIcon = { BackNavigationIcon(onBack = onBack, modifier = Modifier.testTag(NEW_MESSAGE_BACK_TAG)) },
                ) { TopBarTitle(stringResource(Res.string.chat_new_message)) }
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest)
            }
        },
        snackbarHost = { NearYouSnackbarHost(snackbarHostState) },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = viewModel::reload,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            // The non-Content states are the shared list-state kit (docs/11 § 2.1).
            when (val state = uiState) {
                NewMessageUiState.Loading ->
                    ListLoadingState(message = stringResource(Res.string.loading), testTag = NEW_MESSAGE_LIST_TAG)
                NewMessageUiState.Empty ->
                    ListCenteredMessageState(
                        message = stringResource(Res.string.chat_new_message_empty),
                        testTag = NEW_MESSAGE_LIST_TAG,
                        icon = Res.drawable.ic_person_add_filled,
                    )
                NewMessageUiState.Error -> ListErrorState(onRetry = viewModel::reload, testTag = NEW_MESSAGE_LIST_TAG)
                is NewMessageUiState.Content -> {
                    val listState = rememberLazyListState()
                    LoadMoreOnScrollEnd(listState = listState, onLoadMore = viewModel::onLoadMore)
                    LazyColumn(state = listState, modifier = Modifier.fillMaxSize().testTag(NEW_MESSAGE_LIST_TAG)) {
                        items(items = state.people, key = { it.userId }, contentType = { "person" }) { person ->
                            UserRow(
                                displayName = person.displayName,
                                username = person.username,
                                isPremium = person.isPremium,
                                onClick = { viewModel.onPick(person) },
                                modifier = Modifier.testTag(NEW_MESSAGE_ROW_TAG),
                            )
                        }
                        item(key = "loadMoreFooter", contentType = "footer") {
                            LoadMoreFooter(
                                isLoadingMore = isLoadingMore,
                                loadMoreError = loadMoreError,
                                onRetry = viewModel::onRetryLoadMore,
                            )
                        }
                    }
                }
            }
        }
    }
}
