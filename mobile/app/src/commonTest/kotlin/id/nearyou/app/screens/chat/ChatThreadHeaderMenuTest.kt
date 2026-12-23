package id.nearyou.app.screens.chat

import androidx.lifecycle.ViewModelStore
import id.nearyou.app.chat.ChatMessageDto
import id.nearyou.app.chat.ChatThreadOutcome
import id.nearyou.app.chat.FakeChatFlow
import id.nearyou.app.chat.FakeChatRealtimeSubscriber
import id.nearyou.app.chat.SendOutcome
import id.nearyou.app.chat.ThreadPartner
import id.nearyou.app.chat.ThreadPartnerOutcome
import id.nearyou.app.chat.ViewerIdProvider
import id.nearyou.app.data.block.BlockOutcome
import id.nearyou.app.data.block.FakeBlockSubmitter
import id.nearyou.app.data.report.FakeReportSubmitter
import id.nearyou.app.data.report.ReportOutcome
import id.nearyou.app.data.report.ReportReasonCategory
import id.nearyou.app.data.report.ReportTargetType
import id.nearyou.app.infra.supabaserealtime.ChatMessageInbound
import id.nearyou.app.infra.supabaserealtime.ChatRealtimeRejoined
import id.nearyou.app.post.FakePostEditFlow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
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
private const val PARTNER = "33333333-3333-3333-3333-333333333333"
private const val MSG = "55555555-5555-5555-5555-555555555555"

/**
 * `chat-thread-header-menu` at the ViewModel: the header's partner read (route first, then the server's; latest read
 * wins; a failed read keeps what the header holds; a masked partner gets nothing), the menu's actions (profile one-shot,
 * block with its guard and after-block state, partner report copy), and the stored-message signal the prompt follows.
 */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalUuidApi::class)
class ChatThreadHeaderMenuTest {
    private fun partner(
        city: String? = "Jakarta Selatan",
        displayName: String = "Dewi Lestari",
        username: String = "dewi",
    ) = ThreadPartnerOutcome.Loaded(ThreadPartner(PARTNER, username, displayName, isPremium = true, locationCity = city))

    private fun message(
        id: String = MSG,
        sender: String = PARTNER,
    ) = ChatMessageDto(id = id, conversationId = CONV, senderId = sender, content = "halo", createdAt = "2026-06-01T10:00:00Z")

    private fun vm(
        flow: FakeChatFlow,
        block: FakeBlockSubmitter = FakeBlockSubmitter(),
        report: FakeReportSubmitter = FakeReportSubmitter(),
        realtime: FakeChatRealtimeSubscriber = FakeChatRealtimeSubscriber(),
    ) = ChatThreadViewModel(
        conversationId = CONV,
        flow = flow,
        chatRealtimeSubscriber = realtime,
        viewerIdProvider = ViewerIdProvider { VIEWER },
        reportSubmitter = report,
        postEditFlow = FakePostEditFlow(),
        nowIso = { "2026-06-01T12:00:00Z" },
        deletedPostIds = MutableStateFlow(emptySet()),
        blockSubmitter = block,
        partnerDisplayName = "Dewi L",
        partnerUsername = "dewi",
        partnerIsPremium = false,
    )

    private fun test(body: suspend TestScope.() -> Unit) =
        runTest {
            Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
            try {
                body()
            } finally {
                Dispatchers.resetMain()
            }
        }

    // Cancels viewModelScope (the realtime loop) while Main is still the test dispatcher.
    private fun ChatThreadViewModel.tearDown() {
        ViewModelStore().apply {
            put("vm", this@tearDown)
            clear()
        }
    }

    private val loadedPage = ChatThreadOutcome.Loaded(emptyList(), null)

    private val routeHeader = ThreadHeader(displayName = "Dewi L", username = "dewi", isPremium = false)

