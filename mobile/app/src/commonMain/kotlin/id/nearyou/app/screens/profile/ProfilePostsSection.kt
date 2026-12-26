package id.nearyou.app.screens.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.chat.ChatFlow
import id.nearyou.app.data.block.BlockSubmitter
import id.nearyou.app.data.like.LikeFlow
import id.nearyou.app.data.post.PostDeleteRepository
import id.nearyou.app.data.profile.ProfilePostsFlow
import id.nearyou.app.data.report.ReportSubmitter
import id.nearyou.app.followlist.FollowListTab
import id.nearyou.app.profile.UserProfile
import id.nearyou.app.screens.home.PostDetailTarget
import id.nearyou.app.screens.home.toTarget
import id.nearyou.app.screens.routing.PaywallEntry
import id.nearyou.app.screens.timeline.toCardModel
import id.nearyou.app.ui.components.DailyCapUpsellDialog
import id.nearyou.app.ui.components.FEED_BOTTOM_CLEARANCE
import id.nearyou.app.ui.components.ListErrorContent
import id.nearyou.app.ui.components.ListLoadingContent
import id.nearyou.app.ui.components.ListMessageContent
import id.nearyou.app.ui.components.PostFeedList
import id.nearyou.app.ui.components.TextTabRow
import id.nearyou.app.ui.timeline.PostChatTarget
import id.nearyou.app.ui.timeline.TimelineActionsOverlay
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.ic_edit_square
import id.nearyou.resources.generated.resources.ic_lock
import id.nearyou.resources.generated.resources.ic_nav_profile
import id.nearyou.resources.generated.resources.ic_post_like
import id.nearyou.resources.generated.resources.post_detail_likes_cap_upsell
import id.nearyou.resources.generated.resources.profile_liked_empty
import id.nearyou.resources.generated.resources.profile_not_found
import id.nearyou.resources.generated.resources.profile_posts_empty_other
import id.nearyou.resources.generated.resources.profile_posts_empty_self
import id.nearyou.resources.generated.resources.profile_private_body
import id.nearyou.resources.generated.resources.profile_private_title
import id.nearyou.resources.generated.resources.profile_tab_liked
import id.nearyou.resources.generated.resources.profile_tab_posts
import id.nearyou.resources.generated.resources.timeline_loading
import id.nearyou.resources.generated.resources.timeline_session_redirect
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.getKoin
import org.koin.compose.koinInject

/** The hoisted post navigation of the profile lists (`mobile-profile-post-tabs`), threaded from the host. */
internal class ProfilePostsCallbacks(
    val onOpenPost: (PostDetailTarget) -> Unit,
    val onOpenPostReply: (PostDetailTarget) -> Unit,
    val onOpenProfile: (authorUserId: String) -> Unit,
    val onActivatePremium: (PaywallEntry) -> Unit,
    // mobile-post-card-send-message: a card's send action resolved a conversation → the host pushes the thread.
    val onOpenPostChat: (PostChatTarget) -> Unit,
)

/** The key of the header item with the name. */
private const val PROFILE_IDENTITY_KEY = "profileIdentity"

