package id.nearyou.app.screens.chat

import id.nearyou.app.chat.CreateConversationOutcome
import id.nearyou.app.chat.FakeChatFlow
import id.nearyou.app.followlist.FakeFollowListFlow
import id.nearyou.app.followlist.FollowListOutcome
import id.nearyou.app.followlist.FollowListTab
import id.nearyou.app.screens.username.FakeSelfUserIdProvider
import id.nearyou.app.ui.timeline.TimelineChatMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Unit coverage of [NewMessageViewModel] (`mobile-chat` § "A new-message button starts a conversation with a followed
 * person"): the followed people with their states and paging, and the create-or-return outcome of a pick.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NewMessageViewModelTest {
    @BeforeTest
    fun setMainDispatcher() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun resetMainDispatcher() {
        Dispatchers.resetMain()
    }

    private val people = FakeFollowListFlow()
    private val chat = FakeChatFlow()

    private fun vm(selfId: String? = "self-id"): NewMessageViewModel =
        NewMessageViewModel(FakeSelfUserIdProvider(selfId), people, chat).also { vm ->
            CoroutineScope(Dispatchers.Main).launch { vm.uiState.collect {} }
        }

    private fun NewMessageViewModel.ids(): List<String> = (uiState.value as NewMessageUiState.Content).people.map { it.userId }

    @Test
    fun `the people the caller follows are listed and paged`() {
        people.responder = { _, cursor ->
            if (cursor == null) FakeFollowListFlow.page(listOf("u1", "u2"), "c2") else FakeFollowListFlow.page(listOf("u2", "u3"), null)
        }
        val vm = vm()
        assertEquals(listOf("u1", "u2"), vm.ids())
        vm.onLoadMore()
        assertEquals(listOf("u1", "u2", "u3"), vm.ids(), "a person who moved between pages appears once")
        vm.onLoadMore()
        assertEquals(
            listOf<Pair<FollowListTab, String?>>(FollowListTab.Following to null, FollowListTab.Following to "c2"),
            people.calls,
        )
    }

    @Test
    fun `a failed further page keeps the people and can be retried`() {
        var answer: FollowListOutcome = FollowListOutcome.NetworkError
        people.responder = { _, cursor -> if (cursor == null) FakeFollowListFlow.page(listOf("u1"), "c2") else answer }
        val vm = vm()
        vm.onLoadMore()
        assertEquals(true, vm.loadMoreError.value)
        assertEquals(listOf("u1"), vm.ids())
        answer = FakeFollowListFlow.page(listOf("u2"), null)
        vm.onRetryLoadMore()
        assertEquals(listOf("u1", "u2"), vm.ids())
    }

    @Test
    fun `following nobody is Empty`() {
        assertEquals(NewMessageUiState.Empty, vm().uiState.value)
    }

    @Test
    fun `a failed or not-found read is Error and a retry loads again`() {
        for (failure in listOf(FollowListOutcome.NetworkError, FollowListOutcome.NotFound)) {
            people.responder = { _, _ -> failure }
            val vm = vm()
            assertEquals(NewMessageUiState.Error, vm.uiState.value)
            people.responder = { _, _ -> FakeFollowListFlow.page(listOf("u1"), null) }
            vm.reload()
            assertEquals(listOf("u1"), vm.ids())
            assertEquals(false, vm.isRefreshing.value)
        }
    }

    @Test
    fun `a missing own id is Error and reads nothing`() {
        assertEquals(NewMessageUiState.Error, vm(selfId = null).uiState.value)
        assertEquals(0, people.calls.size)
    }

    @Test
    fun `a failed refresh keeps the loaded people`() {
        people.responder = { _, _ -> FakeFollowListFlow.page(listOf("u1"), null) }
        val vm = vm()
        people.responder = { _, _ -> FollowListOutcome.NetworkError }
        vm.reload()
        assertEquals(listOf("u1"), vm.ids())
        assertEquals(false, vm.isRefreshing.value)
    }

    @Test
    fun `a pick opens the thread with the person's display identity`() {
        people.responder = { _, _ -> FakeFollowListFlow.page(listOf("u1"), null) }
        chat.createOutcome = CreateConversationOutcome.Ready("conv-1")
        val vm = vm()
        vm.onPick(FakeFollowListFlow.user("u1", premium = true))
        assertEquals(listOf("u1"), chat.createdRecipientIds)
        assertEquals(NewMessageTarget("conv-1", "user_u1", "User u1", partnerIsPremium = true), vm.openThread.value)
        vm.onThreadOpened()
        assertNull(vm.openThread.value)
    }

    @Test
    fun `a refused conversation shows the post card's copy and opens nothing`() {
        val vm = vm()
        val cases =
            mapOf(
                CreateConversationOutcome.Blocked to TimelineChatMessage.BLOCKED,
                CreateConversationOutcome.RecipientNotFound to TimelineChatMessage.UNAVAILABLE,
                CreateConversationOutcome.NetworkError to TimelineChatMessage.FAILED,
            )
        for ((outcome, message) in cases) {
            chat.createOutcome = outcome
            vm.onPick(FakeFollowListFlow.user("u1"))
            assertEquals(message, vm.message.value)
            assertNull(vm.openThread.value)
            vm.onMessageShown()
            assertNull(vm.message.value)
        }
    }

    @Test
    fun `a second tap while a pick is in flight or navigating is ignored`() {
        val gate = CompletableDeferred<Unit>()
        chat.createGate = gate
        val vm = vm()
        vm.onPick(FakeFollowListFlow.user("u1"))
        vm.onPick(FakeFollowListFlow.user("u2"))
        assertEquals(listOf("u1"), chat.createdRecipientIds)
        gate.complete(Unit)
        vm.onPick(FakeFollowListFlow.user("u2"))
        assertEquals(listOf("u1"), chat.createdRecipientIds, "the thread is about to open")
    }
}
