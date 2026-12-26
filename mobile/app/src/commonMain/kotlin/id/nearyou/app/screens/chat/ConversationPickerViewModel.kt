package id.nearyou.app.screens.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.nearyou.app.chat.ChatFlow
import id.nearyou.app.chat.ConversationListOutcome
import id.nearyou.app.chat.ConversationsFlow
import id.nearyou.app.chat.SendOutcome
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * The one-shot result of sharing the post into the picked conversation (`mobile-chat-embedded-posts`).
 * Each maps from the embed-send [SendOutcome] with NO generic fallthrough:
 *  - [Navigate] (`Sent`) — carries the picked conversation's id + PII-free partner display fields so the
 *    caller can open the thread;
 *  - [Blocked] (`Blocked`, a 403 on the send) — the recipient blocked the sender (or vice versa);
 *  - [RateLimited] (`RateLimited`, a 429) — the Free 50/day chat cap (a share is a chat send); the screen
 *    shows the shared cap dialog, NOT the failed snackbar (cap-upsell-parity);
 *  - [Failed] (every other non-`Sent` outcome — `TooLong`/`Error`/`NetworkError`/`SessionExpired`) — a
 *    retryable failure surfaced as a neutral message (no thread navigation).
 */
sealed interface ChatShareResult {
    data class Navigate(
        val conversationId: String,
        val partnerUsername: String,
        val partnerDisplayName: String,
        val partnerIsPremium: Boolean = false,
    ) : ChatShareResult

    data object Blocked : ChatShareResult

    /** The 50/day chat cap; [retryAfterSeconds] drives the cap dialog's countdown. */
    data class RateLimited(val retryAfterSeconds: Long) : ChatShareResult

    data object Failed : ChatShareResult
}

/**
 * `ConversationPickerRoute`-scoped ViewModel — the share-a-post-to-chat picker. Lists the user's
 * existing conversations (the shipped [ConversationsFlow.loadPage], paged on scroll, reusing the conversation-list
 * single-`stateIn` `uiState` projection) and, on a pick, sends the post embed into the chosen
 * conversation via the shipped [ChatFlow.send] (the SAME send path, carrying `embedded_post_id`). The
 * conversation already exists, so create-or-return collapses to the "return" arm — its id is the row's
 * `conversationId`; the conversation-list rows are PII-stripped (no partner UUID), so the picker shares
 * to the conversation id directly rather than re-deriving a recipient id. A `403` on the send maps to
 * [ChatShareResult.Blocked]; `Sent` → [ChatShareResult.Navigate] (open the thread).
 */
class ConversationPickerViewModel(
    private val postId: String,
    private val conversationsFlow: ConversationsFlow,
    private val chatFlow: ChatFlow,
) : ViewModel() {
    private val _outcome = MutableStateFlow<ConversationListOutcome?>(null)
    val outcome: StateFlow<ConversationListOutcome?> = _outcome.asStateFlow()

    private val initialLoad = MutableStateFlow(true)
    private var loadInFlight = false

    /** The single list state — reuses the conversation-list projection (identical list shape). */
    val uiState: StateFlow<ConversationListUiState> =
        combine(_outcome, initialLoad) { outcome, isInitialLoad ->
            conversationListUiState(outcome, isInitialLoad)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ConversationListUiState.Loading)

    private val loadMoreController =
        conversationsLoadMore(
            scope = viewModelScope,
            flow = conversationsFlow,
            outcome = _outcome,
            query = { null },
            canLoadMore = { !initialLoad.value },
        )

    /** True while a further page is in flight (the list-end footer spinner). */
    val isLoadingMore: StateFlow<Boolean> = loadMoreController.isLoadingMore

    /** True after a failed further page (the retry footer; the loaded rows stay). */
    val loadMoreError: StateFlow<Boolean> = loadMoreController.loadMoreError

    private val _sharing = MutableStateFlow(false)
    val sharing: StateFlow<Boolean> = _sharing.asStateFlow()

    private val _shareResult = MutableStateFlow<ChatShareResult?>(null)
    val shareResult: StateFlow<ChatShareResult?> = _shareResult.asStateFlow()

    init {
        load(initial = true)
    }

    /** Scroll-end trigger: appends the next page. */
    fun onLoadMore() = loadMoreController.loadMore()

    /** The footer's retry control. */
    fun onRetryLoadMore() = loadMoreController.retry()

    /** Error-retry — re-fetch the conversation list. */
    fun reload() {
        if (loadInFlight) return
        loadMoreController.reset()
        load(initial = false)
    }

    private fun load(initial: Boolean) {
        loadInFlight = true
        viewModelScope.launch {
            try {
                _outcome.value = conversationsFlow.loadPage()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                _outcome.value = ConversationListOutcome.NetworkError
            } finally {
                loadInFlight = false
                if (initial) initialLoad.value = false
            }
        }
    }

    /**
     * Share the post into [row]'s conversation: send a message carrying `embedded_post_id = postId`,
     * then map the [SendOutcome] to a [ChatShareResult] one-shot (`Sent` → [ChatShareResult.Navigate]).
     * A reentrancy guard ([_sharing]) prevents a same-frame double-share.
     */
    fun shareTo(row: ConversationRow) {
        if (_sharing.value) return
        _sharing.value = true
        _shareResult.value = null // The same failure again is a new message, and the old one must not clear this share's result.
        viewModelScope.launch {
            try {
                _shareResult.value =
                    when (val outcome = chatFlow.send(row.conversationId, content = null, embeddedPostId = postId)) {
                        is SendOutcome.Sent ->
                            ChatShareResult.Navigate(
                                conversationId = row.conversationId,
                                partnerUsername = row.partnerUsername,
                                partnerDisplayName = row.partnerDisplayName,
                                partnerIsPremium = row.partnerIsPremium,
                            )
                        SendOutcome.Blocked -> ChatShareResult.Blocked
                        is SendOutcome.RateLimited -> ChatShareResult.RateLimited(outcome.retryAfterSeconds)
                        SendOutcome.TooLong,
                        SendOutcome.Error,
                        SendOutcome.NetworkError,
                        SendOutcome.SessionExpired,
                        -> ChatShareResult.Failed
                    }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                _shareResult.value = ChatShareResult.Failed
            } finally {
                _sharing.value = false
            }
        }
    }

    /** Clears the one-shot [shareResult] after the screen has consumed it (navigation / snackbar). */
    fun clearShareResult() {
        _shareResult.value = null
    }
}
