package id.nearyou.app.screens.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.chat.ChatFlow
import id.nearyou.app.chat.PendingPostEmbed
import id.nearyou.app.data.block.BlockSubmitter
import id.nearyou.app.data.like.LikeFlow
import id.nearyou.app.data.post.PostDeleteRepository
import id.nearyou.app.data.profile.ProfilePostsFlow
import id.nearyou.app.data.profile.ProfilePostsOutcome
import id.nearyou.app.data.report.ReportReasonCategory
import id.nearyou.app.data.report.ReportSubmitter
import id.nearyou.app.infra.supabaserealtime.EmbeddedPostSnapshot
import id.nearyou.app.timeline.GlobalPostDto
import id.nearyou.app.ui.timeline.InlineLikeController
import id.nearyou.app.ui.timeline.LoadMoreController
import id.nearyou.app.ui.timeline.LoadMorePage
import id.nearyou.app.ui.timeline.PostChatTarget
import id.nearyou.app.ui.timeline.TimelineBlockController
import id.nearyou.app.ui.timeline.TimelineBlockMessage
import id.nearyou.app.ui.timeline.TimelineBlockTarget
import id.nearyou.app.ui.timeline.TimelineChatController
import id.nearyou.app.ui.timeline.TimelineChatMessage
import id.nearyou.app.ui.timeline.TimelineDeleteController
import id.nearyou.app.ui.timeline.TimelineReportController
import id.nearyou.app.ui.timeline.TimelineReportMessage
import id.nearyou.app.ui.timeline.afterLikeChange
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/** Which list a [ProfilePostsViewModel] owns. */
sealed interface ProfilePostsSource {
    /** "Postingan": [userId]'s posts (the caller's own when it is the self id). */
    data class Authored(val userId: String) : ProfilePostsSource

    /** "Disukai": the caller's liked posts (self-only). */
    data object Liked : ProfilePostsSource
}

/**
 * One profile post list (`mobile-profile-post-tabs`), built on the shared timeline substrate exactly like
 * `GlobalTimelineViewModel`: ONE `uiState` via `combine(outcome, initialLoad, postDeleteRepository.deletedPostIds)`,
 * and the shared like / load-more / report / block / delete controllers. The [PostDeleteRepository] is REQUIRED
 * (no default) so the list drops posts deleted anywhere in the app (`mobile-post-deletion`).
 *
 * [viewerFollows] is REQUIRED: the profile's `settledFollowedByViewer` for another user's Postingan, `flowOf(null)`
 * for the self lists (no follow edge to yourself).
 *
 * Kebab matrix (fail-closed: unresolved self id or unknown post → no action):
 *  - delete: own posts, on either list;
 *  - report: other authors' posts, on either list;
 *  - block: other authors' posts on [ProfilePostsSource.Liked] only. On another user's "Postingan" every
 *    card is that user's, and blocking stays on the profile kebab (which pops the profile).
 */
