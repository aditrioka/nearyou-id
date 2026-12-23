package id.nearyou.app.ui.timeline

import id.nearyou.app.chat.CreateConversationOutcome
import id.nearyou.app.chat.FakeChatFlow
import id.nearyou.app.chat.PendingPostEmbed
import id.nearyou.app.infra.supabaserealtime.EmbeddedPostSnapshot
import id.nearyou.app.screens.routing.toRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Unit coverage of [TimelineChatController] — the ONE shared post-card "kirim pesan" flow every card host delegates to
 * (`mobile-post-card-send-message` design D3): `Ready` → the [PostChatTarget] one-shot carrying the pending embed, the
 * non-`Ready` outcome table, the in-flight double-tap guard, the fail-safe null `ChatFlow`, and both one-shot clears.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TimelineChatControllerTest {
    private val embed =
        PendingPostEmbed(
            postId = "post-1",
            snapshot =
                EmbeddedPostSnapshot(
                    authorUsername = "raka.jkt",
                    authorDisplayName = "Raka",
                    content = "Kopi enak di Blok M",
                    cityName = "Jakarta Selatan",
                    createdAt = "2026-06-01T10:00:00Z",
                ),
        )

    @Test
    fun readyOpensTheConversationWithThePendingEmbedForTheAuthor() =
        runTest {
            val chat = FakeChatFlow(createOutcome = CreateConversationOutcome.Ready("conv-9"))
            val controller = TimelineChatController(chat, this)

            assertNotNull(controller.actionFor("author-1", embed, authorIsPremium = false)).invoke()
            advanceUntilIdle()

            assertEquals(listOf("author-1"), chat.createdRecipientIds, "create-or-return targets the post author")
            assertEquals(PostChatTarget("conv-9", embed, authorIsPremium = false), controller.openChat.value)
            assertNull(controller.chatMessage.value, "Ready shows no message")
        }

    // content-author-premium-badge: the author is the chat partner, so the thread header starts with their badge.
    @Test
    fun theThreadOpensWithTheAuthorsPremiumFlag() =
        runTest {
            for (premium in listOf(true, false)) {
                val controller = TimelineChatController(FakeChatFlow(createOutcome = CreateConversationOutcome.Ready("conv-9")), this)
                assertNotNull(controller.actionFor("author-1", embed, authorIsPremium = premium)).invoke()
                advanceUntilIdle()
                assertEquals(premium, assertNotNull(controller.openChat.value).toRoute().partnerIsPremium)
            }
        }

    @Test
    fun everyNonReadyOutcomeMapsToItsMessageAndOpensNothing() =
        runTest {
            val table =
                listOf(
                    CreateConversationOutcome.Blocked to TimelineChatMessage.BLOCKED,
                    CreateConversationOutcome.RecipientNotFound to TimelineChatMessage.UNAVAILABLE,
                    CreateConversationOutcome.SelfConversation to TimelineChatMessage.FAILED,
                    CreateConversationOutcome.NetworkError to TimelineChatMessage.FAILED,
                    CreateConversationOutcome.Error to TimelineChatMessage.FAILED,
                    CreateConversationOutcome.SessionExpired to TimelineChatMessage.FAILED,
                )
            for ((outcome, expected) in table) {
                val controller = TimelineChatController(FakeChatFlow(createOutcome = outcome), this)
                assertNotNull(controller.actionFor("author-1", embed, authorIsPremium = false)).invoke()
                advanceUntilIdle()
                assertEquals(expected, controller.chatMessage.value, "$outcome")
                assertNull(controller.openChat.value, "$outcome opens no thread")
            }
            assertNull(timelineChatMessage(CreateConversationOutcome.Ready("c")), "Ready maps to no message")
        }

    @Test
    fun aSecondTapOnAnyCardWhileTheCallIsInFlightIsIgnored() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val chat = FakeChatFlow(createGate = gate)
            val controller = TimelineChatController(chat, this)
            val action = assertNotNull(controller.actionFor("author-1", embed, authorIsPremium = false))

            action()
            advanceUntilIdle()
            action()
            assertNotNull(controller.actionFor("author-2", embed, authorIsPremium = false)).invoke()
            advanceUntilIdle()
            assertEquals(listOf("author-1"), chat.createdRecipientIds, "a tap on the same or another card is dropped")

            gate.complete(Unit)
            advanceUntilIdle()
            assertNotNull(controller.openChat.value)

            // The guard resets once the call finishes: a later tap runs again.
            controller.onChatOpened()
            action()
            advanceUntilIdle()
            assertEquals(2, chat.createdRecipientIds.size)
        }

    @Test
    fun noBoundChatFlowYieldsNoAction() =
        runTest {
            assertNull(TimelineChatController(null, this).actionFor("author-1", embed, authorIsPremium = false))
        }

    @Test
    fun theOneShotsClearOnceConsumed() =
        runTest {
            val chat = FakeChatFlow()
            val controller = TimelineChatController(chat, this)
            val action = assertNotNull(controller.actionFor("author-1", embed, authorIsPremium = false))

            action()
            advanceUntilIdle()
            controller.onChatOpened()
            assertNull(controller.openChat.value, "a pushed thread is not re-pushed")

            chat.createOutcome = CreateConversationOutcome.Blocked
            action()
            advanceUntilIdle()
            controller.onMessageShown()
            assertNull(controller.chatMessage.value, "a shown message does not re-fire")
        }
}
