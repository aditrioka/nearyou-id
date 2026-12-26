package id.nearyou.app.screens.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.nearyou.app.chat.ConversationListItemDto
import id.nearyou.app.chat.ConversationListOutcome
import id.nearyou.app.chat.ConversationsFlow
import id.nearyou.app.search.SearchQueryGuard
import id.nearyou.app.ui.timeline.LoadMoreController
import id.nearyou.app.ui.timeline.LoadMorePage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/** The wait after the last keystroke before a conversation search is sent. */
internal const val CONVERSATION_SEARCH_DEBOUNCE_MILLIS: Long = 300

/** Longest conversation search in code points: the server's `q` limit (`chat-conversations`). */
internal const val CONVERSATION_SEARCH_MAX: Int = 60

/**
 * `HomeRoute`-scoped ViewModel (the Pesan section body's, so it survives section switches) owning the conversation-list
 * load state: the first page loads once on
 * construction, [reload] re-fetches it (pull-to-refresh + error retry), [onLoadMore] appends further pages through
 * the shared [LoadMoreController], and [onSearchTextChange] narrows the list to one person.
 *
 * The single screen state is exposed as ONE [uiState] `StateFlow` (docs/11 §2.2) — the pure
 * `conversationListUiState(outcome, isInitialLoad, query)` projection folded into the ViewModel via `stateIn`, so
 * it is owned here, not recomputed in the composable. The initial-load flag is INTERNAL ([initialLoad],
 * private), reflected through [uiState] (`Loading` until the first outcome arrives), NOT a separate public
 * flow; [isRefreshing] (the `PullToRefreshBox` indicator over retained content) drives only the refresh
 * spinner and is never folded into [uiState], so the list never shows a skeleton + pull spinner at once.
 * The raw [outcome] stays exposed as the domain-state seam the white-box tests read (it carries the
 * partner UUID the PII-free `ConversationListUiState.Content` rows strip).
 *
 * `chat-unread-badge` (design D4): [onThreadOpened] zeroes the tapped row's unread count in the retained outcome,
 * and [onResumed] re-reads every loaded row silently on every return after the first resume (docs/11 §2.3).
 *
 * `chat-bottom-nav-section` (design D6): [onUnreadConversationCount] hears the shell's Pesan count and re-reads the list
 * when it names unread conversations the loaded rows lack (the docs/11 §2.3 shell-signal rule of `NotificationsViewModel`).
 *
 * `tablet-layout` (design D6): beside an open thread there is no return to the list, so [onOpenConversation] re-reads it
 * instead, and the row of the open conversation is never unread.
 */
