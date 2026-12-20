package id.nearyou.app.screens.chat

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import id.nearyou.app.chat.ChatFlow
import id.nearyou.app.chat.ConversationDto
import id.nearyou.app.chat.ConversationListItemDto
import id.nearyou.app.chat.ConversationListOutcome
import id.nearyou.app.chat.ConversationsFlow
import id.nearyou.app.chat.CreateConversationOutcome
import id.nearyou.app.chat.FakeChatFlow
import id.nearyou.app.chat.FakeConversationsFlow
import id.nearyou.app.chat.LastMessageDto
import id.nearyou.app.chat.PartnerProfileDto
import id.nearyou.app.followlist.FakeFollowListFlow
import id.nearyou.app.followlist.FollowListFlow
import id.nearyou.app.screens.startFlowTestKoin
import id.nearyou.app.screens.stopFlowTestKoin
import id.nearyou.app.theme.NearYouTheme
import id.nearyou.app.ui.components.SEARCH_FIELD_TAG
import org.koin.compose.KoinContext
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * iOS counterpart to the Robolectric `ConversationListScreenTest` and `NewMessageScreenTest`: the last-message line,
 * the person search and the "Pesan baru" pick, run natively on the simulator. K/N-legal fn names.
 */
@Suppress("DEPRECATION")
@OptIn(ExperimentalTestApi::class)
class ConversationListFlowIosTest {
    private fun item(
        id: String,
        name: String,
        message: String,
    ) = ConversationListItemDto(
        conversation = ConversationDto(id = id, createdAt = "2026-06-01T10:00:00Z", lastMessageAt = "2026-06-02T11:00:00Z"),
        partner = PartnerProfileDto(id = "ignored-$id", username = "user_$id", displayName = name, isPremium = false),
        lastMessage = LastMessageDto(content = message, createdAt = "2026-06-02T11:00:00Z", isOwn = true, isRedacted = false),
    )

    @AfterTest
    fun tearDown() = stopFlowTestKoin()

    @Test
    fun previewRendersAndTheSearchFiltersTheList() {
        val dewi = item("c1", "Dewi Lestari", "Oke")
        val rina = item("c2", "Rina Kusuma", "Sampai nanti")
        val conversations = FakeConversationsFlow()
        conversations.responder = { query, _ ->
            ConversationListOutcome.Loaded(if (query == null) listOf(dewi, rina) else listOf(rina), null)
        }
        startFlowTestKoin(module { single<ConversationsFlow> { conversations } })
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConversationListScreen(onBack = {}, onOpenThread = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().size == 2 }
            onNodeWithText("Kamu: Oke", useUnmergedTree = true).assertExists()
            onNodeWithTag(SEARCH_FIELD_TAG).performTextInput("rina")
            onNodeWithTag(SEARCH_FIELD_TAG).performImeAction()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().size == 1 }
            onNodeWithText("Kamu: Sampai nanti", useUnmergedTree = true).assertExists()
            assertEquals("rina" to null, conversations.calls.last())
        }
    }

    @Test
    fun pickingAFollowedPersonOpensTheThread() {
        val people = FakeFollowListFlow().apply { responder = { _, _ -> FakeFollowListFlow.page(listOf("u1"), null) } }
        startFlowTestKoin(
            module {
                single<FollowListFlow> { people }
                single<ChatFlow> { FakeChatFlow(createOutcome = CreateConversationOutcome.Ready("conv-1")) }
            },
        )
        var opened: NewMessageTarget? = null
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NewMessageScreen(onBack = {}, onOpenThread = { opened = it }) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEW_MESSAGE_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(NEW_MESSAGE_ROW_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { opened != null }
            assertEquals(NewMessageTarget("conv-1", "user_u1", "User u1", partnerIsPremium = false), opened)
        }
    }
}
