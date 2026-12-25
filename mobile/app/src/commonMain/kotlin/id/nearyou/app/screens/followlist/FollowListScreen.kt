package id.nearyou.app.screens.followlist

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import id.nearyou.app.followlist.FollowListFlow
import id.nearyou.app.followlist.FollowListTab
import id.nearyou.app.followlist.FollowListUser
import id.nearyou.app.profile.ProfileFlow
import id.nearyou.app.screens.profile.resource
import id.nearyou.app.ui.components.BackNavigationIcon
import id.nearyou.app.ui.components.FollowToggle
import id.nearyou.app.ui.components.ListCenteredMessageState
import id.nearyou.app.ui.components.ListErrorState
import id.nearyou.app.ui.components.ListLoadingState
import id.nearyou.app.ui.components.NearYouSnackbarHost
import id.nearyou.app.ui.components.NearYouTopBar
import id.nearyou.app.ui.components.TextTabRow
import id.nearyou.app.ui.components.TopBarTitle
import id.nearyou.app.ui.components.UserRow
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.follow_list_empty_followers
import id.nearyou.resources.generated.resources.follow_list_empty_following
import id.nearyou.resources.generated.resources.follow_list_load_more_failed
import id.nearyou.resources.generated.resources.follow_list_tab_followers
import id.nearyou.resources.generated.resources.follow_list_tab_following
import id.nearyou.resources.generated.resources.ic_nav_profile
import id.nearyou.resources.generated.resources.ic_person_add_filled
import id.nearyou.resources.generated.resources.loading
import id.nearyou.resources.generated.resources.profile_not_found
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

/** Test tags for the follow-list surface (Robolectric `FollowListScreenTest`). */
const val FOLLOW_LIST_PAGER_TAG: String = "followListPager"
const val FOLLOW_LIST_BACK_TAG: String = "followListBack"
const val FOLLOW_LIST_LOAD_MORE_RETRY_TAG: String = "followListLoadMoreRetry"

/** The state of a tab without rows: loading, empty, not found or failed. */
const val FOLLOW_LIST_STATE_TAG: String = "followListState"

/** The inline row follow toggle (one constant tag on every row — the row UUID never enters the semantics tree). */
const val FOLLOW_LIST_TOGGLE_TAG: String = "followListToggle"

/**
 * The follow-list surface (`mobile-follow-lists`) — a root-stack overlay reached via `FollowListRoute`,
 * opened by tapping the profile's follower / following counts. Renders a single screen with two tabs
 * (Pengikut / Mengikuti) as a [TextTabRow] + swipeable [HorizontalPager] synced to it (the
 * shipped Home feed-tabs idiom), opening on [initialTab] (the tapped count's side). Each tab is a paginated
 * `LazyColumn` over the shipped `GET /users/{id}/followers` + `/following`, observing a
 * `FollowListRoute`-scoped [FollowListViewModel]; the deep-linked tab fetches in the VM init, the other on
 * first reveal ([FollowListViewModel.onTabRevealed]). Each row taps through to [onOpenProfile]
 * (`ProfileRoute`). Owns its own bar, like the other-user `ProfileScreen` overlay, with the name of the lists' owner.
 * No hardcoded UI string literal appears here.
 *
 * Each non-self row carries an inline follow toggle (`mobile-follow-list-inline-follow`) driven by the VM's
 * `ProfileFlow`-backed [FollowListViewModel.onToggleFollow]; its 429 / constant-404 message surfaces as a
 * snackbar. A row tap records the opened user, and every `ON_RESUME` lets the VM re-read that one user.
 */
