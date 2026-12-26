package id.nearyou.app.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import id.nearyou.app.data.block.BlockedUser
import id.nearyou.app.data.block.BlockedUsersFlow
import id.nearyou.app.data.block.BlockedUsersOutcome
import id.nearyou.app.ui.components.ListCenteredMessageState
import id.nearyou.app.ui.components.ListErrorState
import id.nearyou.app.ui.components.ListLoadingState
import id.nearyou.app.ui.components.LoadMoreFooter
import id.nearyou.app.ui.components.LoadMoreOnScrollEnd
import id.nearyou.app.ui.components.NearYouSnackbarHost
import id.nearyou.app.ui.components.PillButton
import id.nearyou.app.ui.components.UserRow
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.blocked_users_empty
import id.nearyou.resources.generated.resources.blocked_users_title
import id.nearyou.resources.generated.resources.blocked_users_unblock
import id.nearyou.resources.generated.resources.ic_block
import id.nearyou.resources.generated.resources.loading
import id.nearyou.resources.generated.resources.signin_error_network
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

/** Test tag on the block list and on its loading, empty and error states. */
const val BLOCKED_USERS_LIST_TAG: String = "blockedUsersList"

/**
 * The block-list management surface (`mobile-settings` § "Block-list management") — Settings › Privasi ›
 * "Pengguna diblokir". A pushed root-stack overlay owning its own Scaffold + back bar. Lists the viewer's
 * outbound blocks (`GET /api/v1/blocks`) via a `BlockedUsersRoute`-scoped [BlockedUsersViewModel] and
 * unblocks (`DELETE /api/v1/blocks/{userId}`). Each row shows the blocked user's display name + @handle —
 * NEVER the UUID (PII discipline). A terminal `401` routes to sign-in via [onTokenInvalid]; an unblock
 * failure keeps the row and shows a non-trapping snackbar (NOT an optimistic drop). All copy via
 * `:shared:resources`, under `NearYouTheme`.
 */
@Composable
fun BlockedUsersScreen(
    onBack: () -> Unit,
    onTokenInvalid: () -> Unit,
) {
    val flow = koinInject<BlockedUsersFlow>()
    val viewModel = viewModel { BlockedUsersViewModel(flow) }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    // Kept alongside uiState only for the terminal-401 → sign-in navigation side-effect below (the raw
    // domain-state seam); the rendered state is the single uiState, not an in-composable re-projection.
    val outcome by viewModel.outcome.collectAsStateWithLifecycle()
    val unblockError by viewModel.unblockError.collectAsStateWithLifecycle()
    val unblocking by viewModel.unblocking.collectAsStateWithLifecycle()
    val isLoadingMore by viewModel.isLoadingMore.collectAsStateWithLifecycle()
    val loadMoreError by viewModel.loadMoreError.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val unblockErrorText = stringResource(Res.string.signin_error_network)

    // Terminal 401 → route to sign-in (the SessionInvalidator re-route is already in flight).
    LaunchedEffect(outcome) {
        if (outcome is BlockedUsersOutcome.TokenInvalid) onTokenInvalid()
    }
    // One-shot unblock-failure snackbar (row kept) → then clear the flag.
    LaunchedEffect(unblockError) {
        if (unblockError) {
            snackbarHostState.showSnackbar(unblockErrorText)
            viewModel.consumeUnblockError()
        }
    }

    Scaffold(
        topBar = { SettingsTopBar(title = stringResource(Res.string.blocked_users_title), onBack = onBack) },
        snackbarHost = { NearYouSnackbarHost(snackbarHostState) },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding).background(MaterialTheme.colorScheme.background)) {
            // Bind to a local so the Content branch can smart-cast (uiState is a delegated property).
            when (val state = uiState) {
                BlockedUsersUiState.Loading ->
                    ListLoadingState(message = stringResource(Res.string.loading), testTag = BLOCKED_USERS_LIST_TAG)
                BlockedUsersUiState.Empty ->
                    ListCenteredMessageState(
                        message = stringResource(Res.string.blocked_users_empty),
                        testTag = BLOCKED_USERS_LIST_TAG,
                        icon = Res.drawable.ic_block,
                    )
                BlockedUsersUiState.Error -> ListErrorState(onRetry = viewModel::reload, testTag = BLOCKED_USERS_LIST_TAG)
                // Terminal 401 → neutral placeholder while the sign-in re-route lands.
                BlockedUsersUiState.SessionRedirect ->
                    ListLoadingState(message = stringResource(Res.string.loading), testTag = BLOCKED_USERS_LIST_TAG)
                is BlockedUsersUiState.Content ->
                    BlockedUsersList(
                        rows = state.rows,
                        unblocking = unblocking,
                        onUnblock = viewModel::unblock,
                        isLoadingMore = isLoadingMore,
                        loadMoreError = loadMoreError,
                        onLoadMore = viewModel::onLoadMore,
                        onRetryLoadMore = viewModel::onRetryLoadMore,
                    )
            }
        }
    }
}

@Composable
private fun BlockedUsersList(
    rows: List<BlockedUser>,
    unblocking: Set<String>,
    onUnblock: (String) -> Unit,
    isLoadingMore: Boolean,
    loadMoreError: Boolean,
    onLoadMore: () -> Unit,
    onRetryLoadMore: () -> Unit,
) {
    val listState = rememberLazyListState()
    LoadMoreOnScrollEnd(listState = listState, onLoadMore = onLoadMore)
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().testTag(BLOCKED_USERS_LIST_TAG),
    ) {
        items(items = rows, key = { it.userId }, contentType = { "blockedUser" }) { user ->
            // The row opens nothing: only the button reacts, disabled while this user's `DELETE` is in flight.
            UserRow(displayName = user.displayName, username = user.username, isPremium = user.isPremium, onClick = null) {
                PillButton(
                    text = stringResource(Res.string.blocked_users_unblock),
                    onClick = { onUnblock(user.userId) },
                    enabled = user.userId !in unblocking,
                )
            }
        }
        // Load-more footer: spinner while a page loads, non-destructive retry on error, nothing at end
        // (mobile-design-system § "Canonical list load-more pattern"). The scroll-end detector above
        // drives onLoadMore; the LoadMoreController's guards make an eager trigger on a short list a no-op.
        item(key = "loadMoreFooter", contentType = "footer") {
            LoadMoreFooter(
                isLoadingMore = isLoadingMore,
                loadMoreError = loadMoreError,
                onRetry = onRetryLoadMore,
            )
        }
    }
}
