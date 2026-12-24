package id.nearyou.app.screens.chat

import androidx.lifecycle.ViewModelStore
import id.nearyou.app.chat.ChatMessageDto
import id.nearyou.app.chat.ChatThreadOutcome
import id.nearyou.app.chat.FakeChatFlow
import id.nearyou.app.chat.FakeChatRealtimeSubscriber
import id.nearyou.app.chat.PendingPostEmbed
import id.nearyou.app.chat.SendOutcome
import id.nearyou.app.chat.ViewerIdProvider
import id.nearyou.app.data.block.FakeBlockSubmitter
import id.nearyou.app.data.report.FakeReportSubmitter
import id.nearyou.app.data.report.ReportOutcome
import id.nearyou.app.data.report.ReportReasonCategory
import id.nearyou.app.data.report.ReportSubmitter
import id.nearyou.app.data.report.ReportTargetType
import id.nearyou.app.infra.supabaserealtime.ChatMessageInbound
import id.nearyou.app.infra.supabaserealtime.ChatRealtimeEvent
import id.nearyou.app.infra.supabaserealtime.ChatRealtimeRejoined
import id.nearyou.app.infra.supabaserealtime.ChatRealtimeSubscriber
import id.nearyou.app.infra.supabaserealtime.EmbeddedPostSnapshot
import id.nearyou.app.infra.supabaserealtime.ReadReceiptInbound
import id.nearyou.app.post.FakePostEditFlow
import id.nearyou.app.post.PostRefreshOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

private const val CONV = "11111111-1111-1111-1111-111111111111"
private const val VIEWER = "22222222-2222-2222-2222-222222222222"
private const val OTHER = "33333333-3333-3333-3333-333333333333"
private const val SERVER_MSG = "44444444-4444-4444-4444-444444444444"
private const val MSG_ID = "55555555-5555-5555-5555-555555555555"
private const val POST_A = "66666666-6666-6666-6666-666666666666"
private const val POST_B = "77777777-7777-7777-7777-777777777777"
private const val POST_C = "88888888-8888-8888-8888-888888888888"
private const val POST_D = "99999999-9999-9999-9999-999999999999"
private const val SHARED_EDITED_AT = "2026-06-01T09:00:00Z"
private const val EDITED_LATER = "2026-06-02T09:00:00Z"

@OptIn(ExperimentalCoroutinesApi::class, ExperimentalUuidApi::class)
class ChatThreadViewModelTest {
    private fun dto(
        id: String,
        sender: String = OTHER,
        content: String? = "c",
        createdAt: String = "2026-06-01T10:00:00Z",
        redactedAt: String? = null,
    ) = ChatMessageDto(id = id, conversationId = CONV, senderId = sender, content = content, createdAt = createdAt, redactedAt = redactedAt)

    private fun snapshot(editedAt: String? = SHARED_EDITED_AT) =
        EmbeddedPostSnapshot(
            authorUsername = "raka",
            authorDisplayName = "Raka",
            content = "halo",
            cityName = "Jakarta",
            createdAt = "2026-06-01T08:00:00Z",
            editedAt = editedAt,
        )

    // An embed-only message sharing [postId] (null = the source post was deleted, snapshot kept).
    private fun embedDto(
        id: String,
        postId: String?,
        sharedEditedAt: String? = SHARED_EDITED_AT,
        createdAt: String = "2026-06-01T10:00:00Z",
        redactedAt: String? = null,
    ) = dto(id, content = null, createdAt = createdAt, redactedAt = redactedAt)
        .copy(embeddedPostId = postId, embeddedPostSnapshot = snapshot(sharedEditedAt))

    private fun inbound(
        id: String,
        sender: String = OTHER,
        content: String? = "c",
        createdAt: String = "2026-06-01T11:00:00Z",
        redactedAt: String? = null,
    ) = ChatMessageInbound(
        id = Uuid.parse(id),
        conversationId = Uuid.parse(CONV),
        senderId = Uuid.parse(sender),
        content = content,
        createdAt = Instant.parse(createdAt),
        redactedAt = redactedAt?.let { Instant.parse(it) },
    )

    private fun vm(
        flow: FakeChatFlow,
        subscriber: ChatRealtimeSubscriber,
        reportSubmitter: ReportSubmitter = FakeReportSubmitter(),
        postEditFlow: FakePostEditFlow = FakePostEditFlow(),
        deletedPostIds: StateFlow<Set<String>> = MutableStateFlow(emptySet()),
        viewerIdProvider: ViewerIdProvider = ViewerIdProvider { VIEWER },
        pendingEmbed: PendingPostEmbed? = null,
    ) = ChatThreadViewModel(
        conversationId = CONV,
        flow = flow,
        chatRealtimeSubscriber = subscriber,
        viewerIdProvider = viewerIdProvider,
        reportSubmitter = reportSubmitter,
        postEditFlow = postEditFlow,
        nowIso = { "2026-06-01T12:00:00Z" },
        resubscribeDelayMillis = 3000L,
        deletedPostIds = deletedPostIds,
        pendingEmbed = pendingEmbed,
        blockSubmitter = FakeBlockSubmitter(),
        partnerDisplayName = "Dewi Lestari",
        partnerUsername = "dewi",
        partnerIsPremium = false,
    )

    private fun test(block: suspend TestScope.() -> Unit) =
        runTest {
            Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
            try {
                block()
            } finally {
                Dispatchers.resetMain()
            }
        }

    // Cancels the VM's viewModelScope (the stateIn share + the realtime loop) the same path Nav3 takes on
    // route pop — within the test body while Main is still the test dispatcher, so the WhileSubscribed share
    // is dead before runTest's end-of-test drain (else its stop is scheduled onto a reset Main; the same
    // teardown realtimeFailureLeavesThreadRestUsable does inline).
    // The screen reports ON_RESUME: mark-read runs only while the thread is shown.
    private fun ChatThreadViewModel.shown(): ChatThreadViewModel = apply { onScreenShown() }

    private fun ChatThreadViewModel.tearDown() {
        ViewModelStore().apply {
            put("vm", this@tearDown)
            clear()
        }
    }

    // Found while fixing #565: once the older pages are exhausted, a resync (pull-to-refresh) must not rewind
    // paging to the second page. The first row heads its day chip only once no older page remains (startsDay).
    @Test
    fun resyncAfterPagingToTheEnd_doesNotRewindPaging_andTheFirstDayChipTracksTheCursor() =
        test {
            val flow =
                FakeChatFlow(
                    listOf(
                        ChatThreadOutcome.Loaded(listOf(dto("m2")), "older-cursor"),
                        ChatThreadOutcome.Loaded(listOf(dto("m1")), null),
                        ChatThreadOutcome.Loaded(listOf(dto("m2")), "older-cursor"),
                    ),
                )
            val viewModel = vm(flow, FakeChatRealtimeSubscriber())
            advanceUntilIdle()
            assertFalse(viewModel.rows.value.first().startsDay, "the first page has an older page behind it: no chip yet")
            viewModel.loadOlder()
            advanceUntilIdle()
            assertTrue(viewModel.rows.value.first().startsDay, "the last older page ends paging: the first row heads its day")

            viewModel.retry()
            advanceUntilIdle()
            assertTrue(viewModel.rows.value.first().startsDay, "a resync does not restore the exhausted cursor")
            val fetches = flow.loadHistoryCount
            viewModel.loadOlder()
            advanceUntilIdle()
            assertEquals(fetches, flow.loadHistoryCount, "no older fetch once paged to the end")
            viewModel.tearDown()
        }