class ProfilePostsViewModel(
    private val source: ProfilePostsSource,
    private val flow: ProfilePostsFlow,
    likeFlow: LikeFlow,
    reportSubmitter: ReportSubmitter,
    selfUserIdProvider: SelfUserIdProvider,
    blockSubmitter: BlockSubmitter,
    postDeleteRepository: PostDeleteRepository,
    viewerFollows: Flow<Boolean?>,
    initialResumeEpoch: Int = 0,
    // mobile-post-card-send-message: null when no ChatFlow is bound (fail-safe) → no card send action.
    chatFlow: ChatFlow? = null,
) : ViewModel() {
    private val outcome = MutableStateFlow<ProfilePostsOutcome?>(null)
    private val initialLoad = MutableStateFlow(true)

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    val uiState: StateFlow<ProfilePostsUiState> =
        combine(outcome, initialLoad, postDeleteRepository.deletedPostIds) { o, isInitialLoad, deleted ->
            profilePostsUiState(o, isInitialLoad, deleted)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ProfilePostsUiState.Loading)

    private val loadedPosts: List<GlobalPostDto>? get() = (outcome.value as? ProfilePostsOutcome.Loaded)?.posts

    private fun writePosts(posts: List<GlobalPostDto>) {
        val current = outcome.value
        if (current is ProfilePostsOutcome.Loaded) outcome.value = current.copy(posts = posts)
    }

    private val likeController =
        InlineLikeController(
            likeFlow = likeFlow,
            scope = viewModelScope,
            idOf = { it.id },
            setLiked = { post, liked ->
                post.copy(likedByViewer = liked, likeCount = post.likeCount.afterLikeChange(post.likedByViewer, liked))
            },
            readPosts = { loadedPosts },
            writePosts = ::writePosts,
            onPostGone = ::reload,
        )

    val likeCapRetryAfterSeconds: StateFlow<Long?> = likeController.capRetryAfterSeconds

    private val loadMoreController =
        LoadMoreController<GlobalPostDto>(
            scope = viewModelScope,
            currentCursor = { (outcome.value as? ProfilePostsOutcome.Loaded)?.nextCursor },
            // `loading` too: a silent re-read (resume / follow) sets no indicator, and a page appended from the old
            // cursor onto the fresh page 1 would repeat or skip posts.
            canLoadMore = { !initialLoad.value && !_isRefreshing.value && !loading },
            fetchPage = { cursor ->
                when (val page = fetch(cursor)) {
                    is ProfilePostsOutcome.Loaded -> LoadMorePage.Success(page.posts, page.nextCursor)
                    else -> LoadMorePage.Failure
                }
            },
            appendItems = { items, next ->
                val current = outcome.value
                if (current is ProfilePostsOutcome.Loaded) {
                    outcome.value = current.copy(posts = current.posts + items, nextCursor = next)
                    paged = true
                }
            },
        )

    val isLoadingMore: StateFlow<Boolean> = loadMoreController.isLoadingMore
    val loadMoreError: StateFlow<Boolean> = loadMoreController.loadMoreError

    private val reportController = TimelineReportController(reportSubmitter, viewModelScope)
    val reportingPostId: StateFlow<String?> = reportController.reportingPostId
    val reportMessage: StateFlow<TimelineReportMessage?> = reportController.reportMessage

    private val blockController =
        TimelineBlockController(
            blockSubmitter = blockSubmitter,
            scope = viewModelScope,
            removeAuthorPosts = {
                    authorUserId ->
                loadedPosts?.let { posts -> writePosts(posts.filterNot { it.authorUserId == authorUserId }) }
            },
        )
    val blockTarget: StateFlow<TimelineBlockTarget?> = blockController.blockTarget
    val blockMessage: StateFlow<TimelineBlockMessage?> = blockController.blockMessage

    // mobile-post-card-send-message: the per-surface instance of the ONE shared card "kirim pesan" flow
    // (ui/timeline/TimelineChatController) over the shipped ChatFlow.createOrReturn.
    private val chatController = TimelineChatController(chatFlow, viewModelScope)

    /** Non-null once a card's send action resolved a conversation (one-shot; the overlay pushes the thread). */
    val openChat: StateFlow<PostChatTarget?> = chatController.openChat

    /** The one-shot send-action failure message (Blocked / unavailable / failed). */
    val chatMessage: StateFlow<TimelineChatMessage?> = chatController.chatMessage

    private val _headerStale = MutableStateFlow(false)

    /** One-shot: a server-confirmed own-post delete made the header's post count stale. The screen re-reads the
     *  header, then calls [onHeaderRefreshRequested]. A flag, not a counter, so re-entering composition after it
     *  was handled (a return from post detail) never re-reads again. */
    val headerStale: StateFlow<Boolean> = _headerStale.asStateFlow()

    private val deleteController =
        TimelineDeleteController(postDeleteRepository, viewModelScope, onDeleted = { _headerStale.value = true })
    val deleteTarget: StateFlow<String?> = deleteController.deleteTarget
    val deleteFailed: StateFlow<Boolean> = deleteController.deleteFailed

    private val _selfUserId = MutableStateFlow<String?>(null)
    val selfUserId: StateFlow<String?> = _selfUserId.asStateFlow()

    // True once load-more appended a page: the silent resume refresh then keeps the loaded pages + scroll.
    // Cleared only when a fresh page 1 is applied (a failed silent read keeps the pages, so it stays set).
    private var paged = false

    // Declared before `init`, whose initial load writes them.
    private var loading = false

    // The latest screen-resume epoch (ProfileViewModel.resumeEpoch) this list has read at. A new list starts
    // current: its initial read is fresh.
    private var seenResumeEpoch = initialResumeEpoch

    // A follow-driven or pull re-read requested while one is in flight runs once that one lands (e.g. a follow
    // that settles during the initial load), so the newest gate state always wins. `pendingIndicator` carries a
    // queued pull's indicator onto that re-read.
    private var pendingReload = false
    private var pendingIndicator = false

    init {
        load(initial = true)
        viewModelScope.launch { _selfUserId.value = selfUserIdProvider.selfUserId() }
        // The SETTLED follow of the profile owner (ProfileViewModel.settledFollowedByViewer, a sibling input per
        // docs/11 § 2.2): a change after the first value re-reads the list, so following a private author opens
        // their posts and unfollowing re-gates them. Null (loading / toggle in flight) never triggers a read.
        viewModelScope.launch {
            viewerFollows.filterNotNull().distinctUntilChanged().drop(1).collect { requestLoad(showIndicator = false) }
        }
    }

    fun authorUserIdForPost(postId: String): String? = loadedPosts?.firstOrNull { it.id == postId }?.authorUserId

    fun deleteActionFor(
        postId: String,
        selfUserId: String?,
    ): (() -> Unit)? {
        if (selfUserId == null || authorUserIdForPost(postId) != selfUserId) return null
        return { deleteController.onDeleteClicked(postId) }
    }

    fun reportActionFor(
        postId: String,
        selfUserId: String?,
    ): (() -> Unit)? {
        if (selfUserId == null) return null
        val author = authorUserIdForPost(postId) ?: return null
        if (author == selfUserId) return null
        return { reportController.onReportClicked(postId) }
    }

    fun blockActionFor(
        postId: String,
        selfUserId: String?,
    ): (() -> Unit)? {
        if (source != ProfilePostsSource.Liked || selfUserId == null) return null
        val post = loadedPosts?.firstOrNull { it.id == postId } ?: return null
        if (post.authorUserId == selfUserId) return null
        return { blockController.onBlockClicked(post.authorUserId, post.authorUsername) }
    }

    fun onDeleteDialogDismissed() = deleteController.onDialogDismissed()

    fun onDeleteConfirmed() = deleteController.onConfirmed()

    fun onDeleteMessageShown() = deleteController.onMessageShown()

    fun onHeaderRefreshRequested() {
        _headerStale.value = false
    }

    fun onBlockDialogDismissed() = blockController.onDialogDismissed()

    fun onBlockConfirmed() = blockController.onConfirmed()

    fun onBlockMessageShown() = blockController.onMessageShown()

    /** The card's "kirim pesan" action for [postId], or null when ineligible — the block gate: the self id is
     *  unresolved (fail-closed), the post left the loaded set, or the viewer authored it (raw-DTO authorship;
     *  the card model stays UUID-free). The pending embed is the post's public display fields only. */
    fun sendMessageActionFor(
        postId: String,
        selfUserId: String?,
    ): (() -> Unit)? {
        if (selfUserId == null) return null
        val post = loadedPosts?.firstOrNull { it.id == postId } ?: return null
        if (post.authorUserId == selfUserId) return null
        val snapshot =
            EmbeddedPostSnapshot(
                authorUsername = post.authorUsername,
                authorDisplayName = post.authorDisplayName,
                content = post.content,
                cityName = post.cityName,
                createdAt = post.createdAt,
                editedAt = post.editedAt,
            )
        return chatController.actionFor(post.authorUserId, PendingPostEmbed(post.id, snapshot), post.authorIsPremium)
    }

    /** Clears the [openChat] one-shot after the screen has pushed the thread. */
    fun onChatOpened() = chatController.onChatOpened()

    /** Clears the one-shot [chatMessage] after the screen has shown it. */
    fun onChatMessageShown() = chatController.onMessageShown()

    fun onReportDialogDismissed() = reportController.onDialogDismissed()

    fun onReportSubmitted(
        category: ReportReasonCategory,
        note: String?,
    ) = reportController.onSubmitted(category, note)

    fun onReportMessageShown() = reportController.onMessageShown()

    fun onLoadMore() = loadMoreController.loadMore()

    fun onRetryLoadMore() = loadMoreController.retry()

    fun toggleLike(
        postId: String,
        currentlyLiked: Boolean,
    ) = likeController.toggle(postId, currentlyLiked)

    fun onLikeCapDialogDismissed() = likeController.onCapDialogDismissed()

    /** Pull-to-refresh / error retry: re-reads page 1 with the refresh indicator. */
    fun reload() = requestLoad(showIndicator = true)

    /**
     * ON_RESUME: re-reads page 1 silently (no indicator; the list stays mounted, never back to Loading), so a
     * like given elsewhere shows in Disukai on return. A failed silent read keeps the loaded list. Skipped once load-more appended a page: returning from
     * post-detail keeps the loaded pages and the scroll position (pull-to-refresh still resets). Also skipped
     * while a read is in flight (the first ON_RESUME lands during the initial load): that read is fresh.
     */
    fun refresh() {
        if (!paged && !loading) requestLoad(showIndicator = false)
    }

    /** The list is shown at screen-resume [epoch]: a silent [refresh] once per resume this list has not read at
     *  (the resume itself, or the first time it is shown after one). Same skips as [refresh]. */
    fun onShown(epoch: Int) {
        if (epoch <= seenResumeEpoch) return
        seenResumeEpoch = epoch
        refresh()
    }

    private suspend fun fetch(cursor: String?): ProfilePostsOutcome =
        when (source) {
            is ProfilePostsSource.Authored -> flow.loadUserPosts(source.userId, cursor)
            ProfilePostsSource.Liked -> flow.loadLikedPosts(cursor)
        }

    private fun requestLoad(showIndicator: Boolean) {
        if (loading) {
            pendingReload = true
            if (showIndicator) {
                // A pull during a silent read keeps its indicator and its error surfacing on the queued read.
                pendingIndicator = true
                _isRefreshing.value = true
            }
            return
        }
        loadMoreController.reset()
        load(initial = false, showIndicator = showIndicator)
    }

    private fun load(
        initial: Boolean,
        showIndicator: Boolean = false,
    ) {
        loading = true
        viewModelScope.launch {
            if (showIndicator) _isRefreshing.value = true
            try {
                val result =
                    try {
                        fetch(null)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Throwable) {
                        ProfilePostsOutcome.NetworkError
                    }
                // A transient failure of a silent re-read keeps the loaded list mounted (the ProfileViewModel.refresh
                // rule); pull-to-refresh and retry still surface it. Authoritative answers (Private / NotFound /
                // SessionExpired) always apply.
                val transient = result == ProfilePostsOutcome.NetworkError || result == ProfilePostsOutcome.Error
                if (!(transient && !initial && !showIndicator && outcome.value is ProfilePostsOutcome.Loaded)) {
                    outcome.value = result
                    paged = false
                }
            } finally {
                if (initial) initialLoad.value = false
                if (!pendingIndicator) _isRefreshing.value = false
                loading = false
            }
            if (pendingReload) {
                val indicator = pendingIndicator
                pendingReload = false
                pendingIndicator = false
                requestLoad(showIndicator = indicator)
            }
        }
    }
}
