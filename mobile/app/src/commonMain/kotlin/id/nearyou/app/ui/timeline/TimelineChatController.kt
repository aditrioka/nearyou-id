package id.nearyou.app.ui.timeline

import id.nearyou.app.chat.ChatFlow
import id.nearyou.app.chat.CreateConversationOutcome
import id.nearyou.app.chat.PendingPostEmbed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The thread a card's send action resolved (`mobile-post-card-send-message`): the conversation to open, the
 *  post it carries as the pending embed, and whether its author shows the Premium badge. The host turns it into
 *  a `ChatThreadRoute`. */
data class PostChatTarget(
    val conversationId: String,
    val embed: PendingPostEmbed,
    val authorIsPremium: Boolean = false,
)

/** The one-shot result message of a card's send action (rendered as a snackbar by `TimelineActionsOverlay`). */
enum class TimelineChatMessage {
    /** `403` — a block in either direction → `chat_send_blocked`. */
    BLOCKED,

    /** `404` unknown recipient → the neutral `profile_action_user_unavailable` (no block / deletion hint). */
    UNAVAILABLE,

    /** Every other non-`Ready` outcome → `profile_action_failed`. */
    FAILED,
}

/** Maps a non-`Ready` [CreateConversationOutcome] to its message (null for `Ready`, which navigates). Pure and
 *  exhaustive — the same buckets as `ProfileViewModel.onSendMessage`, so both "Kirim pesan" entries agree. */
fun timelineChatMessage(outcome: CreateConversationOutcome): TimelineChatMessage? =
    when (outcome) {
        is CreateConversationOutcome.Ready -> null
        CreateConversationOutcome.Blocked -> TimelineChatMessage.BLOCKED
        CreateConversationOutcome.RecipientNotFound -> TimelineChatMessage.UNAVAILABLE
        // SelfConversation is unreachable (own posts get no action); SessionExpired is re-routed by the Auth plugin.
        CreateConversationOutcome.SelfConversation,
        CreateConversationOutcome.Error,
        CreateConversationOutcome.NetworkError,
        CreateConversationOutcome.SessionExpired,
        -> TimelineChatMessage.FAILED
    }

/**
 * The ONE shared post-card "kirim pesan" flow (`mobile-post-card-send-message`) — each card host ViewModel
 * (Nearby / Global / Following / profile lists) holds its own instance, the [TimelineBlockController] pattern.
 * Compose-free and commonTest-unit-testable.
 *
 * A tap runs the shipped `ChatFlow.createOrReturn(authorUserId)` on the host scope; `Ready` sets [openChat]
 * (the host pushes the thread with the post pending), anything else sets [chatMessage]. Both are one-shot
 * state cleared by [onChatOpened] / [onMessageShown] (docs/11 § 2.2). A tap while a call is in flight is
 * ignored: the endpoint is idempotent, a second pushed thread is not. Not `NonCancellable` — the result only
 * navigates, and a popped host has nowhere to go (the `ProfileViewModel` posture).
 *
 * [chatFlow] is null when no `ChatFlow` is bound (hosts resolve it fail-safe); every [actionFor] is then null,
 * so no card renders the affordance.
 */
class TimelineChatController(
    private val chatFlow: ChatFlow?,
    private val scope: CoroutineScope,
) {
    private val _openChat = MutableStateFlow<PostChatTarget?>(null)

    /** Non-null once a send action resolved a conversation; the host pushes the thread then calls [onChatOpened]. */
    val openChat: StateFlow<PostChatTarget?> = _openChat.asStateFlow()

    private val _chatMessage = MutableStateFlow<TimelineChatMessage?>(null)

    /** Non-null while the one-shot failure message should be shown. */
    val chatMessage: StateFlow<TimelineChatMessage?> = _chatMessage.asStateFlow()

    private var inFlight = false

    /** The card's send action for a post by [authorUserId] carrying [embed], or null when no `ChatFlow` is
     *  bound. [authorUserId] is only the create-or-return recipient — never rendered or logged. Authorship
     *  gating stays in the host VM. */
    fun actionFor(
        authorUserId: String,
        embed: PendingPostEmbed,
        authorIsPremium: Boolean = false,
    ): (() -> Unit)? {
        val chat = chatFlow ?: return null
        return { open(chat, authorUserId, embed, authorIsPremium) }
    }

    private fun open(
        chat: ChatFlow,
        authorUserId: String,
        embed: PendingPostEmbed,
        authorIsPremium: Boolean,
    ) {
        if (inFlight) return
        inFlight = true
        scope.launch {
            try {
                val outcome = chat.createOrReturn(authorUserId)
                if (outcome is CreateConversationOutcome.Ready) {
                    _openChat.value = PostChatTarget(outcome.conversationId, embed, authorIsPremium)
                } else {
                    _chatMessage.value = timelineChatMessage(outcome)
                }
            } finally {
                inFlight = false
            }
        }
    }

    /** Clears [openChat] after the host has navigated (no re-push on recomposition). */
    fun onChatOpened() {
        _openChat.value = null
    }

    /** Clears [chatMessage] after the host has shown it. */
    fun onMessageShown() {
        _chatMessage.value = null
    }
}