@Composable
fun FollowListScreen(
    userId: String,
    initialTab: FollowListTab,
    onBack: () -> Unit,
    onOpenProfile: (userId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val flow = koinInject<FollowListFlow>()
    val profileFlow = koinInject<ProfileFlow>()
    val viewModel = viewModel { FollowListViewModel(flow, profileFlow, userId, initialTab) }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    // Return from a row's profile → re-read that one user (its follow state / visibility may have changed
    // there). The VM no-ops when no row was opened (incl. the first resume).
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.onResumed() }

    // One-shot toggle message (429 / constant 404) → snackbar; the shipped profile copy.
    val message = uiState.message
    val messageText = message?.let { stringResource(it.resource()) }
    LaunchedEffect(message) {
        if (messageText != null) {
            snackbarHostState.showSnackbar(messageText)
            viewModel.onMessageShown()
        }
    }
    val tabs = FollowListTab.entries
    val pagerState = rememberPagerState(initialPage = initialTab.ordinal) { tabs.size }
    val scope = rememberCoroutineScope()

    // Lazy-fetch the tab that becomes current (the initial tab fetched in the VM init); a settled swipe or
    // tab tap reveals the page and triggers its first fetch once.
    LaunchedEffect(pagerState.settledPage) {
        viewModel.onTabRevealed(tabs[pagerState.settledPage])
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            NearYouTopBar(
                navigationIcon = { BackNavigationIcon(onBack = onBack, modifier = Modifier.testTag(FOLLOW_LIST_BACK_TAG)) },
            ) {
                uiState.ownerName?.let { TopBarTitle(it) }
            }
        },
        snackbarHost = { NearYouSnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            TextTabRow(
                // In the order of FollowListTab.
                labels = listOf(stringResource(Res.string.follow_list_tab_followers), stringResource(Res.string.follow_list_tab_following)),
                selected = pagerState.currentPage,
                onSelect = { page -> scope.launch { pagerState.animateScrollToPage(page) } },
            )
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize().testTag(FOLLOW_LIST_PAGER_TAG),
            ) { page ->
                val tab = tabs[page]
                FollowListTabContent(
                    tab = tab,
                    state = uiState.tab(tab),
                    isRefreshing = uiState.isRefreshing(tab),
                    onRefresh = { viewModel.onRefresh(tab) },
                    onRetry = { viewModel.onRetry(tab) },
                    onLoadMore = { viewModel.onLoadMore(tab) },
                    onRetryLoadMore = { viewModel.onRetryLoadMore(tab) },
                    followInFlight = uiState.followInFlight,
                    onToggleFollow = { rowUserId -> viewModel.onToggleFollow(tab, rowUserId) },
                    onOpenProfile = { rowUserId ->
                        viewModel.onRowOpened(rowUserId)
                        onOpenProfile(rowUserId)
                    },
                )
            }
        }
    }
}