    @Test
    fun theHeaderShowsTheRouteFirstThenTheServerPartner() =
        test {
            val gate = CompletableDeferred<Unit>()
            val flow = FakeChatFlow(partnerOutcomes = listOf(partner()), partnerGates = mutableListOf(gate))
            val viewModel = vm(flow)
            advanceUntilIdle()
            assertEquals(routeHeader, viewModel.chrome.value.header)

            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(
                ThreadHeader("Dewi Lestari", "dewi", isPremium = true, city = "Jakarta Selatan", hasMenu = true),
                viewModel.chrome.value.header,
            )
            viewModel.tearDown()
        }

    @Test
    fun aFailedReadKeepsTheRouteIdentityWithoutAMenuAndARefreshRetries() =
        test {
            val flow =
                FakeChatFlow(
                    historyOutcomes = listOf(ChatThreadOutcome.NetworkError, loadedPage),
                    partnerOutcomes = listOf(ThreadPartnerOutcome.Unavailable, partner()),
                )
            val viewModel = vm(flow)
            advanceUntilIdle()
            assertEquals(routeHeader, viewModel.chrome.value.header)
            assertFalse(viewModel.chrome.value.header.hasMenu)

            viewModel.retry()
            advanceUntilIdle()
            assertEquals(2, flow.loadPartnerCount)
            assertTrue(viewModel.chrome.value.header.hasMenu)
            assertEquals("Jakarta Selatan", viewModel.chrome.value.header.city)
            viewModel.tearDown()
        }

    // section-back-to-home: opened offline, the thread reloads by itself, and with it a partner that was never read.
    @Test
    fun aThreadOpenedOfflineGetsItsCityWhenTheConnectionReturns() =
        test {
            val flow =
                FakeChatFlow(
                    historyOutcomes = listOf(ChatThreadOutcome.NetworkError, loadedPage),
                    partnerOutcomes = listOf(ThreadPartnerOutcome.Unavailable, partner()),
                )
            val realtime = FakeChatRealtimeSubscriber().apply { failNextSubscribe = true }
            val viewModel = vm(flow, realtime = realtime)
            advanceUntilIdle()
            assertEquals(2, flow.loadHistoryCount, "the realtime loop reloaded the page by itself")
            assertEquals("Jakarta Selatan", viewModel.chrome.value.header.city)
            assertTrue(viewModel.chrome.value.header.hasMenu)

            realtime.emit(ChatRealtimeRejoined)
            advanceUntilIdle()
            assertEquals(3, flow.loadHistoryCount)
            assertEquals(2, flow.loadPartnerCount, "a loaded partner is not read again")
            viewModel.tearDown()
        }

    @Test
    fun aPartnerReadInFlightIsAwaitedAndRepeatedOnlyWhenItFailed() =
        test {
            for ((first, reads) in listOf(partner() to 1, ThreadPartnerOutcome.Unavailable to 2)) {
                val gate = CompletableDeferred<Unit>()
                val flow = FakeChatFlow(partnerOutcomes = listOf(first, partner()), partnerGates = mutableListOf(gate))
                val viewModel = vm(flow)
                advanceUntilIdle()
                assertEquals(1, flow.loadHistoryCount)
                assertEquals(1, flow.loadPartnerCount, "the page loaded while the first read is still open")

                gate.complete(Unit)
                advanceUntilIdle()
                assertEquals(reads, flow.loadPartnerCount)
                assertEquals("Jakarta Selatan", viewModel.chrome.value.header.city)
                viewModel.tearDown()
            }
        }

    @Test
    fun aMaskedPartnerFromTheSecondReadGetsNoCity() =
        test {
            val masked = partner(displayName = "Akun Dihapus", username = "akun_dihapus")
            val flow = FakeChatFlow(partnerOutcomes = listOf(ThreadPartnerOutcome.Unavailable, masked))
            val viewModel = vm(flow)
            advanceUntilIdle()
            assertEquals(2, flow.loadPartnerCount)
            val header = viewModel.chrome.value.header
            assertTrue(isMaskedPartner(header.username, header.displayName))
            assertNull(header.city)
            assertFalse(header.hasMenu)
            viewModel.tearDown()
        }

