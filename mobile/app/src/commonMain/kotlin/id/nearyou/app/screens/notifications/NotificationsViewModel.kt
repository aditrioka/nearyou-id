package id.nearyou.app.screens.notifications

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.nearyou.app.notifications.MarkAllReadResult
import id.nearyou.app.notifications.MarkReadResult
import id.nearyou.app.notifications.NotificationDto
import id.nearyou.app.notifications.NotificationsFlow
import id.nearyou.app.notifications.NotificationsOutcome
import id.nearyou.app.ui.timeline.LoadMoreController
import id.nearyou.app.ui.timeline.LoadMorePage
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Instant

/**
 * Shell-NavEntry-scoped ViewModel owning the notifications feed's load state + the optimistic read
 * mutations. Resolved via `viewModel { … }` inside `NotificationsScreen` — which composes under the shell
 * (the `HomeRoute` `NavEntry`), so the VM binds to that store and **survives bottom-nav section switches**
 * without re-fetch (design D7), mirroring the `HomeRoute`-scoped feed ViewModels. Constructed on the first
 * composition of the Notifikasi section; the first page loads once in [init]; [reload] re-fetches
 * (pull-to-refresh + error retry); [onUnreadCount] silently reloads the loaded rows when the shell's badge count
 * shows unread notifications the loaded list does not hold (STG-45), so a section switch alone still never re-fetches.
 *
 * Mark-read / mark-all-read are **optimistic** local mutations of the `Loaded` items: the row(s) flip to
 * read immediately, then `204`/`404` keeps the flip while any other transport failure reverts it — no full
 * re-fetch (design D8), except when another load overlaps [markAllRead]: then one silent reload follows.
 * Both map over the retained `Loaded.items`, so once load-more has appended pages
 * they operate over the GROWN list (mark-all-read flips appended rows too). The unread **badge** count is
 * owned separately by the shell (a one-shot `unread-count` fetch, refreshed on leaving the section), so it
 * is NOT recomputed here.
 *
 * Cursor load-more (infinite scroll) appends pages into the same retained `Loaded` outcome via the shared
 * [LoadMoreController] (`mobile-nearby-timeline-infinite-scroll`, extended to notifications), reusing the
 * first page's `unread=false` filter and gated so it never runs during the initial load or a refresh.
 */