class ConversationListViewModel(
    private val flow: ConversationsFlow,
) : ViewModel() {
    private val _outcome = MutableStateFlow<ConversationListOutcome?>(null)
    val outcome: StateFlow<ConversationListOutcome?> = _outcome.asStateFlow()

    private val initialLoad = MutableStateFlow(true)

    /** The search the held outcome belongs to; null = the plain list. */
    private val activeQuery = MutableStateFlow<String?>(null)

    private val _searchText = MutableStateFlow("")

    /** The search field's text. Its own flow: a `TextField` value must not take the [uiState] combine's async hop. */
    val searchText: StateFlow<String> = _searchText.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    // The construction load covers the first ON_RESUME (the AppShellViewModel.resumedOnce idiom).
    private var resumedOnce = false
    private var loadInFlight = false
    private var loadJob: Job? = null
    private var searchWait: Job? = null

    // Rows tapped while a read was in flight: that read predates their mark-read, so it must not restore the badge.
    private val clearedDuringLoad = HashSet<String>()

    // The shell count last reported (null until the first report) and a qualifying report that arrived while a read was
    // in flight: that read may predate the new message, so one trailing re-read runs when it settles, if still short.
    private var seenUnreadCount: Int? = null
    private var reReadQueued = false

    // The conversation open beside the list, and a change of it that the read in flight may not hold.
    private var openConversation: OpenConversation? = null
    private var changeQueued = false

    /**
     * The single screen state (docs/11 §2.2): the pure [conversationListUiState] projection folded into the
     * ViewModel via [stateIn] — computed once per outcome/initial-load/search change, NOT re-derived in the
     * composable. `Loading` until the first outcome arrives; the refresh indicator is the separate
     * [isRefreshing] flag, never folded in here.
     */
    val uiState: StateFlow<ConversationListUiState> =
        combine(_outcome, initialLoad, activeQuery, ::conversationListUiState)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ConversationListUiState.Loading)

    private val loadMoreController =
        conversationsLoadMore(
            scope = viewModelScope,
            flow = flow,
            outcome = _outcome,
            query = { activeQuery.value },
            canLoadMore = { !initialLoad.value && !_isRefreshing.value },
        )

    /** True while a further page is in flight (the list-end footer spinner). */
    val isLoadingMore: StateFlow<Boolean> = loadMoreController.isLoadingMore

    /** True after a failed further page (the retry footer; the loaded rows stay). */
    val loadMoreError: StateFlow<Boolean> = loadMoreController.loadMoreError

    init {
        load(silent = false)
        // A load-more settling is a read settling too: a report queued during it runs now.
        viewModelScope.launch { loadMoreController.isLoadingMore.collect { if (!it) runQueuedReRead() } }
    }

    /** Pull-to-refresh + error-retry both call this — re-fetches page 1 while keeping content mounted. */
    fun reload() {
        if (loadInFlight) return
        // This read is newer than a queued report; left queued, the reset below would start it alongside.
        reReadQueued = false
        changeQueued = false
        loadMoreController.reset()
        load(silent = false)
    }

    /** Scroll-end trigger: appends the next page. */
    fun onLoadMore() = loadMoreController.loadMore()

    /** The footer's retry control. */
    fun onRetryLoadMore() = loadMoreController.retry()

    /** A keystroke or the clear button. An emptied field restores the plain list at once. */
    fun onSearchTextChange(text: String) {
        _searchText.value = SearchQueryGuard.cap(text, CONVERSATION_SEARCH_MAX)
        scheduleSearch(now = text.isEmpty())
    }

    /** The keyboard's search action. */
    fun onSearchSubmit() = scheduleSearch(now = true)

    private fun scheduleSearch(now: Boolean) {
        // Cancelled first, also when nothing new starts: text typed and deleted again must not filter the list.
        searchWait?.cancel()
        val query = _searchText.value.trim().ifEmpty { null }
        if (query == activeQuery.value) return
        if (now) {
            search(query)
        } else {
            searchWait =
                viewModelScope.launch {
                    delay(CONVERSATION_SEARCH_DEBOUNCE_MILLIS)
                    search(query)
                }
        }
    }

    /** Replaces whatever is loaded or loading with [query]'s first page, under the standard loading state. */
    private fun search(query: String?) {
        loadJob?.cancel()
        // As in reload(): the reset settles a load-more, which would run a queued plain re-read under the new search.
        reReadQueued = false
        changeQueued = false
        loadMoreController.reset()
        _isRefreshing.value = false
        _outcome.value = null
        activeQuery.value = query
        load(silent = true)
    }

    /** Zeroes [conversationId]'s unread count in the retained list, so its badge is gone on return (design D4). */
    fun onThreadOpened(conversationId: String) {
        // A read already in flight was issued before the thread's mark-read: its count for this row is stale.
        if (loadInFlight) clearedDuringLoad += conversationId
        val loaded = _outcome.value as? ConversationListOutcome.Loaded ?: return
        _outcome.value = loaded.zeroed(setOf(conversationId))
    }

    /**
     * Forwarded from `LifecycleEventEffect(ON_RESUME)`. Skips the first resume; each later one re-reads every loaded
     * row with no pull indicator and the list kept mounted. A network/retryable failure keeps the retained list (a
     * background re-read never swaps content for the error state). A read already in flight absorbs the call.
     */
    fun onResumed() {
        if (!resumedOnce) {
            resumedOnce = true
            return
        }
        if (loadInFlight) return
        load(silent = true)
    }

    /** The conversation open beside the list, null without one; a change re-reads the list silently. */
    fun onOpenConversation(open: OpenConversation?) {
        if (open == openConversation) return
        openConversation = open
        if (readInFlight()) changeQueued = true else load(silent = true)
    }

    /**
     * The shell's Pesan count, forwarded on every Pesan entry and on every change while it is open. The first report is
     * only recorded (the construction load is current). A later one re-reads silently when the count changed AND exceeds
     * the loaded rows with unread messages: the server holds unread conversations this list has not read. The loaded
     * rows are the baseline, not the last count, because the shell count goes stale-high while rows are opened here.
     * A qualifying report during any read (a load, a search, a further page) queues one trailing re-read instead.
     */
    fun onUnreadConversationCount(count: Int) {
        val previous = seenUnreadCount
        seenUnreadCount = count
        if (previous == null || previous == count || count <= loadedUnreadRows()) return
        if (readInFlight()) reReadQueued = true else load(silent = true)
    }

    private fun loadedUnreadRows(): Int =
        (_outcome.value as? ConversationListOutcome.Loaded)?.conversations?.count { it.unreadCount > 0 } ?: 0

    private fun readInFlight(): Boolean = loadInFlight || loadMoreController.isLoadingMore.value

    private fun runQueuedReRead() {
        if (readInFlight()) return
        // The settled read may already hold the rows the queued count named.
        val countIsAhead = reReadQueued && (seenUnreadCount ?: 0) > loadedUnreadRows()
        reReadQueued = false
        if (changeQueued || countIsAhead) load(silent = true)
    }

    // One read at a time (construction, pull, a search, or a silent re-read), so results never land out of order. Only a
    // search replaces a running read.
    private fun load(silent: Boolean) {
        loadInFlight = true
        changeQueued = false
        clearedDuringLoad.clear()
        if (!silent && !initialLoad.value) _isRefreshing.value = true
        loadJob =
            viewModelScope.launch {
                val result =
                    try {
                        read(coverLoadedRows = silent)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Throwable) {
                        ConversationListOutcome.NetworkError
                    }
                // A read replaced by a search ends here: the flags below already belong to its successor.
                currentCoroutineContext().ensureActive()
                val retained = _outcome.value as? ConversationListOutcome.Loaded
                val keepRetained =
                    silent &&
                        retained != null &&
                        (result == ConversationListOutcome.NetworkError || result == ConversationListOutcome.Error)
                if (!keepRetained) {
                    // Ask for the further page (again) when it was in flight or failed with the replaced list's cursor, or
                    // when a list that was complete has one now: the scroll-end trigger has fired for these rows already.
                    val wasComplete = silent && retained != null && retained.nextCursor == null
                    val repeatLoadMore =
                        wasComplete || loadMoreController.isLoadingMore.value || loadMoreController.loadMoreError.value
                    if (repeatLoadMore) loadMoreController.reset()
                    val readRows = clearedDuringLoad + listOfNotNull(openConversation?.conversationId)
                    _outcome.value = if (result is ConversationListOutcome.Loaded) result.zeroed(readRows) else result
                    if (repeatLoadMore) loadMoreController.loadMore()
                }
                loadInFlight = false
                initialLoad.value = false
                _isRefreshing.value = false
                runQueuedReRead()
            }
    }

    /**
     * Page 1 of the active search. With [coverLoadedRows] it goes on until it holds as many rows as the list on screen
     * (re-counted per page: a further page may land meanwhile), so no row keeps a message a moderator removed since.
     *
     * ponytail: one request per loaded page, in sequence; ask for bigger pages if people scroll far in this list.
     */
    private suspend fun read(coverLoadedRows: Boolean): ConversationListOutcome {
        val query = activeQuery.value
        var read = flow.loadPage(query)
        while (coverLoadedRows) {
            val loaded = read as? ConversationListOutcome.Loaded ?: break
            val cursor = loaded.nextCursor ?: break
            val onScreen = (_outcome.value as? ConversationListOutcome.Loaded)?.conversations?.size ?: 0
            if (loaded.conversations.size >= onScreen) break
            val next = flow.loadPage(query, cursor)
            read = if (next is ConversationListOutcome.Loaded) loaded.plusPage(next.conversations, next.nextCursor) else next
        }
        return read
    }
}