/**
 * A loaded profile (`mobile-profile-post-tabs`): ONE scrolling list — the frame-3 header, the self-only
 * Postingan / Disukai tab row and the selected tab's state, all passed through the shared [PostFeedList] header
 * slot, then that tab's cards. Each tab is its own [ProfilePostsViewModel] keyed in the hosting entry's store
 * (docs/11 § 2.2); Disukai is created only on its first selection, and each tab keeps its loaded list across
 * switches. Pull re-reads the header and reloads the selected list; after a screen `ON_RESUME` the shown list
 * refreshes silently, once per resume (the VM skips it while a read is in flight or after paging).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProfileLoaded(
    profile: UserProfile,
    listState: LazyListState,
    actions: @Composable RowScope.() -> Unit,
    onOpenFollowList: (userId: String, tab: FollowListTab) -> Unit,
    settledFollowedByViewer: StateFlow<Boolean?>,
    resumeEpoch: StateFlow<Int>,
    onRefreshProfile: () -> Unit,
    callbacks: ProfilePostsCallbacks,
    modifier: Modifier = Modifier,
) {
    val flow = koinInject<ProfilePostsFlow>()
    val likeFlow = koinInject<LikeFlow>()
    val reportSubmitter = koinInject<ReportSubmitter>()
    val selfUserIdProvider = koinInject<SelfUserIdProvider>()
    val blockSubmitter = koinInject<BlockSubmitter>()
    val postDeleteRepository = koinInject<PostDeleteRepository>()
    // mobile-post-card-send-message: fail-safe (the ProfileScreen getOrNull idiom) — unbound → no card send action.
    val koin = getKoin()
    val chatFlow = remember(koin) { koin.getOrNull<ChatFlow>() }

    var selectedTab by rememberSaveable { mutableStateOf(TAB_POSTS) }
    val epoch by resumeEpoch.collectAsState()
    var likedOpened by rememberSaveable { mutableStateOf(false) }

    val postsViewModel =
        viewModel(key = "profilePosts:${profile.userId}") {
            ProfilePostsViewModel(
                ProfilePostsSource.Authored(profile.userId),
                flow,
                likeFlow,
                reportSubmitter,
                selfUserIdProvider,
                blockSubmitter,
                postDeleteRepository,
                // The self list has no follow gate; another user's list re-reads on a SETTLED follow change.
                viewerFollows = if (profile.isSelf) flowOf(null) else settledFollowedByViewer,
                initialResumeEpoch = epoch,
                chatFlow = chatFlow,
            )
        }
    // "Disukai" is self-only (operator decision 2026-12-06) and lazy: never created for another user's profile.
    val likedViewModel =
        if (profile.isSelf && likedOpened) {
            viewModel(key = "profileLiked") {
                ProfilePostsViewModel(
                    ProfilePostsSource.Liked,
                    flow,
                    likeFlow,
                    reportSubmitter,
                    selfUserIdProvider,
                    blockSubmitter,
                    postDeleteRepository,
                    viewerFollows = flowOf(null),
                    initialResumeEpoch = epoch,
                    chatFlow = chatFlow,
                )
            }
        } else {
            null
        }
    val listViewModel = if (selectedTab == TAB_LIKED && likedViewModel != null) likedViewModel else postsViewModel
    // The resume refresh: the SHOWN list re-reads page 1 silently when a screen ON_RESUME happened since its last
    // read. Keyed on the list too, so a list that was not on screen at that resume (a section return counts as one)
    // refreshes when it is shown next, instead of showing its stale cached list.
    LaunchedEffect(listViewModel, epoch) { listViewModel.onShown(epoch) }
    // A server-confirmed own-post delete (either list) silently re-reads the header, so its post count and
    // location follow; the count itself is never adjusted locally.
    val postsHeaderStale by postsViewModel.headerStale.collectAsState()
    val likedHeaderStale = likedViewModel?.headerStale?.collectAsState()?.value ?: false
    LaunchedEffect(postsHeaderStale, likedHeaderStale) {
        if (postsHeaderStale || likedHeaderStale) {
            postsViewModel.onHeaderRefreshRequested()
            likedViewModel?.onHeaderRefreshRequested()
            onRefreshProfile()
        }
    }

    ProfilePostsList(
        viewModel = listViewModel,
        listState = listState,
        empty =
            when {
                listViewModel === likedViewModel -> ProfileEmptyList(Res.string.profile_liked_empty, Res.drawable.ic_post_like)
                profile.isSelf -> ProfileEmptyList(Res.string.profile_posts_empty_self, Res.drawable.ic_edit_square)
                else -> ProfileEmptyList(Res.string.profile_posts_empty_other, Res.drawable.ic_edit_square)
            },
        profileUserId = profile.userId,
        onRefresh = {
            onRefreshProfile()
            listViewModel.reload()
        },
        header = {
            // Two items: the bar takes over the name when the first one is gone (ProfileScreen).
            item(key = PROFILE_IDENTITY_KEY, contentType = PROFILE_IDENTITY_KEY) {
                ProfileIdentity(profile, Modifier.fillMaxWidth().padding(top = if (profile.isSelf) 8.dp else 4.dp), actions)
            }
            item(key = "profileDetails", contentType = "profileDetails") {
                ProfileDetails(profile, onOpenFollowList, Modifier.fillMaxWidth().padding(bottom = if (profile.isSelf) 10.dp else 12.dp))
                if (!profile.isSelf) HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest)
            }
            if (profile.isSelf) {
                item(key = "profileTabs", contentType = "profileTabs") {
                    TextTabRow(
                        labels = listOf(stringResource(Res.string.profile_tab_posts), stringResource(Res.string.profile_tab_liked)),
                        selected = selectedTab,
                        onSelect = { tab ->
                            if (tab == TAB_LIKED) likedOpened = true
                            selectedTab = tab
                        },
                        tabModifier = { Modifier.testTag(if (it == TAB_LIKED) PROFILE_TAB_LIKED_TAG else PROFILE_TAB_POSTS_TAG) },
                    )
                }
            }
        },
        callbacks = callbacks,
        modifier = modifier,
    )
}

private const val TAB_POSTS = 0
private const val TAB_LIKED = 1

/**
 * One profile list in its `PullToRefreshBox`: the header items ([header]), then the state body item for a
 * non-`Content` state (the list-state kit's in-list bodies, docs/11 § 2.1) or the cards, the shared
 * [TimelineActionsOverlay] for the card kebab actions, and the Free like-cap dialog. The card kebabs follow the
 * surface matrix in [ProfilePostsViewModel]; an identity tap on the shown profile's own card is a no-op.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProfilePostsList(
    viewModel: ProfilePostsViewModel,
    listState: LazyListState,
    empty: ProfileEmptyList,
    profileUserId: String,
    onRefresh: () -> Unit,
    header: LazyListScope.() -> Unit,
    callbacks: ProfilePostsCallbacks,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    val isLoadingMore by viewModel.isLoadingMore.collectAsStateWithLifecycle()
    val loadMoreError by viewModel.loadMoreError.collectAsStateWithLifecycle()
    val likeCapRetryAfterSeconds by viewModel.likeCapRetryAfterSeconds.collectAsStateWithLifecycle()
    val selfUserId by viewModel.selfUserId.collectAsStateWithLifecycle()
    val reportingPostId by viewModel.reportingPostId.collectAsStateWithLifecycle()
    val reportMessage by viewModel.reportMessage.collectAsStateWithLifecycle()
    val blockTarget by viewModel.blockTarget.collectAsStateWithLifecycle()
    val blockMessage by viewModel.blockMessage.collectAsStateWithLifecycle()
    val deleteTarget by viewModel.deleteTarget.collectAsStateWithLifecycle()
    val deleteFailed by viewModel.deleteFailed.collectAsStateWithLifecycle()
    val openChat by viewModel.openChat.collectAsStateWithLifecycle()
    val chatMessage by viewModel.chatMessage.collectAsStateWithLifecycle()

    PullToRefreshBox(isRefreshing = isRefreshing, onRefresh = onRefresh, modifier = modifier.fillMaxSize()) {
        val state = uiState
        PostFeedList(
            posts = (state as? ProfilePostsUiState.Content)?.posts.orEmpty(),
            keyOf = { it.id },
            cardModelOf = { it.toCardModel() },
            isRefreshing = isRefreshing,
            isLoadingMore = isLoadingMore,
            loadMoreError = loadMoreError,
            onLoadMore = viewModel::onLoadMore,
            onRetryLoadMore = viewModel::onRetryLoadMore,
            onOpenPost = { post -> callbacks.onOpenPost(post.toTarget()) },
            onToggleLike = { post -> viewModel.toggleLike(post.id, post.likedByViewer) },
            onReplyShortcut = { post -> callbacks.onOpenPostReply(post.toTarget()) },
            onOpenProfile = { post ->
                viewModel.authorUserIdForPost(post.id)?.takeIf { it != profileUserId }?.let(callbacks.onOpenProfile)
            },
            listTag = PROFILE_POSTS_LIST_TAG,
            cardTag = PROFILE_POST_CARD_TAG,
            reportActionOf = { post -> viewModel.reportActionFor(post.id, selfUserId) },
            blockActionOf = { post -> viewModel.blockActionFor(post.id, selfUserId) },
            deleteActionOf = { post -> viewModel.deleteActionFor(post.id, selfUserId) },
            // mobile-post-card-send-message: authorship-gated like the feeds (self Postingan → none; Disukai →
            // others' posts; another user's Postingan → every card, all by the profile owner).
            sendMessageActionOf = { post -> viewModel.sendMessageActionFor(post.id, selfUserId) },
            header = {
                header()
                if (state !is ProfilePostsUiState.Content) {
                    item(key = "profileListState", contentType = "profileListState") {
                        ProfileListState(state = state, empty = empty, onRetry = viewModel::reload)
                    }
                }
            },
            listState = listState,
            verticalArrangement =
                when (state) {
                    is ProfilePostsUiState.Content, ProfilePostsUiState.Loading -> Arrangement.Top
                    else -> CenteredState
                },
        )
        TimelineActionsOverlay(
            reportingPostId = reportingPostId,
            reportMessage = reportMessage,
            onSubmit = viewModel::onReportSubmitted,
            onDismiss = viewModel::onReportDialogDismissed,
            onMessageShown = viewModel::onReportMessageShown,
            dialogTestTag = PROFILE_POST_REPORT_DIALOG_TAG,
            blockTarget = blockTarget,
            blockMessage = blockMessage,
            onBlockConfirm = viewModel::onBlockConfirmed,
            onBlockDismiss = viewModel::onBlockDialogDismissed,
            onBlockMessageShown = viewModel::onBlockMessageShown,
            blockDialogTestTag = PROFILE_POST_BLOCK_DIALOG_TAG,
            modifier = Modifier.align(Alignment.BottomCenter),
            deleteTarget = deleteTarget,
            deleteFailed = deleteFailed,
            onDeleteConfirm = viewModel::onDeleteConfirmed,
            onDeleteDismiss = viewModel::onDeleteDialogDismissed,
            onDeleteMessageShown = viewModel::onDeleteMessageShown,
            deleteDialogTestTag = PROFILE_POST_DELETE_DIALOG_TAG,
            chatMessage = chatMessage,
            onChatMessageShown = viewModel::onChatMessageShown,
            openChat = openChat,
            onOpenChat = callbacks.onOpenPostChat,
            onChatOpened = viewModel::onChatOpened,
        )
    }

    // The Free like-cap dialog (mobile-cap-upsell-dialog), the feeds' wiring: the Premium CTA dismisses AND opens
    // the paywall as LIKE_CAP through the host.
    likeCapRetryAfterSeconds?.let { retryAfterSeconds ->
        DailyCapUpsellDialog(
            retryAfterSeconds = retryAfterSeconds,
            body = { countdown -> stringResource(Res.string.post_detail_likes_cap_upsell, countdown) },
            onDismiss = viewModel::onLikeCapDialogDismissed,
            onActivatePremium = {
                viewModel.onLikeCapDialogDismissed()
                callbacks.onActivatePremium(PaywallEntry.LIKE_CAP)
            },
        )
    }
}

/** What an empty list of the profile says. */
private class ProfileEmptyList(
    val copy: StringResource,
    val icon: DrawableResource,
)