    @Test
    fun aFailedRefreshKeepsTheLoadedPartner() =
        test {
            val flow = FakeChatFlow(partnerOutcomes = listOf(partner(city = "Bandung"), ThreadPartnerOutcome.Unavailable))
            val viewModel = vm(flow)
            advanceUntilIdle()
            viewModel.retry()
            advanceUntilIdle()
            assertEquals(2, flow.loadPartnerCount)
            assertEquals("Bandung", viewModel.chrome.value.header.city)
            assertTrue(viewModel.chrome.value.header.hasMenu)
            viewModel.tearDown()
        }

    @Test
    fun anOlderReadCannotOverwriteANewerOne() =
        test {
            val first = CompletableDeferred<Unit>()
            val second = CompletableDeferred<Unit>()
            val flow =
                FakeChatFlow(
                    partnerOutcomes = listOf(partner(city = "Jakarta Selatan"), partner(city = "Bandung")),
                    partnerGates = mutableListOf(first, second),
                )
            val viewModel = vm(flow)
            advanceUntilIdle()
            viewModel.retry()
            advanceUntilIdle()

            second.complete(Unit)
            advanceUntilIdle()
            assertEquals("Bandung", viewModel.chrome.value.header.city)
            first.complete(Unit)
            advanceUntilIdle()
            assertEquals("Bandung", viewModel.chrome.value.header.city)
            // The first page waited for the replaced read; the newer one already speaks for it.
            assertEquals(2, flow.loadPartnerCount)
            viewModel.tearDown()
        }

    @Test
    fun aMaskedPartnerGetsNoCityAndNoMenu() =
        test {
            val flow = FakeChatFlow(partnerOutcomes = listOf(partner(displayName = "Akun Dihapus", username = "akun_dihapus")))
            val block = FakeBlockSubmitter()
            val report = FakeReportSubmitter()
            val viewModel = vm(flow, block, report)
            advanceUntilIdle()
            val header = viewModel.chrome.value.header
            assertTrue(isMaskedPartner(header.username, header.displayName))
            assertNull(header.city)
            assertFalse(header.hasMenu)

            viewModel.onViewProfileClicked()
            viewModel.onBlockConfirmed()
            viewModel.onPartnerReportSubmitted(ReportReasonCategory.SPAM, null)
            advanceUntilIdle()
            assertNull(viewModel.chrome.value.openProfileUserId)
            assertEquals(0, block.submitCount)
            assertEquals(0, report.submitCount)
            viewModel.tearDown()
        }

    @Test
    fun lihatProfilSetsTheOneShotProfileTargetAndClearsIt() =
        test {
            val viewModel = vm(FakeChatFlow(partnerOutcomes = listOf(partner())))
            advanceUntilIdle()
            viewModel.onViewProfileClicked()
            assertEquals(PARTNER, viewModel.chrome.value.openProfileUserId)
            viewModel.onProfileOpened()
            assertNull(viewModel.chrome.value.openProfileUserId)
            viewModel.tearDown()
        }

    @Test
    fun blockingFromTheMenu() =
        test {
            // The re-read after the block fails: the city must be gone anyway.
            val flow =
                FakeChatFlow(
                    historyOutcomes = listOf(ChatThreadOutcome.Loaded(listOf(message()), null)),
                    partnerOutcomes = listOf(partner(city = "Bandung"), ThreadPartnerOutcome.Unavailable),
                )
            val block = FakeBlockSubmitter(BlockOutcome.Blocked)
            val viewModel = vm(flow, block)
            advanceUntilIdle()

            viewModel.onBlockConfirmed()
            advanceUntilIdle()
            assertEquals(1, block.submitCount)
            assertEquals(PARTNER, block.lastUserId)
            val chrome = viewModel.chrome.value
            assertEquals(ThreadMenuMessage.BLOCK_SUCCESS, chrome.menuMessage)
            assertEquals(SendOutcome.Blocked, viewModel.sendOutcome.value, "the send-blocked banner shows without a send")
            assertEquals(1, viewModel.rows.value.size, "the loaded messages stay")
            assertNull(chrome.header.city)
            assertTrue(chrome.reportOnly, "the menu lists only Laporkan")
            assertEquals(2, flow.loadPartnerCount, "the partner is read again")

            viewModel.onMenuMessageShown()
            assertNull(viewModel.chrome.value.menuMessage)
            viewModel.tearDown()
        }

