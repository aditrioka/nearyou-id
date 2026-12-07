package id.nearyou.app.screens.profile

import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.chat.ChatFlow
import id.nearyou.app.chat.CreateConversationOutcome
import id.nearyou.app.chat.FakeChatFlow
import id.nearyou.app.data.block.BlockOutcome
import id.nearyou.app.data.report.ReportOutcome
import id.nearyou.app.data.report.ReportReasonCategory
import id.nearyou.app.profile.FakeProfileFlow
import id.nearyou.app.profile.FollowToggleOutcome
import id.nearyou.app.profile.ProfileOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class FakeSelfUserIdProvider(private val id: String?) : SelfUserIdProvider {
    override suspend fun selfUserId(): String? = id
}

class ProfileViewModelTest {
    @BeforeTest
    fun setMainDispatcher() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun resetMainDispatcher() {
        Dispatchers.resetMain()
    }

    /** Creates the VM and activates a background collector so the `WhileSubscribed` uiState shares. */
    private fun TestScope.vm(
        flow: FakeProfileFlow = FakeProfileFlow(),
        self: SelfUserIdProvider = FakeSelfUserIdProvider("self-id"),
        target: String? = "u1",
        chat: ChatFlow? = null,
    ): ProfileViewModel {
        val viewModel = ProfileViewModel(flow, self, target, chat)
        backgroundScope.launch { viewModel.uiState.collect {} }
        return viewModel
    }

