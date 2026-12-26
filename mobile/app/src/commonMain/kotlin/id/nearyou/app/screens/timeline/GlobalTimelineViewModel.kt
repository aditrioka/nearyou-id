package id.nearyou.app.screens.timeline

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.chat.ChatFlow
import id.nearyou.app.chat.PendingPostEmbed
import id.nearyou.app.data.block.BlockSubmitter
import id.nearyou.app.data.like.LikeFlow
import id.nearyou.app.data.post.PostChanges
import id.nearyou.app.data.post.PostDeleteRepository
import id.nearyou.app.data.report.ReportReasonCategory
import id.nearyou.app.data.report.ReportSubmitter
import id.nearyou.app.infra.supabaserealtime.EmbeddedPostSnapshot
import id.nearyou.app.timeline.GlobalPostDto
import id.nearyou.app.timeline.GlobalTimelineFlow
import id.nearyou.app.timeline.GlobalTimelineOutcome
import id.nearyou.app.ui.timeline.InlineLikeController
import id.nearyou.app.ui.timeline.LoadMoreController
import id.nearyou.app.ui.timeline.LoadMorePage
import id.nearyou.app.ui.timeline.PostChangeController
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
import id.nearyou.app.ui.timeline.likeCountAfter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * `HomeRoute`-scoped ViewModel owning the Global feed's first-page load state. Resolved via
 * `viewModel { … }` inside the Global tab's screen — which (design D1/D2) composes **directly** under
 * the `HomeRoute` `NavEntry`, so the VM binds to the `HomeRoute` ViewModel store and **survives both
 * tab switches and the composer round-trip**, cleared only when `HomeRoute` is popped. That is what
 * makes returning to the Global tab reuse the already-loaded feed instead of re-running
 * `loadFirstPage()` — mirroring the shipped `NearbyTimelineViewModel`.
 *
 * The first load runs once on construction; [reload] re-fetches (pull-to-refresh + error retry). A
 * load failure maps to the EXISTING retryable [GlobalTimelineOutcome.NetworkError] (no new outcome
 * member).
 *
 * The single screen state is exposed as ONE [uiState] `StateFlow` (docs/11 §2.2) — the pure
 * `globalTimelineUiState(outcome, isInitialLoad)` projection folded into the ViewModel via `stateIn`, so
 * it is owned here, not recomputed in the composable. The initial-load flag is INTERNAL (`initialLoad`,
 * private), reflected through [uiState] (`Loading` until the first outcome arrives), NOT a separate public
 * flow; [isRefreshing] (true during a [reload] while a prior outcome is retained) drives only the
 * `PullToRefreshBox` indicator and is never folded into [uiState] (mobile-design-system § "Canonical list
 * loading and refresh pattern", design D3). On [reload] the existing outcome is kept and only [isRefreshing]
 * flips, so [uiState] keeps projecting `Content` and there is never a skeleton + pull-to-refresh spinner at
 * once. The raw [outcome] stays exposed as the domain-state seam the controllers + white-box tests read.
 * Mirrors `NearbyTimelineViewModel`.
 */
class GlobalTimelineViewModel(
    private val flow: GlobalTimelineFlow,
    likeFlow: LikeFlow,
    reportSubmitter: ReportSubmitter,
    private val selfUserIdProvider: SelfUserIdProvider,
    blockSubmitter: BlockSubmitter,
    postDeleteRepository: PostDeleteRepository,
    postChanges: PostChanges,
    // mobile-post-card-send-message: null when no ChatFlow is bound (fail-safe) → no card send action.
    chatFlow: ChatFlow? = null,
) : ViewModel() {
    private val _outcome = MutableStateFlow<GlobalTimelineOutcome?>(null)
    val outcome: StateFlow<GlobalTimelineOutcome?> = _outcome.asStateFlow()

    private val initialLoad = MutableStateFlow(true)

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    /**
     * The single screen state (docs/11 §2.2): the pure [globalTimelineUiState] projection folded into the
     * ViewModel via [stateIn] — computed once per outcome/initial-load/session-deleted-ids change, NOT re-derived in the
     * composable. `Loading` until the first outcome arrives; the refresh indicator is the separate
     * [isRefreshing] flag (design D3), never folded in here.
     */
    val uiState: StateFlow<GlobalTimelineUiState> =
        combine(_outcome, initialLoad, postDeleteRepository.deletedPostIds) { outcome, isInitialLoad, deleted ->
            globalTimelineUiState(outcome, isInitialLoad, deleted)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GlobalTimelineUiState.Loading)

    // mobile-inline-post-actions: the Global surface's instance of the SAME shared inline-like
    // controller class Nearby uses (no per-feed duplicate of the lifecycle), over the same LikeFlow
    // Koin singleton. Behavior identical: optimistic flip in the retained Loaded outcome; PostGone
    // self-heals via reload(); NetworkError reverts silently (declared v1).
    private val likeController =
        InlineLikeController(
            likeFlow = likeFlow,
            scope = viewModelScope,
            idOf = { it.id },
            setLiked = { post, liked ->
                post.copy(likedByViewer = liked, likeCount = post.likeCount.afterLikeChange(post.likedByViewer, liked))
            },
            readPosts = { (_outcome.value as? GlobalTimelineOutcome.Loaded)?.posts },
            writePosts = { posts ->
                val current = _outcome.value
                if (current is GlobalTimelineOutcome.Loaded) _outcome.value = current.copy(posts = posts)
            },
            onPostGone = ::reload,
        )

    // What happened to a loaded post on another screen (a like, a reply, an edit), applied to the retained rows.
    private val postChangeController =
        PostChangeController<GlobalPostDto>(
            postChanges = postChanges,
            scope = viewModelScope,
            idOf = { it.id },
            applyChange = { post, change ->
                post.copy(
                    content = change.content ?: post.content,
                    editedAt = change.editedAt ?: post.editedAt,
                    likedByViewer = change.likedByViewer ?: post.likedByViewer,
                    likeCount = change.likeCountAfter(post.likeCount, post.likedByViewer),
                    replyCount = change.replyCount ?: post.replyCount,
                )
            },
            readPosts = { (_outcome.value as? GlobalTimelineOutcome.Loaded)?.posts },
            writePosts = { posts ->
                val current = _outcome.value
                if (current is GlobalTimelineOutcome.Loaded) _outcome.value = current.copy(posts = posts)
            },
        )

    /** Non-null while the Free like-cap dialog should be shown (one-shot state, docs/11 § 2.2). */
    val likeCapRetryAfterSeconds: StateFlow<Long?> = likeController.capRetryAfterSeconds

    // mobile-nearby-timeline-infinite-scroll (extended to Global): the Global instance of the ONE shared
    // load-more lifecycle (ui/timeline/LoadMoreController). Appends pages into the retained Loaded
    // outcome. Unlike Nearby, Global is CURSOR-ONLY — there is no spatial anchor to reuse (no spatial
    // filter), so fetchPage passes only the cursor. Eligibility-gated so load-more never runs during the
    // initial load or a refresh.
    private val loadMoreController =
        LoadMoreController<GlobalPostDto>(
            scope = viewModelScope,
            currentCursor = { (_outcome.value as? GlobalTimelineOutcome.Loaded)?.nextCursor },
            canLoadMore = { !initialLoad.value && !_isRefreshing.value },
            fetchPage = { cursor ->
                val mark = postChangeController.mark()
                when (val outcome = flow.loadMore(cursor)) {
                    is GlobalTimelineOutcome.Loaded ->
                        LoadMorePage.Success(postChangeController.since(mark, outcome.posts), outcome.nextCursor)
                    else -> LoadMorePage.Failure
                }
            },
            appendItems = { items, next ->
                val current = _outcome.value
                if (current is GlobalTimelineOutcome.Loaded) {
                    _outcome.value = current.copy(posts = current.posts + items, nextCursor = next)
                }
            },
        )

    /** True while a load-more page is in flight — drives only the list-end footer spinner. */
    val isLoadingMore: StateFlow<Boolean> = loadMoreController.isLoadingMore

    /** True after a failed load-more — drives the non-destructive retry footer (loaded list retained). */
    val loadMoreError: StateFlow<Boolean> = loadMoreController.loadMoreError

    // timeline-card-report-kebab: the per-surface instance of the ONE shared report lifecycle
    // (ui/timeline/TimelineReportController) over the shared ReportSubmitter seam (target_type=post).
    private val reportController = TimelineReportController(reportSubmitter, viewModelScope)

    /** Non-null while the report dialog should be shown (one-shot, docs/11 § 2.2). */
    val reportingPostId: StateFlow<String?> = reportController.reportingPostId

    /** The one-shot report-result message (anti-enumeration mapping in the shared controller). */
    val reportMessage: StateFlow<TimelineReportMessage?> = reportController.reportMessage

    // timeline-card-block-kebab: the per-surface instance of the ONE shared block lifecycle
    // (ui/timeline/TimelineBlockController) over the shared BlockSubmitter seam. A Blocked outcome
    // filters the blocked author's posts out of the retained Loaded outcome (design D4 — mutual
    // invisibility made immediate; cursor/anchor untouched, later pages are server-side excluded).
    private val blockController =
        TimelineBlockController(
            blockSubmitter = blockSubmitter,
            scope = viewModelScope,
            removeAuthorPosts = { authorUserId ->
                val current = _outcome.value
                if (current is GlobalTimelineOutcome.Loaded) {
                    _outcome.value = current.copy(posts = current.posts.filterNot { it.authorUserId == authorUserId })
                }
            },
        )

    /** Non-null while the block confirmation dialog should be shown (one-shot, docs/11 § 2.2). */
    val blockTarget: StateFlow<TimelineBlockTarget?> = blockController.blockTarget

    /** The one-shot block-result message (Blocked/RateLimited/NetworkError mapping in the controller). */
    val blockMessage: StateFlow<TimelineBlockMessage?> = blockController.blockMessage

    // mobile-post-card-send-message: the per-surface instance of the ONE shared card "kirim pesan" flow
    // (ui/timeline/TimelineChatController) over the shipped ChatFlow.createOrReturn.
    private val chatController = TimelineChatController(chatFlow, viewModelScope)

    /** Non-null once a card's send action resolved a conversation (one-shot; the overlay pushes the thread). */
    val openChat: StateFlow<PostChatTarget?> = chatController.openChat

    /** The one-shot send-action failure message (Blocked / unavailable / failed). */
    val chatMessage: StateFlow<TimelineChatMessage?> = chatController.chatMessage

    // mobile-post-deletion: the Global instance of the ONE shared own-post delete lifecycle over the shared
    // PostDeleteRepository. The card leaves through the repository's session-deleted set (filtered in
    // uiState), so the retained outcome and the cursor are never touched.
    private val deleteController = TimelineDeleteController(postDeleteRepository, viewModelScope)

    /** Non-null while the delete confirmation dialog should be shown (one-shot, docs/11 § 2.2). */
    val deleteTarget: StateFlow<String?> = deleteController.deleteTarget

    /** True while the one-shot delete-failure snackbar should be shown. */
    val deleteFailed: StateFlow<Boolean> = deleteController.deleteFailed

    // The viewer's own user id, resolved once on entry — the report + block kebabs' authorship gate.
    // Null until resolved (or unresolvable) → NO kebab (fail-closed: never offer an action we can't gate).
    private val _selfUserId = MutableStateFlow<String?>(null)
    val selfUserId: StateFlow<String?> = _selfUserId.asStateFlow()

    // The last HomeRoute feed reload key this VM observed (#173); null until the first observation.
    // Declared before `init` — the first load() reads it.
    private var feedReloadKey: Int? = null

    init {
        load(initial = true)
        viewModelScope.launch { _selfUserId.value = selfUserIdProvider.selfUserId() }
    }

    /** The card kebab's report action for [postId], or null when ineligible: the self id is unresolved
     *  (fail-closed), the post left the loaded set, or the viewer authored it. [selfUserId] is passed
     *  back by the screen (collected compose state) so resolving it recomposes the cards. The authorship
     *  comparison runs on the RAW DTO's `authorUserId` — the PII-free card model stays UUID-free. */
    fun reportActionFor(
        postId: String,
        selfUserId: String?,
    ): (() -> Unit)? {
        if (selfUserId == null) return null
        val authorUserId = authorUserIdForPost(postId) ?: return null
        if (authorUserId == selfUserId) return null
        return { reportController.onReportClicked(postId) }
    }

    /** The card kebab's block action for [postId], or null when ineligible — the same fail-closed gate
     *  as [reportActionFor] (unresolved self id / post left the loaded set / viewer-authored). The
     *  closure carries the RAW DTO's `authorUserId` + `authorUsername`; the card model stays UUID-free. */
    fun blockActionFor(
        postId: String,
        selfUserId: String?,
    ): (() -> Unit)? {
        if (selfUserId == null) return null
        val post =
            (_outcome.value as? GlobalTimelineOutcome.Loaded)?.posts?.firstOrNull { it.id == postId }
                ?: return null
        if (post.authorUserId == selfUserId) return null
        return { blockController.onBlockClicked(post.authorUserId, post.authorUsername) }
    }

    /** The card kebab's delete action for [postId], or null when ineligible — the exact inverse of the
     *  [blockActionFor] gate: only the viewer's OWN post, fail-closed while the self id is unresolved or the
     *  post left the loaded set (authorship on the RAW DTO; the card model stays UUID-free). */
    fun deleteActionFor(
        postId: String,
        selfUserId: String?,
    ): (() -> Unit)? {
        if (selfUserId == null) return null
        if (authorUserIdForPost(postId) != selfUserId) return null
        return { deleteController.onDeleteClicked(postId) }
    }

    /** Dismiss the delete dialog without a request. */
    fun onDeleteDialogDismissed() = deleteController.onDialogDismissed()

    /** Confirm the delete for the targeted post (dialog closes; the card leaves at once). */
    fun onDeleteConfirmed() = deleteController.onConfirmed()

    /** Clears the one-shot delete-failure message after the screen has shown it. */
    fun onDeleteMessageShown() = deleteController.onMessageShown()

    /** Dismiss the block dialog without submitting. */
    fun onBlockDialogDismissed() = blockController.onDialogDismissed()

    /** Confirm the block for the currently-targeted author (dialog closes immediately). */
    fun onBlockConfirmed() = blockController.onConfirmed()

    /** Clears the one-shot block message after the screen has shown it. */
    fun onBlockMessageShown() = blockController.onMessageShown()

    /** The card's "kirim pesan" action for [postId], or null when ineligible — the block gate: the self id is
     *  unresolved (fail-closed), the post left the loaded set, or the viewer authored it (raw-DTO authorship;
     *  the card model stays UUID-free). The pending embed is the post's public display fields only. */
    fun sendMessageActionFor(
        postId: String,
        selfUserId: String?,
    ): (() -> Unit)? {
        if (selfUserId == null) return null
        val post = (_outcome.value as? GlobalTimelineOutcome.Loaded)?.posts?.firstOrNull { it.id == postId } ?: return null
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

    /** Dismiss the report dialog without submitting. */
    fun onReportDialogDismissed() = reportController.onDialogDismissed()

    /** Submit the report for the currently-targeted post (dialog closes immediately). */
    fun onReportSubmitted(
        category: ReportReasonCategory,
        note: String?,
    ) = reportController.onSubmitted(category, note)

    /** Clears the one-shot report message after the screen has shown it. */
    fun onReportMessageShown() = reportController.onMessageShown()

    /** Scroll-end trigger from the screen — appends the next page (no-op during initial/refresh or at end). */
    fun onLoadMore() = loadMoreController.loadMore()

    /** Retry control on the load-more error footer — re-issues for the still-current cursor. */
    fun onRetryLoadMore() = loadMoreController.retry()

    /** Inline like tap: [currentlyLiked] is the tapped card's CURRENT state (both directions valid). */
    fun toggleLike(
        postId: String,
        currentlyLiked: Boolean,
    ) = likeController.toggle(postId, currentlyLiked)

    /** Clears the one-shot cap-dialog state (the dialog's dismiss + v1 Premium-CTA wiring). */
    fun onLikeCapDialogDismissed() = likeController.onCapDialogDismissed()

    /** Resolves the tapped card's author UUID from the RAW [GlobalTimelineOutcome] (the DTO carries
     *  `author_user_id`, never rendered/serialized into the PII-free card model). Returns null when the
     *  post is no longer in the loaded set. The host uses it to push `ProfileRoute(authorUserId)`
     *  (`mobile-profile` — the card identity tap), keeping the screen navigation-free. */
    fun authorUserIdForPost(postId: String): String? =
        (_outcome.value as? GlobalTimelineOutcome.Loaded)?.posts?.firstOrNull { it.id == postId }?.authorUserId

    /** The HomeRoute feed reload key (bumped by each successful post, `mobile-post-creation`). The first key
     *  is only recorded — this VM's own load is already current; every later change re-fetches page 1 so the
     *  viewer's new post shows (prior list kept mounted, like a pull-to-refresh). */
    fun onFeedReloadKey(key: Int) {
        val previous = feedReloadKey
        feedReloadKey = key
        if (previous != null && previous != key) reload()
    }

    /** Pull-to-refresh + error-retry both call this — re-fetches page 1 while keeping content mounted. */
    fun reload() {
        // Reentrancy guard (2026-06-10 audit, 06 medium): stacked PTR + retry taps
        // raced concurrent fetches — latest-writer-wins on outcome and a flickering
        // isRefreshing. One reload at a time; the next gesture re-fires after.
        if (_isRefreshing.value || initialLoad.value) return
        // Refresh resets paging: load() swaps in a fresh first page (dropping the appended tail) and the
        // footer state is cleared here (mobile-design-system § load-more pattern, design D3).
        loadMoreController.reset()
        load(initial = false)
    }

    private fun load(initial: Boolean) {
        // #173: a reload key that changed while this load was in flight re-fetches once more when it lands
        // (null = this VM's own first load, already current — no follow-up).
        val keyAtStart = feedReloadKey
        viewModelScope.launch {
            if (!initial) _isRefreshing.value = true
            try {
                val mark = postChangeController.mark()
                val page = flow.loadFirstPage()
                _outcome.value =
                    if (page is GlobalTimelineOutcome.Loaded) page.copy(posts = postChangeController.since(mark, page.posts)) else page
            } catch (cancellation: CancellationException) {
                // Never swallow cancellation — let structured concurrency unwind (mirrors AuthApiClient).
                throw cancellation
            } catch (_: Throwable) {
                // The fetch threw → existing retryable error state (network copy + retry). No new
                // GlobalTimelineOutcome member is introduced.
                _outcome.value = GlobalTimelineOutcome.NetworkError
            } finally {
                initialLoad.value = false
                _isRefreshing.value = false
            }
            if (keyAtStart != null && keyAtStart != feedReloadKey) reload()
        }
    }
}