/** The conversation shown beside the list on a wide tablet. [changes] counts up when its row may be out of date. */
data class OpenConversation(
    val conversationId: String,
    val changes: Int,
)

/** The shared load-more lifecycle over a retained conversation-list [outcome] (this list and the share picker). */
internal fun conversationsLoadMore(
    scope: CoroutineScope,
    flow: ConversationsFlow,
    outcome: MutableStateFlow<ConversationListOutcome?>,
    query: () -> String?,
    canLoadMore: () -> Boolean,
): LoadMoreController<ConversationListItemDto> =
    LoadMoreController(
        scope = scope,
        currentCursor = { (outcome.value as? ConversationListOutcome.Loaded)?.nextCursor },
        canLoadMore = canLoadMore,
        fetchPage = { cursor ->
            when (val page = flow.loadPage(query(), cursor)) {
                is ConversationListOutcome.Loaded -> LoadMorePage.Success(page.conversations, page.nextCursor)
                else -> LoadMorePage.Failure
            }
        },
        appendItems = { items, nextCursor ->
            (outcome.value as? ConversationListOutcome.Loaded)?.let { outcome.value = it.plusPage(items, nextCursor) }
        },
    )

// De-duplicated by the list key: a repeated key crashes a LazyColumn.
private fun ConversationListOutcome.Loaded.plusPage(
    items: List<ConversationListItemDto>,
    nextCursor: String?,
): ConversationListOutcome.Loaded = copy(conversations = (conversations + items).distinctBy { it.conversation.id }, nextCursor = nextCursor)

private fun ConversationListOutcome.Loaded.zeroed(conversationIds: Set<String>): ConversationListOutcome.Loaded =
    if (conversationIds.isEmpty()) {
        this
    } else {
        copy(conversations = conversations.map { if (it.conversation.id in conversationIds) it.copy(unreadCount = 0) else it })
    }