/**
 * One tab's body: a `PullToRefreshBox` over the tab's state. Every non-`Content` state is the shared list-state kit,
 * which scrolls, so the pull-to-refresh gesture is recognized from it too
 * (`mobile-design-system` § "Canonical list loading and refresh pattern"); [isRefreshing] drives only the
 * refresh indicator (never the initial-load skeleton).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FollowListTabContent(
    tab: FollowListTab,
    state: FollowListTabUiState,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    onRetryLoadMore: () -> Unit,
    followInFlight: Set<String>,
    onToggleFollow: (userId: String) -> Unit,
    onOpenProfile: (userId: String) -> Unit,
) {
    PullToRefreshBox(isRefreshing = isRefreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
        when (state) {
            FollowListTabUiState.Loading -> ListLoadingState(stringResource(Res.string.loading), FOLLOW_LIST_STATE_TAG)
            FollowListTabUiState.Empty ->
                ListCenteredMessageState(
                    message =
                        when (tab) {
                            FollowListTab.Followers -> stringResource(Res.string.follow_list_empty_followers)
                            FollowListTab.Following -> stringResource(Res.string.follow_list_empty_following)
                        },
                    testTag = FOLLOW_LIST_STATE_TAG,
                    icon = Res.drawable.ic_person_add_filled,
                    rings = false,
                )
            FollowListTabUiState.NotFound ->
                ListCenteredMessageState(
                    message = stringResource(Res.string.profile_not_found),
                    testTag = FOLLOW_LIST_STATE_TAG,
                    icon = Res.drawable.ic_nav_profile,
                )
            FollowListTabUiState.Error -> ListErrorState(onRetry = onRetry, testTag = FOLLOW_LIST_STATE_TAG)
            is FollowListTabUiState.Content ->
                FollowListRows(
                    content = state,
                    onLoadMore = onLoadMore,
                    onRetryLoadMore = onRetryLoadMore,
                    followInFlight = followInFlight,
                    onToggleFollow = onToggleFollow,
                    onOpenProfile = onOpenProfile,
                )
        }
    }
}

@Composable
private fun FollowListRows(
    content: FollowListTabUiState.Content,
    onLoadMore: () -> Unit,
    onRetryLoadMore: () -> Unit,
    followInFlight: Set<String>,
    onToggleFollow: (userId: String) -> Unit,
    onOpenProfile: (userId: String) -> Unit,
) {
    val listState = rememberLazyListState()
    // Auto load-more: when the last item nears the end and a cursor remains (and no load-more is failed),
    // request the next page. The VM guards against a duplicate in-flight fetch.
    LaunchedEffect(listState, content.canLoadMore, content.loadMoreFailed, content.users.size) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { lastVisible ->
                if (content.canLoadMore && !content.loadMoreFailed && lastVisible >= content.users.size - LOAD_MORE_THRESHOLD) {
                    onLoadMore()
                }
            }
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
    ) {
        items(items = content.users, key = { it.userId }, contentType = { "followUser" }) { user ->
            FollowListRow(
                user = user,
                isFollowInFlight = user.userId in followInFlight,
                onToggleFollow = { onToggleFollow(user.userId) },
                onClick = { onOpenProfile(user.userId) },
            )
        }
        when {
            content.loadMoreFailed -> item { LoadMoreFailedFooter(onRetry = onRetryLoadMore) }
            content.canLoadMore -> item { LoadMoreSpinner() }
        }
    }
}

/**
 * One member row — the identity treatment reused from the profile / post card (letter avatar + display
 * name + `@username` + a Premium badge when applicable). The whole row is the tap target → the row user's
 * profile. The row `userId` (a UUID) is the navigation key only — it is NEVER rendered as a UI string.
 * A non-self row ends with the inline [FollowToggle] (it consumes its own click — no navigation).
 */
@Composable
private fun FollowListRow(
    user: FollowListUser,
    isFollowInFlight: Boolean,
    onToggleFollow: () -> Unit,
    onClick: () -> Unit,
) {
    UserRow(
        displayName = user.displayName,
        username = user.username,
        isPremium = user.isPremium,
        onClick = onClick,
    ) {
        if (!user.isSelf) {
            FollowToggle(
                followed = user.followedByViewer,
                enabled = !isFollowInFlight,
                onClick = onToggleFollow,
                modifier = Modifier.testTag(FOLLOW_LIST_TOGGLE_TAG),
            )
        }
    }
}

/** The auto-load-more in-progress footer (a small centered spinner under the last loaded row). */
@Composable
private fun LoadMoreSpinner() {
    Box(modifier = Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(modifier = Modifier.size(24.dp))
    }
}

/** The load-more-failed footer: the retained rows stay above; tapping this re-issues the next-page fetch
 *  (the load-more-failure-retains-rows contract — never a full-screen error). */
@Composable
private fun LoadMoreFailedFooter(onRetry: () -> Unit) {
    Box(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onRetry).padding(16.dp).testTag(FOLLOW_LIST_LOAD_MORE_RETRY_TAG),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(Res.string.follow_list_load_more_failed),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** How close to the end (in rows) auto-load-more fires. */
private const val LOAD_MORE_THRESHOLD: Int = 3