    // chat-read-receipts: the server shares no read state across a block, so the ticks go with the block.
    @Test
    fun aBlockFromTheMenuClearsTheTicksAtOnce() =
        test {
            val flow =
                FakeChatFlow(
                    historyOutcomes =
                        listOf(
                            ChatThreadOutcome.Loaded(
                                listOf(message(sender = VIEWER)),
                                null,
                                partnerReadThrough = "2026-06-01T10:00:00Z",
                            ),
                        ),
                    partnerOutcomes = listOf(partner()),
                )
            val viewModel = vm(flow, FakeBlockSubmitter(BlockOutcome.Blocked))
            advanceUntilIdle()
            assertEquals(listOf(MSG), viewModel.rows.value.filter { it.isRead }.map { it.id }, "ticked before the block")
            val loads = flow.loadHistoryCount

            viewModel.onBlockConfirmed()
            advanceUntilIdle()
            assertEquals(emptyList(), viewModel.rows.value.filter { it.isRead }.map { it.id })
            assertEquals(loads, flow.loadHistoryCount, "cleared without another history load")
            viewModel.tearDown()
        }

    @Test
    fun aLoadInFlightDuringTheBlockDoesNotBringTheTicksBack() =
        test {
            val ticked = ChatThreadOutcome.Loaded(listOf(message(sender = VIEWER)), null, partnerReadThrough = "2026-06-01T10:00:00Z")
            val flow = FakeChatFlow(historyOutcomes = listOf(ticked), partnerOutcomes = listOf(partner()))
            val viewModel = vm(flow, FakeBlockSubmitter(BlockOutcome.Blocked))
            advanceUntilIdle()
            assertEquals(listOf(MSG), viewModel.rows.value.filter { it.isRead }.map { it.id })
            val refresh = CompletableDeferred<Unit>()
            flow.historyGate = refresh
            viewModel.retry() // a pull-to-refresh whose answer was computed before the block

            viewModel.onBlockConfirmed()
            advanceUntilIdle()
            refresh.complete(Unit)
            advanceUntilIdle()
            assertEquals(emptyList(), viewModel.rows.value.filter { it.isRead }.map { it.id }, "the stale answer is ignored")
            viewModel.tearDown()
        }

    @Test
    fun aReadAfterTheBlockNeverBringsTheCityBack() =
        test {
            val flow = FakeChatFlow(partnerOutcomes = listOf(partner(city = "Bandung")))
            val viewModel = vm(flow, FakeBlockSubmitter(BlockOutcome.Blocked))
            advanceUntilIdle()
            viewModel.onBlockConfirmed()
            advanceUntilIdle()
            assertEquals(2, flow.loadPartnerCount)
            assertNull(viewModel.chrome.value.header.city)
            assertTrue(viewModel.chrome.value.header.hasMenu, "Laporkan stays")
            viewModel.tearDown()
        }

    @Test
    fun aSecondBlockWhileOneIsInFlightIsNotSent() =
        test {
            val gate = CompletableDeferred<Unit>()
            val block = FakeBlockSubmitter(BlockOutcome.Blocked, gate = gate)
            val viewModel = vm(FakeChatFlow(partnerOutcomes = listOf(partner())), block)
            advanceUntilIdle()
            viewModel.onBlockConfirmed()
            viewModel.onBlockConfirmed()
            advanceUntilIdle()
            assertEquals(1, block.submitCount)
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(1, block.submitCount)
            viewModel.tearDown()
        }