/**
 * The header's items from the top, and the state below them in the middle of what is left of the screen. A `LazyColumn`
 * asks its arrangement only while everything fits; otherwise it stacks the items and scrolls.
 */
private object CenteredState : Arrangement.Vertical {
    override fun Density.arrange(
        totalSize: Int,
        sizes: IntArray,
        outPositions: IntArray,
    ) {
        // The load-more footer is always the last item, and empty here.
        val state = sizes.lastIndex - 1
        val bottom = totalSize + FEED_BOTTOM_CLEARANCE.roundToPx()
        var y = 0
        sizes.forEachIndexed { index, size ->
            if (index == state) y += (bottom - y - size) / 2
            outPositions[index] = y
            y += size
        }
    }
}

/** A non-`Content` list state below the header, via the list-state kit's in-list bodies. */
@Composable
private fun ProfileListState(
    state: ProfilePostsUiState,
    empty: ProfileEmptyList,
    onRetry: () -> Unit,
) {
    if (state == ProfilePostsUiState.Loading) {
        ListLoadingContent(
            message = stringResource(Res.string.timeline_loading),
            showSkeleton = true,
            modifier = Modifier.testTag(PROFILE_POSTS_STATE_TAG),
        )
        return
    }
    Box(
        modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp).testTag(PROFILE_POSTS_STATE_TAG),
        contentAlignment = Alignment.TopCenter,
    ) {
        when (state) {
            ProfilePostsUiState.Empty -> ListMessageContent(message = stringResource(empty.copy), icon = empty.icon)
            ProfilePostsUiState.Private ->
                ListMessageContent(
                    title = stringResource(Res.string.profile_private_title),
                    message = stringResource(Res.string.profile_private_body),
                    icon = Res.drawable.ic_lock,
                )
            ProfilePostsUiState.NotFound ->
                ListMessageContent(message = stringResource(Res.string.profile_not_found), icon = Res.drawable.ic_nav_profile)
            ProfilePostsUiState.Error -> ListErrorContent(onRetry = onRetry)
            ProfilePostsUiState.SessionRedirect ->
                ListMessageContent(message = stringResource(Res.string.timeline_session_redirect))
            ProfilePostsUiState.Loading, is ProfilePostsUiState.Content -> Unit
        }
    }
}
