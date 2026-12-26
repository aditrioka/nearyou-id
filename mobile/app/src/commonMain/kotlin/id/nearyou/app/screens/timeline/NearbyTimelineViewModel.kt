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
import id.nearyou.app.profile.ProfileFlow
import id.nearyou.app.profile.ProfileOutcome
import id.nearyou.app.timeline.NEARBY_RADIUS_M
import id.nearyou.app.timeline.NearbyFetchResult
import id.nearyou.app.timeline.NearbyPostDto
import id.nearyou.app.timeline.NearbyTimelineFlow
import id.nearyou.app.timeline.NearbyTimelineOutcome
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * `HomeRoute`-scoped ViewModel owning the Nearby feed's first-page load state. Resolved via
 * `viewModel { … }` inside the `HomeRoute` `NavEntry` (with `rememberViewModelStoreNavEntryDecorator`),
 * so it **survives the entry going off-screen** — e.g. while the post composer (`PostCreationRoute`)
 * is on top — and is cleared only when `HomeRoute` is popped. That is the fix for the
 * reload-on-return papercut: returning from the composer reuses the already-loaded feed instead of
 * re-running `loadFirstPage()` (which would re-acquire location + re-hit the network). This is the
 * canonical Navigation 3 state-retention pattern (design Decision 5). The one exception is a SUCCESSFUL
 * post: the HomeRoute feed reload key changes and [onFeedReloadKey] re-fetches page 1 once (#173).
 *
 * The first load runs once on construction; [reload] re-fetches (pull-to-refresh + error retry). A missing
 * position arrives from the repository as an outcome, never as an exception.
 *
 * The single screen state is exposed as ONE [uiState] `StateFlow` (docs/11 §2.2) — the pure
 * `nearbyTimelineUiState(outcome, isInitialLoad)` projection folded into the ViewModel via `stateIn`, so
 * it is owned here, not recomputed in the composable. Loading is split (mobile-design-system § "Canonical
 * list loading and refresh pattern", design D3), replacing the prior single `inFlight`:
 * - the initial-load flag is INTERNAL (`initialLoad`, private) — true only until the FIRST outcome
 *   arrives; reflected through [uiState] (which projects `Loading` until then), NOT a separate public flow.
 * - [isRefreshing] — true during a [reload] while a prior outcome is RETAINED (so [uiState] keeps
 *   projecting `Content`). Drives only the `PullToRefreshBox` indicator (not folded into [uiState]).
 *
 * On [reload] the existing outcome is kept (never nulled) and [isRefreshing] is set true; the outcome is
 * swapped + [isRefreshing] cleared on completion. So there is never an initial-load skeleton AND a
 * pull-to-refresh spinner at once. The raw [outcome] stays exposed as the domain-state seam the inline-like
 * / load-more controllers (and the white-box tests) read — it carries cursor/anchor paging the PII-free
 * [NearbyTimelineUiState] deliberately strips.
 */
class NearbyTimelineViewModel(
    private val flow: NearbyTimelineFlow,
    likeFlow: LikeFlow,
    private val profileFlow: ProfileFlow,
    private val selfUserIdProvider: SelfUserIdProvider,
    reportSubmitter: ReportSubmitter,
    blockSubmitter: BlockSubmitter,
    postDeleteRepository: PostDeleteRepository,
    postChanges: PostChanges,
    // premium-entitlement-lifecycle: the client-confirmed purchase (PremiumEntitlementSession). Effective tier
    // = self-profile isPremium OR this, so a buyer returning from the paywall (pushed atop this HomeRoute-scoped
    // VM) unlocks the Premium radii without a cold start; the radius_premium_only 403 still backstops.
    private val premiumConfirmed: StateFlow<Boolean> = MutableStateFlow(false),
    // mobile-post-card-send-message: null when no ChatFlow is bound (fail-safe) → no card send action.
    chatFlow: ChatFlow? = null,
) : ViewModel() {
    private val _outcome = MutableStateFlow<NearbyTimelineOutcome?>(null)
    val outcome: StateFlow<NearbyTimelineOutcome?> = _outcome.asStateFlow()

    private val initialLoad = MutableStateFlow(true)

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    /**
     * The single screen state (docs/11 §2.2): the pure [nearbyTimelineUiState] projection folded into the
     * ViewModel via [stateIn] — computed once per outcome/initial-load/session-deleted-ids change, NOT re-derived in the
     * composable. `Loading` until the first outcome arrives; the refresh indicator is the separate
     * [isRefreshing] flag (design D3), never folded in here.
     */
    val uiState: StateFlow<NearbyTimelineUiState> =
        combine(_outcome, initialLoad, postDeleteRepository.deletedPostIds) { outcome, isInitialLoad, deleted ->
            nearbyTimelineUiState(outcome, isInitialLoad, deleted)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NearbyTimelineUiState.Loading)

    // mobile-nearby-radius-slider: the selected Nearby radius (default 20 km — the Free anchor). In-session
    // only (resets on cold start; no local-preference seam — design Decision 2). Drives every fetch.
    private val _selectedRadiusM = MutableStateFlow(NEARBY_RADIUS_M)
    val selectedRadiusM: StateFlow<Int> = _selectedRadiusM.asStateFlow()

    // The on-entry self-`isPremium` resolution (null = Resolving, mirrors UsernameCustomizationViewModel).
    // Until known, the gate behaves as Free (anchored at 20 km).
    private val _isPremiumKnown = MutableStateFlow<Boolean?>(null)
    val isPremiumKnown: StateFlow<Boolean?> = _isPremiumKnown.asStateFlow()

    // One-shot signal that the Premium radius upsell should be shown (Free non-20km drag OR the
    // radius_premium_only 403 backstop). Mirrors the like-cap one-shot (docs/11 §2.2); the screen
    // shows the upsell then calls [onRadiusUpsellShown]. No new NearbyTimelineOutcome member (task 4.4).
    private val _radiusUpsell = MutableStateFlow(false)
    val radiusUpsell: StateFlow<Boolean> = _radiusUpsell.asStateFlow()

    // mobile-inline-post-actions: the per-surface instance of the ONE shared inline-like lifecycle
    // (ui/timeline/InlineLikeController) over the extracted LikeFlow seam — the same
    // PostDetailRepository singleton post-detail uses. The optimistic flip mutates the tapped post
    // inside the retained Loaded outcome; PostGone self-heals via reload().
    private val likeController =
        InlineLikeController(
            likeFlow = likeFlow,
            scope = viewModelScope,
            idOf = { it.id },
            setLiked = { post, liked ->
                post.copy(likedByViewer = liked, likeCount = post.likeCount.afterLikeChange(post.likedByViewer, liked))
            },
            readPosts = { (_outcome.value as? NearbyTimelineOutcome.Loaded)?.posts },
            writePosts = { posts ->
                val current = _outcome.value
                if (current is NearbyTimelineOutcome.Loaded) _outcome.value = current.copy(posts = posts)
            },
            onPostGone = ::reload,
        )

    // What happened to a loaded post on another screen (a like, a reply, an edit), applied to the retained rows.
    private val postChangeController =
        PostChangeController<NearbyPostDto>(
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
            readPosts = { (_outcome.value as? NearbyTimelineOutcome.Loaded)?.posts },
            writePosts = { posts ->
                val current = _outcome.value
                if (current is NearbyTimelineOutcome.Loaded) _outcome.value = current.copy(posts = posts)
            },
        )

    /** Non-null while the Free like-cap dialog should be shown (one-shot state, docs/11 § 2.2). */
    val likeCapRetryAfterSeconds: StateFlow<Long?> = likeController.capRetryAfterSeconds

    // mobile-nearby-timeline-infinite-scroll: the Nearby instance of the ONE shared load-more lifecycle
    // (ui/timeline/LoadMoreController). Appends pages into the retained Loaded outcome, reusing the
    // page-1 anchor for every follow-up request (design D4 — chronological cursor ⇒ ordering is
    // anchor-independent; anchor is VM-held request state, never rendered/logged). Eligibility-gated so
    // load-more never runs during the initial load or a refresh.
    private val loadMoreController =
        LoadMoreController<NearbyPostDto>(
            scope = viewModelScope,
            currentCursor = { (_outcome.value as? NearbyTimelineOutcome.Loaded)?.nextCursor },
            canLoadMore = { !initialLoad.value && !_isRefreshing.value },
            fetchPage = { cursor ->
                val anchor = (_outcome.value as? NearbyTimelineOutcome.Loaded)?.anchor
                if (anchor == null) {
                    LoadMorePage.Failure
                } else {
                    val radiusM = _selectedRadiusM.value
                    val mark = postChangeController.mark()
                    when (val result = flow.loadMore(cursor, anchor, radiusM)) {
                        is NearbyFetchResult.Loaded ->
                            (result.outcome as? NearbyTimelineOutcome.Loaded)
                                ?.let { LoadMorePage.Success(postChangeController.since(mark, it.posts), it.nextCursor) }
                                ?: LoadMorePage.Failure
                        // The radius_premium_only backstop on a load-more (#518): revert + upsell, then a page-1
                        // reload at 20 km. reload() resets this controller's generation, so the Failure below is
                        // dropped as stale — no retry footer for a page that can never load. Invariant this relies
                        // on: every path that sets _isRefreshing goes through reload() → loadMoreController.reset().
                        // A gated 20 km load-more is a server fault (D4): the plain retry footer, no upsell/reload.
                        // A STALE gated load-more (a refresh already moved the radius) applies nothing twice.
                        NearbyFetchResult.PremiumGated -> {
                            if (radiusM != NEARBY_RADIUS_M && _selectedRadiusM.value == radiusM) {
                                applyPremiumGate()
                                reload()
                            }
                            LoadMorePage.Failure
                        }
                    }
                }
            },
            appendItems = { items, next ->
                val current = _outcome.value
                if (current is NearbyTimelineOutcome.Loaded) {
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
                if (current is NearbyTimelineOutcome.Loaded) {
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

    // mobile-post-deletion: the Nearby instance of the ONE shared own-post delete lifecycle over the shared
    // PostDeleteRepository. The card leaves through the repository's session-deleted set (filtered in
    // uiState), so the retained outcome, cursor and anchor are never touched.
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

    // A radius selected during a load, for the next one: the sheet stays open, so its slider can be faster than the feed.
    private var radiusChanged = false

    init {
        load(initial = true)
        resolvePremiumOnEntry()
        viewModelScope.launch {
            premiumConfirmed.first { it }
            _isPremiumKnown.value = true
        }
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
            (_outcome.value as? NearbyTimelineOutcome.Loaded)?.posts?.firstOrNull { it.id == postId }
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
        val post = (_outcome.value as? NearbyTimelineOutcome.Loaded)?.posts?.firstOrNull { it.id == postId } ?: return null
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

    /** Resolves the tapped card's author UUID from the RAW [NearbyTimelineOutcome] (the DTO carries
     *  `author_user_id`, never rendered/serialized into the PII-free card model). Returns null when the
     *  post is no longer in the loaded set. The host uses it to push `ProfileRoute(authorUserId)`
     *  (`mobile-profile` — the card identity tap), keeping the screen navigation-free. */
    fun authorUserIdForPost(postId: String): String? =
        (_outcome.value as? NearbyTimelineOutcome.Loaded)?.posts?.firstOrNull { it.id == postId }?.authorUserId

    /** The HomeRoute feed reload key (bumped by each successful post, `mobile-post-creation`). The first key
     *  is only recorded — this VM's own load is already current; every later change re-fetches page 1 so the
     *  viewer's new post shows (prior list kept mounted, like a pull-to-refresh). */
    fun onFeedReloadKey(key: Int) {
        val previous = feedReloadKey
        feedReloadKey = key
        if (previous != null && previous != key) reload()
    }

    /** Pull-to-refresh, error-retry, and a radius selection all call this — re-fetches page 1 while keeping
     *  content mounted. */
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
        // #173: the reload key this load was issued under; a key that changed while it was in flight (a post made
        // during a slow refresh) re-fetches once more when it lands. Null = issued before any key was observed
        // (the VM's own first load, already current) — no follow-up.
        val keyAtStart = feedReloadKey
        radiusChanged = false
        viewModelScope.launch {
            // A refresh keeps the prior outcome + flips only isRefreshing (the list stays mounted, the
            // screen keeps rendering Content). The initial load keeps isInitialLoad = true (skeleton).
            if (!initial) _isRefreshing.value = true
            try {
                val mark = postChangeController.mark()
                val page = fetchFirstPage()
                _outcome.value =
                    if (page is NearbyTimelineOutcome.Loaded) page.copy(posts = postChangeController.since(mark, page.posts)) else page
            } catch (cancellation: CancellationException) {
                // Never swallow cancellation — let structured concurrency unwind (mirrors AuthApiClient).
                throw cancellation
            } catch (_: Throwable) {
                // Nothing should escape the repository; if something does, stay on the retryable error.
                _outcome.value = NearbyTimelineOutcome.NetworkError
            } finally {
                // After the first outcome arrives the screen leaves the skeleton for good; subsequent
                // reloads toggle isRefreshing only.
                initialLoad.value = false
                _isRefreshing.value = false
            }
            if (radiusChanged || (keyAtStart != null && keyAtStart != feedReloadKey)) reload()
        }
    }

    /**
     * The ONE page-1 fetch every path routes through — the initial load, pull-to-refresh, the error retry and a
     * radius selection (#518). A `radius_premium_only` 403 at a Premium radius is the stale-tier backstop:
     * [applyPremiumGate], then ONE re-fetch at 20 km. A gated 20 km fetch (original or re-fetch) is a server
     * fault — the Free anchor is never gated — so it maps to the retryable error: no upsell, no further fetch.
     * No new [NearbyTimelineOutcome] member.
     */
    private suspend fun fetchFirstPage(): NearbyTimelineOutcome {
        val radiusM = _selectedRadiusM.value
        val result = flow.loadFirstPage(radiusM)
        if (result is NearbyFetchResult.Loaded) return result.outcome
        if (radiusM == NEARBY_RADIUS_M) return NearbyTimelineOutcome.NetworkError
        applyPremiumGate()
        return (flow.loadFirstPage(NEARBY_RADIUS_M) as? NearbyFetchResult.Loaded)?.outcome
            ?: NearbyTimelineOutcome.NetworkError
    }

    /** The `radius_premium_only` backstop for any Nearby fetch: revert the control to 20 km + raise the SAME
     *  upsell one-shot as the client snap-back. `isPremiumKnown` is left alone (a webhook-lag buyer stays
     *  unlocked; only this selection is reverted). */
    private fun applyPremiumGate() {
        _selectedRadiusM.value = NEARBY_RADIUS_M
        _radiusUpsell.value = true
    }

    /** Slider selection from the screen. The pure [radiusSelectionDecision] decides: a Premium-permitted
     *  radius (re)loads page 1; a Free/unknown viewer choosing a Premium-only radius keeps 20 km AND
     *  raises the upsell one-shot (no fetch issued). */
    fun selectRadius(radiusM: Int) {
        when (val decision = radiusSelectionDecision(_isPremiumKnown.value, radiusM)) {
            is RadiusSelectionDecision.Apply -> {
                if (decision.radiusM == _selectedRadiusM.value) return // no-op when unchanged
                // A new radius is a fresh page-1 load at it (new cursor lineage) — the same fetch as a refresh.
                _selectedRadiusM.value = decision.radiusM
                // One fetch at a time: during a load reload() does nothing, and load() follows up when it lands.
                radiusChanged = true
                reload()
            }
            RadiusSelectionDecision.SnapBackAndUpsell -> _radiusUpsell.value = true
        }
    }

    /** The radius-upsell one-shot consumer (docs/11 §2.2): clears the signal after the screen shows it. */
    fun onRadiusUpsellShown() {
        _radiusUpsell.value = false
    }

    /** On-entry self-profile read → seed the Premium gate (mirrors `UsernameCustomizationViewModel`). A
     *  missing self-id or a read failure degrades **optimistically** to Premium-known so the reactive
     *  `radius_premium_only` 403 governs (a Free viewer whose read failed is corrected by the server
     *  backstop → upsell + revert), never an error wall. A successful read seeds the actual tier. */
    private fun resolvePremiumOnEntry() {
        viewModelScope.launch {
            val id = selfUserIdProvider.selfUserId()
            // timeline-card-report-kebab: the resolved self id also seeds the report kebab's
            // authorship gate (null keeps the kebab absent — fail-closed).
            _selfUserId.value = id
            if (id == null) {
                _isPremiumKnown.value = true
                return@launch
            }
            _isPremiumKnown.value =
                when (val outcome = profileFlow.loadProfile(id)) {
                    // OR the confirmed purchase: a read lagging the webhook must not re-lock a buyer.
                    is ProfileOutcome.Loaded -> outcome.profile.isPremium || premiumConfirmed.value
                    else -> true // NotFound / NetworkError → reactive-403 backstops correctness.
                }
        }
    }
}
