package id.nearyou.app.screens.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.nearyou.app.chat.ConversationListOutcome
import id.nearyou.app.chat.ConversationsFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * `ConversationListRoute`-scoped ViewModel owning the conversation-list first-page load state. Mirrors
 * `GlobalTimelineViewModel`: the first load runs once on construction; [reload] re-fetches
 * (pull-to-refresh + error retry) with a reentrancy guard.
 *
 * The single screen state is exposed as ONE [uiState] `StateFlow` (docs/11 §2.2) — the pure
 * `conversationListUiState(outcome, isInitialLoad)` projection folded into the ViewModel via `stateIn`, so
 * it is owned here, not recomputed in the composable. The initial-load flag is INTERNAL ([initialLoad],
 * private), reflected through [uiState] (`Loading` until the first outcome arrives), NOT a separate public
 * flow; [isRefreshing] (the `PullToRefreshBox` indicator over retained content) drives only the refresh
 * spinner and is never folded into [uiState], so the list never shows a skeleton + pull spinner at once.
 * The raw [outcome] stays exposed as the domain-state seam the white-box tests read (it carries the
 * partner UUID the PII-free `ConversationListUiState.Content` rows strip).
 *
 * `chat-unread-badge` (design D4): [onThreadOpened] zeroes the tapped row's unread count in the retained outcome,
 * and [onResumed] re-reads page 1 silently on every return after the first resume (docs/11 §2.3).
 */
class ConversationListViewModel(
    private val flow: ConversationsFlow,
) : ViewModel() {
    private val _outcome = MutableStateFlow<ConversationListOutcome?>(null)
    val outcome: StateFlow<ConversationListOutcome?> = _outcome.asStateFlow()

    private val initialLoad = MutableStateFlow(true)

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    // The construction load covers the first ON_RESUME (the AppShellViewModel.resumedOnce idiom).
    private var resumedOnce = false
    private var loadInFlight = false

    // Rows tapped while a read was in flight: that read predates their mark-read, so it must not restore the badge.
    private val clearedDuringLoad = HashSet<String>()

    /**
     * The single screen state (docs/11 §2.2): the pure [conversationListUiState] projection folded into the
     * ViewModel via [stateIn] — computed once per outcome/initial-load change, NOT re-derived in the
     * composable. `Loading` until the first outcome arrives; the refresh indicator is the separate
     * [isRefreshing] flag, never folded in here.
     */
    val uiState: StateFlow<ConversationListUiState> =
        combine(_outcome, initialLoad) { outcome, isInitialLoad ->
            conversationListUiState(outcome, isInitialLoad)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ConversationListUiState.Loading)

    init {
        load(silent = false)
    }

    /** Pull-to-refresh + error-retry both call this — re-fetches page 1 while keeping content mounted. */
    fun reload() {
        if (loadInFlight) return
        load(silent = false)
    }

    /** Zeroes [conversationId]'s unread count in the retained list, so its badge is gone on return (design D4). */
    fun onThreadOpened(conversationId: String) {
        // A read already in flight was issued before the thread's mark-read: its count for this row is stale.
        if (loadInFlight) clearedDuringLoad += conversationId
        val loaded = _outcome.value as? ConversationListOutcome.Loaded ?: return
        _outcome.value = loaded.zeroed(setOf(conversationId))
    }

    /**
     * Forwarded from `LifecycleEventEffect(ON_RESUME)`. Skips the first resume; each later one re-reads page 1
     * with no pull indicator and the list kept mounted. A network/retryable failure keeps the retained list (a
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

    // One page-1 read at a time (construction, pull, or a silent resume re-read), so results never land out of order.
    private fun load(silent: Boolean) {
        loadInFlight = true
        if (!silent && !initialLoad.value) _isRefreshing.value = true
        viewModelScope.launch {
            try {
                val result =
                    try {
                        flow.loadFirstPage()
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Throwable) {
                        ConversationListOutcome.NetworkError
                    }
                val keepRetained =
                    silent &&
                        _outcome.value is ConversationListOutcome.Loaded &&
                        (result == ConversationListOutcome.NetworkError || result == ConversationListOutcome.Error)
                if (!keepRetained) {
                    _outcome.value = if (result is ConversationListOutcome.Loaded) result.zeroed(clearedDuringLoad) else result
                }
            } finally {
                clearedDuringLoad.clear()
                loadInFlight = false
                initialLoad.value = false
                _isRefreshing.value = false
            }
        }
    }
}

private fun ConversationListOutcome.Loaded.zeroed(conversationIds: Set<String>): ConversationListOutcome.Loaded =
    if (conversationIds.isEmpty()) {
        this
    } else {
        copy(conversations = conversations.map { if (it.conversation.id in conversationIds) it.copy(unreadCount = 0) else it })
    }
