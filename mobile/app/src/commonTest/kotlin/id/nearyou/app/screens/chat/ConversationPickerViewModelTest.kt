package id.nearyou.app.screens.chat

import androidx.lifecycle.ViewModelStore
import id.nearyou.app.chat.ChatMessageDto
import id.nearyou.app.chat.ConversationDto
import id.nearyou.app.chat.ConversationListItemDto
import id.nearyou.app.chat.ConversationListOutcome
import id.nearyou.app.chat.FakeChatFlow
import id.nearyou.app.chat.FakeConversationsFlow
import id.nearyou.app.chat.PartnerProfileDto
import id.nearyou.app.chat.SendOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `ConversationPickerViewModel` tests (task 8.1): a recipient pick sends the embed (carrying
 * `embedded_post_id = postId` to the picked conversation) and yields a [ChatShareResult.Navigate]; a
 * `403` on the send yields [ChatShareResult.Blocked] with NO navigation.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ConversationPickerViewModelTest {
    private val postId = "99999999-9999-9999-9999-999999999999"

    private fun row(isPremium: Boolean = false) =
        ConversationListItemDto(
            conversation = ConversationDto(id = "conv-1", createdAt = "2026-06-01T09:00:00Z", lastMessageAt = null),
            partner = PartnerProfileDto(id = "ignored", username = "raka", displayName = "Raka", isPremium = isPremium),
        )

    // Constructs the VM AND activates its `stateIn(WhileSubscribed)` uiState by collecting it in the
    // background — without an active collector, uiState.value stays Loading (the audit #409 pattern).
    private fun TestScope.vm(
        conversationsFlow: FakeConversationsFlow,
        chatFlow: FakeChatFlow,
    ): ConversationPickerViewModel {
        val viewModel = ConversationPickerViewModel(postId = postId, conversationsFlow = conversationsFlow, chatFlow = chatFlow)
        backgroundScope.launch { viewModel.uiState.collect {} }
        return viewModel
    }

    // Cancels the VM's viewModelScope (the WhileSubscribed share) within the test body while Main is
    // still the test dispatcher, so the share is dead before runTest's end-of-test drain (else its
    // stop is scheduled onto a reset Main → DispatchException — the ChatThreadViewModelTest pattern).
    private fun ConversationPickerViewModel.tearDown() {
        ViewModelStore().apply {
            put("vm", this@tearDown)
            clear()
        }
    }

    private fun test(block: suspend TestScope.() -> Unit) =
        runTest {
            Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
            try {
                block()
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun listsConversationsOnLoad() =
        test {
            val convs = FakeConversationsFlow(outcome = ConversationListOutcome.Loaded(listOf(row()), null))
            val viewModel = vm(convs, FakeChatFlow())
            advanceUntilIdle()
            val state = viewModel.uiState.value
            assertTrue(state is ConversationListUiState.Content)
            assertEquals(listOf("conv-1"), state.rows.map { it.conversationId })
            viewModel.tearDown()
        }

    @Test
    fun pickSendsEmbedAndNavigates() =
        test {
            val convs = FakeConversationsFlow(outcome = ConversationListOutcome.Loaded(listOf(row(isPremium = true)), null))
            val chat =
                FakeChatFlow(
                    sendOutcome =
                        SendOutcome.Sent(
                            ChatMessageDto(id = "m1", conversationId = "conv-1", senderId = "viewer", createdAt = "2026-06-01T12:00:00Z"),
                        ),
                )
            val viewModel = vm(convs, chat)
            advanceUntilIdle()
            val picked = (viewModel.uiState.value as ConversationListUiState.Content).rows.single()

            viewModel.shareTo(picked)
            advanceUntilIdle()

            // The send carried the embed to the picked conversation — content null, embedded_post_id = postId.
            assertEquals(listOf("conv-1"), chat.sentConversationIds)
            assertEquals(listOf<String?>(null), chat.sentContents)
            assertEquals(listOf<String?>(postId), chat.sentEmbeddedPostIds)
            // Result is Navigate to that conversation, carrying the PII-free partner display fields.
            val result = viewModel.shareResult.value
            assertTrue(result is ChatShareResult.Navigate)
            assertEquals("conv-1", result.conversationId)
            assertEquals("Raka", result.partnerDisplayName)
            assertEquals(true, result.partnerIsPremium, "the Premium flag rides to the thread header badge")
            viewModel.tearDown()
        }

    @Test
    fun blockedSendMapsToBlockedResultNoNavigation() =
        test {
            val convs = FakeConversationsFlow(outcome = ConversationListOutcome.Loaded(listOf(row()), null))
            val chat = FakeChatFlow(sendOutcome = SendOutcome.Blocked)
            val viewModel = vm(convs, chat)
            advanceUntilIdle()
            val picked = (viewModel.uiState.value as ConversationListUiState.Content).rows.single()

            viewModel.shareTo(picked)
            advanceUntilIdle()

            assertEquals(ChatShareResult.Blocked, viewModel.shareResult.value)
            viewModel.tearDown()
        }

    // cap-upsell-parity: a share is a chat send — the 50/day cap's 429 maps to its own RateLimited result
    // (the screen shows the cap dialog), NOT the generic Failed snackbar, and never navigates.
    @Test
    fun rateLimitedSendMapsToRateLimitedResultNotFailed() =
        test {
            val convs = FakeConversationsFlow(outcome = ConversationListOutcome.Loaded(listOf(row()), null))
            val chat = FakeChatFlow(sendOutcome = SendOutcome.RateLimited(retryAfterSeconds = 3_600))
            val viewModel = vm(convs, chat)
            advanceUntilIdle()
            val picked = (viewModel.uiState.value as ConversationListUiState.Content).rows.single()

            viewModel.shareTo(picked)
            advanceUntilIdle()

            assertEquals(ChatShareResult.RateLimited(retryAfterSeconds = 3_600), viewModel.shareResult.value)
            viewModel.clearShareResult()
            assertNull(viewModel.shareResult.value)
            viewModel.tearDown()
        }

    @Test
    fun failedSendMapsToFailedResult() =
        test {
            val convs = FakeConversationsFlow(outcome = ConversationListOutcome.Loaded(listOf(row()), null))
            val chat = FakeChatFlow(sendOutcome = SendOutcome.NetworkError)
            val viewModel = vm(convs, chat)
            advanceUntilIdle()
            val picked = (viewModel.uiState.value as ConversationListUiState.Content).rows.single()

            viewModel.shareTo(picked)
            advanceUntilIdle()

            assertEquals(ChatShareResult.Failed, viewModel.shareResult.value)

            val gate = CompletableDeferred<Unit>()
            chat.sendGate = gate
            viewModel.shareTo(picked)
            assertNull(viewModel.shareResult.value, "a new share starts without the last one's result")
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(ChatShareResult.Failed, viewModel.shareResult.value)
            viewModel.clearShareResult()
            assertNull(viewModel.shareResult.value)
            viewModel.tearDown()
        }

    // mobile-chat-embedded-posts: a conversation past the first page can be picked too.
    @Test
    fun furtherPageIsAppendedAndCanBePicked() =
        test {
            val second = row().copy(conversation = ConversationDto(id = "conv-2", createdAt = "2026-06-01T08:00:00Z"))
            val convs = FakeConversationsFlow()
            convs.responder = { _, cursor ->
                if (cursor == null) {
                    ConversationListOutcome.Loaded(listOf(row()), "c2")
                } else {
                    ConversationListOutcome.Loaded(listOf(second), null)
                }
            }
            val chat = FakeChatFlow()
            val viewModel = vm(convs, chat)
            advanceUntilIdle()
            viewModel.onLoadMore()
            advanceUntilIdle()
            val rows = (viewModel.uiState.value as ConversationListUiState.Content).rows
            assertEquals(listOf("conv-1", "conv-2"), rows.map { it.conversationId })
            viewModel.shareTo(rows.last())
            advanceUntilIdle()
            assertEquals(listOf("conv-2"), chat.sentConversationIds)
            viewModel.tearDown()
        }

    @Test
    fun failedFurtherPageKeepsTheRowsAndCanBeRetried() =
        test {
            val convs = FakeConversationsFlow()
            convs.responder = { _, cursor ->
                if (cursor == null) ConversationListOutcome.Loaded(listOf(row()), "c2") else ConversationListOutcome.NetworkError
            }
            val viewModel = vm(convs, FakeChatFlow())
            advanceUntilIdle()
            viewModel.onLoadMore()
            advanceUntilIdle()
            assertEquals(true, viewModel.loadMoreError.value)
            assertEquals(1, (viewModel.uiState.value as ConversationListUiState.Content).rows.size)
            viewModel.onRetryLoadMore()
            advanceUntilIdle()
            assertEquals(listOf<Pair<String?, String?>>(null to null, null to "c2", null to "c2"), convs.calls)
            viewModel.tearDown()
        }

    @Test
    fun secondRetryDuringAReadIsAbsorbed() =
        test {
            val convs = FakeConversationsFlow(outcome = ConversationListOutcome.NetworkError)
            val viewModel = vm(convs, FakeChatFlow())
            advanceUntilIdle()
            val gate = CompletableDeferred<Unit>()
            convs.loadGate = gate
            viewModel.reload()
            viewModel.reload()
            assertEquals(2, convs.loadInvocationCount)
            gate.complete(Unit)
            viewModel.reload()
            assertEquals(3, convs.loadInvocationCount, "a retry after the answer reads again")
            viewModel.tearDown()
        }
}
