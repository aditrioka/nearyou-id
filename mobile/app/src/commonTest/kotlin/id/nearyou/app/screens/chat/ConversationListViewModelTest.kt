package id.nearyou.app.screens.chat

import id.nearyou.app.chat.ConversationDto
import id.nearyou.app.chat.ConversationListItemDto
import id.nearyou.app.chat.ConversationListOutcome
import id.nearyou.app.chat.ConversationsFlow
import id.nearyou.app.chat.FakeConversationsFlow
import id.nearyou.app.chat.LastMessageDto
import id.nearyou.app.chat.PartnerProfileDto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit coverage of [ConversationListViewModel] — the `HomeRoute`-scoped holder (the Pesan section) for the
 * conversation-list first-page load state. Pins: the first page loads exactly once on construction,
 * [ConversationListViewModel.reload] re-fetches (pull-to-refresh + error retry), a thrown load failure
 * maps to the retryable [ConversationListOutcome.NetworkError] (and `uiState` projects to `Error`), and
 * the single-`uiState` contract (docs/11 §2.2): `uiState` delegates to the pure
 * `conversationListUiState(...)` projection and retains the resolved state across a fresh collector
 * (the configuration-change proxy). Mirrors `GlobalTimelineViewModelTest`.
 *
 * `viewModelScope` dispatches on `Dispatchers.Main`; an [UnconfinedTestDispatcher] over an explicit
 * [TestCoroutineScheduler] is installed as Main, so the init/reload coroutines run eagerly against the (non-suspending)
 * fake and the search wait is advanced by hand.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ConversationListViewModelTest {
    private val scheduler = TestCoroutineScheduler()

    @BeforeTest
    fun setMainDispatcher() {
        Dispatchers.setMain(UnconfinedTestDispatcher(scheduler))
    }

    @AfterTest
    fun resetMainDispatcher() {
        Dispatchers.resetMain()
    }

    private fun item(
        id: String,
        unread: Int = 0,
        lastMessage: LastMessageDto? = null,
    ) = ConversationListItemDto(
        conversation = ConversationDto(id = id, createdAt = "2026-06-01T10:00:00Z", lastMessageAt = "2026-06-02T11:00:00Z"),
        partner = PartnerProfileDto(id = "partner-uuid-$id", username = "u$id", displayName = "D$id", isPremium = false),
        unreadCount = unread,
        lastMessage = lastMessage,
    )

    private fun loadedFlow(vararg ids: String) =
        FakeConversationsFlow(outcome = ConversationListOutcome.Loaded(ids.map { item(it) }, nextCursor = null))

    @Test
    fun `first page loads once on construction and exposes the outcome`() {
        val flow = loadedFlow("c1")
        val vm = ConversationListViewModel(flow)
        assertEquals(1, flow.loadInvocationCount, "the first page loads exactly once on construction")
        assertTrue(vm.outcome.value is ConversationListOutcome.Loaded, "the loaded outcome is exposed")
        assertEquals(false, vm.isRefreshing.value, "isRefreshing is false after the initial load completes")
    }

    @Test
    fun `reload re-fetches page one`() {
        val flow = loadedFlow("c1")
        val vm = ConversationListViewModel(flow)
        vm.reload()
        assertEquals(2, flow.loadInvocationCount, "a reload reads page 1 again")
    }

    @Test
    fun `a thrown load failure maps to NetworkError and uiState projects to Error`() {
        val throwing =
            object : ConversationsFlow {
                override suspend fun loadPage(
                    query: String?,
                    cursor: String?,
                ): ConversationListOutcome = throw RuntimeException("boom")

                override suspend fun unreadConversationCount(): Int? = null
            }
        val vm = ConversationListViewModel(throwing)
        vm.activateUiState()
        assertEquals(ConversationListOutcome.NetworkError, vm.outcome.value, "a thrown fetch maps to the retryable NetworkError")
        assertTrue(vm.uiState.value is ConversationListUiState.Error, "and uiState projects to Error")
    }

    @Test
    fun `uiState delegates to the pure projection`() {
        val flow = loadedFlow("c1")
        val vm = ConversationListViewModel(flow)
        vm.activateUiState()
        // The single uiState equals the pure projection for the held outcome (reused, not reimplemented);
        // after the first outcome arrives the initial-load flag is false.
        assertEquals(
            conversationListUiState(vm.outcome.value, isInitialLoad = false),
            vm.uiState.value,
            "uiState delegates to conversationListUiState(outcome, isInitialLoad)",
        )
        assertTrue(vm.uiState.value is ConversationListUiState.Content, "a loaded non-empty outcome projects to Content")
    }

    @Test
    fun `uiState retains Content across a fresh collector`() {
        // The config-change proxy: the entry-scoped VM retains the resolved outcome, so a FRESH uiState
        // collector (the recomposed screen) still sees Content — not a reset to Loading.
        val flow = loadedFlow("c1")
        val vm = ConversationListViewModel(flow)
        vm.activateUiState()
        assertTrue(vm.uiState.value is ConversationListUiState.Content, "loaded → Content")
        vm.activateUiState() // a second, fresh collector (the config-change case)
        assertTrue(
            vm.uiState.value is ConversationListUiState.Content,
            "a fresh collector still sees the retained Content (not reset to Loading)",
        )
    }

    // chat-unread-badge (design D4)

    private fun ConversationListViewModel.unreadById(): Map<String, Int> =
        (uiState.value as ConversationListUiState.Content).rows.associate { it.conversationId to it.unreadCount }

    @Test
    fun `tapping a row zeroes its unread count and leaves the other rows alone`() {
        val flow = FakeConversationsFlow(outcome = ConversationListOutcome.Loaded(listOf(item("c1", 2), item("c2", 5)), null))
        val vm = ConversationListViewModel(flow)
        vm.activateUiState()
        assertEquals(mapOf("c1" to 2, "c2" to 5), vm.unreadById())
        vm.onThreadOpened("c1")
        assertEquals(mapOf("c1" to 0, "c2" to 5), vm.unreadById(), "only the opened row clears")
        assertEquals(1, flow.loadInvocationCount, "the local clear issues no request")
    }

    @Test
    fun `the first resume does not double-fetch`() {
        val flow = loadedFlow("c1")
        val vm = ConversationListViewModel(flow)
        vm.onResumed()
        assertEquals(1, flow.loadInvocationCount, "the construction load covers the first ON_RESUME")
    }

    @Test
    fun `a later resume re-reads silently and the server counts replace the local clear`() {
        val flow = FakeConversationsFlow(outcome = ConversationListOutcome.Loaded(listOf(item("c1", 2), item("c2", 5)), null))
        val vm = ConversationListViewModel(flow)
        val refreshing = mutableListOf<Boolean>()
        val states = mutableListOf<ConversationListUiState>()
        CoroutineScope(Dispatchers.Main).launch { vm.isRefreshing.collect { refreshing.add(it) } }
        CoroutineScope(Dispatchers.Main).launch { vm.uiState.collect { states.add(it) } }
        vm.onResumed()
        vm.onThreadOpened("c1")
        flow.outcome = ConversationListOutcome.Loaded(listOf(item("c1", 0), item("c2", 6)), null)
        vm.onResumed()
        assertEquals(2, flow.loadInvocationCount, "the second resume re-reads page 1")
        assertEquals(mapOf("c1" to 0, "c2" to 6), vm.unreadById(), "the server's counts replace the retained list")
        assertTrue(refreshing.none { it }, "the silent re-read never shows the pull indicator")
        val firstContent = states.indexOfFirst { it is ConversationListUiState.Content }
        assertTrue(
            states.drop(firstContent).all { it is ConversationListUiState.Content },
            "the list stays mounted: no return to Loading",
        )
    }

    @Test
    fun `a failed silent re-read keeps the retained list`() {
        // Both failure outcomes the spec names: a transport failure and a retryable server error.
        for (failure in listOf(ConversationListOutcome.NetworkError, ConversationListOutcome.Error)) {
            val flow = FakeConversationsFlow(outcome = ConversationListOutcome.Loaded(listOf(item("c1", 2)), null))
            val vm = ConversationListViewModel(flow)
            vm.activateUiState()
            vm.onResumed()
            flow.outcome = failure
            vm.onResumed()
            assertEquals(2, flow.loadInvocationCount)
            assertEquals(mapOf("c1" to 2), vm.unreadById(), "a background $failure never swaps content for the error state")
        }
    }

    @Test
    fun `a resume during an in-flight silent re-read is absorbed`() {
        // The second load (the first silent re-read) suspends, so the third resume lands while it is in flight.
        val flow = FakeConversationsFlow(outcome = ConversationListOutcome.Loaded(listOf(item("c1", 1)), null), suspendFromCall = 2)
        val vm = ConversationListViewModel(flow)
        vm.onResumed()
        vm.onResumed()
        vm.onResumed()
        assertEquals(2, flow.loadInvocationCount, "the in-flight re-read absorbs the extra resume")
    }

    @Test
    fun `a read in flight at the tap does not restore the cleared badge`() {
        val flow = FakeConversationsFlow(outcome = ConversationListOutcome.Loaded(listOf(item("c1", 2), item("c2", 5)), null))
        val vm = ConversationListViewModel(flow)
        vm.activateUiState()
        vm.onResumed()
        val gate = CompletableDeferred<Unit>()
        flow.loadGate = gate
        vm.onResumed() // a silent re-read is in flight, answered with the pre-tap counts
        vm.onThreadOpened("c1")
        gate.complete(Unit)
        assertEquals(mapOf("c1" to 0, "c2" to 5), vm.unreadById(), "the pre-tap snapshot keeps the tapped row cleared")

        flow.loadGate = null
        flow.outcome = ConversationListOutcome.Loaded(listOf(item("c1", 1), item("c2", 5)), null)
        vm.onResumed()
        assertEquals(mapOf("c1" to 1, "c2" to 5), vm.unreadById(), "a read issued after the tap is trusted")
    }

    @Test
    fun `a pull during a silent re-read is absorbed`() {
        val flow = FakeConversationsFlow(outcome = ConversationListOutcome.Loaded(listOf(item("c1", 1)), null))
        val vm = ConversationListViewModel(flow)
        vm.onResumed()
        flow.loadGate = CompletableDeferred()
        vm.onResumed()
        vm.reload()
        assertEquals(2, flow.loadInvocationCount, "one page-1 read at a time")
        assertEquals(false, vm.isRefreshing.value, "the absorbed pull shows no indicator")
    }

    // chat-list-preview-search: further pages (design D7)

    private fun page(
        vararg ids: String,
        next: String? = null,
    ) = ConversationListOutcome.Loaded(ids.map { item(it) }, next)

    private fun ConversationListViewModel.ids(): List<String> =
        (outcome.value as ConversationListOutcome.Loaded).conversations.map { it.conversation.id }

    /** A list with page 1 (a, b) and page 2 (c, d) loaded, a cursor for page 3, and the first resume spent. */
    private fun twoPagesLoaded(flow: FakeConversationsFlow): ConversationListViewModel {
        flow.responder = { _, cursor -> if (cursor == null) page("a", "b", next = "c2") else page("c", "d", next = "c3") }
        val vm = ConversationListViewModel(flow)
        vm.activateUiState()
        vm.onResumed()
        vm.onLoadMore()
        assertEquals(listOf("a", "b", "c", "d"), vm.ids())
        flow.calls.clear()
        return vm
    }

    @Test
    fun `scrolling to the end appends the next page until the list ends`() {
        val flow = FakeConversationsFlow()
        flow.responder = { _, cursor -> if (cursor == null) page("a", "b", next = "c2") else page("c") }
        val vm = ConversationListViewModel(flow)
        vm.onLoadMore()
        assertEquals(listOf("a", "b", "c"), vm.ids())
        vm.onLoadMore()
        assertEquals(listOf<Pair<String?, String?>>(null to null, null to "c2"), flow.calls, "no request past the last page")
        assertEquals(false, vm.isLoadingMore.value)
        assertEquals(false, vm.loadMoreError.value)
    }

    @Test
    fun `a row that moved between pages appears once`() {
        val flow = FakeConversationsFlow()
        flow.responder = { _, cursor -> if (cursor == null) page("a", "b", next = "c2") else page("b", "c") }
        val vm = ConversationListViewModel(flow)
        vm.onLoadMore()
        assertEquals(listOf("a", "b", "c"), vm.ids())
    }

    @Test
    fun `a failed page keeps the list and a retry repeats the same cursor`() {
        val flow = FakeConversationsFlow()
        var answer: ConversationListOutcome = ConversationListOutcome.NetworkError
        flow.responder = { _, cursor -> if (cursor == null) page("a", next = "c2") else answer }
        val vm = ConversationListViewModel(flow)
        vm.onLoadMore()
        assertEquals(listOf("a"), vm.ids())
        assertEquals(true, vm.loadMoreError.value)
        vm.onLoadMore()
        assertEquals(2, flow.calls.size, "the scroll trigger does not hammer a failing page")
        answer = page("b")
        vm.onRetryLoadMore()
        assertEquals(null to "c2", flow.calls.last())
        assertEquals(listOf("a", "b"), vm.ids())
        assertEquals(false, vm.loadMoreError.value)
    }

    @Test
    fun `a pull to refresh returns to the first page and its cursor`() {
        val flow = FakeConversationsFlow()
        val vm = twoPagesLoaded(flow)
        flow.responder = { _, cursor -> if (cursor == null) page("x", "a", next = "n2") else page("b") }
        vm.reload()
        assertEquals(listOf("x", "a"), vm.ids())
        vm.onLoadMore()
        assertEquals(listOf<Pair<String?, String?>>(null to null, null to "n2"), flow.calls)
    }

    @Test
    fun `a silent re-read covers the appended pages and takes the last cursor`() {
        val flow = FakeConversationsFlow()
        val vm = twoPagesLoaded(flow)
        // d got a new message: every row above it moves down by one.
        flow.responder = { _, cursor ->
            when (cursor) {
                null -> page("d", "a", next = "n2")
                "n2" -> page("b", "c", next = "n3")
                else -> page("e")
            }
        }
        vm.onResumed()
        assertEquals(listOf("d", "a", "b", "c"), vm.ids())
        assertEquals(listOf<Pair<String?, String?>>(null to null, null to "n2"), flow.calls)
        vm.onLoadMore()
        assertEquals(null to "n3", flow.calls.last())
        assertEquals(listOf("d", "a", "b", "c", "e"), vm.ids())
    }

    @Test
    fun `a silent re-read refreshes a row on a later page`() {
        val flow = FakeConversationsFlow()
        val text = LastMessageDto(content = "teks", createdAt = "2026-06-02T11:00:00Z", isOwn = false, isRedacted = false)
        var last = text
        flow.responder = { _, cursor ->
            if (cursor == null) {
                page("a", next = "c2")
            } else {
                ConversationListOutcome.Loaded(listOf(item("b", lastMessage = last)), null)
            }
        }
        val vm = ConversationListViewModel(flow)
        vm.activateUiState()
        vm.onResumed()
        vm.onLoadMore()
        last = text.copy(content = null, isRedacted = true)
        vm.onResumed()
        val row = (vm.uiState.value as ConversationListUiState.Content).rows.single { it.conversationId == "b" }
        assertEquals(ConversationPreview.Redacted, row.preview)
    }

    @Test
    fun `a failure on a later page of a silent re-read keeps the list`() {
        val flow = FakeConversationsFlow()
        val vm = twoPagesLoaded(flow)
        flow.responder = { _, cursor -> if (cursor == null) page("x", "y", next = "n2") else ConversationListOutcome.NetworkError }
        vm.onResumed()
        assertEquals(listOf("a", "b", "c", "d"), vm.ids())
        assertTrue(vm.uiState.value is ConversationListUiState.Content)
    }

    @Test
    fun `a silent re-read that returns the whole list replaces it`() {
        val flow = FakeConversationsFlow()
        val vm = twoPagesLoaded(flow)
        flow.responder = { _, _ -> page("a") }
        vm.onResumed()
        assertEquals(listOf("a"), vm.ids(), "rows that are gone on the server leave the list")
    }

    @Test
    fun `a load-more in flight when the silent re-read lands is issued again`() {
        val flow = FakeConversationsFlow()
        val old = CompletableDeferred<Unit>()
        var fresh = false
        flow.responder = { _, cursor ->
            when (cursor) {
                null -> if (fresh) page("x", "a", next = "n2") else page("a", "b", next = "c2")
                "c2" -> {
                    old.await()
                    page("b", "c")
                }
                else -> page("b", "c")
            }
        }
        val vm = ConversationListViewModel(flow)
        vm.onResumed()
        vm.onLoadMore()
        fresh = true
        vm.onResumed()
        assertEquals(null to "n2", flow.calls.last(), "the next page is asked for with the fresh cursor")
        assertEquals(listOf("x", "a", "b", "c"), vm.ids())
        old.complete(Unit)
        assertEquals(listOf("x", "a", "b", "c"), vm.ids(), "the page for the old cursor is dropped")
        assertEquals(false, vm.isLoadingMore.value)
    }

    @Test
    fun `a load-more that lands during the silent re-read is covered by it`() {
        val flow = FakeConversationsFlow()
        val more = CompletableDeferred<Unit>()
        val reRead = CompletableDeferred<Unit>()
        var resumed = false
        flow.responder = { _, cursor ->
            when (cursor) {
                null -> {
                    if (resumed) reRead.await()
                    page("a", "b", next = if (resumed) "n2" else "c2")
                }
                "c2" -> {
                    more.await()
                    page("c", "d")
                }
                else -> page("c", "d")
            }
        }
        val vm = ConversationListViewModel(flow)
        vm.onResumed()
        vm.onLoadMore()
        resumed = true
        vm.onResumed()
        more.complete(Unit)
        assertEquals(listOf("a", "b", "c", "d"), vm.ids())
        reRead.complete(Unit)
        assertEquals(null to "n2", flow.calls.last(), "the row count is taken when the page lands, not at the start")
        assertEquals(listOf("a", "b", "c", "d"), vm.ids())
    }

    @Test
    fun `a tapped row on a later page of the re-read stays cleared`() {
        val flow = FakeConversationsFlow()
        val gate = CompletableDeferred<Unit>()
        var gated = false
        flow.responder = { _, cursor ->
            if (gated) gate.await()
            if (cursor == null) page("a", next = "c2") else ConversationListOutcome.Loaded(listOf(item("b", unread = 3)), null)
        }
        val vm = ConversationListViewModel(flow)
        vm.activateUiState()
        vm.onResumed()
        vm.onLoadMore()
        assertEquals(mapOf("a" to 0, "b" to 3), vm.unreadById())
        gated = true
        vm.onResumed()
        vm.onThreadOpened("b")
        gate.complete(Unit)
        assertEquals(mapOf("a" to 0, "b" to 0), vm.unreadById())
    }

    @Test
    fun `a new empty conversation is reachable after a return`() {
        val flow = FakeConversationsFlow()
        var opened = false
        flow.responder = { _, cursor -> if (cursor == null) page("a", "b", next = if (opened) "n2" else null) else page("new") }
        val vm = ConversationListViewModel(flow)
        vm.onResumed()
        opened = true
        vm.onResumed()
        // Without a scroll: at the end of a complete list the trigger has fired already.
        assertEquals(listOf("a", "b", "new"), vm.ids())
    }

    @Test
    fun `a silent re-read repeats a page that had failed`() {
        val flow = FakeConversationsFlow()
        var online = false
        flow.responder = { _, cursor ->
            when {
                cursor == null -> page("a", next = "c2")
                online -> page("b")
                else -> ConversationListOutcome.NetworkError
            }
        }
        val vm = ConversationListViewModel(flow)
        vm.onResumed()
        vm.onLoadMore()
        assertEquals(true, vm.loadMoreError.value)
        online = true
        vm.onResumed()
        assertEquals(listOf("a", "b"), vm.ids())
        assertEquals(false, vm.loadMoreError.value)
    }

    // chat-list-preview-search: the person search (design D6)

    /** Answers a plain read with "plain" and a search with the query as the only conversation id. */
    private fun searchableFlow() = FakeConversationsFlow().apply { responder = { query, _ -> page(query ?: "plain") } }

    private fun ConversationListViewModel.searchNow(text: String) {
        onSearchTextChange(text)
        onSearchSubmit()
    }

    @Test
    fun `typing loads the filtered list once after the wait`() {
        val flow = searchableFlow()
        val vm = ConversationListViewModel(flow)
        vm.onSearchTextChange("ri")
        scheduler.advanceTimeBy(200)
        vm.onSearchTextChange("rin")
        scheduler.advanceTimeBy(200)
        vm.onSearchTextChange("rina ")
        scheduler.advanceTimeBy(CONVERSATION_SEARCH_DEBOUNCE_MILLIS)
        assertEquals(1, flow.calls.size, "nothing is sent before the wait is over")
        scheduler.advanceTimeBy(1)
        assertEquals(listOf<Pair<String?, String?>>(null to null, "rina" to null), flow.calls)
        assertEquals(listOf("rina"), vm.ids())
        assertEquals("rina ", vm.searchText.value, "the field keeps what was typed")
    }

    @Test
    fun `the search action skips the wait and no second request follows`() {
        val flow = searchableFlow()
        val vm = ConversationListViewModel(flow)
        vm.searchNow("rina")
        assertEquals("rina" to null, flow.calls.last())
        scheduler.advanceTimeBy(1_000)
        assertEquals(2, flow.calls.size)
    }

    @Test
    fun `clearing the field restores the plain list at once`() {
        val flow = searchableFlow()
        val vm = ConversationListViewModel(flow)
        vm.searchNow("rina")
        vm.onSearchTextChange("")
        assertEquals(null to null, flow.calls.last())
        assertEquals(listOf("plain"), vm.ids())
    }

    @Test
    fun `a superseded search result is dropped`() {
        val flow = FakeConversationsFlow()
        val late = CompletableDeferred<Unit>()
        flow.responder = { query, _ ->
            // Not cancellable: the response is already on its way when the next search starts.
            if (query == "ri") withContext(NonCancellable) { late.await() }
            page(query ?: "plain")
        }
        val vm = ConversationListViewModel(flow)
        vm.searchNow("ri")
        vm.searchNow("budi")
        assertEquals(listOf("budi"), vm.ids())
        late.complete(Unit)
        assertEquals(listOf("budi"), vm.ids())
    }

    @Test
    fun `a search replaces a silent re-read and owns the in-flight guard`() {
        val flow = FakeConversationsFlow()
        val plain = CompletableDeferred<Unit>()
        val search = CompletableDeferred<Unit>()
        var gated = false
        flow.responder = { query, _ ->
            if (query != null) {
                search.await()
            } else if (gated) {
                withContext(NonCancellable) { plain.await() }
            }
            page(query ?: "plain")
        }
        val vm = ConversationListViewModel(flow)
        vm.onResumed()
        gated = true
        vm.onResumed()
        vm.searchNow("rina")
        assertEquals("rina" to null, flow.calls.last())
        plain.complete(Unit) // the replaced read ends while the search is still in flight
        assertNull(vm.outcome.value, "the plain list never replaces the search")
        val sent = flow.calls.size
        vm.onResumed()
        assertEquals(sent, flow.calls.size, "the search still holds the one-read-at-a-time guard")
        search.complete(Unit)
        assertEquals(listOf("rina"), vm.ids())
    }

    @Test
    fun `whitespace or a deleted keystroke starts no search`() {
        val flow = searchableFlow()
        val vm = ConversationListViewModel(flow)
        vm.onSearchTextChange("   ")
        scheduler.advanceTimeBy(1_000)
        vm.onSearchTextChange("r")
        scheduler.advanceTimeBy(100)
        vm.onSearchTextChange("")
        scheduler.advanceTimeBy(1_000)
        assertEquals(1, flow.calls.size)
        assertEquals(listOf("plain"), vm.ids())
    }

    @Test
    fun `a search during a pull to refresh shows one indicator`() {
        val flow = FakeConversationsFlow()
        val pull = CompletableDeferred<Unit>()
        val search = CompletableDeferred<Unit>()
        var gated = false
        flow.responder = { query, _ ->
            if (query != null) {
                search.await()
            } else if (gated) {
                pull.await()
            }
            page(query ?: "plain")
        }
        val vm = ConversationListViewModel(flow)
        vm.activateUiState()
        gated = true
        vm.reload()
        assertEquals(true, vm.isRefreshing.value, "precondition: the pull is in flight")
        vm.searchNow("rina")
        val refreshing = mutableListOf<Boolean>()
        CoroutineScope(Dispatchers.Main).launch { vm.isRefreshing.collect { refreshing.add(it) } }
        assertEquals(ConversationListUiState.Loading, vm.uiState.value)
        search.complete(Unit)
        assertTrue(vm.uiState.value is ConversationListUiState.Content)
        assertEquals(listOf(false), refreshing)
    }

    @Test
    fun `an empty search result is NoMatches with the searched text`() {
        val flow = FakeConversationsFlow()
        flow.responder = { query, _ -> if (query == null) page("plain") else page() }
        val vm = ConversationListViewModel(flow)
        vm.activateUiState()
        vm.searchNow("zzz")
        assertEquals(ConversationListUiState.NoMatches("zzz"), vm.uiState.value)
    }

    @Test
    fun `return and refresh and paging keep the search`() {
        val flow = FakeConversationsFlow()
        flow.responder = { query, cursor -> page("${query ?: "plain"}-${cursor ?: "1"}", next = if (cursor == null) "c2" else null) }
        val vm = ConversationListViewModel(flow)
        vm.onResumed()
        vm.searchNow("rina")
        flow.calls.clear()
        vm.onResumed()
        vm.reload()
        vm.onLoadMore()
        assertEquals(listOf<Pair<String?, String?>>("rina" to null, "rina" to null, "rina" to "c2"), flow.calls)
        assertEquals(listOf("rina-1", "rina-c2"), vm.ids())
    }

    @Test
    fun `a search drops a load-more of the plain list and its footer`() {
        val flow = FakeConversationsFlow()
        val more = CompletableDeferred<Unit>()
        flow.responder = { query, cursor ->
            if (cursor != null) withContext(NonCancellable) { more.await() }
            if (query == null) page("plain-${cursor ?: "1"}", next = "c2") else page(query)
        }
        val vm = ConversationListViewModel(flow)
        vm.onLoadMore()
        assertEquals(true, vm.isLoadingMore.value, "precondition: the load-more is in flight")
        vm.searchNow("rina")
        assertEquals(false, vm.isLoadingMore.value)
        more.complete(Unit)
        assertEquals(listOf("rina"), vm.ids(), "a plain row is never appended to a filtered list")
    }

    @Test
    fun `a search clears the retry footer of a failed page`() {
        val flow = FakeConversationsFlow()
        flow.responder = { query, cursor ->
            if (cursor != null) ConversationListOutcome.NetworkError else page(query ?: "plain", next = "c2")
        }
        val vm = ConversationListViewModel(flow)
        vm.onLoadMore()
        assertEquals(true, vm.loadMoreError.value)
        vm.searchNow("rina")
        assertEquals(false, vm.loadMoreError.value)
    }

    @Test
    fun `the field stops at 60 characters`() {
        val flow = searchableFlow()
        val vm = ConversationListViewModel(flow)
        // Characters, not UTF-16 units: an emoji is two units.
        vm.searchNow("\uD83D\uDE00".repeat(61))
        assertEquals("\uD83D\uDE00".repeat(60), vm.searchText.value)
        assertEquals("\uD83D\uDE00".repeat(60) to null, flow.calls.last())
    }

    // chat-bottom-nav-section § "A changed unread-conversation count that exceeds the loaded unread rows re-reads the list"

    private fun unreadList(vararg rows: Pair<String, Int>) =
        ConversationListOutcome.Loaded(rows.map { (id, unread) -> item(id, unread) }, nextCursor = null)

    @Test
    fun `the first count report is only recorded`() {
        val flow = FakeConversationsFlow(outcome = unreadList("c1" to 1))
        val vm = ConversationListViewModel(flow)
        vm.onUnreadConversationCount(5)
        assertEquals(1, flow.loadInvocationCount, "the construction load is current")
    }

    @Test
    fun `an unchanged count reads nothing`() {
        val flow = FakeConversationsFlow(outcome = unreadList())
        val vm = ConversationListViewModel(flow)
        vm.onUnreadConversationCount(2)
        vm.onUnreadConversationCount(2)
        assertEquals(1, flow.loadInvocationCount)
    }

    @Test
    fun `a count the loaded unread rows cover reads nothing`() {
        val flow = FakeConversationsFlow(outcome = unreadList("c1" to 3, "c2" to 1, "c3" to 0))
        val vm = ConversationListViewModel(flow)
        vm.onUnreadConversationCount(1)
        vm.onUnreadConversationCount(2)
        assertEquals(1, flow.loadInvocationCount, "two loaded rows have unread messages")
    }

    @Test
    fun `a count re-read keeps the list mounted with no indicator and a failed one keeps the list`() {
        val flow = FakeConversationsFlow(outcome = unreadList("c1" to 1))
        val vm = ConversationListViewModel(flow)
        val refreshing = mutableListOf<Boolean>()
        CoroutineScope(Dispatchers.Main).launch { vm.isRefreshing.collect { refreshing.add(it) } }
        vm.activateUiState()
        vm.onUnreadConversationCount(1)
        val gate = CompletableDeferred<Unit>()
        flow.loadGate = gate
        flow.outcome = unreadList("c2" to 1, "c1" to 1)
        vm.onUnreadConversationCount(2)
        assertEquals(2, flow.loadInvocationCount, "precondition: the count re-read is in flight")
        assertTrue(vm.uiState.value is ConversationListUiState.Content, "the list stays mounted while it is held")
        gate.complete(Unit)
        assertEquals(listOf("c2", "c1"), vm.ids())
        flow.loadGate = null
        flow.outcome = ConversationListOutcome.NetworkError
        vm.onUnreadConversationCount(3)
        assertEquals(3, flow.loadInvocationCount)
        assertEquals(listOf("c2", "c1"), vm.ids(), "a failed count re-read keeps the list")
        assertTrue(vm.uiState.value is ConversationListUiState.Content)
        assertTrue(refreshing.none { it }, "a count re-read never shows the pull indicator")
    }

    @Test
    fun `a drop after reading everything still re-reads`() {
        val flow = FakeConversationsFlow(outcome = unreadList("c1" to 1, "c2" to 2))
        val vm = ConversationListViewModel(flow)
        vm.onUnreadConversationCount(2)
        vm.onThreadOpened("c1")
        vm.onThreadOpened("c2")
        flow.outcome = unreadList("c3" to 1, "c1" to 0, "c2" to 0)
        vm.onUnreadConversationCount(1) // lower than before, but above the zero loaded unread rows
        assertEquals(2, flow.loadInvocationCount)
        assertEquals(listOf("c3", "c1", "c2"), vm.ids())
    }

    @Test
    fun `two rises during an in-flight read queue one trailing re-read whose result is shown`() {
        val flow = FakeConversationsFlow(outcome = unreadList())
        val vm = ConversationListViewModel(flow)
        vm.onUnreadConversationCount(0)
        vm.onResumed()
        val gate = CompletableDeferred<Unit>()
        flow.loadGate = gate
        vm.onResumed() // a silent re-read in flight, answered with the empty list
        flow.outcome = unreadList("c1" to 1)
        vm.onUnreadConversationCount(1)
        flow.outcome = unreadList("c2" to 1, "c1" to 1)
        vm.onUnreadConversationCount(2)
        assertEquals(2, flow.loadInvocationCount, "the reports wait for the read in flight")
        gate.complete(Unit)
        assertEquals(3, flow.loadInvocationCount, "one trailing re-read for both rises")
        assertEquals(listOf("c2", "c1"), vm.ids())
    }

    @Test
    fun `a queued re-read is skipped when the settled list holds the rows`() {
        val flow = FakeConversationsFlow(outcome = unreadList())
        val vm = ConversationListViewModel(flow)
        vm.onUnreadConversationCount(0)
        vm.onResumed()
        flow.outcome = unreadList("c1" to 1, "c2" to 4)
        val gate = CompletableDeferred<Unit>()
        flow.loadGate = gate
        vm.onResumed() // in flight, and its answer already holds both unread rows
        vm.onUnreadConversationCount(2)
        gate.complete(Unit)
        assertEquals(2, flow.loadInvocationCount, "the settled read covered the count")
        assertEquals(listOf("c1", "c2"), vm.ids())
    }

    @Test
    fun `a qualifying report during a load-more queues one trailing re-read`() {
        val flow = FakeConversationsFlow()
        val more = CompletableDeferred<Unit>()
        var rows = listOf(item("a"), item("b"))
        flow.responder = { _, cursor ->
            if (cursor == null) {
                ConversationListOutcome.Loaded(rows, "c2")
            } else {
                more.await()
                page("c")
            }
        }
        val vm = ConversationListViewModel(flow)
        vm.onUnreadConversationCount(0)
        vm.onLoadMore()
        rows = listOf(item("n", 1), item("a"), item("b"))
        vm.onUnreadConversationCount(1)
        assertEquals(listOf<Pair<String?, String?>>(null to null, null to "c2"), flow.calls, "nothing while the page is in flight")
        more.complete(Unit)
        assertEquals(null to null, flow.calls[2], "the trailing re-read starts at page 1")
        assertEquals("n", vm.ids().first())
        assertEquals(1, flow.calls.count { it == null to null } - 1, "exactly one trailing re-read")
    }

    @Test
    fun `a qualifying report during a search read queues one trailing re-read`() {
        val flow = FakeConversationsFlow()
        val search = CompletableDeferred<Unit>()
        var searchRows = listOf(item("rina"))
        flow.responder = { query, _ ->
            if (query == null) {
                page("plain")
            } else {
                val answer = searchRows
                if (flow.calls.size == 2) search.await()
                ConversationListOutcome.Loaded(answer, null)
            }
        }
        val vm = ConversationListViewModel(flow)
        vm.onUnreadConversationCount(0)
        vm.searchNow("rina")
        searchRows = listOf(item("rina", 2))
        vm.onUnreadConversationCount(1)
        vm.onUnreadConversationCount(2)
        assertEquals(2, flow.calls.size, "nothing while the search is in flight")
        search.complete(Unit)
        assertEquals(listOf<Pair<String?, String?>>(null to null, "rina" to null, "rina" to null), flow.calls)
        val shown = (vm.outcome.value as ConversationListOutcome.Loaded).conversations.single()
        assertEquals("rina" to 2, shown.conversation.id to shown.unreadCount, "the trailing re-read keeps the search and shows its result")
    }

    @Test
    fun `a search replaces a re-read queued during a load-more`() {
        val flow = FakeConversationsFlow()
        val more = CompletableDeferred<Unit>()
        val plain = CompletableDeferred<Unit>()
        flow.responder = { query, cursor ->
            when {
                cursor != null -> {
                    withContext(NonCancellable) { more.await() }
                    page("c")
                }
                query == null && flow.calls.size > 1 -> {
                    withContext(NonCancellable) { plain.await() }
                    ConversationListOutcome.Loaded(listOf(item("n", 1), item("a")), null)
                }
                query == null -> ConversationListOutcome.Loaded(listOf(item("a"), item("b")), "c2")
                else -> page(query)
            }
        }
        val vm = ConversationListViewModel(flow)
        vm.onUnreadConversationCount(0)
        vm.onLoadMore()
        vm.onUnreadConversationCount(1)
        vm.searchNow("rina")
        plain.complete(Unit)
        more.complete(Unit)
        assertEquals(listOf<Pair<String?, String?>>(null to null, null to "c2", "rina" to null), flow.calls, "no plain re-read starts")
        assertEquals(listOf("rina"), vm.ids(), "a plain list never lands under the search")
    }

    @Test
    fun `a pull replaces a re-read queued during a load-more`() {
        val flow = FakeConversationsFlow()
        val more = CompletableDeferred<Unit>()
        val pull = CompletableDeferred<Unit>()
        flow.responder = { _, cursor ->
            when {
                cursor != null -> {
                    more.await()
                    page("c")
                }
                flow.calls.size > 1 -> {
                    pull.await()
                    ConversationListOutcome.Loaded(listOf(item("n", 1), item("a")), null)
                }
                else -> ConversationListOutcome.Loaded(listOf(item("a"), item("b")), "c2")
            }
        }
        val vm = ConversationListViewModel(flow)
        vm.onUnreadConversationCount(0)
        vm.onLoadMore()
        vm.onUnreadConversationCount(1)
        vm.reload()
        assertEquals(listOf<Pair<String?, String?>>(null to null, null to "c2", null to null), flow.calls, "one page-1 read")
        assertEquals(true, vm.isRefreshing.value)
        pull.complete(Unit)
        assertEquals(false, vm.isRefreshing.value, "the indicator ends with the one read")
        assertEquals("n", vm.ids().first())
        assertEquals(3, flow.calls.size, "no trailing re-read: the pull covers the count")
    }

    @Test
    fun `a change of the open conversation re-reads silently and an unchanged one reads nothing`() {
        val flow = FakeConversationsFlow(outcome = unreadList("c1" to 2, "c2" to 1))
        val vm = ConversationListViewModel(flow)
        vm.activateUiState()
        vm.onOpenConversation(null)
        assertEquals(1, flow.loadInvocationCount, "no conversation open, as on a phone")

        flow.loadGate = CompletableDeferred()
        vm.onOpenConversation(OpenConversation("c1", changes = 0))
        assertEquals(2, flow.loadInvocationCount)
        assertEquals(false, vm.isRefreshing.value, "silent")
        flow.loadGate?.complete(Unit)
        flow.loadGate = null
        // The server may not have the mark-read yet; the user is looking at the messages.
        assertEquals(mapOf("c1" to 0, "c2" to 1), vm.unreadById(), "the open row is never unread")

        vm.onOpenConversation(OpenConversation("c1", changes = 0))
        assertEquals(2, flow.loadInvocationCount, "the same report")
        vm.onOpenConversation(OpenConversation("c1", changes = 1))
        assertEquals(3, flow.loadInvocationCount, "read, or a message sent")
        vm.onOpenConversation(null)
        assertEquals(4, flow.loadInvocationCount, "closed")
        assertEquals(mapOf("c1" to 2, "c2" to 1), vm.unreadById(), "from here the server's count counts")
    }

    @Test
    fun `changes during a read queue one trailing re-read`() {
        val flow = FakeConversationsFlow(outcome = unreadList("c1" to 0))
        val vm = ConversationListViewModel(flow)
        val gate = CompletableDeferred<Unit>()
        flow.loadGate = gate
        vm.onResumed()
        vm.onResumed()
        assertEquals(2, flow.loadInvocationCount, "a silent re-read is in flight")
        vm.onOpenConversation(OpenConversation("c1", changes = 1))
        vm.onOpenConversation(OpenConversation("c1", changes = 2))
        assertEquals(2, flow.loadInvocationCount, "one read at a time")
        flow.loadGate = null
        gate.complete(Unit)
        assertEquals(3, flow.loadInvocationCount, "exactly one follows")
    }

    // Activates the WhileSubscribed(5000) uiState share (on the Unconfined Main) so uiState.value reflects
    // the projected state in these synchronous tests; the collector is abandoned at test end (no runTest).
    private fun ConversationListViewModel.activateUiState() {
        CoroutineScope(Dispatchers.Main).launch { uiState.collect {} }
    }
}
