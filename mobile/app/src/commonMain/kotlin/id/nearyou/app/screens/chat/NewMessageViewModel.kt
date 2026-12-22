package id.nearyou.app.screens.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.chat.ChatFlow
import id.nearyou.app.chat.CreateConversationOutcome
import id.nearyou.app.followlist.FollowListFlow
import id.nearyou.app.followlist.FollowListOutcome
import id.nearyou.app.followlist.FollowListTab
import id.nearyou.app.followlist.FollowListUser
import id.nearyou.app.ui.timeline.LoadMoreController
import id.nearyou.app.ui.timeline.LoadMorePage
import id.nearyou.app.ui.timeline.TimelineChatMessage
import id.nearyou.app.ui.timeline.timelineChatMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/** The render state of the "Pesan baru" screen. A row's user id is only the create-or-return argument. */
sealed interface NewMessageUiState {
    data object Loading : NewMessageUiState

    data class Content(val people: List<FollowListUser>) : NewMessageUiState

    /** The caller follows nobody. */
    data object Empty : NewMessageUiState

    data object Error : NewMessageUiState
}

/** The thread a pick resolved: the conversation and the partner's display identity, never the user id. */
data class NewMessageTarget(
    val conversationId: String,
    val partnerUsername: String,
    val partnerDisplayName: String,
    val partnerIsPremium: Boolean,
)

/** Pure outcome → state projection; `null` is the first load. */
internal fun newMessageUiState(outcome: FollowListOutcome?): NewMessageUiState =
    when (outcome) {
        null -> NewMessageUiState.Loading
        is FollowListOutcome.Loaded ->
            if (outcome.page.users.isEmpty()) NewMessageUiState.Empty else NewMessageUiState.Content(outcome.page.users)
        FollowListOutcome.NotFound, FollowListOutcome.NetworkError -> NewMessageUiState.Error
    }

/**
 * `NewMessageRoute`-scoped ViewModel (`mobile-chat` § "A new-message button starts a conversation with a followed
 * person"): the people the caller follows, read through the shipped [FollowListFlow] and paged by the shared
 * [LoadMoreController]. Picking one runs the shipped create-or-return; [openThread] and [message] are its one-shot
 * results, cleared by a callback (docs/11 § 2.2).
 */
class NewMessageViewModel(
    private val selfUserIdProvider: SelfUserIdProvider,
    private val followListFlow: FollowListFlow,
    private val chatFlow: ChatFlow,
) : ViewModel() {
    private val outcome = MutableStateFlow<FollowListOutcome?>(null)

    val uiState: StateFlow<NewMessageUiState> =
        outcome
            .map(::newMessageUiState)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NewMessageUiState.Loading)

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val loadMoreController =
        LoadMoreController<FollowListUser>(
            scope = viewModelScope,
            currentCursor = { (outcome.value as? FollowListOutcome.Loaded)?.page?.nextCursor },
            canLoadMore = { outcome.value != null && !_isRefreshing.value },
            fetchPage = { cursor ->
                when (val page = read(cursor)) {
                    is FollowListOutcome.Loaded -> LoadMorePage.Success(page.page.users, page.page.nextCursor)
                    else -> LoadMorePage.Failure
                }
            },
            appendItems = { users, nextCursor ->
                (outcome.value as? FollowListOutcome.Loaded)?.let { loaded ->
                    val all = (loaded.page.users + users).distinctBy { it.userId }
                    outcome.value = FollowListOutcome.Loaded(loaded.page.copy(users = all, nextCursor = nextCursor))
                }
            },
        )

    /** True while a further page is in flight (the list-end footer spinner). */
    val isLoadingMore: StateFlow<Boolean> = loadMoreController.isLoadingMore

    /** True after a failed further page (the retry footer; the loaded rows stay). */
    val loadMoreError: StateFlow<Boolean> = loadMoreController.loadMoreError

    private val _openThread = MutableStateFlow<NewMessageTarget?>(null)

    /** Non-null once a pick resolved a conversation; the host navigates, then calls [onThreadOpened]. */
    val openThread: StateFlow<NewMessageTarget?> = _openThread.asStateFlow()

    private val _message = MutableStateFlow<TimelineChatMessage?>(null)

    /** Non-null while the one-shot failure message should be shown. */
    val message: StateFlow<TimelineChatMessage?> = _message.asStateFlow()

    private var loadInFlight = false
    private var pickInFlight = false

    init {
        load()
    }

    /** Pull-to-refresh and the error state's retry: page 1 again, over whatever is shown. */
    fun reload() {
        if (loadInFlight) return
        _isRefreshing.value = true
        loadMoreController.reset()
        load()
    }

    private fun load() {
        loadInFlight = true
        viewModelScope.launch {
            val result = read(cursor = null)
            // A failed refresh keeps the loaded people.
            if (result is FollowListOutcome.Loaded || outcome.value !is FollowListOutcome.Loaded) outcome.value = result
            loadInFlight = false
            _isRefreshing.value = false
        }
    }

    private suspend fun read(cursor: String?): FollowListOutcome {
        try {
            val selfUserId = selfUserIdProvider.selfUserId() ?: return FollowListOutcome.NotFound
            return followListFlow.load(selfUserId, FollowListTab.Following, cursor)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            return FollowListOutcome.NetworkError
        }
    }

    /** Scroll-end trigger: appends the next page. */
    fun onLoadMore() = loadMoreController.loadMore()

    /** The footer's retry control. */
    fun onRetryLoadMore() = loadMoreController.retry()

    /** Opens or resumes the conversation with [person]. Ignored while an earlier pick is in flight or navigating. */
    fun onPick(person: FollowListUser) {
        if (pickInFlight || _openThread.value != null) return
        pickInFlight = true
        viewModelScope.launch {
            try {
                val result = chatFlow.createOrReturn(person.userId)
                if (result is CreateConversationOutcome.Ready) {
                    _openThread.value =
                        NewMessageTarget(result.conversationId, person.username, person.displayName, person.isPremium)
                } else {
                    _message.value = timelineChatMessage(result)
                }
            } finally {
                pickInFlight = false
            }
        }
    }

    /** Clears [openThread] after the host has navigated. */
    fun onThreadOpened() {
        _openThread.value = null
    }

    /** Clears [message] after the snackbar was shown. */
    fun onMessageShown() {
        _message.value = null
    }
}
