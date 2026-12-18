package id.nearyou.app.screens.chat

import id.nearyou.app.chat.ConversationListItemDto
import id.nearyou.app.chat.ConversationListOutcome
import id.nearyou.app.chat.LastMessageDto

/**
 * The display-only projection of one conversation row — the PII-stripped model the list renders. It
 * carries ONLY what a row shows plus the [conversationId] needed for navigation (a conversation
 * identifier, NOT user PII — design D3). There is deliberately NO `partner.id` (the partner's user
 * UUID): the rendered state STRUCTURALLY cannot leak it. [partnerDisplayName] is the COALESCE-masked
 * value when the partner is shadow-banned/deleted (`"Akun Dihapus"`). [preview] is the newest message the
 * viewer may see and [lastMessageAtIso] its time; both are null when there is none. [unreadCount] is the
 * caller's server-capped unread count (`chat-unread-badge`; 0 = read, no badge).
 */
data class ConversationRow(
    val conversationId: String,
    val partnerUsername: String,
    val partnerDisplayName: String,
    val partnerIsPremium: Boolean,
    val lastMessageAtIso: String?,
    val unreadCount: Int,
    val preview: ConversationPreview? = null,
)

/** A row's second line (`mobile-chat` § "Conversation rows render a last-message preview"). */
sealed interface ConversationPreview {
    /** The message text on one line. */
    data class Text(
        val text: String,
        val isOwn: Boolean,
    ) : ConversationPreview

    /** A post shared without text. */
    data class SharedPost(val isOwn: Boolean) : ConversationPreview

    /** Removed by a moderator: the neutral placeholder, whoever sent it. */
    data object Redacted : ConversationPreview
}

private val WHITESPACE_RUN = Regex("\\s+")

private fun LastMessageDto.toPreview(): ConversationPreview =
    when {
        isRedacted -> ConversationPreview.Redacted
        content == null -> ConversationPreview.SharedPost(isOwn)
        // A line break would end the one-line preview early.
        else -> ConversationPreview.Text(content.trim().replace(WHITESPACE_RUN, " "), isOwn)
    }

/** The handle of the backend's COALESCE mask for a shadow-banned / deleted partner (`chat-conversations`). It
 *  is a reserved username (seeded by V3), so no real user holds it. */
internal const val MASKED_PARTNER_USERNAME: String = "akun_dihapus"

/**
 * True when a partner identity is the deleted / shadow-banned mask: the backend placeholder
 * (`username = "akun_dihapus"`, `displayName = "Akun Dihapus"`), or a blank display name (a route restored
 * from an older back stack, or a failed push-tap partner lookup). A masked partner renders the
 * `chat_account_deleted` label with no handle and no Premium badge, on the list row and the thread header.
 */
internal fun isMaskedPartner(
    username: String,
    displayName: String,
): Boolean = username == MASKED_PARTNER_USERNAME || displayName.isBlank()

private fun ConversationListItemDto.toRow(): ConversationRow =
    ConversationRow(
        conversationId = conversation.id,
        partnerUsername = partner.username,
        partnerDisplayName = partner.displayName,
        partnerIsPremium = partner.isPremium,
        // The preview message's own time, not `conversation.last_message_at`: that one also moves for a message
        // this viewer cannot see.
        lastMessageAtIso = lastMessage?.createdAt,
        unreadCount = unreadCount,
        preview = lastMessage?.toPreview(),
    )

/**
 * Pure, Compose-free projection of the conversation-list UI state, mirroring `GlobalTimelineUiState`.
 * The states are deterministic functions of the [ConversationListOutcome] + the [isInitialLoad]
 * flag + the active search (no wall-clock / platform dependency), and carry NO PII — [Content] rows are [ConversationRow]
 * (partner UUID already dropped).
 */
sealed interface ConversationListUiState {
    /** Initial load (no content yet) → skeleton + loading copy. NOT used during a refresh of loaded content. */
    data object Loading : ConversationListUiState

    /** `Loaded`, non-empty → the conversation row list. */
    data class Content(val rows: List<ConversationRow>) : ConversationListUiState

    /** `Loaded`, empty → the "no conversations yet" empty state. */
    data object Empty : ConversationListUiState

    /** `Loaded`, empty, for an active search → "no conversation with [query]". */
    data class NoMatches(val query: String) : ConversationListUiState

    /** `NetworkError` or retryable `Error` → network copy + a retry control. */
    data object Error : ConversationListUiState

    /** `SessionExpired` (terminal 401) → a neutral redirect placeholder (NO retry). */
    data object SessionRedirect : ConversationListUiState
}

/**
 * Maps the current [outcome] (null = not yet loaded) + [isInitialLoad] to the screen state. Exhaustive
 * over [ConversationListOutcome] — no generic fallthrough. The [isInitialLoad] flag distinguishes the
 * initial skeleton from a refresh: during a refresh of loaded content [isInitialLoad] is false and the
 * retained `Loaded` outcome projects to [Content]/[Empty] (the list stays mounted); the refresh
 * indicator is conveyed separately via the `PullToRefreshBox` `isRefreshing` value. [query] is the search
 * [outcome] belongs to (null = the plain list).
 */
fun conversationListUiState(
    outcome: ConversationListOutcome?,
    isInitialLoad: Boolean,
    query: String? = null,
): ConversationListUiState {
    if (isInitialLoad) return ConversationListUiState.Loading
    return when (outcome) {
        null -> ConversationListUiState.Loading
        is ConversationListOutcome.Loaded -> {
            val rows = outcome.conversations.map { it.toRow() }
            when {
                rows.isNotEmpty() -> ConversationListUiState.Content(rows)
                query != null -> ConversationListUiState.NoMatches(query)
                else -> ConversationListUiState.Empty
            }
        }
        ConversationListOutcome.NetworkError, ConversationListOutcome.Error -> ConversationListUiState.Error
        ConversationListOutcome.SessionExpired -> ConversationListUiState.SessionRedirect
    }
}