class NotificationsViewModel(
    private val flow: NotificationsFlow,
) : ViewModel() {
    private val _outcome = MutableStateFlow<NotificationsOutcome?>(null)
    val outcome: StateFlow<NotificationsOutcome?> = _outcome.asStateFlow()

    // Loading is split into isInitialLoad (drives the skeleton, true until the
    // first outcome arrives) and isRefreshing (drives ONLY the PullToRefreshBox
    // indicator while the prior outcome stays mounted) — the canonical
    // mobile-design-system "list loading and refresh" pattern the timeline VMs
    // migrated to in #167. This VM had kept the pre-split single `inFlight`
    // flag (2026-06-10 audit, finding 05-#2): refresh tore Content down to the
    // skeleton AND showed two progress indicators at once.
    private val initialLoad = MutableStateFlow(true)

    // Any load of the list, a silent one included. Declared before `init`, which starts the first one.
    private var loadInFlight = false

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    /**
     * The single screen state (docs/11 §2.2): the pure [notificationsUiState] projection folded into the
     * ViewModel via [stateIn] — computed once per outcome/initial-load change, NOT re-derived in the
     * composable. `Loading` until the first outcome arrives; the refresh indicator is the separate
     * [isRefreshing] flag, never folded in here. The raw [outcome] stays exposed as the domain-state seam
     * the optimistic read mutations / load-more controller / deep-link resolution + white-box tests read.
     */
    val uiState: StateFlow<NotificationsUiState> =
        combine(_outcome, initialLoad) { outcome, isInitialLoad ->
            notificationsUiState(outcome, isInitialLoad)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NotificationsUiState.Loading)

    // mobile-nearby-timeline-infinite-scroll (extended to notifications): the notifications instance of the
    // ONE shared load-more lifecycle (ui/timeline/LoadMoreController). Appends pages into the retained
    // Loaded outcome — so the optimistic markRead / markAllRead mutations (which map over the retained
    // items list) operate over the GROWN list, appended rows included. There is NO spatial anchor (unlike
    // Nearby) and NO rate-limit / upsell state. Eligibility-gated so load-more never runs during the
    // initial load or a refresh.
    private val loadMoreController =
        LoadMoreController<NotificationDto>(
            scope = viewModelScope,
            currentCursor = { (_outcome.value as? NotificationsOutcome.Loaded)?.nextCursor },
            canLoadMore = { !initialLoad.value && !_isRefreshing.value },
            fetchPage = { cursor ->
                when (val outcome = flow.loadMore(cursor)) {
                    is NotificationsOutcome.Loaded -> LoadMorePage.Success(outcome.items, outcome.nextCursor)
                    else -> LoadMorePage.Failure
                }
            },
            appendItems = { items, next ->
                val current = _outcome.value
                if (current is NotificationsOutcome.Loaded) {
                    _outcome.value = current.copy(items = current.items + items, nextCursor = next)
                }
            },
        )

    /** True while a load-more page is in flight — drives only the list-end footer spinner. */
    val isLoadingMore: StateFlow<Boolean> = loadMoreController.isLoadingMore

    /** True after a failed load-more — drives the non-destructive retry footer (loaded list retained). */
    val loadMoreError: StateFlow<Boolean> = loadMoreController.loadMoreError

    // mobile-notifications-deep-link-targets: tapping a row resolves a deep-link target IN ADDITION to the
    // optimistic mark-read. The resolved target is a NULLABLE, CONSUMED-ONCE field on the StateFlow (the
    // EditPostUiState one-shot-signal pattern) — the screen invokes the hoisted nav callback then calls
    // onNavConsumed() to clear it, so navigation does NOT re-fire on recomposition. NO Channel/SharedFlow
    // (forbidden by docs/11 § 2.2). actor_user_id / target_id / conversation_id are used ONLY as the
    // resolved target's payload / a fetch path param — never rendered nor logged (the no-PII discipline).
    private val _pendingNavTarget = MutableStateFlow<NotificationNavTarget?>(null)
    val pendingNavTarget: StateFlow<NotificationNavTarget?> = _pendingNavTarget.asStateFlow()

    // Consumed-once non-blocking signal: a by-id deep-link read was Unavailable (404 / any failure). Names WHICH
    // "tidak tersedia" copy the screen shows transiently (POST: post / reply target; CONVERSATION: the actor-less
    // redacted chat) — no navigation — then clears it via onTargetUnavailableConsumed(kind).
    private val _targetUnavailable = MutableStateFlow<UnavailableTarget?>(null)
    val targetUnavailable: StateFlow<UnavailableTarget?> = _targetUnavailable.asStateFlow()

    // The id of the row whose deep-link resolution (a fetch) is in flight, or null — drives a per-row
    // resolving indicator. A new tap supersedes/cancels the prior in-flight resolution (latest-tap-wins).
    private val _resolvingRowId = MutableStateFlow<String?>(null)
    val resolvingRowId: StateFlow<String?> = _resolvingRowId.asStateFlow()

    private var resolveJob: Job? = null

    // The ONE shared fetch-following deep-link resolver (mobile-push-message-handling task 4.1 lifted
    // it out of this VM so the push-tap path reuses it verbatim — no second resolver).
    private val navResolver = NotificationNavTargetResolver(flow)

    init {
        load(silent = false)
    }

    /** Scroll-end trigger from the screen — appends the next page (no-op during initial/refresh or at end). */
    fun onLoadMore() = loadMoreController.loadMore()

    /** Retry control on the load-more error footer — re-issues for the still-current cursor. */
    fun onRetryLoadMore() = loadMoreController.retry()

    /** Pull-to-refresh + error-retry both call this — re-fetches page 1 while keeping content mounted. */
    fun reload() {
        // Reentrancy guard (2026-06-10 audit, 06 medium): stacked PTR + retry taps
        // raced concurrent fetches — latest-writer-wins on outcome and a flickering
        // isRefreshing. One load at a time, a silent one included; the next gesture re-fires after.
        if (loadInFlight) return
        // Refresh resets paging: load() swaps in a fresh first page (dropping the appended tail) and the
        // footer state is cleared here (mobile-design-system § load-more pattern).
        loadMoreController.reset()
        load(silent = false)
    }

    // The shell's unread count as last reported by [onUnreadCount]; null until the first report, which is only
    // recorded (the init load is already current) — the onFeedReloadKey idiom of the feed ViewModels.
    private var seenUnreadCount: Long? = null

    // A qualifying report that landed while a load was in flight: that load may predate the new notification,
    // so one trailing reload runs when it settles — if the loaded rows still fall short of the count.
    private var reloadQueued = false

    // The last silent reload failed, so the list still lacks the rows its count named: the next report tries again.
    private var silentReloadFailed = false

    // The server marked everything read while a load was in flight: that load may hold rows from before it, after it or
    // both, so one trailing reload asks the server which are read.
    private var allReadDuringLoad = false

    /**
     * The screen forwards the shell's unread-badge count on every Notifikasi entry and on every change while
     * the section is open (STG-45: the badge was lit but the list still showed the stale / empty inbox until a
     * manual pull-to-refresh). The list reloads silently when the count CHANGED since the last report AND exceeds
     * the unread rows already loaded — i.e. the server holds unread notifications this list has not fetched (a
     * push or the resume re-read, while away or while open). The loaded rows, not the last count, are the
     * baseline because the shell count goes stale-high while rows are read here (it re-reads only on leave,
     * resume and push arrival), so a "rose since last time" test would miss a push that lands after the user
     * read rows here. An unchanged
     * count, or one the loaded rows already cover (the user read some), keeps the list: a plain section switch
     * still does not re-fetch, nor does a backlog of unread rows beyond page 1. After a failed reload an unchanged
     * count is enough.
     */
    fun onUnreadCount(count: Long) {
        val previous = seenUnreadCount
        seenUnreadCount = count
        if (previous == null || (previous == count && !silentReloadFailed) || count <= loadedUnreadRows()) return
        if (loadInFlight) reloadQueued = true else load(silent = true)
    }

    private fun loadedRows(): List<NotificationDto> = (_outcome.value as? NotificationsOutcome.Loaded)?.items.orEmpty()

    private fun loadedUnreadRows(): Int = loadedRows().count { it.readAt == null }

    // One load at a time: the construction load, a pull or a retry, or a silent reload.
    private fun load(silent: Boolean) {
        loadInFlight = true
        allReadDuringLoad = false
        if (!silent && !initialLoad.value) _isRefreshing.value = true
        viewModelScope.launch {
            try {
                val result =
                    try {
                        read(coverLoadedRows = silent)
                    } catch (cancellation: CancellationException) {
                        // Never swallow cancellation — let structured concurrency unwind (mirrors AuthApiClient).
                        throw cancellation
                    } catch (_: Throwable) {
                        // The fetch threw → existing retryable error state. No new outcome member.
                        NotificationsOutcome.NetworkError
                    }
                silentReloadFailed = silent && (result == NotificationsOutcome.NetworkError || result == NotificationsOutcome.Error)
                // A failed background reload never swaps loaded rows for the error state.
                if (!silentReloadFailed || loadedRows().isEmpty()) show(result, silent)
            } finally {
                loadInFlight = false
                initialLoad.value = false
                _isRefreshing.value = false
            }
            val queued = reloadQueued
            reloadQueued = false
            // The settled load may already hold the rows the queued count named (it ran after the push).
            if (allReadDuringLoad || (queued && (seenUnreadCount ?: 0L) > loadedUnreadRows())) load(silent = true)
        }
    }

    /**
     * Page 1. With [coverLoadedRows] it goes on until it holds the last loaded row or an older one, so a user far down
     * keeps the row they were reading. Not until it holds as many rows: new ones push the old ones down, and loaded ones
     * can be gone. The last loaded row is looked up per page, because a further page may land meanwhile.
     *
     * ponytail: one request per loaded page, in sequence, as in `ConversationListViewModel`.
     */
    private suspend fun read(coverLoadedRows: Boolean): NotificationsOutcome {
        var read = flow.loadFirstPage()
        while (coverLoadedRows) {
            val soFar = read as? NotificationsOutcome.Loaded ?: break
            val cursor = soFar.nextCursor ?: break
            val lastLoaded = loadedRows().lastOrNull() ?: break
            if (soFar.items.lastOrNull()?.isNewerThan(lastLoaded) != true) break
            val next = flow.loadMore(cursor)
            read = if (next is NotificationsOutcome.Loaded) next.copy(items = soFar.items + next.items) else next
        }
        return read
    }

    private fun show(
        result: NotificationsOutcome,
        silent: Boolean,
    ) {
        // A further page that is in flight or has failed belongs to the replaced list's cursor: ask again with the new
        // one, because the scroll-end trigger has already fired for these rows.
        val repeatLoadMore = loadMoreController.isLoadingMore.value || loadMoreController.loadMoreError.value
        loadMoreController.reset()
        // A row opened during a silent reload stays read: its page may have been read before the mark-read request. So do
        // the rows of a mark-all during any load.
        val keepRead = silent || allReadDuringLoad
        val readIds = if (keepRead) loadedRows().filter { it.readAt != null }.map { it.id }.toSet() else emptySet()
        _outcome.value =
            if (result is NotificationsOutcome.Loaded) {
                result.copy(items = result.items.map { if (it.id in readIds) it.asRead() else it })
            } else {
                result
            }
        if (repeatLoadMore) loadMoreController.loadMore()
    }

    /**
     * The row tap entry point: marks the row read (optimistic, unchanged) AND independently resolves its
     * deep-link target (mobile-notifications-deep-link-targets). The two are independent — a tap ALWAYS
     * marks read, and a post-target whose fetch fails still marks read while surfacing the non-blocking
     * "tidak tersedia" affordance.
     */
    fun onRowTap(id: String) {
        markRead(id)
        resolveNavTarget(id)
    }

    /** The screen calls this after consuming [pendingNavTarget] (invoking the hoisted nav callback) so the
     *  one-shot signal does not re-fire on recomposition (the EditPostUiState consumed-marker pattern). */
    fun onNavConsumed() {
        _pendingNavTarget.value = null
    }

    /** The screen calls this after showing the transient target-unavailable affordance, to clear the signal.
     *  Clears only the [shown] kind: a newer kind that landed while the old one's timer ran stays visible. */
    fun onTargetUnavailableConsumed(shown: UnavailableTarget) {
        _targetUnavailable.compareAndSet(shown, null)
    }

    /**
     * Optimistically flips the row [id] to read, then issues `PATCH /{id}/read`. `204`/`404` keep the
     * flip (both look read); any other transport failure reverts it. Already-read rows are a no-op.
     */
    fun markRead(id: String) {
        val current = _outcome.value as? NotificationsOutcome.Loaded ?: return
        val target = current.items.firstOrNull { it.id == id } ?: return
        if (target.readAt != null) return // already read — nothing to do
        _outcome.value = current.withRowRead(id)
        viewModelScope.launch {
            val result =
                try {
                    flow.markRead(id)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    MarkReadResult.Failed
                }
            when (result) {
                MarkReadResult.Acknowledged, MarkReadResult.NotFound -> Unit // keep the flip
                MarkReadResult.Failed -> revertRowRead(id)
            }
        }
    }

    /**
     * Optimistically flips ALL loaded rows to read, then issues `PATCH /read-all`. On success the flip
     * stays; on any failure the pre-mutation snapshot is restored. Rows that a load or a further page brings
     * meanwhile are not flipped, because one may be newer than the request: a silent reload asks the server.
     */
    fun markAllRead() {
        val current = _outcome.value as? NotificationsOutcome.Loaded ?: return
        // Capture the IDs we actually flip (the currently-unread rows) so a failure reverts ONLY those,
        // mapping over the CURRENT list — an interleaved reload's newer rows survive (no whole-list clobber
        // / no resurrecting of since-removed rows), mirroring the per-id discipline of markRead's revert.
        val flippedIds = current.items.filter { it.readAt == null }.map { it.id }.toSet()
        _outcome.value = current.copy(items = current.items.map { it.asRead() })
        viewModelScope.launch {
            val result =
                try {
                    flow.markAllRead()
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    MarkAllReadResult.Failed
                }
            when (result) {
                is MarkAllReadResult.Success -> {
                    // A load that landed since the tap may have brought the flipped rows back as unread.
                    (_outcome.value as? NotificationsOutcome.Loaded)?.let { now ->
                        _outcome.value = now.copy(items = now.items.map { if (it.id in flippedIds) it.asRead() else it })
                    }
                    if (loadInFlight) {
                        allReadDuringLoad = true
                    } else if (loadMoreController.isLoadingMore.value || loadedUnreadRows() > 0) {
                        load(silent = true)
                    }
                }
                MarkAllReadResult.Failed -> {
                    val now = _outcome.value as? NotificationsOutcome.Loaded ?: return@launch
                    _outcome.value = now.copy(items = now.items.map { if (it.id in flippedIds) it.asUnread() else it })
                }
            }
        }
    }

    // Monotonic token guarding the per-row resolving indicator against a superseded job's `finally`
    // clearing a newer job's indicator. The supersede CORRECTNESS (only the latest tap navigates) is
    // guaranteed independently by resolveJob.cancel() — a cancelled coroutine stops at the fetch
    // suspension point and never reaches the `_pendingNavTarget` assignment.
    private var resolveToken = 0

    /**
     * Resolves the tapped row's deep-link destination per the canonical (target_type, target_id) + actor
     * model and sets the consumed-once [pendingNavTarget]. `post` → full-projection fetch → post detail
     * (Unavailable → the non-blocking [targetUnavailable] `POST` signal, no nav); `followed` (null target + actor) →
     * profile, no fetch; `chat_message` (message target + actor) → fetch the partner identity → chat thread
     * (partner-fetch failure → empty partner fields, the conversation is still opened); `reply` target → the
     * by-id reply read → the PARENT post focused on the reply (Unavailable → `POST`); `chat_message_redacted`
     * (message target, NO actor) → the by-id conversation read → chat thread (Unavailable → `CONVERSATION`).
     * Informational null-target types and unknown/missing-field rows → no navigation. A new tap supersedes a prior in-flight resolution.
     */
    private fun resolveNavTarget(id: String) {
        resolveJob?.cancel()
        val token = ++resolveToken
        val current = _outcome.value as? NotificationsOutcome.Loaded ?: return
        val notification = current.items.firstOrNull { it.id == id } ?: return
        val intent =
            resolveNotificationNavIntent(
                targetType = notification.targetType,
                targetId = notification.targetId,
                actorUserId = notification.actorUserId,
                bodyData = notification.bodyData,
            )
        when (intent) {
            is NotificationNavIntent.OpenProfile -> {
                // No fetch — set synchronously (no per-row resolving indicator flash).
                _resolvingRowId.value = null
                _pendingNavTarget.value = NotificationNavTarget.Profile(intent.userId)
            }
            NotificationNavIntent.OpenAppeal -> {
                // No fetch — the appeal screen reads the caller's own status itself.
                _resolvingRowId.value = null
                _pendingNavTarget.value = NotificationNavTarget.Appeal
            }
            NotificationNavIntent.None -> _resolvingRowId.value = null
            is NotificationNavIntent.OpenPost,
            is NotificationNavIntent.OpenReply,
            is NotificationNavIntent.OpenChat,
            is NotificationNavIntent.OpenRedactedChat,
            ->
                resolveJob =
                    viewModelScope.launch {
                        _resolvingRowId.value = id
                        try {
                            when (val res = navResolver.resolve(intent)) {
                                is NotificationNavTargetResolver.Resolution.Target ->
                                    _pendingNavTarget.value = res.target
                                is NotificationNavTargetResolver.Resolution.Unavailable ->
                                    _targetUnavailable.value = res.kind
                                NotificationNavTargetResolver.Resolution.None -> Unit
                            }
                        } finally {
                            if (token == resolveToken) _resolvingRowId.value = null
                        }
                    }
        }
    }

    private fun NotificationsOutcome.Loaded.withRowRead(id: String): NotificationsOutcome.Loaded =
        copy(items = items.map { if (it.id == id) it.asRead() else it })

    private fun revertRowRead(id: String) {
        val now = _outcome.value as? NotificationsOutcome.Loaded ?: return
        _outcome.value = now.copy(items = now.items.map { if (it.id == id) it.asUnread() else it })
    }
}

/** A non-null `read_at` sentinel — the projection only checks `read_at != null`, so the value is opaque
 *  (never rendered). Used for the optimistic read flip before the server timestamp is known. */
private const val OPTIMISTIC_READ_AT = "optimistic"

private fun NotificationDto.asRead(): NotificationDto = if (readAt != null) this else copy(readAt = OPTIMISTIC_READ_AT)

/**
 * Reverts an optimistic read flip back to unread. **Only valid on rows we optimistically flipped from a
 * null `read_at`** — `markRead` early-returns on already-read rows, and `markAllRead` reverts only the IDs
 * it flipped, so this is never applied to a genuinely server-read row (which it would silently un-read).
 */
private fun NotificationDto.asUnread(): NotificationDto = copy(readAt = null)

/** Whether this row stands above [other] in the server's order: `created_at`, then `id`, both descending. */
private fun NotificationDto.isNewerThan(other: NotificationDto): Boolean {
    val byTime = Instant.parse(createdAt).compareTo(Instant.parse(other.createdAt))
    return if (byTime == 0) id > other.id else byTime > 0
}