    @Test
    fun inboundNewIdAppends() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(dto("m1")), null)))
            val viewModel = vm(flow, sub)
            advanceUntilIdle()
            sub.emit(inbound(MSG_ID))
            advanceUntilIdle()
            assertEquals(listOf("m1", MSG_ID), viewModel.rows.value.map { it.id })
        }

    @Test
    fun inboundExistingIdCollapses() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(dto(MSG_ID)), null)))
            val viewModel = vm(flow, sub)
            advanceUntilIdle()
            sub.emit(inbound(MSG_ID))
            advanceUntilIdle()
            assertEquals(1, viewModel.rows.value.size, "a realtime echo of an existing id dedupes")
        }

    @Test
    fun ownEchoCollapsesOntoOptimisticRow() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val flow =
                FakeChatFlow(
                    historyOutcomes = listOf(ChatThreadOutcome.Loaded(emptyList(), null)),
                    sendOutcome = SendOutcome.Sent(dto(SERVER_MSG, sender = VIEWER, content = "hi")),
                )
            val viewModel = vm(flow, sub)
            advanceUntilIdle()
            viewModel.send("hi")
            advanceUntilIdle()
            // The optimistic row reconciled to the server id; a realtime echo of that id collapses (D6 —
            // own echoes are NOT dropped, they dedupe).
            sub.emit(inbound(SERVER_MSG, sender = VIEWER, content = "hi"))
            advanceUntilIdle()
            assertEquals(1, viewModel.rows.value.size, "optimistic + server-id echo = one row")
            assertTrue(viewModel.rows.value.single().isOwn)
        }

    @Test
    fun redactionInboundFlipsExistingRow() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(dto(MSG_ID, content = "secret")), null)))
            val viewModel = vm(flow, sub)
            advanceUntilIdle()
            sub.emit(inbound(MSG_ID, content = null, redactedAt = "2026-06-02T00:00:00Z"))
            advanceUntilIdle()
            val row = viewModel.rows.value.single()
            assertTrue(row.isRedacted)
            assertNull(row.content)
        }

    @Test
    fun resubscribeFiresRestResyncAndDedupesOverlap() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            // Initial page has m1; the resync page has m1 (overlap) + m2.
            val flow =
                FakeChatFlow(
                    listOf(
                        ChatThreadOutcome.Loaded(listOf(dto("m1")), null),
                        ChatThreadOutcome.Loaded(listOf(dto("m1"), dto("m2", createdAt = "2026-06-01T10:05:00Z")), null),
                    ),
                )
            val viewModel = vm(flow, sub)
            advanceUntilIdle()
            assertEquals(1, flow.loadHistoryCount)
            assertEquals(1, sub.subscribeCount)

            sub.endCurrentSubscription()
            advanceTimeBy(3001L)
            advanceUntilIdle()

            assertEquals(2, flow.loadHistoryCount, "a re-subscribe triggers a REST first-page resync (no-outbox recovery)")
            assertEquals(2, sub.subscribeCount, "the subscription re-establishes")
            assertEquals(listOf("m1", "m2"), viewModel.rows.value.map { it.id }, "the overlap dedupes by id")
        }

    // refresh-signout-only-on-rejection (design D5): while every attempt fails, an open chat asks our server less and
    // less often. The eighth attempt delivers an event before it fails, so the pause starts again at the bottom.
    @Test
    fun reconnectPauseDoublesUpToAMinute_andStartsAgainAfterAMessage() = assertPauseResetsAfter(inbound(MSG_ID))

    // chat-read-receipts: a read receipt proves the connection works just as a message does.
    @Test
    fun reconnectPauseStartsAgainAfterAReadReceipt() = assertPauseResetsAfter(receipt(OTHER, t1))

    // A rejoin proves it too. It also loads the first page once beside the subscription.
    @Test
    fun reconnectPauseStartsAgainAfterARejoin() = assertPauseResetsAfter(ChatRealtimeRejoined, extraLoads = 1)

    private fun assertPauseResetsAfter(
        event: ChatRealtimeEvent,
        extraLoads: Int = 0,
    ) = test {
        val attempts = mutableListOf<Long>()
        val sub =
            object : ChatRealtimeSubscriber {
                override fun subscribe(conversationId: Uuid): Flow<ChatRealtimeEvent> =
                    flow {
                        attempts += currentTime
                        if (attempts.size == 8) emit(event)
                        throw RuntimeException("realtime transport failure")
                    }
            }
        val flow = FakeChatFlow()
        val viewModel = vm(flow, sub)
        advanceTimeBy(300_000L)
        viewModel.tearDown()

        val pauses = attempts.zipWithNext { previous, next -> next - previous }
        assertEquals(listOf(3L, 6L, 12L, 24L, 48L, 60L, 60L, 3L, 6L, 12L, 24L), pauses.map { it / 1000 })
        assertEquals(attempts.size + extraLoads, flow.loadHistoryCount, "the history reload waits for the same pause")
    }

    @Test
    fun onClearedCancelsTheSubscription() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(emptyList(), null)))
            val viewModel = vm(flow, sub)
            advanceUntilIdle()
            assertTrue(sub.active, "collection started on construction")
            // ViewModel.clear() is internal; clearing the store the VM is registered in invokes it
            // (→ onCleared → viewModelScope cancellation), the same path Nav3 takes on route pop.
            val store = ViewModelStore()
            store.put("chatThread", viewModel)
            store.clear()
            advanceUntilIdle()
            assertFalse(sub.active, "onCleared cancels viewModelScope → the subscription collection stops")
        }

    @Test
    fun aMessageOnItsWay_isStillSent_whenTheThreadCloses() =
        test {
            val flow = FakeChatFlow().apply { sendGate = CompletableDeferred() }
            val viewModel = vm(flow, FakeChatRealtimeSubscriber())
            advanceUntilIdle()
            viewModel.send("halo")
            viewModel.tearDown()
            flow.sendGate?.complete(Unit)
            advanceUntilIdle()
            assertEquals(1, flow.sendCompletedCount)
        }

    @Test
    fun realtimeFailureLeavesThreadRestUsable() =
        test {
            val sub = FakeChatRealtimeSubscriber().apply { failNextSubscribe = true }
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(dto("m1")), null)))
            val viewModel = vm(flow, sub)
            // runCurrent (NOT advanceUntilIdle) so the 3000ms re-subscribe backoff stays pending — we
            // observe the post-failure REST-only state, not the eventual re-subscribe.
            testScheduler.runCurrent()
            // The realtime subscribe threw, but REST history loaded and send still works — no error chrome.
            assertTrue(viewModel.historyOutcome.value is ChatThreadOutcome.Loaded)
            assertFalse(sub.active)
            viewModel.send("hi")
            testScheduler.runCurrent()
            assertEquals(1, flow.sendCount, "send still maps via REST despite the realtime failure")
            // Tear down the VM so the pending re-subscribe backoff coroutine is cancelled before runTest's
            // end-of-test drain (else it resumes the delay under Main.immediate and trips the dispatcher).
            ViewModelStore().apply {
                put("vm", viewModel)
                clear()
            }
        }

    // chat-realtime-join-recovery: the subscriber ends its flow when a join fails, and the next one is live.
    @Test
    fun aFailedSubscriptionRecoversByItself() =
        test {
            val sub = FakeChatRealtimeSubscriber().apply { failNextSubscribe = true }
            val viewModel = vm(FakeChatFlow(), sub)
            testScheduler.runCurrent()
            assertFalse(sub.active)

            advanceTimeBy(3_001L)
            assertEquals(2, sub.subscribeCount, "one new subscription after the pause, without a reopen or a tap")
            sub.emit(inbound(MSG_ID))
            testScheduler.runCurrent()
            assertEquals(listOf(MSG_ID), viewModel.rows.value.map { it.id })
            viewModel.tearDown()
        }

    @Test
    fun blockedSendSurfacesBlockedOutcomeAndDropsOptimisticRow() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val flow =
                FakeChatFlow(
                    historyOutcomes = listOf(ChatThreadOutcome.Loaded(emptyList(), null)),
                    sendOutcome = SendOutcome.Blocked,
                )
            val viewModel = vm(flow, sub)
            advanceUntilIdle()
            viewModel.send("hi")
            advanceUntilIdle()
            assertEquals(SendOutcome.Blocked, viewModel.sendOutcome.value)
            assertTrue(viewModel.rows.value.isEmpty(), "a blocked send drops the optimistic bubble")
        }

    // cap-upsell-parity (mobile-chat § "A rate-limited send shows the chat cap upsell"): the 429 drops the
    // optimistic bubble (not accepted), holds the RateLimited one-shot for the cap dialog, and
    // clearSendOutcome() — every dialog dismissal path — clears it.
    @Test
    fun rateLimitedSendHoldsTheCapOutcomeDropsTheBubbleAndClears() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val flow =
                FakeChatFlow(
                    historyOutcomes = listOf(ChatThreadOutcome.Loaded(emptyList(), null)),
                    sendOutcome = SendOutcome.RateLimited(retryAfterSeconds = 1_140),
                )
            val viewModel = vm(flow, sub)
            advanceUntilIdle()
            viewModel.send("halo")
            advanceUntilIdle()
            assertEquals(SendOutcome.RateLimited(retryAfterSeconds = 1_140), viewModel.sendOutcome.value)
            assertTrue(viewModel.rows.value.isEmpty(), "a rate-limited send drops the optimistic bubble")
            viewModel.clearSendOutcome()
            assertEquals(null, viewModel.sendOutcome.value, "dismissing the cap dialog clears the one-shot")
        }

    // #494: a failed send (transport / 5xx) holds the outcome the bar renders as network-retry, and a retry
    // re-sends through the same path.
    @Test
    fun networkErrorSendHoldsRetryOutcomeAndARetrySendsAgain() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val flow =
                FakeChatFlow(
                    historyOutcomes = listOf(ChatThreadOutcome.Loaded(emptyList(), null)),
                    sendOutcome = SendOutcome.NetworkError,
                )
            val viewModel = vm(flow, sub)
            advanceUntilIdle()
            viewModel.send("halo")
            advanceUntilIdle()
            assertEquals(SendOutcome.NetworkError, viewModel.sendOutcome.value)
            assertEquals(SendBarState.NetworkRetry, sendBarState(viewModel.sendOutcome.value, viewModel.sendInFlight.value))
            assertTrue(viewModel.rows.value.isEmpty(), "the failed optimistic bubble is dropped")
            flow.sendOutcome = SendOutcome.Sent(dto(SERVER_MSG, sender = VIEWER, content = "halo"))
            viewModel.send("halo")
            advanceUntilIdle()
            assertEquals(2, flow.sendCount, "the retry re-sends via REST")
            assertEquals(listOf(SERVER_MSG), viewModel.rows.value.map { it.id })
            assertEquals(SendBarState.Idle, sendBarState(viewModel.sendOutcome.value, viewModel.sendInFlight.value))
        }

    // --- pull-to-refresh (#494, mobile-design-system § "Canonical list loading and refresh pattern") ---

    @Test
    fun retryShowsRefreshingOverRetainedContentThenClears() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(dto("m1")), null)))
            val viewModel = vm(flow, sub)
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            assertFalse(viewModel.isRefreshing.value, "the initial load is not a refresh")
            val loadsBefore = flow.loadHistoryCount
            val gate = CompletableDeferred<Unit>()
            flow.historyGate = gate
            viewModel.retry()
            testScheduler.runCurrent()
            assertTrue(viewModel.isRefreshing.value, "a pull shows the refresh indicator")
            assertTrue(viewModel.uiState.value is ChatThreadUiState.Content, "the thread stays mounted during the refresh")
            viewModel.retry()
            testScheduler.runCurrent()
            assertEquals(loadsBefore + 1, flow.loadHistoryCount, "a second pull while refreshing is ignored")
            gate.complete(Unit)
            advanceUntilIdle()
            assertFalse(viewModel.isRefreshing.value, "the indicator clears when the resync lands")
            viewModel.tearDown()
        }

    @Test
    fun retryFromErrorRetainsErrorWhileRefreshingThenShowsContent() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val flow =
                FakeChatFlow(
                    listOf(ChatThreadOutcome.NetworkError, ChatThreadOutcome.Loaded(listOf(dto("m1")), null)),
                )
            val viewModel = vm(flow, sub)
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            assertEquals(ChatThreadUiState.Error, viewModel.uiState.value)
            val gate = CompletableDeferred<Unit>()
            flow.historyGate = gate
            viewModel.retry()
            testScheduler.runCurrent()
            assertTrue(viewModel.isRefreshing.value)
            assertEquals(ChatThreadUiState.Error, viewModel.uiState.value, "a refresh from Error retains Error (no skeleton flash)")
            gate.complete(Unit)
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value is ChatThreadUiState.Content)
            assertFalse(viewModel.isRefreshing.value)
            viewModel.tearDown()
        }

    @Test
    fun retryDuringInitialLoadIsANoOp() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val gate = CompletableDeferred<Unit>()
            val flow = FakeChatFlow(historyGate = gate)
            val viewModel = vm(flow, sub)
            testScheduler.runCurrent()
            viewModel.retry()
            testScheduler.runCurrent()
            assertFalse(viewModel.isRefreshing.value, "no refresh indicator over the initial-load skeleton")
            assertEquals(1, flow.loadHistoryCount, "the initial load is the only fetch")
            gate.complete(Unit)
            advanceUntilIdle()
            viewModel.tearDown()
        }

    // --- single-uiState fold (audit #414): the content uiState delegates to the pure 3-arg projection ---

    @Test
    fun uiStateDelegatesToPureProjectionAfterLoad() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(dto("m1")), null)))
            val viewModel = vm(flow, sub)
            // stateIn(WhileSubscribed) only runs while collected — activate it before reading uiState.value.
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            // The single uiState equals the pure projection over the retained seams (reused, not
            // reimplemented); after the first resync the initial-load flag is false.
            assertEquals(
                chatThreadUiState(viewModel.historyOutcome.value, isInitialLoad = false, rows = viewModel.rows.value),
                viewModel.uiState.value,
                "uiState delegates to chatThreadUiState(historyOutcome, isInitialLoad, rows)",
            )
            assertTrue(viewModel.uiState.value is ChatThreadUiState.Content, "a loaded history with rows projects to Content")
            viewModel.tearDown()
        }

    @Test
    fun uiStateRetainsContentAcrossFreshCollector() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(dto("m1")), null)))
            val viewModel = vm(flow, sub)
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value is ChatThreadUiState.Content, "loaded → Content")
            // The config-change proxy: a FRESH collector on the same entry-scoped VM still sees the retained
            // Content (the VM kept _historyOutcome + _rows), not a reset to Loading.
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            assertTrue(
                viewModel.uiState.value is ChatThreadUiState.Content,
                "a fresh collector still sees the retained Content (not reset to Loading)",
            )
            viewModel.tearDown()
        }

    // --- chat-unread-badge (design D3): the open thread marks the conversation read ---

    @Test
    fun successfulInitialLoadMarksTheThreadReadOnce() =
        test {
            // Load first, then the screen's first resume.
            val loadFirst = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(dto("m1")), null)))
            val first = vm(loadFirst, FakeChatRealtimeSubscriber())
            advanceUntilIdle()
            assertEquals(emptyList(), loadFirst.markReadConversationIds, "not shown yet")
            first.shown()
            advanceUntilIdle()
            assertEquals(listOf(CONV), loadFirst.markReadConversationIds)
            assertEquals(1, loadFirst.loadHistoryCount, "no second history load")
            first.tearDown()

            // The resume first, then the load.
            val gate = CompletableDeferred<Unit>()
            val resumeFirst = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(dto("m1")), null)), historyGate = gate)
            val second = vm(resumeFirst, FakeChatRealtimeSubscriber()).shown()
            advanceUntilIdle()
            assertEquals(emptyList(), resumeFirst.markReadConversationIds, "the load is still in flight")
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf(CONV), resumeFirst.markReadConversationIds)
            assertEquals(1, resumeFirst.loadHistoryCount, "no second history load")
            second.tearDown()
        }

    // tablet-layout: the list beside the thread re-reads on this count, so it rises only once the server has the change.
    @Test
    fun theListChangeCountRisesAfterAMarkReadAndAfterASentMessage() =
        test {
            val gate = CompletableDeferred<Unit>()
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(dto("m1")), null)), markReadGate = gate)
            val viewModel = vm(flow, FakeChatRealtimeSubscriber()).shown()
            advanceUntilIdle()
            assertEquals(0, viewModel.listChanges.value, "the mark-read is still in flight")
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(1, viewModel.listChanges.value)

            viewModel.send("halo")
            advanceUntilIdle()
            assertEquals(2, viewModel.listChanges.value)
            flow.sendOutcome = SendOutcome.NetworkError
            viewModel.send("halo lagi")
            advanceUntilIdle()
            assertEquals(2, viewModel.listChanges.value, "a failed send changed nothing")
            viewModel.tearDown()
        }

    @Test
    fun failedInitialLoadDoesNotMarkRead() =
        test {
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.NetworkError))
            val viewModel = vm(flow, FakeChatRealtimeSubscriber()).shown()
            advanceUntilIdle()
            assertEquals(1, flow.loadHistoryCount, "the failed initial load ran")
            assertEquals(emptyList(), flow.markReadConversationIds)
            viewModel.tearDown()
        }

    @Test
    fun partnerRealtimeMessageMarksTheOpenThreadRead() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(dto("m1")), null)))
            val viewModel = vm(flow, sub).shown()
            advanceUntilIdle()
            sub.emit(inbound(MSG_ID, sender = OTHER))
            advanceUntilIdle()
            assertEquals(listOf(CONV, CONV), flow.markReadConversationIds)
            viewModel.tearDown()
        }

    @Test
    fun ownRealtimeEchoDoesNotMarkRead() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(dto("m1")), null)))
            val viewModel = vm(flow, sub).shown()
            advanceUntilIdle()
            sub.emit(inbound(SERVER_MSG, sender = VIEWER))
            advanceUntilIdle()
            assertTrue(viewModel.rows.value.any { it.id == SERVER_MSG }, "the echo was delivered and merged")
            assertEquals(listOf(CONV), flow.markReadConversationIds, "only the initial load marked read")
            viewModel.tearDown()
        }

    @Test
    fun partnerMessageBeforeTheViewerIdResolvesStillMarksRead() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val viewerGate = CompletableDeferred<Unit>()
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(dto("m1")), null)))
            val gatedViewer =
                ViewerIdProvider {
                    viewerGate.await()
                    VIEWER
                }
            val viewModel = vm(flow, sub, viewerIdProvider = gatedViewer).shown()
            advanceUntilIdle()
            sub.emit(inbound(MSG_ID, sender = OTHER))
            advanceUntilIdle()
            assertEquals(listOf(CONV, CONV), flow.markReadConversationIds, "an inbound before the id resolves counts as the partner's")
            viewerGate.complete(Unit)
            advanceUntilIdle()
            viewModel.tearDown()
        }

    @Test
    fun burstOfPartnerMessagesConflatesIntoOneTrailingMarkRead() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val gate = CompletableDeferred<Unit>()
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(dto("m1")), null)), markReadGate = gate)
            val viewModel = vm(flow, sub).shown()
            advanceUntilIdle()
            assertEquals(1, flow.markReadConversationIds.size, "the initial mark-read is in flight")
            sub.emit(inbound("aaaaaaaa-0000-0000-0000-000000000001"))
            sub.emit(inbound("aaaaaaaa-0000-0000-0000-000000000002"))
            sub.emit(inbound("aaaaaaaa-0000-0000-0000-000000000003"))
            advanceUntilIdle()
            assertEquals(1, flow.markReadConversationIds.size, "triggers during the in-flight call only set the pending flag")
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(2, flow.markReadConversationIds.size, "exactly one trailing call follows the in-flight one")
            viewModel.tearDown()
        }

    @Test
    fun olderPageLoadDoesNotMarkRead() =
        test {
            val flow =
                FakeChatFlow(
                    listOf(
                        ChatThreadOutcome.Loaded(listOf(dto("m2")), "older-cursor"),
                        ChatThreadOutcome.Loaded(listOf(dto("m1")), null),
                    ),
                )
            val viewModel = vm(flow, FakeChatRealtimeSubscriber()).shown()
            advanceUntilIdle()
            viewModel.loadOlder()
            advanceUntilIdle()
            assertEquals(2, flow.loadHistoryCount)
            assertEquals(listOf(CONV), flow.markReadConversationIds, "the older page is history, not new reading")
            viewModel.tearDown()
        }

    @Test
    fun pullToRefreshAndResubscribeResyncsMarkReadAgain() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(dto("m1")), null)))
            val viewModel = vm(flow, sub).shown()
            advanceUntilIdle()
            viewModel.retry()
            advanceUntilIdle()
            assertEquals(2, flow.markReadConversationIds.size, "pull-to-refresh resync marks read")
            sub.endCurrentSubscription()
            advanceTimeBy(3_001L)
            testScheduler.runCurrent()
            assertEquals(3, flow.markReadConversationIds.size, "the resubscribe resync marks read")
            viewModel.tearDown()
        }

    @Test
    fun markReadInFlightCompletesAfterTheThreadIsLeft() =
        test {
            val gate = CompletableDeferred<Unit>()
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(dto("m1")), null)), markReadGate = gate)
            val viewModel = vm(flow, FakeChatRealtimeSubscriber()).shown()
            advanceUntilIdle()
            viewModel.tearDown() // the user backs out while the PATCH is in flight
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(1, flow.markReadCompletedCount, "the must-complete write lands despite the cleared scope")
        }

    // --- mobile-chat § "An open thread marks the conversation read": only while shown ---

    @Test
    fun aPartnerMessageWhileTheAppIsInTheBackgroundWaitsForTheReturn() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(dto("m1")), null)))
            val viewModel = vm(flow, sub).shown()
            advanceUntilIdle()
            assertEquals(1, flow.markReadConversationIds.size, "the initial load marked read")
            viewModel.onScreenHidden() // ON_PAUSE
            sub.emit(inbound(MSG_ID))
            advanceUntilIdle()
            assertEquals(1, flow.markReadConversationIds.size, "no mark while paused")
            assertEquals(1, flow.loadHistoryCount)
            viewModel.onScreenShown() // ON_RESUME
            advanceUntilIdle()
            assertEquals(2, flow.loadHistoryCount, "the resume loads the first page")
            assertEquals(2, flow.markReadConversationIds.size, "exactly one mark follows that load")
            viewModel.tearDown()
        }

    @Test
    fun aPartnerMessageWhileAnotherScreenIsOnTopIsNotMarkedRead() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(dto("m1")), null)))
            val viewModel = vm(flow, sub).shown()
            advanceUntilIdle()
            viewModel.onScreenHidden() // the partner's profile is pushed on top: the thread leaves composition
            sub.emit(inbound(MSG_ID))
            sub.endCurrentSubscription()
            advanceTimeBy(3_001L)
            testScheduler.runCurrent()
            assertEquals(2, flow.loadHistoryCount, "the resubscribe resync loaded")
            assertEquals(1, flow.markReadConversationIds.size, "neither the message nor the resync marked read")
            viewModel.onScreenShown()
            advanceUntilIdle()
            assertEquals(3, flow.loadHistoryCount, "showing the thread again loads the first page once")
            assertEquals(2, flow.markReadConversationIds.size, "and exactly one mark follows it")
            viewModel.tearDown()
        }

    @Test
    fun messagesThatOnlyTheServerHasAreLoadedBeforeTheMark() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val m2 = "aaaaaaaa-0000-0000-0000-000000000002"
            val m3 = "aaaaaaaa-0000-0000-0000-000000000003"
            val flow =
                FakeChatFlow(
                    listOf(
                        ChatThreadOutcome.Loaded(listOf(dto("m0")), null),
                        ChatThreadOutcome.Loaded(
                            listOf(dto("m0"), dto(m2, createdAt = "2026-06-01T11:02:00Z"), dto(m3, createdAt = "2026-06-01T11:03:00Z")),
                            null,
                        ),
                    ),
                )
            val viewModel = vm(flow, sub).shown()
            advanceUntilIdle()
            viewModel.onScreenHidden()
            sub.emit(inbound(MSG_ID)) // M1: the flag is set; then the realtime flow stops delivering
            advanceUntilIdle()
            var rowsAtMark: List<String> = emptyList()
            flow.onMarkRead = { rowsAtMark = viewModel.rows.value.map { it.id } }
            viewModel.onScreenShown()
            advanceUntilIdle()
            assertEquals(2, flow.loadHistoryCount, "the first page loaded before the mark")
            assertEquals(2, flow.markReadConversationIds.size)
            assertTrue(m2 in rowsAtMark && m3 in rowsAtMark, "M2 and M3 were in the rows when the mark was sent")
            viewModel.tearDown()
        }

    // The SDK rejoined on its own after a drop (the flow never failed): what was broadcast meanwhile only the server has.
    private fun rejoinFlow(m2: String) =
        FakeChatFlow(
            listOf(
                ChatThreadOutcome.Loaded(listOf(dto("m0")), null),
                ChatThreadOutcome.Loaded(listOf(dto("m0"), dto(m2, createdAt = "2026-06-01T11:02:00Z")), null),
            ),
        )

    @Test
    fun aRejoinReloadsTheFirstPageAndMarksItReadWhileShown() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val m2 = "aaaaaaaa-0000-0000-0000-000000000002"
            val flow = rejoinFlow(m2)
            val viewModel = vm(flow, sub).shown()
            advanceUntilIdle()
            assertEquals(1, flow.markReadConversationIds.size)
            sub.emit(ChatRealtimeRejoined)
            advanceUntilIdle()
            assertEquals(2, flow.loadHistoryCount, "the rejoin loaded the first page")
            assertEquals(listOf("m0", m2), viewModel.rows.value.map { it.id }, "the message lost in the drop is shown")
            assertEquals(2, flow.markReadConversationIds.size, "that load marks read: the thread is shown")
            assertEquals(1, sub.subscribeCount, "the subscription carries on; no resubscribe")
            viewModel.tearDown()
        }

    // chat-realtime-join-recovery: a thread opened offline has no first page yet when its subscription reports the late join.
    @Test
    fun aThreadOpenedOfflineLoadsWhenItsSubscriptionJoins() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.NetworkError, ChatThreadOutcome.Loaded(listOf(dto("m0")), null)))
            val viewModel = vm(flow, sub)
            advanceUntilIdle()
            assertEquals(ChatThreadOutcome.NetworkError, viewModel.historyOutcome.value)

            sub.emit(ChatRealtimeRejoined)
            advanceUntilIdle()
            assertTrue(viewModel.historyOutcome.value is ChatThreadOutcome.Loaded)
            assertEquals(listOf("m0"), viewModel.rows.value.map { it.id })
            assertEquals(1, sub.subscribeCount)
            viewModel.tearDown()
        }

    @Test
    fun aRejoinWhileHiddenLoadsButTheMarkWaitsForTheReturn() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val m2 = "aaaaaaaa-0000-0000-0000-000000000002"
            val flow = rejoinFlow(m2)
            val viewModel = vm(flow, sub).shown()
            advanceUntilIdle()
            viewModel.onScreenHidden()
            sub.emit(ChatRealtimeRejoined)
            advanceUntilIdle()
            assertEquals(2, flow.loadHistoryCount)
            assertEquals(1, flow.markReadConversationIds.size, "no mark while hidden")
            viewModel.onScreenShown()
            advanceUntilIdle()
            assertEquals(3, flow.loadHistoryCount, "the return loads the first page again before it marks")
            assertEquals(2, flow.markReadConversationIds.size)
            viewModel.tearDown()
        }

    @Test
    fun aFailedLoadOnResumeKeepsThePendingMark() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val flow =
                FakeChatFlow(
                    listOf(
                        ChatThreadOutcome.Loaded(listOf(dto("m1")), null),
                        ChatThreadOutcome.NetworkError,
                        ChatThreadOutcome.Loaded(listOf(dto("m1")), null),
                    ),
                )
            val viewModel = vm(flow, sub).shown()
            advanceUntilIdle()
            viewModel.onScreenHidden()
            sub.emit(inbound(MSG_ID))
            advanceUntilIdle()
            viewModel.onScreenShown()
            advanceUntilIdle()
            assertEquals(2, flow.loadHistoryCount, "the resume loaded")
            assertEquals(1, flow.markReadConversationIds.size, "a failed load marks nothing")
            viewModel.onScreenHidden()
            viewModel.onScreenShown()
            advanceUntilIdle()
            assertEquals(3, flow.loadHistoryCount, "the flag stayed, so the next resume loads again")
            assertEquals(2, flow.markReadConversationIds.size, "and sends exactly one mark")
            viewModel.tearDown()
        }

    @Test
    fun aResumeDuringAFirstPageLoadLetsThatLoadMarkRead() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(dto("m1")), null)))
            val viewModel = vm(flow, sub).shown()
            advanceUntilIdle()
            viewModel.onScreenHidden()
            sub.emit(inbound(MSG_ID))
            val gate = CompletableDeferred<Unit>()
            flow.historyGate = gate
            sub.endCurrentSubscription()
            advanceTimeBy(3_001L)
            testScheduler.runCurrent()
            assertEquals(2, flow.loadHistoryCount, "the resubscribe resync is in flight")
            viewModel.onScreenShown()
            advanceUntilIdle()
            assertEquals(2, flow.loadHistoryCount, "no second history load")
            assertEquals(1, flow.markReadConversationIds.size)
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(2, flow.markReadConversationIds.size, "exactly one mark follows the in-flight load")
            viewModel.tearDown()
        }

    @Test
    fun aResumeWithNothingPendingMarksNothing() =
        test {
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(dto("m1")), null)))
            val viewModel = vm(flow, FakeChatRealtimeSubscriber()).shown()
            advanceUntilIdle()
            viewModel.onScreenHidden()
            viewModel.onScreenShown()
            advanceUntilIdle()
            assertEquals(1, flow.markReadConversationIds.size, "no further mark")
            assertEquals(1, flow.loadHistoryCount, "no history load")
            viewModel.tearDown()
        }

    @Test
    fun aTriggerWhileHiddenNeverBecomesTheTrailingCallOfAnInFlightMark() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val gate = CompletableDeferred<Unit>()
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(dto("m1")), null)), markReadGate = gate)
            val viewModel = vm(flow, sub).shown()
            advanceUntilIdle()
            assertEquals(1, flow.markReadConversationIds.size, "the initial mark is in flight")
            viewModel.onScreenHidden()
            sub.emit(inbound(MSG_ID))
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(1, flow.markReadConversationIds.size, "no trailing call while hidden")
            viewModel.onScreenShown()
            advanceUntilIdle()
            assertEquals(2, flow.loadHistoryCount, "the pending mark loads first on the next show")
            assertEquals(2, flow.markReadConversationIds.size)
            viewModel.tearDown()
        }

    // The trailing call was queued while shown; when the in-flight call returns after the thread came back, it must
    // not run ahead of the resume's first-page load (the server marks everything up to its NOW()).
    @Test
    fun aTrailingMarkQueuedBeforeTheThreadWasHiddenWaitsForTheResumeLoad() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val gate = CompletableDeferred<Unit>()
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(dto("m1")), null)), markReadGate = gate)
            val viewModel = vm(flow, sub).shown()
            advanceUntilIdle()
            assertEquals(1, flow.markReadConversationIds.size, "the initial mark is in flight")
            sub.emit(inbound(MSG_ID)) // shown: queues the trailing call
            advanceUntilIdle()
            viewModel.onScreenHidden()
            sub.emit(inbound(SERVER_MSG, createdAt = "2026-06-01T11:01:00Z")) // hidden: the pending flag
            val resumeLoad = CompletableDeferred<Unit>()
            flow.historyGate = resumeLoad
            viewModel.onScreenShown()
            gate.complete(Unit) // the in-flight call returns before the resume's load does
            advanceUntilIdle()
            assertEquals(1, flow.markReadConversationIds.size, "nothing marks ahead of the resume's load")
            resumeLoad.complete(Unit)
            advanceUntilIdle()
            assertEquals(2, flow.markReadConversationIds.size, "exactly one mark follows that load")
            viewModel.tearDown()
        }

    @Test
    fun aReceiptEventWhileHiddenSetsNoPendingMark() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(dto("m1")), null)))
            val viewModel = vm(flow, sub).shown()
            advanceUntilIdle()
            viewModel.onScreenHidden()
            sub.emit(receipt(OTHER, "2026-06-01T10:00:00Z"))
            advanceUntilIdle()
            viewModel.onScreenShown()
            advanceUntilIdle()
            assertEquals(1, flow.markReadConversationIds.size)
            assertEquals(1, flow.loadHistoryCount)
            viewModel.tearDown()
        }

    // --- chat-read-receipts: the partner read-through and the ticks ---

    private val t1 = "2026-06-01T10:01:00.123456Z"
    private val t2 = "2026-06-01T10:02:00Z"
    private val t3 = "2026-06-01T10:03:00Z"

    private fun receipt(
        reader: String,
        readThrough: String,
    ) = ReadReceiptInbound(Uuid.parse(CONV), Uuid.parse(reader), kotlin.time.Instant.parse(readThrough))

    private fun ChatThreadViewModel.readIds(): List<String> = rows.value.filter { it.isRead }.map { it.id }

    // Own m1 (T1) and m3 (T3), the partner's p2 (T2); [readThrough] is the response's partner_read_through.
    private fun page(readThrough: String?) =
        ChatThreadOutcome.Loaded(
            listOf(dto("m1", sender = VIEWER, createdAt = t1), dto("p2", createdAt = t2), dto("m3", sender = VIEWER, createdAt = t3)),
            null,
            partnerReadThrough = readThrough,
        )

    @Test
    fun noFieldMeansNoTicks() =
        test {
            val viewModel = vm(FakeChatFlow(listOf(page(null))), FakeChatRealtimeSubscriber())
            advanceUntilIdle()
            assertEquals(emptyList(), viewModel.readIds())
            viewModel.tearDown()
        }

    @Test
    fun ownMessagesUpToTheReadThroughAreTicked() =
        test {
            val viewModel = vm(FakeChatFlow(listOf(page(t1))), FakeChatRealtimeSubscriber())
            advanceUntilIdle()
            assertEquals(listOf("m1"), viewModel.readIds(), "m1 (T1) only: never the partner's row, never a later one")
            viewModel.tearDown()
        }

    @Test
    fun aResyncWithoutTheFieldClearsTheTicks() =
        test {
            val viewModel = vm(FakeChatFlow(listOf(page(t3), page(null))), FakeChatRealtimeSubscriber())
            advanceUntilIdle()
            assertEquals(listOf("m1", "m3"), viewModel.readIds())
            viewModel.retry()
            advanceUntilIdle()
            assertEquals(emptyList(), viewModel.readIds())
            viewModel.tearDown()
        }

    @Test
    fun aRefreshDoesNotTakeBackANewerLiveTick() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val flow = FakeChatFlow(listOf(page(null), page(t1)))
            val viewModel = vm(flow, sub)
            advanceUntilIdle()
            val gate = CompletableDeferred<Unit>()
            flow.historyGate = gate
            viewModel.retry()
            sub.emit(receipt(OTHER, t3)) // the live event lands while the refresh is in flight
            advanceUntilIdle()
            assertEquals(listOf("m1", "m3"), viewModel.readIds())
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf("m1", "m3"), viewModel.readIds(), "the refresh's T1 does not lower the held T3")
            viewModel.tearDown()
        }

    @Test
    fun aRefreshWithoutTheFieldDoesNotClearATickThatArrivedDuringIt() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val flow = FakeChatFlow(listOf(page(null), page(null)))
            val viewModel = vm(flow, sub)
            advanceUntilIdle()
            val gate = CompletableDeferred<Unit>()
            flow.historyGate = gate
            viewModel.retry()
            sub.emit(receipt(OTHER, t1))
            advanceUntilIdle()
            assertEquals(listOf("m1"), viewModel.readIds(), "the event applied while the refresh is held")
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf("m1"), viewModel.readIds(), "the held T1 stays")
            viewModel.tearDown()
        }

    @Test
    fun anOlderPageKeepsTheValue() =
        test {
            for (olderValue in listOf<String?>(null, t3)) {
                val older =
                    ChatThreadOutcome.Loaded(
                        listOf(dto("m0", sender = VIEWER, createdAt = "2026-06-01T09:00:00Z")),
                        null,
                        partnerReadThrough = olderValue,
                    )
                val first =
                    ChatThreadOutcome.Loaded(
                        listOf(dto("m1", sender = VIEWER, createdAt = t1), dto("m3", sender = VIEWER, createdAt = t3)),
                        "older-cursor",
                        partnerReadThrough = t1,
                    )
                val viewModel = vm(FakeChatFlow(listOf(first, older)), FakeChatRealtimeSubscriber())
                advanceUntilIdle()
                viewModel.loadOlder()
                advanceUntilIdle()
                assertEquals(listOf("m0", "m1"), viewModel.readIds(), "older value $olderValue: still T1, and m0 <= T1 is ticked")
                viewModel.tearDown()
            }
        }

    @Test
    fun aPendingOrFailedOwnMessageNeverShowsTheTick() =
        test {
            val sendGate = CompletableDeferred<Unit>()
            val flow = FakeChatFlow(listOf(page("2026-06-02T00:00:00Z")), sendGate = sendGate)
            val viewModel = vm(flow, FakeChatRealtimeSubscriber())
            advanceUntilIdle()
            viewModel.send("pending") // the optimistic row keeps its client id while the send is held
            advanceUntilIdle()
            val pending = viewModel.rows.value.single { it.content == "pending" }
            assertTrue(pending.isPending)
            assertFalse(pending.isRead, "an optimistic row is never ticked")
            flow.sendOutcome = SendOutcome.NetworkError
            sendGate.complete(Unit)
            advanceUntilIdle()
            assertTrue(viewModel.rows.value.none { it.content == "pending" && it.isRead }, "a failed send never shows the tick")
            assertEquals(listOf("m1", "m3"), viewModel.readIds())
            viewModel.tearDown()
        }

    @Test
    fun aPartnerReadEventTicksAMessageLive() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val flow = FakeChatFlow(listOf(page(null)))
            val viewModel = vm(flow, sub).shown()
            advanceUntilIdle()
            val loads = flow.loadHistoryCount
            val marks = flow.markReadConversationIds.size
            sub.emit(receipt(OTHER, t1))
            advanceUntilIdle()
            assertEquals(listOf("m1"), viewModel.readIds())
            assertEquals(loads, flow.loadHistoryCount, "no history load")
            assertEquals(marks, flow.markReadConversationIds.size, "no mark-read")
            viewModel.tearDown()
        }

    @Test
    fun theViewersOwnEventIsIgnored() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val viewModel = vm(FakeChatFlow(listOf(page(null))), sub)
            advanceUntilIdle()
            assertTrue(sub.active, "the event reaches the ViewModel")
            sub.emit(receipt(VIEWER, t1))
            advanceUntilIdle()
            assertEquals(emptyList(), viewModel.readIds())
            viewModel.tearDown()
        }

    @Test
    fun anEventBeforeTheViewerIdResolvesIsIgnored() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val viewerGate = CompletableDeferred<Unit>()
            val gatedViewer =
                ViewerIdProvider {
                    viewerGate.await()
                    VIEWER
                }
            val viewModel = vm(FakeChatFlow(listOf(page(null))), sub, viewerIdProvider = gatedViewer)
            advanceUntilIdle()
            assertTrue(sub.active, "the event reaches the ViewModel")
            sub.emit(receipt(OTHER, t3))
            advanceUntilIdle()
            viewerGate.complete(Unit)
            advanceUntilIdle()
            assertTrue(viewModel.rows.value.any { it.isOwn }, "the viewer id resolved")
            assertEquals(emptyList(), viewModel.readIds(), "the early event changed nothing")
            viewModel.tearDown()
        }

    @Test
    fun anOlderEventDoesNotUntick() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val viewModel = vm(FakeChatFlow(listOf(page(null))), sub)
            advanceUntilIdle()
            sub.emit(receipt(OTHER, t3))
            sub.emit(receipt(OTHER, t1))
            advanceUntilIdle()
            assertEquals(listOf("m1", "m3"), viewModel.readIds(), "the held T3 stays")
            viewModel.tearDown()
        }

    // --- mobile-chat-message-report ---

    private fun loadedVm(
        submitter: ReportSubmitter = FakeReportSubmitter(),
        sender: String = OTHER,
    ): ChatThreadViewModel {
        val flow = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(dto(MSG_ID, sender = sender)), null)))
        return vm(flow, FakeChatRealtimeSubscriber(), submitter)
    }

    @Test
    fun onReportMessageClickedSetsTarget() =
        test {
            val viewModel = loadedVm()
            advanceUntilIdle()
            assertNull(viewModel.reportTargetMessageId.value)
            viewModel.onReportMessageClicked(MSG_ID)
            assertEquals(MSG_ID, viewModel.reportTargetMessageId.value)
        }

    @Test
    fun onReportSubmittedSendsChatMessageTargetAndMapsSubmittedToSuccess() =
        test {
            val submitter = FakeReportSubmitter(ReportOutcome.Submitted)
            val viewModel = loadedVm(submitter)
            advanceUntilIdle()
            viewModel.onReportMessageClicked(MSG_ID)
            viewModel.onReportSubmitted(ReportReasonCategory.HARASSMENT, note = "x")
            advanceUntilIdle()
            assertEquals(1, submitter.submitCount)
            assertEquals(ReportTargetType.CHAT_MESSAGE, submitter.lastTarget)
            assertEquals(MSG_ID, submitter.lastTargetId)
            assertEquals(ReportReasonCategory.HARASSMENT, submitter.lastCategory)
            assertEquals("x", submitter.lastNote)
            assertEquals(ChatReportMessage.SUCCESS, viewModel.reportMessage.value)
            assertNull(viewModel.reportTargetMessageId.value, "the dialog closes on submit")
        }

    @Test
    fun duplicateMapsToSuccessAntiEnumeration() =
        test {
            val viewModel = loadedVm(FakeReportSubmitter(ReportOutcome.Duplicate))
            advanceUntilIdle()
            viewModel.onReportMessageClicked(MSG_ID)
            viewModel.onReportSubmitted(ReportReasonCategory.SPAM, note = null)
            advanceUntilIdle()
            assertEquals(ChatReportMessage.SUCCESS, viewModel.reportMessage.value)
        }

    @Test
    fun rateLimitedMapsToRateLimited() =
        test {
            val viewModel = loadedVm(FakeReportSubmitter(ReportOutcome.RateLimited(retryAfterSeconds = 60)))
            advanceUntilIdle()
            viewModel.onReportMessageClicked(MSG_ID)
            viewModel.onReportSubmitted(ReportReasonCategory.SPAM, note = null)
            advanceUntilIdle()
            assertEquals(ChatReportMessage.RATE_LIMITED, viewModel.reportMessage.value)
        }

    @Test
    fun networkErrorMapsToFailed() =
        test {
            val viewModel = loadedVm(FakeReportSubmitter(ReportOutcome.NetworkError))
            advanceUntilIdle()
            viewModel.onReportMessageClicked(MSG_ID)
            viewModel.onReportSubmitted(ReportReasonCategory.SPAM, note = null)
            advanceUntilIdle()
            assertEquals(ChatReportMessage.FAILED, viewModel.reportMessage.value)
        }

    @Test
    fun onReportSubmittedWithNoTargetIsNoOp() =
        test {
            val submitter = FakeReportSubmitter(ReportOutcome.Submitted)
            val viewModel = loadedVm(submitter)
            advanceUntilIdle()
            // No onReportMessageClicked first → defensive no-op.
            viewModel.onReportSubmitted(ReportReasonCategory.SPAM, note = null)
            advanceUntilIdle()
            assertEquals(0, submitter.submitCount, "no target → no submission")
            assertNull(viewModel.reportMessage.value)
        }

    @Test
    fun onReportDialogDismissedClearsTarget() =
        test {
            val viewModel = loadedVm()
            advanceUntilIdle()
            viewModel.onReportMessageClicked(MSG_ID)
            viewModel.onReportDialogDismissed()
            assertNull(viewModel.reportTargetMessageId.value)
        }

    @Test
    fun onReportMessageShownClearsOneShot() =
        test {
            val viewModel = loadedVm(FakeReportSubmitter(ReportOutcome.Submitted))
            advanceUntilIdle()
            viewModel.onReportMessageClicked(MSG_ID)
            viewModel.onReportSubmitted(ReportReasonCategory.SPAM, note = null)
            advanceUntilIdle()
            assertEquals(ChatReportMessage.SUCCESS, viewModel.reportMessage.value)
            viewModel.onReportMessageShown()
            assertNull(viewModel.reportMessage.value)
        }

    @Test
    fun reportPathSendsOnlyMessageIdAndAddsNoDiagnosticLog() =
        test {
            val loggedLines = mutableListOf<String>()
            val submitter = FakeReportSubmitter(ReportOutcome.NetworkError)
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(dto(MSG_ID, sender = OTHER)), null)))
            val viewModel =
                ChatThreadViewModel(
                    conversationId = CONV,
                    flow = flow,
                    chatRealtimeSubscriber = FakeChatRealtimeSubscriber(),
                    viewerIdProvider = ViewerIdProvider { VIEWER },
                    reportSubmitter = submitter,
                    postEditFlow = FakePostEditFlow(),
                    nowIso = { "2026-06-01T12:00:00Z" },
                    resubscribeDelayMillis = 3000L,
                    diagnosticLog = { loggedLines += it },
                    deletedPostIds = MutableStateFlow(emptySet()),
                    blockSubmitter = FakeBlockSubmitter(),
                    partnerDisplayName = "Dewi Lestari",
                    partnerUsername = "dewi",
                    partnerIsPremium = false,
                )
            advanceUntilIdle()
            // Snapshot any (non-report) log lines from init/realtime, then isolate the report action's
            // contribution — a NetworkError report exercises the failure branch (the most likely place a
            // future regression would add a leaky log line).
            val logsBeforeReport = loggedLines.size
            viewModel.onReportMessageClicked(MSG_ID)
            viewModel.onReportSubmitted(ReportReasonCategory.HARASSMENT, note = "secret note")
            advanceUntilIdle()
            // PII discipline: the report carries ONLY the message id as target_id (never the sender id),
            // routes the note to the submitter (the wire reason_note) — and the report path itself emits
            // ZERO diagnostic log lines, so it cannot leak the sender id, the note, or any content. The
            // count-delta assertion is non-vacuous: any log call added on the report path fails it.
            assertEquals(ReportTargetType.CHAT_MESSAGE, submitter.lastTarget)
            assertEquals(MSG_ID, submitter.lastTargetId, "target_id is the message id, never the sender id")
            assertEquals("secret note", submitter.lastNote, "the note is routed to the wire submitter")
            assertEquals(ChatReportMessage.FAILED, viewModel.reportMessage.value)
            assertEquals(logsBeforeReport, loggedLines.size, "the report path adds no diagnostic log line")
            assertTrue(loggedLines.none { it.contains(OTHER) || it.contains("secret note") })
        }

    @Test
    fun reportProceedsForAnyReceivedMessageWithNoClientBlockGuard() =
        test {
            // The chat thread carries no per-message block signal; reporting a received message — even from
            // a sender the viewer has blocked or who is shadow-banned — proceeds (the client applies NO
            // block-exclusion guard on the report path; reports spec). Only the message id is sent.
            val submitter = FakeReportSubmitter(ReportOutcome.Submitted)
            val viewModel = loadedVm(submitter, sender = OTHER)
            advanceUntilIdle()
            viewModel.onReportMessageClicked(MSG_ID)
            viewModel.onReportSubmitted(ReportReasonCategory.HARASSMENT, note = null)
            advanceUntilIdle()
            assertEquals(1, submitter.submitCount, "the report proceeds (no client block guard)")
            assertEquals(ReportTargetType.CHAT_MESSAGE, submitter.lastTarget)
            assertEquals(MSG_ID, submitter.lastTargetId)
            assertEquals(ChatReportMessage.SUCCESS, viewModel.reportMessage.value)
        }

    // --- chat-embed-live-edit-banner: the per-card live edit read ---

    private fun ChatThreadViewModel.bannerById(): Map<String, Boolean> = rows.value.associate { it.id to it.editedSinceShared }

    @Test
    fun liveEditedAtDrivesTheBanner() =
        test {
            val flow =
                FakeChatFlow(
                    listOf(
                        ChatThreadOutcome.Loaded(
                            listOf(
                                embedDto("m1", POST_A),
                                embedDto("m2", POST_B),
                                embedDto("m3", POST_C, sharedEditedAt = null),
                            ),
                            null,
                        ),
                    ),
                )
            val edits =
                FakePostEditFlow(
                    refreshOutcomesByPost =
                        mapOf(
                            // Edited after the share → banner.
                            POST_A to PostRefreshOutcome.Loaded("halo", EDITED_LATER, isAuthor = false),
                            // No edit since the share → no banner.
                            POST_B to PostRefreshOutcome.Loaded("halo", SHARED_EDITED_AT, isAuthor = false),
                            // Unedited at share time, edited since → banner.
                            POST_C to PostRefreshOutcome.Loaded("halo", EDITED_LATER, isAuthor = false),
                        ),
                )
            val viewModel = vm(flow, FakeChatRealtimeSubscriber(), postEditFlow = edits)
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            assertEquals(mapOf("m1" to true, "m2" to false, "m3" to true), viewModel.bannerById())
            val content = viewModel.uiState.value
            assertTrue(content is ChatThreadUiState.Content && content.rows.first().editedSinceShared, "folded into the one uiState")
            viewModel.tearDown()
        }

    @Test
    fun unknownOrNeverEditedLiveStateShowsNoBanner() =
        test {
            val flow =
                FakeChatFlow(
                    listOf(
                        ChatThreadOutcome.Loaded(listOf(embedDto("m1", POST_A), embedDto("m2", POST_B, sharedEditedAt = null)), null),
                    ),
                )
            val edits =
                FakePostEditFlow(
                    refreshOutcomesByPost =
                        mapOf(
                            // Unavailable = a failure or a 404 (the viewer can no longer see the post) → unknown.
                            POST_A to PostRefreshOutcome.Unavailable,
                            // Never edited, then or now.
                            POST_B to PostRefreshOutcome.Loaded("halo", editedAt = null, isAuthor = false),
                        ),
                )
            val viewModel = vm(flow, FakeChatRealtimeSubscriber(), postEditFlow = edits)
            advanceUntilIdle()
            assertEquals(mapOf("m1" to false, "m2" to false), viewModel.bannerById())
            viewModel.tearDown()
        }

    @Test
    fun noBannerWhileTheLiveReadIsInFlight() =
        test {
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(embedDto("m1", POST_A)), null)))
            val gate = CompletableDeferred<Unit>()
            val edits =
                FakePostEditFlow(
                    refreshOutcome = PostRefreshOutcome.Loaded("halo", EDITED_LATER, isAuthor = false),
                    refreshGate = gate,
                )
            val viewModel = vm(flow, FakeChatRealtimeSubscriber(), postEditFlow = edits)
            advanceUntilIdle()
            assertEquals(listOf(POST_A), edits.refreshedPostIds, "the read started")
            assertFalse(viewModel.rows.value.single().editedSinceShared, "in flight = unknown = no banner")
            gate.complete(Unit)
            advanceUntilIdle()
            assertTrue(viewModel.rows.value.single().editedSinceShared)
            viewModel.tearDown()
        }

    @Test
    fun eachSharedPostIsReadOncePerThreadVisit() =
        test {
            val sub = FakeChatRealtimeSubscriber()
            val flow =
                FakeChatFlow(
                    listOf(
                        // First page: two shares of A + one of B, with an older page behind it.
                        ChatThreadOutcome.Loaded(
                            listOf(embedDto("m2", POST_A), embedDto("m3", POST_A), embedDto("m4", POST_B)),
                            "older-cursor",
                        ),
                        // The older page shares A again and a new post C.
                        ChatThreadOutcome.Loaded(
                            listOf(
                                embedDto("m0", POST_C, createdAt = "2026-06-01T09:20:00Z"),
                                embedDto("m1", POST_A, createdAt = "2026-06-01T09:30:00Z"),
                            ),
                            null,
                        ),
                        // A later resync (pull-to-refresh) returns the first page again.
                        ChatThreadOutcome.Loaded(listOf(embedDto("m2", POST_A)), null),
                    ),
                )
            val edits = FakePostEditFlow(refreshOutcome = PostRefreshOutcome.Loaded("halo", EDITED_LATER, isAuthor = false))
            val viewModel = vm(flow, sub, postEditFlow = edits)
            advanceUntilIdle()
            assertEquals(listOf(POST_A, POST_B), edits.refreshedPostIds.sorted(), "the first page reads A and B once each")
            viewModel.loadOlder()
            advanceUntilIdle()
            assertEquals(listOf(POST_A, POST_B, POST_C), edits.refreshedPostIds.sorted(), "an older page reads only its new post C")
            // Realtime messages arrive sharing a new post D, then A again.
            for ((id, post) in listOf(MSG_ID to POST_D, SERVER_MSG to POST_A)) {
                sub.emit(
                    inbound(id, content = null).copy(embeddedPostId = Uuid.parse(post), embeddedPostSnapshot = snapshot()),
                )
            }
            advanceUntilIdle()
            viewModel.retry()
            advanceUntilIdle()
            assertEquals(listOf(POST_A, POST_B, POST_C, POST_D), edits.refreshedPostIds.sorted(), "one read per distinct post")
            assertTrue(viewModel.rows.value.all { it.editedSinceShared }, "every card of A and B shows the banner")
            viewModel.tearDown()
        }

    @Test
    fun deletedSourceAndRedactedEmbedsAreNeverRead() =
        test {
            val flow =
                FakeChatFlow(
                    listOf(
                        ChatThreadOutcome.Loaded(
                            listOf(
                                // Hard-deleted source: snapshot kept, embedded_post_id null.
                                embedDto("m1", postId = null),
                                // Redacted embed: the placeholder renders, never the card.
                                embedDto("m2", POST_A, redactedAt = "2026-06-01T11:00:00Z"),
                            ),
                            null,
                        ),
                    ),
                )
            val edits = FakePostEditFlow(refreshOutcome = PostRefreshOutcome.Loaded("halo", EDITED_LATER, isAuthor = false))
            val viewModel = vm(flow, FakeChatRealtimeSubscriber(), postEditFlow = edits)
            advanceUntilIdle()
            assertTrue(edits.refreshedPostIds.isEmpty(), "no live read for a deleted-source or redacted embed")
            assertEquals(mapOf("m1" to false, "m2" to false), viewModel.bannerById())
            viewModel.tearDown()
        }

    // --- mobile-post-deletion: a post deleted on this device renders its card deleted, without a resync ---

    @Test
    fun aSessionDeletedPostRendersItsCardDeleted_withoutAResync() =
        test {
            val deleted = MutableStateFlow<Set<String>>(emptySet())
            val flow = FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(embedDto("m1", POST_A), embedDto("m2", POST_B)), null)))
            val viewModel = vm(flow, FakeChatRealtimeSubscriber(), deletedPostIds = deleted)
            advanceUntilIdle()
            val loads = flow.loadHistoryCount
            assertEquals(POST_A, viewModel.rows.value.first { it.id == "m1" }.embeddedPostId)

            deleted.value = setOf(POST_A)
            advanceUntilIdle()

            val m1 = viewModel.rows.value.first { it.id == "m1" }
            assertNull(m1.embeddedPostId, "the deleted post's card renders deleted (no navigation)")
            assertTrue(m1.hasEmbeddedPost, "the snapshot still renders")
            assertEquals(POST_B, viewModel.rows.value.first { it.id == "m2" }.embeddedPostId, "other cards are untouched")
            assertEquals(loads, flow.loadHistoryCount, "no REST resync")
            viewModel.tearDown()
        }

    // ---- mobile-post-card-send-message: the pending post embed ----

    private val pending = PendingPostEmbed(POST_A, snapshot())

    @Test
    fun sendWithTextCarriesThePendingEmbed_theOptimisticRowShowsTheCard_andSentClearsIt() =
        test {
            val gate = CompletableDeferred<Unit>()
            val sent = dto(SERVER_MSG, sender = VIEWER, content = "Halo").copy(embeddedPostId = POST_A, embeddedPostSnapshot = snapshot())
            val flow = FakeChatFlow(sendOutcome = SendOutcome.Sent(sent), sendGate = gate)
            val viewModel = vm(flow, FakeChatRealtimeSubscriber(), pendingEmbed = pending)
            advanceUntilIdle()
            assertEquals(pending, viewModel.pendingEmbed.value)

            viewModel.send("Halo")
            advanceUntilIdle()

            assertEquals(listOf<String?>("Halo"), flow.sentContents)
            assertEquals(listOf<String?>(POST_A), flow.sentEmbeddedPostIds)
            val optimistic = viewModel.rows.value.single()
            assertEquals(snapshot(), optimistic.embeddedPostSnapshot, "the optimistic bubble renders the card at once")
            assertEquals(POST_A, optimistic.embeddedPostId)
            assertEquals(pending, viewModel.pendingEmbed.value, "the embed stays pending until the send resolves")

            gate.complete(Unit)
            advanceUntilIdle()
            assertNull(viewModel.pendingEmbed.value, "Sent clears the pending embed")
            viewModel.tearDown()
        }

    @Test
    fun blankInputWithAPendingEmbedSendsAnEmbedOnlyMessage() =
        test {
            val flow = FakeChatFlow()
            val viewModel = vm(flow, FakeChatRealtimeSubscriber(), pendingEmbed = pending)
            advanceUntilIdle()

            viewModel.send("   ")
            advanceUntilIdle()

            assertEquals(listOf<String?>(null), flow.sentContents, "blank text is not sent as content")
            assertEquals(listOf<String?>(POST_A), flow.sentEmbeddedPostIds)
            viewModel.tearDown()
        }

    @Test
    fun dismissingThePendingEmbedDropsItFromTheNextSend() =
        test {
            val flow = FakeChatFlow()
            val viewModel = vm(flow, FakeChatRealtimeSubscriber(), pendingEmbed = pending)
            advanceUntilIdle()

            viewModel.dismissPendingEmbed()
            assertNull(viewModel.pendingEmbed.value)
            viewModel.send("   ")
            advanceUntilIdle()
            assertEquals(0, flow.sendCount, "without the embed a blank send is rejected again")
            viewModel.send("Halo")
            advanceUntilIdle()

            assertEquals(listOf<String?>("Halo"), flow.sentContents)
            assertEquals(listOf<String?>(null), flow.sentEmbeddedPostIds)
            viewModel.tearDown()
        }

    @Test
    fun aFailedSendKeepsThePendingEmbedForTheRetry() =
        test {
            for (outcome in listOf(SendOutcome.NetworkError, SendOutcome.Blocked, SendOutcome.RateLimited(60))) {
                val flow = FakeChatFlow(sendOutcome = outcome)
                val viewModel = vm(flow, FakeChatRealtimeSubscriber(), pendingEmbed = pending)
                advanceUntilIdle()

                viewModel.send("Halo")
                advanceUntilIdle()
                assertEquals(pending, viewModel.pendingEmbed.value, "$outcome keeps the embed")
                viewModel.clearSendOutcome()
                viewModel.send("Halo")
                advanceUntilIdle()

                assertEquals(listOf<String?>(POST_A, POST_A), flow.sentEmbeddedPostIds, "$outcome: the retry carries the post again")
                viewModel.tearDown()
            }
        }

    @Test
    fun aThreadWithoutAPendingEmbedSendsPlainText() =
        test {
            val flow = FakeChatFlow()
            val viewModel = vm(flow, FakeChatRealtimeSubscriber())
            advanceUntilIdle()
            assertNull(viewModel.pendingEmbed.value)

            viewModel.send("   ")
            advanceUntilIdle()
            assertEquals(0, flow.sendCount, "blank input stays rejected")
            viewModel.send("Halo")
            advanceUntilIdle()

            assertEquals(listOf<String?>("Halo"), flow.sentContents)
            assertEquals(listOf<String?>(null), flow.sentEmbeddedPostIds)
            viewModel.tearDown()
        }
}
