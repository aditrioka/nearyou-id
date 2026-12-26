package id.nearyou.app.screens.notifications

import id.nearyou.app.notifications.FakeNotificationsFlow
import id.nearyou.app.notifications.MarkAllReadResult
import id.nearyou.app.notifications.MarkReadResult
import id.nearyou.app.notifications.NotificationDto
import id.nearyou.app.notifications.NotificationsOutcome
import id.nearyou.app.notifications.agedNotification
import id.nearyou.app.notifications.fakeNotification
import id.nearyou.app.notifications.pageOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit coverage of [NotificationsViewModel] — the shell-`NavEntry`-scoped holder for the notifications
 * feed's load state + the optimistic read mutations. Pins: the first page loads exactly once on
 * construction, [NotificationsViewModel.reload] re-fetches, a load failure maps to the existing retryable
 * [NotificationsOutcome.NetworkError], and the optimistic mark-read / mark-all-read keep on `204`/`404` /
 * revert on failure. Mirrors `GlobalTimelineViewModelTest`.
 *
 * `viewModelScope` dispatches on `Dispatchers.Main`; an [UnconfinedTestDispatcher] is installed as Main so
 * the init/reload/mutation coroutines run eagerly and synchronously against the (non-suspending) fake.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NotificationsViewModelTest {
    @BeforeTest
    fun setMainDispatcher() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun resetMainDispatcher() {
        Dispatchers.resetMain()
    }

    private fun NotificationsViewModel.readAtOf(id: String): String? {
        val loaded = outcome.value as? NotificationsOutcome.Loaded ?: return null
        return loaded.items.first { it.id == id }.readAt
    }

    @Test
    fun init_loadsFirstPageExactlyOnce_andExposesTheOutcome() {
        val fake = FakeNotificationsFlow(NotificationsOutcome.Loaded(listOf(fakeNotification()), null))
        val viewModel = NotificationsViewModel(fake)
        assertEquals(1, fake.loadInvocationCount, "the first page loads exactly once on construction")
        assertTrue(viewModel.outcome.value is NotificationsOutcome.Loaded, "the loaded outcome is exposed")
        assertFalse(viewModel.isRefreshing.value, "isRefreshing stays false for the initial load")
    }

    @Test
    fun reload_reFetchesPageOne() {
        val fake = FakeNotificationsFlow(NotificationsOutcome.Loaded(emptyList(), null))
        val viewModel = NotificationsViewModel(fake)
        assertEquals(1, fake.loadInvocationCount)
        viewModel.reload()
        assertEquals(2, fake.loadInvocationCount, "reload re-fetches page 1 (pull-to-refresh / error retry)")
    }

    @Test
    fun loadFailure_mapsToExistingNetworkError() {
        val fake = FakeNotificationsFlow(failWith = IllegalStateException("fetch threw"))
        val viewModel = NotificationsViewModel(fake)
        viewModel.activateUiState()
        assertEquals(
            NotificationsOutcome.NetworkError,
            viewModel.outcome.value,
            "a fetch failure maps to the existing retryable NetworkError (no new outcome member)",
        )
        assertTrue(viewModel.uiState.value is NotificationsUiState.Error, "and uiState projects to Error")
    }

    @Test
    fun uiState_delegatesToTheProjection() {
        val fake = FakeNotificationsFlow(NotificationsOutcome.Loaded(listOf(fakeNotification()), null))
        val viewModel = NotificationsViewModel(fake)
        viewModel.activateUiState()
        // The single uiState equals the pure projection for the held outcome (reused, not reimplemented);
        // after the first outcome arrives the initial-load flag is false.
        assertEquals(
            notificationsUiState(viewModel.outcome.value, isInitialLoad = false),
            viewModel.uiState.value,
            "uiState delegates to notificationsUiState(outcome, isInitialLoad)",
        )
        assertTrue(viewModel.uiState.value is NotificationsUiState.Content, "a loaded non-empty outcome projects to Content")
    }

    @Test
    fun uiState_retainsContentAcrossAFreshCollector() {
        // The config-change proxy: the entry-scoped VM retains the resolved outcome, so a FRESH uiState
        // collector (the recomposed screen) still sees Content — not a reset to Loading.
        val fake = FakeNotificationsFlow(NotificationsOutcome.Loaded(listOf(fakeNotification()), null))
        val viewModel = NotificationsViewModel(fake)
        viewModel.activateUiState()
        assertTrue(viewModel.uiState.value is NotificationsUiState.Content, "loaded → Content")
        viewModel.activateUiState() // a second, fresh collector (the config-change case)
        assertTrue(
            viewModel.uiState.value is NotificationsUiState.Content,
            "a fresh collector still sees the retained Content (not reset to Loading)",
        )
    }

    @Test
    fun refresh_keepsContent_andTogglesOnlyIsRefreshing() {
        // suspendFromCall = 2 → the reload's loadFirstPage suspends, so we observe the in-flight refresh:
        // isRefreshing = true, uiState stays Content (NOT Loading) — the prior outcome is retained.
        val fake = FakeNotificationsFlow(NotificationsOutcome.Loaded(listOf(fakeNotification()), null), suspendFromCall = 2)
        val viewModel = NotificationsViewModel(fake)
        viewModel.activateUiState()
        assertTrue(viewModel.uiState.value is NotificationsUiState.Content, "after the first load uiState is Content")
        assertFalse(viewModel.isRefreshing.value, "not refreshing before reload")

        viewModel.reload()

        assertTrue(viewModel.isRefreshing.value, "a reload-in-flight sets isRefreshing")
        assertTrue(
            viewModel.uiState.value is NotificationsUiState.Content,
            "uiState stays Content during the refresh (does NOT revert to Loading)",
        )
    }

    @Test
    fun markRead_optimisticFlip_keptOn204() {
        val fake =
            FakeNotificationsFlow(
                outcome = NotificationsOutcome.Loaded(listOf(fakeNotification(id = "n1", readAt = null)), null),
                markReadResult = MarkReadResult.Acknowledged,
            )
        val viewModel = NotificationsViewModel(fake)
        viewModel.markRead("n1")
        assertEquals(listOf("n1"), fake.markReadIds, "a mark-read PATCH is issued for the tapped row")
        assertNotNull(viewModel.readAtOf("n1"), "204 keeps the optimistic read flip")
    }

    @Test
    fun markRead_keptOn404() {
        val fake =
            FakeNotificationsFlow(
                outcome = NotificationsOutcome.Loaded(listOf(fakeNotification(id = "n1", readAt = null)), null),
                markReadResult = MarkReadResult.NotFound,
            )
        val viewModel = NotificationsViewModel(fake)
        viewModel.markRead("n1")
        assertNotNull(viewModel.readAtOf("n1"), "404 is a no-op — the row stays read (idempotent-looking)")
    }

    @Test
    fun markRead_revertsOnExplicitFailure() {
        val fake =
            FakeNotificationsFlow(
                outcome = NotificationsOutcome.Loaded(listOf(fakeNotification(id = "n1", readAt = null)), null),
                markReadResult = MarkReadResult.Failed,
            )
        val viewModel = NotificationsViewModel(fake)
        viewModel.markRead("n1")
        assertNull(viewModel.readAtOf("n1"), "a transport failure reverts the optimistic flip to unread")
    }

    @Test
    fun markRead_revertsOnTransportThrow() {
        val fake =
            FakeNotificationsFlow(
                outcome = NotificationsOutcome.Loaded(listOf(fakeNotification(id = "n1", readAt = null)), null),
                markReadThrows = IllegalStateException("io"),
            )
        val viewModel = NotificationsViewModel(fake)
        viewModel.markRead("n1")
        assertNull(viewModel.readAtOf("n1"), "a thrown transport failure reverts the optimistic flip")
    }

    @Test
    fun markRead_alreadyReadRow_issuesNoPatch() {
        val fake =
            FakeNotificationsFlow(
                outcome =
                    NotificationsOutcome.Loaded(listOf(fakeNotification(id = "n1", readAt = "2026-05-31T11:00:00Z")), null),
            )
        val viewModel = NotificationsViewModel(fake)
        viewModel.markRead("n1")
        assertTrue(fake.markReadIds.isEmpty(), "an already-read row is a no-op (no PATCH issued)")
    }

    @Test
    fun markAllRead_flipsAllLoadedRows() {
        val fake =
            FakeNotificationsFlow(
                outcome =
                    NotificationsOutcome.Loaded(
                        listOf(fakeNotification(id = "n1", readAt = null), fakeNotification(id = "n2", readAt = null)),
                        null,
                    ),
                markAllReadResult = MarkAllReadResult.Success(2),
            )
        val viewModel = NotificationsViewModel(fake)
        viewModel.markAllRead()
        assertEquals(1, fake.markAllReadInvocationCount)
        assertNotNull(viewModel.readAtOf("n1"))
        assertNotNull(viewModel.readAtOf("n2"))
    }

    @Test
    fun markAllRead_revertsOnFailure() {
        val fake =
            FakeNotificationsFlow(
                outcome =
                    NotificationsOutcome.Loaded(
                        listOf(fakeNotification(id = "n1", readAt = null), fakeNotification(id = "n2", readAt = null)),
                        null,
                    ),
                markAllReadResult = MarkAllReadResult.Failed,
            )
        val viewModel = NotificationsViewModel(fake)
        viewModel.markAllRead()
        assertNull(viewModel.readAtOf("n1"), "a failed read-all reverts every optimistic flip")
        assertNull(viewModel.readAtOf("n2"))
    }

    // ---- mobile-nearby-timeline-infinite-scroll (extended to notifications): cursor load-more ----

    private fun NotificationsViewModel.loadedIds(): List<String> = (outcome.value as NotificationsOutcome.Loaded).items.map { it.id }

    @Test
    fun onLoadMore_appendsBelowPage1_andAdvancesCursor() {
        val fake =
            FakeNotificationsFlow(
                outcome = NotificationsOutcome.Loaded(listOf(fakeNotification(id = "n1")), "c1"),
                loadMorePages = listOf(NotificationsOutcome.Loaded(listOf(fakeNotification(id = "n2")), "c2")),
            )
        val viewModel = NotificationsViewModel(fake)

        viewModel.onLoadMore()

        val loaded = viewModel.outcome.value as NotificationsOutcome.Loaded
        assertEquals(listOf("n1", "n2"), loaded.items.map { it.id }, "page 2 appends below page 1")
        assertEquals("c2", loaded.nextCursor, "the cursor advances to the new page's cursor")
        assertEquals(listOf("c1"), fake.loadMoreCalls, "load-more fetches the retained cursor c1")
    }

    @Test
    fun markRead_flipsARowFromAnAppendedPage() {
        // n2 arrives only via load-more — marking it read must flip it in the GROWN list.
        val fake =
            FakeNotificationsFlow(
                outcome = NotificationsOutcome.Loaded(listOf(fakeNotification(id = "n1", readAt = null)), "c1"),
                loadMorePages =
                    listOf(NotificationsOutcome.Loaded(listOf(fakeNotification(id = "n2", readAt = null)), null)),
                markReadResult = MarkReadResult.Acknowledged,
            )
        val viewModel = NotificationsViewModel(fake)
        viewModel.onLoadMore()
        assertEquals(listOf("n1", "n2"), viewModel.loadedIds(), "the appended row is present before mark-read")

        viewModel.markRead("n2")

        assertEquals(listOf("n2"), fake.markReadIds, "a mark-read PATCH is issued for the APPENDED row")
        assertNotNull(viewModel.readAtOf("n2"), "the appended row flips to read in the grown list")
        assertNull(viewModel.readAtOf("n1"), "the page-1 row is untouched")
    }

    @Test
    fun markAllRead_flipsAllLoadedRowsIncludingAppended() {
        val fake =
            FakeNotificationsFlow(
                outcome = NotificationsOutcome.Loaded(listOf(fakeNotification(id = "n1", readAt = null)), "c1"),
                loadMorePages =
                    listOf(NotificationsOutcome.Loaded(listOf(fakeNotification(id = "n2", readAt = null)), null)),
                markAllReadResult = MarkAllReadResult.Success(2),
            )
        val viewModel = NotificationsViewModel(fake)
        viewModel.onLoadMore()

        viewModel.markAllRead()

        assertEquals(1, fake.markAllReadInvocationCount)
        assertNotNull(viewModel.readAtOf("n1"), "the page-1 row is flipped read")
        assertNotNull(viewModel.readAtOf("n2"), "the APPENDED row is flipped read too (mark-all spans the grown list)")
    }

    @Test
    fun onLoadMore_whenEndReached_isNoOp() {
        // First page already end-reached (null cursor) → load-more must not fire.
        val fake = FakeNotificationsFlow(outcome = NotificationsOutcome.Loaded(listOf(fakeNotification(id = "n1")), null))
        val viewModel = NotificationsViewModel(fake)

        viewModel.onLoadMore()

        assertTrue(fake.loadMoreCalls.isEmpty(), "no load-more request when the cursor is null (end-reached)")
    }

    @Test
    fun onLoadMore_failure_raisesErrorFooter_andKeepsLoadedItems() {
        val fake =
            FakeNotificationsFlow(
                outcome = NotificationsOutcome.Loaded(listOf(fakeNotification(id = "n1")), "c1"),
                loadMorePages = listOf(NotificationsOutcome.NetworkError),
            )
        val viewModel = NotificationsViewModel(fake)

        viewModel.onLoadMore()

        assertTrue(viewModel.loadMoreError.value, "a failed load-more raises the non-destructive error footer")
        assertEquals(listOf("n1"), viewModel.loadedIds(), "the loaded items are retained on load-more failure")
    }

    @Test
    fun reload_clearsTheLoadMoreErrorFooter() {
        val fake =
            FakeNotificationsFlow(
                outcome = NotificationsOutcome.Loaded(listOf(fakeNotification(id = "n1")), "c1"),
                loadMorePages = listOf(NotificationsOutcome.NetworkError),
            )
        val viewModel = NotificationsViewModel(fake)
        viewModel.onLoadMore()
        assertTrue(viewModel.loadMoreError.value)

        viewModel.reload()

        assertFalse(viewModel.loadMoreError.value, "a refresh resets paging — the load-more footer state clears")
    }

    @Test
    fun onLoadMore_isSuppressedWhileARefreshIsInFlight() {
        // suspendFromCall = 2 → the reload's loadFirstPage suspends, so the refresh stays in flight.
        val fake =
            FakeNotificationsFlow(
                outcome = NotificationsOutcome.Loaded(listOf(fakeNotification(id = "n1")), "c1"),
                suspendFromCall = 2,
                loadMorePages = listOf(NotificationsOutcome.Loaded(listOf(fakeNotification(id = "n2")), "c2")),
            )
        val viewModel = NotificationsViewModel(fake)

        viewModel.reload()
        assertTrue(viewModel.isRefreshing.value, "the reload is in flight")
        viewModel.onLoadMore()

        assertTrue(fake.loadMoreCalls.isEmpty(), "load-more is suppressed while a refresh is in flight (canLoadMore gate)")
    }

    // STG-45 (b): the shell's unread count reloads a stale list. Baseline = the loaded unread rows, gated on a
    // changed count, so a plain section switch never re-fetches.

    @Test
    fun onUnreadCount_aRiseAboveTheLoadedUnreadRows_reloadsPageOne() {
        val fake = FakeNotificationsFlow(NotificationsOutcome.Loaded(emptyList(), null))
        val viewModel = NotificationsViewModel(fake).apply { onUnreadCount(0) }
        fake.outcome = NotificationsOutcome.Loaded(listOf(fakeNotification(id = "new")), null)

        viewModel.onUnreadCount(1)

        assertEquals(2, fake.loadInvocationCount, "a lit badge over an empty list re-fetches page 1")
        assertEquals("new", (viewModel.outcome.value as NotificationsOutcome.Loaded).items.single().id)
    }

    @Test
    fun onUnreadCount_theFirstReport_isOnlyRecorded_theInitLoadCoversIt() {
        val fake = FakeNotificationsFlow(NotificationsOutcome.Loaded(emptyList(), null))
        val viewModel = NotificationsViewModel(fake)

        viewModel.onUnreadCount(2) // a lit badge on the very first entry: the init load already fetched it

        assertEquals(1, fake.loadInvocationCount, "the first report is only recorded (the onFeedReloadKey idiom)")
    }

    @Test
    fun onUnreadCount_unchanged_doesNotRefetch_onASectionSwitch() {
        // 3 unread on the server but page 1 holds 1: the count exceeds the loaded rows, yet it has not changed.
        val fake = FakeNotificationsFlow(NotificationsOutcome.Loaded(listOf(fakeNotification(id = "n1")), "c1"))
        val viewModel = NotificationsViewModel(fake).apply { onUnreadCount(3) }

        viewModel.onUnreadCount(3)
        viewModel.onUnreadCount(3)

        assertEquals(1, fake.loadInvocationCount, "an unchanged count keeps the loaded list (no re-fetch per entry)")
    }

    @Test
    fun onUnreadCount_aCountTheLoadedRowsCover_doesNotRefetch() {
        val fake =
            FakeNotificationsFlow(
                NotificationsOutcome.Loaded(listOf(fakeNotification(id = "n1"), fakeNotification(id = "n2")), null),
            )
        val viewModel = NotificationsViewModel(fake).apply { onUnreadCount(3) }

        viewModel.onUnreadCount(2) // the user read one elsewhere: changed, but the 2 loaded unread rows cover it
        viewModel.onUnreadCount(0) // the leave re-read after reading everything

        assertEquals(1, fake.loadInvocationCount, "a count the loaded unread rows already cover never re-fetches")
    }

    @Test
    fun onUnreadCount_aPushAfterReadingEverythingHere_reloads_evenThoughTheCountDropped() {
        // The shell count goes stale-high while the section is open (it re-reads only on leave): 3 → mark all
        // read here (shell still says 3) → a push → the re-read says 1. "Rose since last time" would miss it.
        val unread = (1..3).map { fakeNotification(id = "n$it") }
        val fake = FakeNotificationsFlow(NotificationsOutcome.Loaded(unread, null))
        val viewModel = NotificationsViewModel(fake).apply { onUnreadCount(3) }
        viewModel.markAllRead()

        viewModel.onUnreadCount(1)

        assertEquals(2, fake.loadInvocationCount, "1 unread on the server, 0 loaded: the push reloads page 1")
    }

    @Test
    fun onUnreadCount_aRiseDuringAnInFlightRefresh_queuesOneTrailingReload() {
        val fake = FakeNotificationsFlow(NotificationsOutcome.Loaded(emptyList(), null))
        val viewModel = NotificationsViewModel(fake).apply { onUnreadCount(0) }
        val gate = CompletableDeferred<Unit>()
        fake.loadGate = gate
        viewModel.reload()
        assertTrue(viewModel.isRefreshing.value, "the pull-to-refresh is in flight")

        viewModel.onUnreadCount(1)
        viewModel.onUnreadCount(2)
        assertEquals(2, fake.loadInvocationCount, "a rise during an in-flight load does not stack a concurrent fetch")

        fake.outcome = NotificationsOutcome.Loaded(listOf(fakeNotification(id = "late")), null)
        gate.complete(Unit)

        assertEquals(3, fake.loadInvocationCount, "the queued rises run ONE trailing reload once the load settles")
        assertEquals("late", (viewModel.outcome.value as NotificationsOutcome.Loaded).items.single().id)
        assertFalse(viewModel.isRefreshing.value)
    }

    @Test
    fun onUnreadCount_aRiseDuringTheInitialLoad_queuesATrailingReload() {
        val gate = CompletableDeferred<Unit>()
        val fake = FakeNotificationsFlow(NotificationsOutcome.Loaded(emptyList(), null)).apply { loadGate = gate }
        val viewModel = NotificationsViewModel(fake)
        viewModel.onUnreadCount(0) // the first entry's report, recorded while the first page is still loading

        viewModel.onUnreadCount(1) // a push lands while the first page is still loading
        gate.complete(Unit)

        assertEquals(2, fake.loadInvocationCount, "the init load may predate the push, so one trailing reload runs")
    }

    @Test
    fun onUnreadCount_aQueuedReload_isSkipped_whenTheSettledLoadAlreadyHoldsTheRows() {
        val gate = CompletableDeferred<Unit>()
        val fake = FakeNotificationsFlow(NotificationsOutcome.Loaded(emptyList(), null)).apply { loadGate = gate }
        val viewModel = NotificationsViewModel(fake)
        viewModel.onUnreadCount(0)
        viewModel.onUnreadCount(1) // queued: the init load is still in flight

        fake.outcome = NotificationsOutcome.Loaded(listOf(fakeNotification(id = "pushed")), null) // ran after the push
        gate.complete(Unit)

        assertEquals(1, fake.loadInvocationCount, "the settled load already holds the 1 unread row: no trailing fetch")
    }

    // keep-section-position (design D5): the count-triggered reload covers the loaded rows, silently.

    private fun history(ages: IntRange) = ages.map { agedNotification(it, readAt = "2026-06-01T00:00:00Z") }

    /** Two loaded pages (40 read rows) of a history of [size], with the first count (0) recorded. */
    private fun twoLoadedPages(
        fake: FakeNotificationsFlow,
        size: Int = 60,
    ): NotificationsViewModel {
        fake.serve(history(0 until size))
        return NotificationsViewModel(fake).apply {
            onUnreadCount(0)
            onLoadMore()
            assertEquals(40, loadedIds().size, "precondition: two loaded pages")
            fake.loadMoreCalls.clear()
        }
    }

    private fun <T> record(flow: Flow<T>): List<T> =
        mutableListOf<T>().also { seen -> CoroutineScope(Dispatchers.Main).launch { flow.collect { seen += it } } }

    @Test
    fun countReload_coversTheLoadedRows_andReplacesTheListOnceWithoutAnIndicator() {
        val fake = FakeNotificationsFlow()
        val viewModel = twoLoadedPages(fake)
        val before = viewModel.loadedIds()
        val outcomes = record(viewModel.outcome)
        val refreshing = record(viewModel.isRefreshing)
        fake.serve(listOf(agedNotification(-1)) + history(0 until 60))

        viewModel.onUnreadCount(1)

        assertEquals(2, fake.loadInvocationCount)
        assertEquals(2, fake.loadMoreCalls.size, "page 1 plus two more: row 40 moved to the third page")
        assertEquals("n-1", viewModel.loadedIds().first())
        assertTrue(viewModel.loadedIds().containsAll(before), "no loaded row is lost")
        assertEquals(2, outcomes.size, "the old list and the new one, nothing in between")
        assertEquals(listOf(false), refreshing)
    }

    @Test
    fun countReload_stopsBelowTheLastLoadedRow_whenLoadedRowsAreGone() {
        val fake = FakeNotificationsFlow()
        val viewModel = twoLoadedPages(fake, size = 200)
        fake.serve(listOf(agedNotification(-1)) + history(1..38) + history(40 until 200))

        viewModel.onUnreadCount(1)

        assertEquals(1, fake.loadMoreCalls.size, "page 2 already holds a row older than the last loaded one")
        assertFalse("n0" in viewModel.loadedIds())
        assertFalse("n39" in viewModel.loadedIds())
        assertTrue("n38" in viewModel.loadedIds())
    }

    @Test
    fun countReload_ofRowsWithTheSameTime_stopsByTheirId() {
        val same = { id: String -> agedNotification(5, readAt = "2026-06-01T00:00:00Z").copy(id = id) }
        val fake = FakeNotificationsFlow(NotificationsOutcome.Loaded(listOf(same("d"), same("b")), "c1"))
        val viewModel = NotificationsViewModel(fake).apply { onUnreadCount(0) }
        val answers =
            mapOf(
                null to NotificationsOutcome.Loaded(listOf(agedNotification(1), same("d"), same("c")), "p2"),
                "p2" to NotificationsOutcome.Loaded(listOf(same("a")), "p3"),
            )
        fake.responder = { cursor -> answers.getValue(cursor) }

        viewModel.onUnreadCount(1)

        assertEquals(listOf("p2"), fake.loadMoreCalls, "b is gone: c comes before it, a after it")
    }

    @Test
    fun countReload_ofAShortList_costsOneRequest() {
        val fake = FakeNotificationsFlow().apply { serve(history(0 until 5)) }
        val viewModel = NotificationsViewModel(fake).apply { onUnreadCount(0) }

        fake.serve(listOf(agedNotification(-1)) + history(0 until 5))
        viewModel.onUnreadCount(1)

        assertEquals(2, fake.loadInvocationCount)
        assertTrue(fake.loadMoreCalls.isEmpty())
        assertEquals(6, viewModel.loadedIds().size)
    }

    @Test
    fun countReload_thatFails_keepsTheRows_andTheSameCountTriesAgain() {
        val failures =
            listOf<suspend () -> NotificationsOutcome>(
                { NotificationsOutcome.NetworkError },
                { NotificationsOutcome.Error },
                { throw IllegalStateException("fetch threw") },
            )
        for (failingPage in 1..2) {
            for (failure in failures) {
                val fake = FakeNotificationsFlow()
                val viewModel = twoLoadedPages(fake)
                val before = viewModel.loadedIds()
                val rows = (-3..-1).map { agedNotification(it) } + history(0 until 60)
                fake.responder = { cursor -> if ((cursor == null) == (failingPage == 1)) failure() else pageOf(rows, cursor) }

                viewModel.onUnreadCount(3)
                assertEquals(before, viewModel.loadedIds(), "page $failingPage failed: the rows stay")
                assertFalse(viewModel.isRefreshing.value)

                fake.serve(rows)
                viewModel.onUnreadCount(3)
                assertEquals(3, fake.loadInvocationCount, "page $failingPage failed: the same count reloads")
                assertEquals("n-3", viewModel.loadedIds().first())

                viewModel.markAllRead()
                viewModel.onUnreadCount(3)
                assertEquals(3, fake.loadInvocationCount, "after a success an unchanged count does nothing again")
            }
        }
    }

    @Test
    fun countReload_ofAnEmptyListThatFails_showsTheError() {
        val fake = FakeNotificationsFlow(NotificationsOutcome.Loaded(emptyList(), null))
        val viewModel = NotificationsViewModel(fake).apply { onUnreadCount(0) }
        viewModel.activateUiState()
        fake.outcome = NotificationsOutcome.NetworkError

        viewModel.onUnreadCount(1)

        assertEquals(NotificationsUiState.Error, viewModel.uiState.value)
    }

    @Test
    fun countReload_onAnExpiredSession_isHandledAsInEveryOtherLoad() {
        val fake = FakeNotificationsFlow()
        val viewModel = twoLoadedPages(fake)
        fake.responder = { NotificationsOutcome.SessionExpired }

        viewModel.onUnreadCount(1)

        assertEquals(NotificationsOutcome.SessionExpired, viewModel.outcome.value)
    }

    @Test
    fun countReload_letsLoadMoreGoOn_andCoversThatPageToo() {
        val fake = FakeNotificationsFlow()
        val viewModel = twoLoadedPages(fake, size = 100)
        val rows = listOf(agedNotification(-1)) + history(0 until 100)
        val gate = CompletableDeferred<Unit>()
        fake.responder = { cursor ->
            if (cursor == null) gate.await()
            pageOf(rows, cursor)
        }
        viewModel.onUnreadCount(1)

        viewModel.onLoadMore()
        assertEquals(60, viewModel.loadedIds().size, "the next page loads while the reload runs")

        gate.complete(Unit)
        assertEquals("n-1", viewModel.loadedIds().first())
        assertTrue("n59" in viewModel.loadedIds(), "the page that landed meanwhile is covered")
        assertEquals(viewModel.loadedIds().distinct(), viewModel.loadedIds())
    }

    @Test
    fun countReload_thatLandsDuringOrAfterAFailedLoadMore_requestsThatPageAgain() {
        for (failed in listOf(false, true)) {
            val fake = FakeNotificationsFlow()
            val viewModel = twoLoadedPages(fake, size = 100)
            val rows = listOf(agedNotification(-1)) + history(0 until 100)
            val oldCursor = agedNotification(39).createdAt
            val hold = CompletableDeferred<Unit>()
            fake.responder = { cursor ->
                if (cursor == oldCursor) {
                    if (failed) throw IllegalStateException("fetch threw")
                    hold.await()
                }
                pageOf(rows, cursor)
            }
            viewModel.onLoadMore()
            assertEquals(failed, viewModel.loadMoreError.value, "precondition")
            assertEquals(!failed, viewModel.isLoadingMore.value, "precondition")
            fake.loadMoreCalls.clear()

            viewModel.onUnreadCount(1)
            hold.complete(Unit)

            // 61 rows now: pages 2 and 3 of the reload, then the further page once, with the new list's cursor.
            val expected = listOf(18, 38, 58).map { agedNotification(it).createdAt }
            assertEquals(expected, fake.loadMoreCalls, "failed=$failed")
            assertFalse(viewModel.loadMoreError.value, "failed=$failed: no retry footer stays")
            assertFalse(viewModel.isLoadingMore.value)
            assertEquals(rows.take(80).map { it.id }, viewModel.loadedIds(), "failed=$failed")
        }
    }

    @Test
    fun countReload_keepsARowReadMeanwhileRead() {
        val rows = listOf(agedNotification(-1), agedNotification(0)) + history(1 until 60)
        val fake = FakeNotificationsFlow().apply { serve(rows.drop(1)) }
        val viewModel =
            NotificationsViewModel(fake).apply {
                onUnreadCount(1)
                onLoadMore()
            }
        val gate = CompletableDeferred<Unit>()
        fake.responder = { cursor ->
            if (cursor != null) gate.await()
            pageOf(rows, cursor)
        }
        viewModel.onUnreadCount(2)

        viewModel.markRead("n0")
        gate.complete(Unit)

        assertEquals("n-1", viewModel.loadedIds().first(), "precondition: the reload landed")
        assertNotNull(viewModel.readAtOf("n0"), "the server's page was cut before the read")
        assertNull(viewModel.readAtOf("n-1"))
    }

    /** Answers like the server: [rows] in pages, all read once "Tandai semua dibaca" got there; [arrived] came after that. */
    private fun FakeNotificationsFlow.serverPage(
        rows: List<NotificationDto>,
        cursor: String?,
        arrived: List<NotificationDto> = emptyList(),
    ): NotificationsOutcome {
        val allRead = markAllReadInvocationCount > 0
        val now = if (allRead) arrived + rows.map { it.copy(readAt = it.readAt ?: "2026-06-02T00:00:00Z") } else rows
        return pageOf(now, cursor)
    }

    private val oneUnread = listOf(agedNotification(-1)) + history(0 until 60)

    @Test
    fun markAllRead_duringACountReload_alsoCoversTheRowsItBrings() {
        val fake = FakeNotificationsFlow(markAllReadResult = MarkAllReadResult.Success(1))
        val viewModel = twoLoadedPages(fake)
        val gate = CompletableDeferred<Unit>()
        fake.responder = { cursor -> fake.serverPage(oneUnread, cursor).also { if (cursor != null) gate.await() } }
        viewModel.onUnreadCount(1)
        viewModel.markAllRead()
        gate.complete(Unit)

        assertEquals("n-1", viewModel.loadedIds().first(), "precondition: the reload landed")
        assertNotNull(viewModel.readAtOf("n-1"))
    }

    @Test
    fun markAllRead_thatFailsDuringACountReload_leavesTheNewRowsUnread() {
        val fake = FakeNotificationsFlow(markAllReadResult = MarkAllReadResult.Failed)
        val viewModel = twoLoadedPages(fake)
        val gate = CompletableDeferred<Unit>()
        fake.responder = { cursor -> pageOf(oneUnread, cursor).also { if (cursor != null) gate.await() } }
        viewModel.onUnreadCount(1)
        viewModel.markAllRead()
        gate.complete(Unit)

        assertEquals("n-1", viewModel.loadedIds().first(), "precondition: the reload landed")
        assertNull(viewModel.readAtOf("n-1"))
    }

    @Test
    fun aRowThatArrivesAfterMarkAllRead_staysUnread_inTheReloadThatWasRunning() {
        val fake = FakeNotificationsFlow(markAllReadResult = MarkAllReadResult.Success(1))
        val viewModel = twoLoadedPages(fake)
        val gate = CompletableDeferred<Unit>()
        fake.responder = { cursor ->
            gate.await()
            fake.serverPage(oneUnread, cursor, arrived = listOf(agedNotification(-2)))
        }
        viewModel.onUnreadCount(1)
        viewModel.markAllRead()
        gate.complete(Unit)

        assertEquals(listOf("n-2", "n-1"), viewModel.loadedIds().take(2), "precondition: the reload landed")
        assertNull(viewModel.readAtOf("n-2"))
        assertNotNull(viewModel.readAtOf("n-1"))
    }

    @Test
    fun aRowThatArrivesAfterMarkAllRead_staysUnread_whenTheAnswerIsSlow() {
        val fake = FakeNotificationsFlow(markAllReadResult = MarkAllReadResult.Success(0))
        val viewModel = twoLoadedPages(fake)
        val answer = CompletableDeferred<Unit>()
        fake.markAllReadGate = answer
        viewModel.markAllRead()
        fake.responder = { cursor -> fake.serverPage(history(0 until 60), cursor, arrived = listOf(agedNotification(-1))) }
        viewModel.onUnreadCount(1)
        assertNull(viewModel.readAtOf("n-1"), "precondition: the reload landed")
        answer.complete(Unit)

        assertNull(viewModel.readAtOf("n-1"))
    }

    @Test
    fun markAllRead_alsoCoversAFurtherPageThatWasOnItsWay() {
        val unread = (0 until 60).map { agedNotification(it) }
        val fake = FakeNotificationsFlow(markAllReadResult = MarkAllReadResult.Success(60))
        fake.serve(unread)
        val viewModel = NotificationsViewModel(fake)
        val gate = CompletableDeferred<Unit>()
        fake.responder = { cursor -> fake.serverPage(unread, cursor).also { if (cursor != null) gate.await() } }
        viewModel.onLoadMore()
        viewModel.markAllRead()
        gate.complete(Unit)

        assertEquals(40, viewModel.loadedIds().size, "the further page is there")
        assertNotNull(viewModel.readAtOf("n20"))
    }

    @Test
    fun aLoadCancelledFromBelow_doesNotBlockTheNextOne() {
        val fake = FakeNotificationsFlow()
        val viewModel = twoLoadedPages(fake)
        fake.responder = { throw CancellationException("a foreign job") }
        viewModel.reload()
        assertFalse(viewModel.isRefreshing.value)

        fake.serve(listOf(agedNotification(-1)))
        viewModel.reload()

        assertEquals(listOf("n-1"), viewModel.loadedIds())
    }

    @Test
    fun countReload_absorbsAPullAndARetry_andQueuesOneFurtherReload() {
        val fake = FakeNotificationsFlow()
        val viewModel = twoLoadedPages(fake)
        val gate = CompletableDeferred<Unit>()
        fake.responder = { cursor ->
            gate.await()
            pageOf(history(0 until 60), cursor)
        }
        viewModel.onUnreadCount(1)
        assertEquals(2, fake.loadInvocationCount)

        viewModel.reload()
        assertEquals(2, fake.loadInvocationCount, "a pull during the reload is absorbed")
        assertFalse(viewModel.isRefreshing.value)

        viewModel.onUnreadCount(2)
        viewModel.onUnreadCount(3)
        assertEquals(2, fake.loadInvocationCount, "no second fetch runs alongside")
        gate.complete(Unit)
        assertEquals(3, fake.loadInvocationCount, "one trailing reload")
    }

    @Test
    fun aPull_stillReadsPageOneOnly() {
        val fake = FakeNotificationsFlow()
        val viewModel = twoLoadedPages(fake)

        viewModel.reload()

        assertTrue(fake.loadMoreCalls.isEmpty())
        assertEquals(20, viewModel.loadedIds().size)
    }

    // Activates the WhileSubscribed(5000) uiState share (on the Unconfined Main) so uiState.value reflects
    // the projected state in these synchronous tests; the collector is abandoned at test end (no runTest).
    private fun NotificationsViewModel.activateUiState() {
        CoroutineScope(Dispatchers.Main).launch { uiState.collect {} }
    }
}
