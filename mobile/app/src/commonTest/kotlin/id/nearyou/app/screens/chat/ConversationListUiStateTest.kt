package id.nearyou.app.screens.chat

import id.nearyou.app.chat.ConversationDto
import id.nearyou.app.chat.ConversationListItemDto
import id.nearyou.app.chat.ConversationListOutcome
import id.nearyou.app.chat.LastMessageDto
import id.nearyou.app.chat.PartnerProfileDto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun item(
    id: String,
    lastMessage: LastMessageDto? = null,
    unread: Int = 0,
) = ConversationListItemDto(
    conversation = ConversationDto(id = id, createdAt = "2026-06-01T10:00:00Z", lastMessageAt = "2026-06-02T11:00:00Z"),
    partner = PartnerProfileDto(id = "partner-uuid-$id", username = "u$id", displayName = "D$id", isPremium = false),
    unreadCount = unread,
    lastMessage = lastMessage,
)

private fun last(
    content: String?,
    isOwn: Boolean = false,
    isRedacted: Boolean = false,
) = LastMessageDto(content = content, createdAt = "2026-06-02T10:59:00Z", isOwn = isOwn, isRedacted = isRedacted)

private fun rowOf(item: ConversationListItemDto): ConversationRow {
    val state = conversationListUiState(ConversationListOutcome.Loaded(listOf(item), null), isInitialLoad = false)
    return (state as ConversationListUiState.Content).rows.single()
}

/** Pure projection coverage (tasks 7.1 / 12.1) — deterministic outcome→state; rows carry NO partner UUID. */
class ConversationListUiStateTest {
    @Test
    fun `initial load is Loading regardless of outcome`() {
        assertEquals(
            ConversationListUiState.Loading,
            conversationListUiState(ConversationListOutcome.Loaded(listOf(item("c1")), null), isInitialLoad = true),
        )
    }

    @Test
    fun `loaded non-empty projects to content and strips the partner UUID`() {
        val state = conversationListUiState(ConversationListOutcome.Loaded(listOf(item("c1")), "tok"), isInitialLoad = false)
        assertTrue(state is ConversationListUiState.Content)
        val row = state.rows.single()
        assertEquals("c1", row.conversationId)
        assertEquals("uc1", row.partnerUsername)
        assertEquals("Dc1", row.partnerDisplayName)
        // ConversationRow exposes NO partner UUID field — PII cannot leak (structural).
    }

    @Test
    fun `loaded empty projects to empty`() {
        assertEquals(
            ConversationListUiState.Empty,
            conversationListUiState(ConversationListOutcome.Loaded(emptyList(), null), isInitialLoad = false),
        )
    }

    @Test
    fun `network and generic errors project to Error`() {
        assertEquals(ConversationListUiState.Error, conversationListUiState(ConversationListOutcome.NetworkError, false))
        assertEquals(ConversationListUiState.Error, conversationListUiState(ConversationListOutcome.Error, false))
    }

    @Test
    fun `session expired projects to redirect`() {
        assertEquals(
            ConversationListUiState.SessionRedirect,
            conversationListUiState(ConversationListOutcome.SessionExpired, false),
        )
    }

    @Test
    fun `a conversation without a visible message has no preview and no time`() {
        // conversation.last_message_at is set: a message this viewer cannot see moved it.
        val row = rowOf(item("c1", lastMessage = null))
        assertNull(row.preview)
        assertNull(row.lastMessageAtIso)
    }

    @Test
    fun `the time belongs to the preview message`() {
        assertEquals("2026-06-02T10:59:00Z", rowOf(item("c1", lastMessage = last("Halo"))).lastMessageAtIso)
    }

    @Test
    fun `each kind of message has its own preview`() {
        val cases =
            listOf(
                last("Nanti aku kabari") to ConversationPreview.Text("Nanti aku kabari", isOwn = false),
                last("Oke", isOwn = true) to ConversationPreview.Text("Oke", isOwn = true),
                last(null) to ConversationPreview.SharedPost(isOwn = false),
                last(null, isOwn = true) to ConversationPreview.SharedPost(isOwn = true),
                last(null, isRedacted = true) to ConversationPreview.Redacted,
                last(null, isOwn = true, isRedacted = true) to ConversationPreview.Redacted,
            )
        for ((message, expected) in cases) assertEquals(expected, rowOf(item("c1", lastMessage = message)).preview)
    }

    @Test
    fun `a line break does not cut the preview`() {
        val row = rowOf(item("c1", lastMessage = last("Halo\n\nApa  kabar?\t")))
        assertEquals(ConversationPreview.Text("Halo Apa kabar?", isOwn = false), row.preview)
    }

    @Test
    fun `an empty search result is NoMatches and an empty list is Empty`() {
        val nothing = ConversationListOutcome.Loaded(emptyList(), null)
        assertEquals(ConversationListUiState.NoMatches("zzz"), conversationListUiState(nothing, isInitialLoad = false, query = "zzz"))
        assertEquals(ConversationListUiState.Empty, conversationListUiState(nothing, isInitialLoad = false, query = null))
    }

    @Test
    fun `the projected row carries the unread count and still no partner UUID`() {
        val state = conversationListUiState(ConversationListOutcome.Loaded(listOf(item("c1", unread = 7)), null), false)
        assertTrue(state is ConversationListUiState.Content)
        val row = state.rows.single()
        assertEquals(7, row.unreadCount)
        // The data class prints every property it has: the partner UUID is not one of them.
        assertFalse(row.toString().contains("partner-uuid"), "row = $row")
    }
}