    @Test
    fun `other-user load resolves Content for the route id`() =
        runTest {
            val flow = FakeProfileFlow(profileOutcome = ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile("u1")))
            val viewModel = vm(flow, target = "u1")
            advanceUntilIdle()
            val phase = assertIs<ProfilePhase.Content>(viewModel.uiState.value.phase)
            assertEquals("u1", phase.profile.userId)
            assertEquals("u1", flow.loadedUserId)
        }

    @Test
    fun `self load with null target resolves the self id from the session`() =
        runTest {
            val flow = FakeProfileFlow(profileOutcome = ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile("self-id", isSelf = true)))
            val viewModel = vm(flow, self = FakeSelfUserIdProvider("self-id"), target = null)
            advanceUntilIdle()
            assertEquals("self-id", flow.loadedUserId)
            val phase = assertIs<ProfilePhase.Content>(viewModel.uiState.value.phase)
            assertTrue(phase.profile.isSelf)
        }

    @Test
    fun `self load with no resolvable id maps to Error`() =
        runTest {
            val viewModel = vm(self = FakeSelfUserIdProvider(null), target = null)
            advanceUntilIdle()
            assertIs<ProfilePhase.Error>(viewModel.uiState.value.phase)
        }

    @Test
    fun `not-found outcome maps to NotFound`() =
        runTest {
            val viewModel = vm(FakeProfileFlow(profileOutcome = ProfileOutcome.NotFound))
            advanceUntilIdle()
            assertIs<ProfilePhase.NotFound>(viewModel.uiState.value.phase)
        }

    @Test
    fun `follow toggles optimistically and persists on success`() =
        runTest {
            val flow =
                FakeProfileFlow(
                    profileOutcome = ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile(followedByViewer = false)),
                    followOutcome = FollowToggleOutcome.Followed,
                )
            val viewModel = vm(flow)
            advanceUntilIdle()
            assertEquals(false, viewModel.uiState.value.followedByViewer)
            viewModel.onToggleFollow()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.followedByViewer)
            assertEquals("u1", flow.followedUserId)
        }

    // profile-post-tabs — the header city is follower-gated on a private profile, so a settled follow re-reads it.
    @Test
    fun `a settled follow re-reads the header once - the gated city appears and the follow stays settled`() =
        runTest {
            val gated = FakeProfileFlow.sampleProfile(followedByViewer = false).copy(locationCity = null)
            val flow = FakeProfileFlow(profileOutcome = ProfileOutcome.Loaded(gated), followOutcome = FollowToggleOutcome.Followed)
            val viewModel = vm(flow)
            advanceUntilIdle()
            flow.profileOutcome = ProfileOutcome.Loaded(gated.copy(locationCity = "Jakarta Pusat"))
            viewModel.onToggleFollow()
            advanceUntilIdle()
            assertEquals(2, flow.loadCalls, "exactly one header re-read after the follow settles")
            val phase = assertIs<ProfilePhase.Content>(viewModel.uiState.value.phase)
            assertEquals("Jakarta Pusat", phase.profile.locationCity)
            assertTrue(viewModel.uiState.value.followedByViewer, "the settled follow is kept")
            assertEquals(true, viewModel.settledFollowedByViewer.value)
        }

    @Test
    fun `a failed follow issues no header re-read`() =
        runTest {
            val flow =
                FakeProfileFlow(
                    profileOutcome = ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile(followedByViewer = false)),
                    followOutcome = FollowToggleOutcome.NetworkError,
                )
            val viewModel = vm(flow)
            advanceUntilIdle()
            viewModel.onToggleFollow()
            advanceUntilIdle()
            assertEquals(1, flow.loadCalls)
        }

    @Test
    fun `unfollow toggles optimistically and settles to not-followed`() =
        runTest {
            val flow =
                FakeProfileFlow(
                    profileOutcome = ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile(followedByViewer = true)),
                    unfollowOutcome = FollowToggleOutcome.Unfollowed,
                )
            val viewModel = vm(flow)
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.followedByViewer)
            viewModel.onToggleFollow()
            advanceUntilIdle()
            assertEquals(false, viewModel.uiState.value.followedByViewer)
            assertEquals("u1", flow.unfollowedUserId)
            assertNull(viewModel.uiState.value.message)
        }

    // profile-post-tabs: the settled follow (the profile lists' re-read input) never shows the optimistic flip.
    @Test
    fun `settledFollowedByViewer is null until load - withheld while a toggle is in flight - then settled`() =
        runTest {
            val flow =
                FakeProfileFlow(
                    profileOutcome = ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile(followedByViewer = false)),
                    followOutcome = FollowToggleOutcome.Followed,
                )
            flow.loadGate = CompletableDeferred()
            val viewModel = vm(flow)
            assertNull(viewModel.settledFollowedByViewer.value, "null before the profile loads")
            flow.loadGate!!.complete(Unit)
            advanceUntilIdle()
            assertEquals(false, viewModel.settledFollowedByViewer.value)

            flow.actionGate = CompletableDeferred()
            viewModel.onToggleFollow()
            assertTrue(viewModel.uiState.value.followedByViewer, "the uiState flips optimistically")
            assertNull(viewModel.settledFollowedByViewer.value, "the settled value is withheld while the POST is in flight")
            flow.actionGate!!.complete(Unit)
            advanceUntilIdle()
            assertEquals(true, viewModel.settledFollowedByViewer.value, "settles once the POST lands")
        }

    @Test
    fun `a failed follow settles back to the prior value`() =
        runTest {
            val flow =
                FakeProfileFlow(
                    profileOutcome = ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile(followedByViewer = false)),
                    followOutcome = FollowToggleOutcome.NetworkError,
                )
            val viewModel = vm(flow)
            advanceUntilIdle()
            viewModel.onToggleFollow()
            advanceUntilIdle()
            assertEquals(false, viewModel.settledFollowedByViewer.value, "a reverted toggle settles to the prior value")
        }

    @Test
    fun `unfollow 429 reverts to followed and surfaces the churn-limit message`() =
        runTest {
            val flow =
                FakeProfileFlow(
                    profileOutcome = ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile(followedByViewer = true)),
                    unfollowOutcome = FollowToggleOutcome.RateLimited(30L),
                )
            val viewModel = vm(flow)
            advanceUntilIdle()
            viewModel.onToggleFollow()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.followedByViewer)
            assertEquals(ProfileMessage.FOLLOW_RATE_LIMITED, viewModel.uiState.value.message)
        }

    @Test
    fun `follow reverts the optimistic flip on a network failure`() =
        runTest {
            val flow =
                FakeProfileFlow(
                    profileOutcome = ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile(followedByViewer = false)),
                    followOutcome = FollowToggleOutcome.NetworkError,
                )
            val viewModel = vm(flow)
            advanceUntilIdle()
            viewModel.onToggleFollow()
            advanceUntilIdle()
            assertEquals(false, viewModel.uiState.value.followedByViewer)
            assertNull(viewModel.uiState.value.message, "a silent revert surfaces no banner")
        }

    @Test
    fun `follow 429 reverts and surfaces the churn-limit message`() =
        runTest {
            val flow =
                FakeProfileFlow(
                    profileOutcome = ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile(followedByViewer = false)),
                    followOutcome = FollowToggleOutcome.RateLimited(30L),
                )
            val viewModel = vm(flow)
            advanceUntilIdle()
            viewModel.onToggleFollow()
            advanceUntilIdle()
            assertEquals(false, viewModel.uiState.value.followedByViewer)
            assertEquals(ProfileMessage.FOLLOW_RATE_LIMITED, viewModel.uiState.value.message)
        }

    @Test
    fun `follow POST 404 maps to the neutral target-unavailable message and reverts`() =
        runTest {
            val flow =
                FakeProfileFlow(
                    profileOutcome = ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile(followedByViewer = false)),
                    followOutcome = FollowToggleOutcome.TargetGone,
                )
            val viewModel = vm(flow)
            advanceUntilIdle()
            viewModel.onToggleFollow()
            advanceUntilIdle()
            assertEquals(false, viewModel.uiState.value.followedByViewer)
            assertEquals(ProfileMessage.TARGET_UNAVAILABLE, viewModel.uiState.value.message)
            assertEquals(false, viewModel.uiState.value.navigateBack, "a failed follow never navigates")
        }

    @Test
    fun `self profile shows no toggle effect - isSelf guards the action`() =
        runTest {
            val flow = FakeProfileFlow(profileOutcome = ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile("self-id", isSelf = true)))
            val viewModel = vm(flow, target = null, self = FakeSelfUserIdProvider("self-id"))
            advanceUntilIdle()
            viewModel.onToggleFollow()
            advanceUntilIdle()
            assertNull(flow.followedUserId, "self read must not issue a follow")
        }

    @Test
    fun `block success surfaces the toast and the navigate-back one-shot`() =
        runTest {
            val flow = FakeProfileFlow(blockOutcome = BlockOutcome.Blocked)
            val viewModel = vm(flow)
            advanceUntilIdle()
            viewModel.onBlockConfirmed()
            advanceUntilIdle()
            assertEquals(ProfileMessage.BLOCK_SUCCESS, viewModel.uiState.value.message)
            assertTrue(viewModel.uiState.value.navigateBack)
            assertEquals("u1", flow.blockedUserId)
            viewModel.onNavigatedBack()
            assertEquals(false, viewModel.uiState.value.navigateBack)
        }

    @Test
    fun `block rate limit surfaces a message and does not navigate`() =
        runTest {
            val viewModel = vm(FakeProfileFlow(blockOutcome = BlockOutcome.RateLimited(10L)))
            advanceUntilIdle()
            viewModel.onBlockConfirmed()
            advanceUntilIdle()
            assertEquals(ProfileMessage.BLOCK_RATE_LIMITED, viewModel.uiState.value.message)
            assertEquals(false, viewModel.uiState.value.navigateBack)
        }

    @Test
    fun `report success passes the mapped category and surfaces the toast`() =
        runTest {
            val flow = FakeProfileFlow(reportOutcome = ReportOutcome.Submitted)
            val viewModel = vm(flow)
            advanceUntilIdle()
            viewModel.onReportSubmitted(ReportReasonCategory.HARASSMENT, "note")
            advanceUntilIdle()
            assertEquals(ProfileMessage.REPORT_SUCCESS, viewModel.uiState.value.message)
            assertEquals(ReportReasonCategory.HARASSMENT, flow.lastReportCategory)
            assertEquals("note", flow.lastReportNote)
        }

    @Test
    fun `report duplicate surfaces the already-reported message`() =
        runTest {
            val viewModel = vm(FakeProfileFlow(reportOutcome = ReportOutcome.Duplicate))
            advanceUntilIdle()
            viewModel.onReportSubmitted(ReportReasonCategory.SPAM, null)
            advanceUntilIdle()
            assertEquals(ProfileMessage.REPORT_DUPLICATE, viewModel.uiState.value.message)
        }

    @Test
    fun `onMessageShown clears the one-shot message`() =
        runTest {
            val viewModel = vm(FakeProfileFlow(reportOutcome = ReportOutcome.Submitted))
            advanceUntilIdle()
            viewModel.onReportSubmitted(ReportReasonCategory.OTHER, null)
            advanceUntilIdle()
            assertEquals(ProfileMessage.REPORT_SUCCESS, viewModel.uiState.value.message)
            viewModel.onMessageShown()
            assertNull(viewModel.uiState.value.message)
        }

    // #498 — block/report call the flow BEFORE state.update: update is a CAS loop that re-runs its lambda
    // when the state moves mid-request (a snackbar dismissal → onMessageShown), which re-sent the POST.

    /** Loads [flow] and raises a message (a follow 429), so a later onMessageShown() really moves the state. */
    private fun TestScope.vmWithMessageShowing(flow: FakeProfileFlow): ProfileViewModel {
        flow.followOutcome = FollowToggleOutcome.RateLimited(30L)
        val viewModel = vm(flow)
        advanceUntilIdle()
        viewModel.onToggleFollow()
        advanceUntilIdle()
        assertEquals(ProfileMessage.FOLLOW_RATE_LIMITED, viewModel.uiState.value.message)
        return viewModel
    }

    @Test
    fun `block is sent once when the message is cleared mid-request`() =
        runTest {
            val flow = FakeProfileFlow(blockOutcome = BlockOutcome.Blocked)
            val viewModel = vmWithMessageShowing(flow)
            val gate = CompletableDeferred<Unit>()
            flow.actionGate = gate
            viewModel.onBlockConfirmed()
            advanceUntilIdle()
            viewModel.onMessageShown()
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(1, flow.blockCalls, "the block POST must not be re-sent")
            assertEquals(ProfileMessage.BLOCK_SUCCESS, viewModel.uiState.value.message)
            assertTrue(viewModel.uiState.value.navigateBack)
        }

    @Test
    fun `report is sent once when the message is cleared mid-request`() =
        runTest {
            val flow = FakeProfileFlow(reportOutcome = ReportOutcome.Submitted)
            val viewModel = vmWithMessageShowing(flow)
            val gate = CompletableDeferred<Unit>()
            flow.actionGate = gate
            viewModel.onReportSubmitted(ReportReasonCategory.SPAM, null)
            advanceUntilIdle()
            viewModel.onMessageShown()
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(1, flow.reportCalls, "the report POST must not be re-sent")
            assertEquals(ProfileMessage.REPORT_SUCCESS, viewModel.uiState.value.message)
        }

    // #498 — refresh(): the screen's ON_RESUME re-read (e.g. back from a username change in Settings).

    @Test
    fun `refresh re-reads the self profile so a changed username shows`() =
        runTest {
            val self = FakeProfileFlow.sampleProfile("self-id", isSelf = true)
            val flow = FakeProfileFlow(profileOutcome = ProfileOutcome.Loaded(self))
            val viewModel = vm(flow, target = null)
            advanceUntilIdle()
            flow.profileOutcome = ProfileOutcome.Loaded(self.copy(username = "newhandle"))
            viewModel.refresh()
            advanceUntilIdle()
            assertEquals("self-id", flow.loadedUserId)
            val phase = assertIs<ProfilePhase.Content>(viewModel.uiState.value.phase)
            assertEquals("newhandle", phase.profile.username)
        }

    @Test
    fun `refresh network failure keeps the loaded content`() =
        runTest {
            val flow = FakeProfileFlow()
            val viewModel = vm(flow)
            advanceUntilIdle()
            flow.profileOutcome = ProfileOutcome.NetworkError
            viewModel.refresh()
            advanceUntilIdle()
            assertEquals(2, flow.loadCalls)
            assertIs<ProfilePhase.Content>(viewModel.uiState.value.phase)
        }

    // profile-post-tabs — onResume(): the resume epoch the post lists key their resume refresh on.
    @Test
    fun `onResume bumps the resume epoch even when the header re-read is skipped`() =
        runTest {
            val flow = FakeProfileFlow().apply { loadGate = CompletableDeferred() }
            val viewModel = vm(flow)
            advanceUntilIdle()
            assertEquals(0, viewModel.resumeEpoch.value)
            viewModel.onResume() // lands while the initial load is in flight: no second header read
            advanceUntilIdle()
            assertEquals(1, viewModel.resumeEpoch.value)
            assertEquals(1, flow.loadCalls)
            flow.loadGate?.complete(Unit)
            advanceUntilIdle()
            viewModel.onResume()
            advanceUntilIdle()
            assertEquals(2, viewModel.resumeEpoch.value)
            assertEquals(2, flow.loadCalls, "a later resume re-reads the header too")
        }

    @Test
    fun `refresh during the initial load is a no-op`() =
        runTest {
            val flow = FakeProfileFlow().apply { loadGate = CompletableDeferred() }
            val viewModel = vm(flow)
            advanceUntilIdle()
            viewModel.refresh()
            advanceUntilIdle()
            assertEquals(1, flow.loadCalls, "the first resume lands while init is loading — no second read")
            flow.loadGate?.complete(Unit)
            advanceUntilIdle()
            assertIs<ProfilePhase.Content>(viewModel.uiState.value.phase)
        }

    @Test
    fun `refresh keeps an in-flight follow's optimistic value`() =
        runTest {
            val flow = FakeProfileFlow(profileOutcome = ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile(followedByViewer = false)))
            val viewModel = vm(flow)
            advanceUntilIdle()
            val gate = CompletableDeferred<Unit>()
            flow.actionGate = gate
            viewModel.onToggleFollow()
            advanceUntilIdle()
            viewModel.refresh()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.followedByViewer, "a stale re-read must not snap the toggle back")
            gate.complete(Unit)
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.followedByViewer)
            assertEquals(false, viewModel.uiState.value.isFollowInFlight)
        }

    @Test
    fun `a follow tap cancels a running refresh so a stale read cannot undo it`() =
        runTest {
            val flow = FakeProfileFlow(profileOutcome = ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile(followedByViewer = false)))
            val viewModel = vm(flow)
            advanceUntilIdle()
            val gate = CompletableDeferred<Unit>()
            flow.loadGate = gate
            viewModel.refresh()
            viewModel.refresh()
            assertEquals(2, flow.loadCalls, "a second resume while a re-read runs is deduped")
            viewModel.onToggleFollow()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.followedByViewer)
            gate.complete(Unit)
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.followedByViewer, "the pre-follow read must not land after the follow")
        }

    @Test
    fun `refresh after a settled follow adopts the server's follow state`() =
        runTest {
            val flow = FakeProfileFlow(profileOutcome = ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile(followedByViewer = false)))
            val viewModel = vm(flow)
            advanceUntilIdle()
            viewModel.onToggleFollow()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.followedByViewer)
            // Unfollowed elsewhere (another device) — the re-read is the truth once no follow is in flight.
            viewModel.refresh()
            advanceUntilIdle()
            assertEquals(false, viewModel.uiState.value.followedByViewer)
        }

    @Test
    fun `refresh recovers from the error state`() =
        runTest {
            val flow = FakeProfileFlow(profileOutcome = ProfileOutcome.NetworkError)
            val viewModel = vm(flow)
            advanceUntilIdle()
            assertIs<ProfilePhase.Error>(viewModel.uiState.value.phase)
            flow.profileOutcome = ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile())
            viewModel.refresh()
            advanceUntilIdle()
            assertIs<ProfilePhase.Content>(viewModel.uiState.value.phase)
        }

    @Test
    fun `refresh NotFound replaces the content`() =
        runTest {
            val flow = FakeProfileFlow()
            val viewModel = vm(flow)
            advanceUntilIdle()
            flow.profileOutcome = ProfileOutcome.NotFound
            viewModel.refresh()
            advanceUntilIdle()
            assertIs<ProfilePhase.NotFound>(viewModel.uiState.value.phase)
        }

    // profile-send-message — "Kirim pesan" create-or-return.

    @Test
    fun `send message Ready sets the open-chat target for the resolved id and onChatOpened clears it`() =
        runTest {
            val chat = FakeChatFlow(createOutcome = CreateConversationOutcome.Ready("c9"))
            val viewModel = vm(target = "u1", chat = chat)
            advanceUntilIdle()
            viewModel.onSendMessage()
            advanceUntilIdle()
            assertEquals(listOf("u1"), chat.createdRecipientIds)
            assertEquals(ProfileChatTarget("c9", "raka.jkt", "Raka Pratama"), viewModel.uiState.value.openChat)
            assertEquals(false, viewModel.uiState.value.isOpeningChat)
            assertNull(viewModel.uiState.value.message, "a resolved conversation raises no message")
            viewModel.onChatOpened()
            assertNull(viewModel.uiState.value.openChat)
        }

    @Test
    fun `send message Blocked surfaces the send-blocked message and does not open a chat`() =
        runTest {
            val viewModel = vm(chat = FakeChatFlow(createOutcome = CreateConversationOutcome.Blocked))
            advanceUntilIdle()
            viewModel.onSendMessage()
            advanceUntilIdle()
            assertEquals(ProfileMessage.CHAT_BLOCKED, viewModel.uiState.value.message)
            assertNull(viewModel.uiState.value.openChat)
        }

    @Test
    fun `send message RecipientNotFound surfaces the neutral unavailable message`() =
        runTest {
            val viewModel = vm(chat = FakeChatFlow(createOutcome = CreateConversationOutcome.RecipientNotFound))
            advanceUntilIdle()
            viewModel.onSendMessage()
            advanceUntilIdle()
            assertEquals(ProfileMessage.TARGET_UNAVAILABLE, viewModel.uiState.value.message)
            assertNull(viewModel.uiState.value.openChat)
        }

    @Test
    fun `send message self-error-network-session outcomes all surface the generic failure`() =
        runTest {
            listOf(
                CreateConversationOutcome.SelfConversation,
                CreateConversationOutcome.Error,
                CreateConversationOutcome.NetworkError,
                CreateConversationOutcome.SessionExpired,
            ).forEach { outcome ->
                val viewModel = vm(chat = FakeChatFlow(createOutcome = outcome))
                advanceUntilIdle()
                viewModel.onSendMessage()
                advanceUntilIdle()
                assertEquals(ProfileMessage.ACTION_FAILED, viewModel.uiState.value.message, "$outcome")
                assertNull(viewModel.uiState.value.openChat, "$outcome")
                assertEquals(false, viewModel.uiState.value.isOpeningChat, "$outcome")
            }
        }

    @Test
    fun `send message ignores a second tap while the first is in flight`() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val chat = FakeChatFlow(createOutcome = CreateConversationOutcome.Ready("c1"), createGate = gate)
            val viewModel = vm(chat = chat)
            advanceUntilIdle()
            viewModel.onSendMessage()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.isOpeningChat)
            viewModel.onSendMessage()
            advanceUntilIdle()
            assertEquals(1, chat.createdRecipientIds.size, "the in-flight guard drops the second tap")
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals("c1", viewModel.uiState.value.openChat?.conversationId)
            assertEquals(false, viewModel.uiState.value.isOpeningChat)
        }

    @Test
    fun `send message on the self read never calls create-or-return`() =
        runTest {
            val chat = FakeChatFlow()
            val flow = FakeProfileFlow(profileOutcome = ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile("self-id", isSelf = true)))
            val viewModel = vm(flow, target = null, self = FakeSelfUserIdProvider("self-id"), chat = chat)
            advanceUntilIdle()
            viewModel.onSendMessage()
            advanceUntilIdle()
            assertTrue(chat.createdRecipientIds.isEmpty(), "self read must not create a conversation")
            assertNull(viewModel.uiState.value.openChat)
        }

    @Test
    fun `send message is a no-op when no ChatFlow is bound`() =
        runTest {
            val viewModel = vm(chat = null)
            advanceUntilIdle()
            viewModel.onSendMessage()
            advanceUntilIdle()
            assertEquals(false, viewModel.uiState.value.isOpeningChat)
            assertNull(viewModel.uiState.value.openChat)
            assertNull(viewModel.uiState.value.message)
        }

    @Test
    fun `send message Ready after a successful block is dropped - the block wins`() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val chat = FakeChatFlow(createOutcome = CreateConversationOutcome.Ready("c1"), createGate = gate)
            val viewModel = vm(flow = FakeProfileFlow(blockOutcome = BlockOutcome.Blocked), chat = chat)
            advanceUntilIdle()
            viewModel.onSendMessage()
            advanceUntilIdle()
            viewModel.onBlockConfirmed()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.navigateBack)
            gate.complete(Unit)
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.openChat, "a Ready landing after the block must not open the chat")
            assertEquals(false, viewModel.uiState.value.isOpeningChat)
        }

    @Test
    fun `send message before the profile has loaded is a no-op`() =
        runTest {
            listOf(ProfileOutcome.NotFound, ProfileOutcome.NetworkError).forEach { outcome ->
                val chat = FakeChatFlow()
                val viewModel = vm(flow = FakeProfileFlow(profileOutcome = outcome), chat = chat)
                advanceUntilIdle()
                viewModel.onSendMessage()
                advanceUntilIdle()
                assertTrue(chat.createdRecipientIds.isEmpty(), "$outcome")
                assertEquals(false, viewModel.uiState.value.isOpeningChat, "$outcome")
            }
        }
}
