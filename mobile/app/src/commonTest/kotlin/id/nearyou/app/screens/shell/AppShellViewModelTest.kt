package id.nearyou.app.screens.shell

import id.nearyou.app.chat.FakeConversationsFlow
import id.nearyou.app.notifications.FakeNotificationsFlow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Unit coverage of [AppShellViewModel] — the shell-`NavEntry`-scoped holder for the Notifikasi unread-count
 * badge (2026-06-10 audit, finding 05-#9: the fetch moved off the composable into a retained VM). Pins: the
 * count is fetched exactly once on construction, [AppShellViewModel.refreshUnreadCount] re-fetches (the
 * leaving-Notifikasi refresh), a positive count shows the badge while zero / absent hides it; and the live
 * triggers of `mobile-notifications-live-unread-badge` — a push arrival re-reads (never the value current at
 * construction; a burst during an in-flight read conflates), `onResumed` skips its first call then re-reads.
 *
 * `viewModelScope` dispatches on `Dispatchers.Main`; an [UnconfinedTestDispatcher] is installed as Main so the
 * init/refresh coroutines run eagerly and synchronously against the (non-suspending) fake. [activateUiState]
 * activates the `WhileSubscribed(5000)` share so `uiState.value` reflects the projection (mirrors the feed
 * VM tests). Mirrors `NotificationsViewModelTest`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppShellViewModelTest {
    @BeforeTest
    fun setMainDispatcher() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun resetMainDispatcher() {
        Dispatchers.resetMain()
    }

    @Test
    fun pushArrival_reReadsTheCount_andProjectsIt() {
        val fake = FakeNotificationsFlow(unreadCountValue = 1)
        val arrivals = MutableStateFlow(0L)
        val viewModel = AppShellViewModel(fake, FakeConversationsFlow(), arrivals)
        viewModel.activateUiState()

        fake.unreadCountValue = 3
        arrivals.value = 1

        assertEquals(2, fake.unreadCountInvocationCount, "construction + the arrival")
        assertEquals(3L, viewModel.uiState.value.unreadCount, "the re-read server count is projected (never count + 1)")
        assertTrue(viewModel.uiState.value.showBadge)
    }

    @Test
    fun arrivalValueCurrentAtConstruction_isNotReRead() {
        val fake = FakeNotificationsFlow(unreadCountValue = 1)
        AppShellViewModel(fake, FakeConversationsFlow(), MutableStateFlow(5L)).activateUiState()

        assertEquals(1, fake.unreadCountInvocationCount, "only the construction read")
    }

    @Test
    fun burstDuringAnInFlightRead_costsAtMostOneTrailingRead() {
        val fake = FakeNotificationsFlow(unreadCountValue = 1)
        val arrivals = MutableStateFlow(0L)
        AppShellViewModel(fake, FakeConversationsFlow(), arrivals).activateUiState()
        assertEquals(1, fake.unreadCountInvocationCount)

        val gate = CompletableDeferred<Unit>()
        fake.unreadCountGate = gate
        arrivals.value = 1 // the arrival read starts and suspends in flight
        assertEquals(2, fake.unreadCountInvocationCount)
        repeat(10) { arrivals.value += 1 } // ten more while it is in flight
        assertEquals(2, fake.unreadCountInvocationCount, "no read starts while one is in flight")

        fake.unreadCountGate = null
        gate.complete(Unit)

        assertEquals(3, fake.unreadCountInvocationCount, "the burst conflates to exactly one trailing read")
    }

    // ---- The Pesan count (chat-bottom-nav-section, design D5) ----

    @Test
    fun chatCount_isReadAtConstructionOnAnArrivalAndOnTheSecondResume() {
        val chats = FakeConversationsFlow().apply { unreadCount = 1 }
        val arrivals = MutableStateFlow(0L)
        val viewModel = AppShellViewModel(FakeNotificationsFlow(unreadCountValue = 0), chats, arrivals)
        viewModel.activateUiState()

        chats.unreadCount = 4
        arrivals.value = 1
        viewModel.onResumed()
        viewModel.onResumed()

        assertEquals(3, chats.unreadCountCalls, "construction, the arrival and the second resume (the first is skipped)")
        assertEquals(4, viewModel.uiState.value.chatUnreadCount)
    }

    @Test
    fun chatBurstDuringAnInFlightRead_costsAtMostOneTrailingRead() {
        val chats = FakeConversationsFlow().apply { unreadCount = 1 }
        val arrivals = MutableStateFlow(0L)
        AppShellViewModel(FakeNotificationsFlow(unreadCountValue = 0), chats, arrivals).activateUiState()
        assertEquals(1, chats.unreadCountCalls)

        val gate = CompletableDeferred<Unit>()
        chats.unreadGate = gate
        arrivals.value = 1
        assertEquals(2, chats.unreadCountCalls)
        repeat(10) { arrivals.value += 1 }
        assertEquals(2, chats.unreadCountCalls, "no chat read starts while one is in flight")

        chats.unreadGate = null
        gate.complete(Unit)

        assertTrue(chats.unreadCountCalls <= 3, "the burst costs at most one trailing read, was ${chats.unreadCountCalls}")
    }

    @Test
    fun aFailingChatRead_leavesTheNotificationCountAndKeepsItsOwn() {
        val notifications = FakeNotificationsFlow(unreadCountValue = 2)
        val chats = FakeConversationsFlow().apply { unreadCount = 3 }
        val viewModel = AppShellViewModel(notifications, chats)
        viewModel.activateUiState()
        viewModel.onResumed() // the first resume is skipped

        chats.unreadCount = null
        notifications.unreadCountValue = 5
        viewModel.onResumed()

        assertEquals(5L, viewModel.uiState.value.unreadCount)
        assertEquals(3, viewModel.uiState.value.chatUnreadCount, "a failed chat read keeps the current count")
    }

    @Test
    fun aStalledNotificationRead_doesNotHoldTheChatRead() {
        val notifications = FakeNotificationsFlow(unreadCountValue = 1)
        val chats = FakeConversationsFlow().apply { unreadCount = 1 }
        val arrivals = MutableStateFlow(0L)
        val viewModel = AppShellViewModel(notifications, chats, arrivals)
        viewModel.activateUiState()

        notifications.unreadCountGate = CompletableDeferred()
        chats.unreadCount = 6
        arrivals.value = 1

        assertEquals(2, chats.unreadCountCalls, "the chat read ran beside the held notification read")
        assertEquals(6, viewModel.uiState.value.chatUnreadCount)
    }

    @Test
    fun aStalledChatRead_doesNotHoldTheNotificationRead() {
        val notifications = FakeNotificationsFlow(unreadCountValue = 1)
        val chats = FakeConversationsFlow().apply { unreadCount = 1 }
        val arrivals = MutableStateFlow(0L)
        val viewModel = AppShellViewModel(notifications, chats, arrivals)
        viewModel.activateUiState()

        chats.unreadGate = CompletableDeferred()
        notifications.unreadCountValue = 6
        arrivals.value = 1

        assertEquals(2, notifications.unreadCountInvocationCount, "the notification read ran beside the held chat read")
        assertEquals(6L, viewModel.uiState.value.unreadCount)
    }

    @Test
    fun aFailedFirstChatRead_showsNoNumber() {
        val viewModel = AppShellViewModel(FakeNotificationsFlow(unreadCountValue = 1), FakeConversationsFlow().apply { unreadCount = null })
        viewModel.activateUiState()
        assertEquals(0, viewModel.uiState.value.chatUnreadCount)
        assertEquals(1L, viewModel.uiState.value.unreadCount, "the notification count is unaffected")
    }

    @Test
    fun refreshChatUnreadCount_reReadsOnlyTheChatCount_andAFailureKeepsIt() {
        val notifications = FakeNotificationsFlow(unreadCountValue = 1)
        val chats = FakeConversationsFlow().apply { unreadCount = 2 }
        val viewModel = AppShellViewModel(notifications, chats)
        viewModel.activateUiState()

        chats.unreadCount = 0
        viewModel.refreshChatUnreadCount()
        assertEquals(0, viewModel.uiState.value.chatUnreadCount)
        assertEquals(2, chats.unreadCountCalls)
        assertEquals(1, notifications.unreadCountInvocationCount, "leaving Pesan reads only the chat count")

        chats.unreadCount = null
        viewModel.refreshUnreadCount()
        viewModel.refreshChatUnreadCount()
        assertEquals(0, viewModel.uiState.value.chatUnreadCount, "a failed read keeps the current value")
        assertEquals(3, chats.unreadCountCalls, "refreshUnreadCount (leaving Notifikasi) added no chat read")
    }

    @Test
    fun onResumed_skipsTheFirstCall_thenReReads() {
        val fake = FakeNotificationsFlow(unreadCountValue = 2)
        val viewModel = AppShellViewModel(fake, FakeConversationsFlow())
        viewModel.activateUiState()

        viewModel.onResumed()
        assertEquals(1, fake.unreadCountInvocationCount, "the first resume is the shell's first composition — covered by init")

        viewModel.onResumed()
        assertEquals(2, fake.unreadCountInvocationCount, "a later resume (foreground return / overlay pop) re-reads")
    }

    @Test
    fun init_fetchesUnreadCountExactlyOnce_andProjectsTheCount() {
        val fake = FakeNotificationsFlow(unreadCountValue = 4)
        val viewModel = AppShellViewModel(fake, FakeConversationsFlow())
        viewModel.activateUiState()

        assertEquals(1, fake.unreadCountInvocationCount, "the unread count is fetched exactly once on construction")
        assertEquals(4L, viewModel.uiState.value.unreadCount, "the fetched count is projected into uiState")
        assertTrue(viewModel.uiState.value.showBadge, "a positive count shows the badge")
    }

    @Test
    fun refreshUnreadCount_reFetches() {
        val fake = FakeNotificationsFlow(unreadCountValue = 2)
        val viewModel = AppShellViewModel(fake, FakeConversationsFlow())
        viewModel.activateUiState()
        assertEquals(1, fake.unreadCountInvocationCount, "construction fetches once")

        // The leaving-Notifikasi refresh re-fetches the count once (not a poll loop — a single re-fetch).
        viewModel.refreshUnreadCount()
        assertEquals(2, fake.unreadCountInvocationCount, "refreshUnreadCount re-fetches (leaving the Notifikasi section)")
    }

    @Test
    fun zeroCount_hidesTheBadge() {
        val fake = FakeNotificationsFlow(unreadCountValue = 0)
        val viewModel = AppShellViewModel(fake, FakeConversationsFlow())
        viewModel.activateUiState()

        assertEquals(0L, viewModel.uiState.value.unreadCount, "a zero count projects to 0")
        assertFalse(viewModel.uiState.value.showBadge, "the badge is hidden when count == 0")
    }

    @Test
    fun failedFirstRead_showsNoBadge() {
        // A failed/absent first read (the fake returns null) leaves the initial 0 — no badge, never an error.
        val fake = FakeNotificationsFlow(unreadCountValue = null)
        val viewModel = AppShellViewModel(fake, FakeConversationsFlow())
        viewModel.activateUiState()

        assertEquals(0L, viewModel.uiState.value.unreadCount, "a failed first read leaves the initial 0")
        assertFalse(viewModel.uiState.value.showBadge, "no badge after a failed first read")
    }

    @Test
    fun failedReRead_keepsTheCurrentCount() {
        // A re-read that fails (flaky network on resume / a background push) must not clear a correct badge.
        val fake = FakeNotificationsFlow(unreadCountValue = 2)
        val viewModel = AppShellViewModel(fake, FakeConversationsFlow())
        viewModel.activateUiState()
        assertEquals(2L, viewModel.uiState.value.unreadCount, "construction read projects 2")

        fake.unreadCountValue = null
        viewModel.refreshUnreadCount()

        assertEquals(2, fake.unreadCountInvocationCount, "the failed re-read did happen")
        assertEquals(2L, viewModel.uiState.value.unreadCount, "a failed re-read keeps the last count")
        assertTrue(viewModel.uiState.value.showBadge, "the badge stays shown")
    }

    // Activates the WhileSubscribed(5000) uiState share (on the Unconfined Main) so uiState.value reflects the
    // projected state in these synchronous tests; the collector is abandoned at test end (no runTest).
    private fun AppShellViewModel.activateUiState() {
        CoroutineScope(Dispatchers.Main).launch { uiState.collect {} }
    }
}
