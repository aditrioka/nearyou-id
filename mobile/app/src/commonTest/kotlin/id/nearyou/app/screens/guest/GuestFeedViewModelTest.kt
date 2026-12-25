package id.nearyou.app.screens.guest

import id.nearyou.app.data.guest.FakeGuestFeedFlow
import id.nearyou.app.data.guest.GuestFeedOutcome
import id.nearyou.app.data.guest.fakeGuestPost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `mobile-guest-browse` § "Guest feed states": the projection and the load rules. */
@OptIn(ExperimentalCoroutinesApi::class)
class GuestFeedViewModelTest {
    @BeforeTest
    fun setMainDispatcher() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun resetMainDispatcher() = Dispatchers.resetMain()

    @Test
    fun eachOutcomeMapsToOneState() {
        val content = assertIs<GuestFeedUiState.Content>(guestFeedUiState(GuestFeedOutcome.Loaded(listOf(fakeGuestPost()))))
        val card = content.posts.single()
        assertEquals("Halo dari Global", card.content)
        assertEquals(2, card.replyCount)
        assertEquals(12, card.likeCount)
        assertNull(card.distanceM)
        assertFalse(card.likedByViewer)

        assertEquals(GuestFeedUiState.Empty, guestFeedUiState(GuestFeedOutcome.Loaded(emptyList())))
        assertEquals(GuestFeedUiState.LimitReached, guestFeedUiState(GuestFeedOutcome.LimitReached))
        assertEquals(GuestFeedUiState.NetworkLimited, guestFeedUiState(GuestFeedOutcome.NetworkLimited))
        assertEquals(GuestFeedUiState.Error, guestFeedUiState(GuestFeedOutcome.Error))
    }

    @Test
    fun loadsOnceOnCreation_andIgnoresGesturesUntilItEnds() {
        val gate = CompletableDeferred<Unit>()
        val flow = FakeGuestFeedFlow(gate = gate)
        val viewModel = GuestFeedViewModel(flow)
        assertEquals(GuestFeedUiState.Loading, viewModel.uiState.value)

        viewModel.reload()
        assertEquals(1, flow.loadCount)
        assertFalse(viewModel.isRefreshing.value, "the first load shows the skeleton only")

        gate.complete(Unit)
        assertIs<GuestFeedUiState.Content>(viewModel.uiState.value)
    }

    @Test
    fun refreshKeepsContentUntilTheResult_andASecondGestureIsIgnored() {
        val flow = FakeGuestFeedFlow()
        val viewModel = GuestFeedViewModel(flow)
        val firstPage = viewModel.uiState.value
        val gate = CompletableDeferred<Unit>()
        flow.gate = gate
        flow.outcome = GuestFeedOutcome.Loaded(listOf(fakeGuestPost(id = "p2")))

        viewModel.reload()
        viewModel.reload()
        assertEquals(2, flow.loadCount, "one load for the first page and one for both gestures")
        assertTrue(viewModel.isRefreshing.value)
        assertEquals(firstPage, viewModel.uiState.value)

        gate.complete(Unit)
        assertFalse(viewModel.isRefreshing.value)
        assertEquals(listOf("p2"), assertIs<GuestFeedUiState.Content>(viewModel.uiState.value).posts.map { it.id })
    }

    @Test
    fun aCappedOrFailedRefreshReplacesTheList_andARetryRecovers() {
        val flow = FakeGuestFeedFlow()
        val viewModel = GuestFeedViewModel(flow)

        flow.outcome = GuestFeedOutcome.LimitReached
        viewModel.reload()
        assertEquals(GuestFeedUiState.LimitReached, viewModel.uiState.value)

        flow.outcome = GuestFeedOutcome.Error
        viewModel.reload()
        assertEquals(GuestFeedUiState.Error, viewModel.uiState.value)

        flow.outcome = GuestFeedOutcome.Loaded(listOf(fakeGuestPost()))
        viewModel.reload()
        assertIs<GuestFeedUiState.Content>(viewModel.uiState.value)
    }
}