    @Test
    fun aFailedOrRateLimitedBlockShowsItsCopy() =
        test {
            val cases =
                listOf(
                    BlockOutcome.RateLimited(30) to ThreadMenuMessage.BLOCK_RATE_LIMITED,
                    BlockOutcome.NetworkError to ThreadMenuMessage.ACTION_FAILED,
                )
            for ((outcome, copy) in cases) {
                val viewModel = vm(FakeChatFlow(partnerOutcomes = listOf(partner())), FakeBlockSubmitter(outcome))
                advanceUntilIdle()
                viewModel.onBlockConfirmed()
                advanceUntilIdle()
                assertEquals(copy, viewModel.chrome.value.menuMessage, "$outcome")
                assertNull(viewModel.sendOutcome.value, "no send-blocked banner after $outcome")
                assertFalse(viewModel.chrome.value.reportOnly)
                assertEquals("Jakarta Selatan", viewModel.chrome.value.header.city)
                viewModel.tearDown()
            }
        }

    @Test
    fun reportingThePartnerFromTheMenu() =
        test {
            val cases =
                listOf(
                    ReportOutcome.Submitted to ThreadMenuMessage.REPORT_SUCCESS,
                    ReportOutcome.Duplicate to ThreadMenuMessage.REPORT_DUPLICATE,
                    ReportOutcome.RateLimited(60) to ThreadMenuMessage.REPORT_RATE_LIMITED,
                    ReportOutcome.NetworkError to ThreadMenuMessage.ACTION_FAILED,
                )
            for ((outcome, copy) in cases) {
                val report = FakeReportSubmitter(outcome)
                val viewModel = vm(FakeChatFlow(partnerOutcomes = listOf(partner())), report = report)
                advanceUntilIdle()
                viewModel.onPartnerReportSubmitted(ReportReasonCategory.SPAM, null)
                advanceUntilIdle()
                assertEquals(ReportTargetType.USER, report.lastTarget)
                assertEquals(PARTNER, report.lastTargetId)
                assertEquals(ReportReasonCategory.SPAM, report.lastCategory)
                assertEquals(copy, viewModel.chrome.value.menuMessage, "$outcome")
                viewModel.tearDown()
            }
        }

    @Test
    fun anOptimisticRowDoesNotTriggerThePrompt() =
        test {
            val sendGate = CompletableDeferred<Unit>()
            val flow = FakeChatFlow(sendGate = sendGate)
            val viewModel = vm(flow)
            advanceUntilIdle()
            viewModel.send("hai")
            advanceUntilIdle()
            assertEquals(1, viewModel.rows.value.size, "the optimistic bubble shows")
            assertFalse(viewModel.chrome.value.hasStoredMessage)
            sendGate.complete(Unit)
            advanceUntilIdle()
            viewModel.tearDown()
        }

    @Test
    fun aStoredMessageFromHistoryOrRealtimeSetsTheSignal() =
        test {
            val fromHistory = vm(FakeChatFlow(listOf(ChatThreadOutcome.Loaded(listOf(message()), null))))
            advanceUntilIdle()
            assertTrue(fromHistory.chrome.value.hasStoredMessage)
            fromHistory.tearDown()

            val realtime = FakeChatRealtimeSubscriber()
            val live = vm(FakeChatFlow(), realtime = realtime)
            advanceUntilIdle()
            assertFalse(live.chrome.value.hasStoredMessage)
            realtime.emit(
                ChatMessageInbound(
                    id = Uuid.parse(MSG),
                    conversationId = Uuid.parse(CONV),
                    senderId = Uuid.parse(PARTNER),
                    content = "halo",
                    createdAt = Instant.parse("2026-06-01T11:00:00Z"),
                    redactedAt = null,
                ),
            )
            advanceUntilIdle()
            assertTrue(live.chrome.value.hasStoredMessage)
            live.tearDown()
        }
}
