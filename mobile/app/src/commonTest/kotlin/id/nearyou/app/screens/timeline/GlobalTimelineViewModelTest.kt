package id.nearyou.app.screens.timeline

import id.nearyou.app.chat.CreateConversationOutcome
import id.nearyou.app.chat.FakeChatFlow
import id.nearyou.app.chat.PendingPostEmbed
import id.nearyou.app.data.block.FakeBlockSubmitter
import id.nearyou.app.data.like.FakeLikeFlow
import id.nearyou.app.data.post.FakePostDeleteBackend
import id.nearyou.app.data.post.PostChanges
import id.nearyou.app.data.report.FakeReportSubmitter
import id.nearyou.app.infra.supabaserealtime.EmbeddedPostSnapshot
import id.nearyou.app.post.LikeOutcome
import id.nearyou.app.timeline.FakeGlobalTimelineFlow
import id.nearyou.app.timeline.GlobalPostDto
import id.nearyou.app.timeline.GlobalTimelineOutcome
import id.nearyou.app.timeline.UpsellDto
import id.nearyou.app.timeline.fakeGlobalPost
import id.nearyou.app.ui.timeline.PostChatTarget
import id.nearyou.app.ui.timeline.TimelineChatMessage
import io.ktor.http.HttpStatusCode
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
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit coverage of [GlobalTimelineViewModel] — the `HomeRoute`-scoped holder for the Global feed's
 * load state. Pins: the first page loads exactly once on construction, [GlobalTimelineViewModel.reload]
 * re-fetches (pull-to-refresh + error retry), a load failure maps to the EXISTING retryable
 * [GlobalTimelineOutcome.NetworkError] (no new outcome member), and the split-loading contract (design
 * D3): a reload toggles `isRefreshing` (NOT `isInitialLoad`) and RETAINS the prior outcome. Mirrors
 * `NearbyTimelineViewModelTest`.
 *
 * `viewModelScope` dispatches on `Dispatchers.Main`; an [UnconfinedTestDispatcher] is installed as Main
 * so the init/reload coroutines run eagerly and synchronously against the (non-suspending) fake.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GlobalTimelineViewModelTest {
    /** Ctor helper (timeline-card-block-kebab): the report/self/block seams default to shared fakes. */
    private fun viewModelWith(
        flow: FakeGlobalTimelineFlow,
        likeFlow: FakeLikeFlow = FakeLikeFlow(),
        deleteBackend: FakePostDeleteBackend = FakePostDeleteBackend(),
        chatFlow: FakeChatFlow? = null,
    ) = GlobalTimelineViewModel(
        flow,
        likeFlow,
        FakeReportSubmitter(),
        FakeSelfUserId("self"),
        FakeBlockSubmitter(),
        deleteBackend.repository,
        PostChanges(),
        chatFlow = chatFlow,
    )

    @BeforeTest
    fun setMainDispatcher() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun resetMainDispatcher() {
        Dispatchers.resetMain()
    }

    @Test
    fun init_loadsFirstPageExactlyOnce_andExposesTheOutcome() {
        val fake = FakeGlobalTimelineFlow(GlobalTimelineOutcome.Loaded(listOf(fakeGlobalPost(content = "X")), null, null))
        val viewModel = viewModelWith(fake)
        assertEquals(1, fake.loadInvocationCount, "the first page loads exactly once on construction")
        assertTrue(viewModel.outcome.value is GlobalTimelineOutcome.Loaded, "the loaded outcome is exposed")
        assertFalse(viewModel.isRefreshing.value, "isRefreshing is false after the initial load completes")
    }

    @Test
    fun reload_reFetchesPageOne() {
        val fake = FakeGlobalTimelineFlow(GlobalTimelineOutcome.Loaded(emptyList(), null, null))
        val viewModel = viewModelWith(fake)
        assertEquals(1, fake.loadInvocationCount)
        viewModel.reload()
        assertEquals(2, fake.loadInvocationCount, "reload re-fetches page 1 (pull-to-refresh / error retry)")
    }

    // #173: the HomeRoute feed reload key (a successful post re-fetches page 1; the own post shows in Global).
    @Test
    fun feedReloadKey_firstObservationAndRepeats_doNotFetch_aChangeReloadsOnce() {
        val fake = FakeGlobalTimelineFlow(GlobalTimelineOutcome.Loaded(listOf(fakeGlobalPost(content = "X")), null, null))
        val viewModel = viewModelWith(fake)
        assertEquals(1, fake.loadInvocationCount)

        // A NON-zero first key (Global first shown after posts were made): only recorded, never a re-fetch.
        viewModel.onFeedReloadKey(3)
        viewModel.onFeedReloadKey(3)
        assertEquals(1, fake.loadInvocationCount, "the first key is only recorded; a repeat is a no-op")

        viewModel.onFeedReloadKey(4)
        assertEquals(2, fake.loadInvocationCount, "a changed key re-fetches page 1 once")
        viewModel.onFeedReloadKey(4)
        assertEquals(2, fake.loadInvocationCount, "re-observing the same key does not fetch again")
    }

    @Test
    fun feedReloadKey_changeDuringAnInFlightRefresh_reFetchesOnceMoreWhenItLands() {
        val fake = FakeGlobalTimelineFlow(GlobalTimelineOutcome.Loaded(listOf(fakeGlobalPost(content = "X")), null, null))
        val viewModel = viewModelWith(fake)
        viewModel.onFeedReloadKey(3)
        val gate = CompletableDeferred<Unit>()
        fake.firstPageGate = gate
        viewModel.reload() // pull-to-refresh, held in flight
        viewModel.onFeedReloadKey(4) // a post lands mid-refresh → suppressed for now
        assertEquals(2, fake.loadInvocationCount, "one fetch at a time")

        gate.complete(Unit)
        assertEquals(3, fake.loadInvocationCount, "the stale refresh landed → one follow-up page-1 fetch")
    }

    @Test
    fun feedReloadKey_change_keepsThePriorOutcome_whileTheRefreshIsInFlight() {
        val fake =
            FakeGlobalTimelineFlow(GlobalTimelineOutcome.Loaded(listOf(fakeGlobalPost(content = "X")), null, null), suspendFromCall = 2)
        val viewModel = viewModelWith(fake)
        viewModel.onFeedReloadKey(0)

        viewModel.onFeedReloadKey(1)

        assertTrue(viewModel.isRefreshing.value, "the key-driven reload is a refresh (isRefreshing), not a re-skeleton")
        assertTrue(viewModel.outcome.value is GlobalTimelineOutcome.Loaded, "the prior list stays mounted")
    }

    @Test
    fun reload_keepsPriorOutcome_andTogglesIsRefreshing_uiStateStaysContent() {
        // First load completes; the SECOND call (reload) suspends, so we observe the in-flight refresh:
        // isRefreshing = true, uiState stays Content (NOT Loading), prior outcome retained (design D3).
        val loaded = GlobalTimelineOutcome.Loaded(listOf(fakeGlobalPost(content = "RETAINED")), null, null)
        val fake = FakeGlobalTimelineFlow(loaded, suspendFromCall = 2)
        val viewModel = viewModelWith(fake)
        viewModel.activateUiState()
        assertTrue(viewModel.uiState.value is GlobalTimelineUiState.Content, "after the first load uiState is Content")
        assertFalse(viewModel.isRefreshing.value, "not refreshing before reload")
        val priorOutcome = viewModel.outcome.value

        viewModel.reload()

        assertTrue(viewModel.isRefreshing.value, "a reload-in-flight sets isRefreshing")
        assertTrue(
            viewModel.uiState.value is GlobalTimelineUiState.Content,
            "a reload does NOT re-enter the Loading skeleton (uiState stays Content)",
        )
        assertEquals(priorOutcome, viewModel.outcome.value, "the prior outcome is retained during the refresh")
    }

    @Test
    fun loadFailure_mapsToExistingNetworkError() {
        val fake = FakeGlobalTimelineFlow(failWith = IllegalStateException("fetch threw"))
        val viewModel = viewModelWith(fake)
        viewModel.activateUiState()
        assertEquals(
            GlobalTimelineOutcome.NetworkError,
            viewModel.outcome.value,
            "a fetch failure maps to the existing retryable NetworkError (no new outcome member)",
        )
        assertTrue(viewModel.uiState.value is GlobalTimelineUiState.Error, "and uiState projects to Error")
    }

    @Test
    fun uiState_delegatesToTheProjection() {
        val fake = FakeGlobalTimelineFlow(GlobalTimelineOutcome.Loaded(listOf(fakeGlobalPost(content = "X")), null, null))
        val viewModel = viewModelWith(fake)
        viewModel.activateUiState()
        // The single uiState equals the pure projection for the held outcome (reused, not reimplemented);
        // after the first outcome arrives the initial-load flag is false.
        assertEquals(
            globalTimelineUiState(viewModel.outcome.value, isInitialLoad = false),
            viewModel.uiState.value,
            "uiState delegates to globalTimelineUiState(outcome, isInitialLoad)",
        )
        assertTrue(viewModel.uiState.value is GlobalTimelineUiState.Content, "a loaded outcome projects to Content")
    }

    @Test
    fun uiState_retainsContentAcrossAFreshCollector() {
        // The config-change proxy: the entry-scoped VM retains the resolved outcome, so a FRESH uiState
        // collector (the recomposed screen) still sees Content — not a reset to Loading.
        val fake = FakeGlobalTimelineFlow(GlobalTimelineOutcome.Loaded(listOf(fakeGlobalPost(content = "X")), null, null))
        val viewModel = viewModelWith(fake)
        viewModel.activateUiState()
        assertTrue(viewModel.uiState.value is GlobalTimelineUiState.Content, "loaded → Content")
        viewModel.activateUiState() // a second, fresh collector (the config-change case)
        assertTrue(
            viewModel.uiState.value is GlobalTimelineUiState.Content,
            "a fresh collector still sees the retained Content (not reset to Loading)",
        )
    }

    // ---- mobile-inline-post-actions: the inline-like delegation to the SAME shared controller ----

    private fun loadedWith(vararg posts: GlobalPostDto) = GlobalTimelineOutcome.Loaded(posts.toList(), null, null)

    private fun GlobalTimelineViewModel.likedOf(postId: String): Boolean =
        (outcome.value as GlobalTimelineOutcome.Loaded).posts.first { it.id == postId }.likedByViewer

    @Test
    fun toggleLike_flipsThePostInTheRetainedLoadedOutcome_bothDirections() {
        val likeFlow = FakeLikeFlow(LikeOutcome.Liked)
        val viewModel =
            GlobalTimelineViewModel(
                FakeGlobalTimelineFlow(loadedWith(fakeGlobalPost(id = "p1", likedByViewer = false))),
                likeFlow,
                FakeReportSubmitter(),
                FakeSelfUserId("self"),
                FakeBlockSubmitter(),
                FakePostDeleteBackend().repository,
                PostChanges(),
            )

        viewModel.toggleLike("p1", currentlyLiked = false)
        assertTrue(viewModel.likedOf("p1"), "the like flip lands in the retained Loaded outcome")
        assertEquals(13, (viewModel.outcome.value as GlobalTimelineOutcome.Loaded).posts.single().likeCount, "the count follows the like")
        assertEquals("p1" to false, likeFlow.invocations.single(), "the like direction is currentlyLiked = false")

        likeFlow.outcome = LikeOutcome.Unliked
        viewModel.toggleLike("p1", currentlyLiked = true)
        assertFalse(viewModel.likedOf("p1"), "the unlike flip lands too (direction from the CURRENT state)")
        assertEquals("p1" to true, likeFlow.invocations.last(), "the unlike direction is currentlyLiked = true")
    }

    @Test
    fun rateLimitedLike_reverts_andRaisesTheOneShotCapState_dismissClears() {
        val likeFlow = FakeLikeFlow(LikeOutcome.RateLimited(retryAfterSeconds = 1140))
        val viewModel =
            GlobalTimelineViewModel(
                FakeGlobalTimelineFlow(loadedWith(fakeGlobalPost(id = "p1", likedByViewer = false))),
                likeFlow,
                FakeReportSubmitter(),
                FakeSelfUserId("self"),
                FakeBlockSubmitter(),
                FakePostDeleteBackend().repository,
                PostChanges(),
            )

        viewModel.toggleLike("p1", currentlyLiked = false)

        assertFalse(viewModel.likedOf("p1"), "the optimistic flip is reverted on the 429")
        assertEquals(12, (viewModel.outcome.value as GlobalTimelineOutcome.Loaded).posts.single().likeCount, "and so is the count")
        assertEquals(1140L, viewModel.likeCapRetryAfterSeconds.value, "the one-shot cap state carries Retry-After")
        viewModel.onLikeCapDialogDismissed()
        assertNull(viewModel.likeCapRetryAfterSeconds.value, "dismiss clears the one-shot state")
    }

    @Test
    fun postGoneLike_reverts_andSelfHealsViaReload() {
        val fake = FakeGlobalTimelineFlow(loadedWith(fakeGlobalPost(id = "p1", likedByViewer = false)))
        val viewModel = viewModelWith(fake, FakeLikeFlow(LikeOutcome.PostGone))

        viewModel.toggleLike("p1", currentlyLiked = false)

        assertFalse(viewModel.likedOf("p1"), "the flip is reverted on PostGone")
        assertEquals(2, fake.loadInvocationCount, "PostGone triggers the existing reload (self-heal)")
    }

    // mobile-global-timeline § "PostGone and NetworkError mirror the Nearby handling" names BOTH cases
    // on the Global surface — assert NetworkError directly here (not only transitively via
    // InlineLikeControllerTest) so the Global-named fixture honors the spec wording.
    @Test
    fun networkErrorLike_revertsSilently() {
        val fake = FakeGlobalTimelineFlow(loadedWith(fakeGlobalPost(id = "p1", likedByViewer = false)))
        val viewModel = viewModelWith(fake, FakeLikeFlow(LikeOutcome.NetworkError))

        viewModel.toggleLike("p1", currentlyLiked = false)

        assertFalse(viewModel.likedOf("p1"), "the flip is reverted on NetworkError")
        assertNull(viewModel.likeCapRetryAfterSeconds.value, "no cap state — the declared silent v1 posture")
        assertEquals(1, fake.loadInvocationCount, "no reload on NetworkError")
    }

    @Test
    fun inFlightLikeReTaps_areIgnored() {
        val likeFlow = FakeLikeFlow().apply { suspendForever = true }
        val viewModel =
            GlobalTimelineViewModel(
                FakeGlobalTimelineFlow(loadedWith(fakeGlobalPost(id = "p1", likedByViewer = false))),
                likeFlow,
                FakeReportSubmitter(),
                FakeSelfUserId("self"),
                FakeBlockSubmitter(),
                FakePostDeleteBackend().repository,
                PostChanges(),
            )

        viewModel.toggleLike("p1", currentlyLiked = false)
        viewModel.toggleLike("p1", currentlyLiked = true)

        assertEquals(1, likeFlow.invocationCount, "the per-post in-flight guard ignores the re-tap")
    }

    // ---- mobile-nearby-timeline-infinite-scroll (extended to Global): cursor load-more (NO anchor) ----

    private fun loadedPage1(
        cursor: String?,
        vararg posts: GlobalPostDto,
    ) = GlobalTimelineOutcome.Loaded(posts.toList(), cursor, null)

    @Test
    fun onLoadMore_appendsBelowPage1_andAdvancesCursor_cursorOnly() {
        val fake =
            FakeGlobalTimelineFlow(
                outcome = loadedPage1("c1", fakeGlobalPost(id = "p1")),
                loadMorePages = listOf(GlobalTimelineOutcome.Loaded(listOf(fakeGlobalPost(id = "p2")), "c2", null)),
            )
        val viewModel = viewModelWith(fake)

        viewModel.onLoadMore()

        val loaded = viewModel.outcome.value as GlobalTimelineOutcome.Loaded
        assertEquals(listOf("p1", "p2"), loaded.posts.map { it.id }, "page 2 appends below page 1")
        assertEquals("c2", loaded.nextCursor, "the cursor advances to the new page's cursor")
        assertEquals(
            listOf("c1"),
            fake.loadMoreCalls,
            "load-more fetches the retained cursor c1 (cursor-only — Global has no anchor)",
        )
    }

    @Test
    fun onLoadMore_whenEndReached_isNoOp() {
        // First page already end-reached (null cursor) → load-more must not fire.
        val fake = FakeGlobalTimelineFlow(outcome = loadedPage1(null, fakeGlobalPost(id = "p1")))
        val viewModel = viewModelWith(fake)

        viewModel.onLoadMore()

        assertTrue(fake.loadMoreCalls.isEmpty(), "no load-more request when the cursor is null (end-reached)")
    }

    @Test
    fun onLoadMore_failure_raisesErrorFooter_andKeepsLoadedPosts() {
        val fake =
            FakeGlobalTimelineFlow(
                outcome = loadedPage1("c1", fakeGlobalPost(id = "p1")),
                loadMorePages = listOf(GlobalTimelineOutcome.NetworkError),
            )
        val viewModel = viewModelWith(fake)

        viewModel.onLoadMore()

        assertTrue(viewModel.loadMoreError.value, "a failed load-more raises the non-destructive error footer")
        val loaded = viewModel.outcome.value as GlobalTimelineOutcome.Loaded
        assertEquals(listOf("p1"), loaded.posts.map { it.id }, "the loaded posts are retained on load-more failure")
    }

    @Test
    fun reload_clearsTheLoadMoreErrorFooter() {
        val fake =
            FakeGlobalTimelineFlow(
                outcome = loadedPage1("c1", fakeGlobalPost(id = "p1")),
                loadMorePages = listOf(GlobalTimelineOutcome.NetworkError),
            )
        val viewModel = viewModelWith(fake)
        viewModel.onLoadMore()
        assertTrue(viewModel.loadMoreError.value)

        viewModel.reload()

        assertFalse(viewModel.loadMoreError.value, "a refresh resets paging — the load-more footer state clears")
    }

    @Test
    fun onLoadMore_isSuppressedWhileARefreshIsInFlight() {
        // suspendFromCall = 2 → the reload's loadFirstPage suspends, so the refresh stays in flight.
        val fake =
            FakeGlobalTimelineFlow(
                outcome = loadedPage1("c1", fakeGlobalPost(id = "p1")),
                suspendFromCall = 2,
                loadMorePages = listOf(GlobalTimelineOutcome.Loaded(listOf(fakeGlobalPost(id = "p2")), "c2", null)),
            )
        val viewModel = viewModelWith(fake)

        viewModel.reload()
        assertTrue(viewModel.isRefreshing.value, "the reload is in flight")
        viewModel.onLoadMore()

        assertTrue(fake.loadMoreCalls.isEmpty(), "load-more is suppressed while a refresh is in flight (canLoadMore gate)")
    }

    // timeline-card-report-kebab: the authorship gate is FAIL-CLOSED — no kebab action while the self
    // id is unresolved, for a post gone from the loaded set, or for the viewer's own post; only a
    // resolved-self + other-author post yields an action (spec § "The viewer's own post exposes no
    // report entry point").
    @Test
    fun reportActionFor_isFailClosed_andYieldsAnActionOnlyForAnotherAuthorsLoadedPost() {
        val fake = FakeGlobalTimelineFlow(loadedWith(fakeGlobalPost(id = "p1", authorUserId = "other")))
        val viewModel = viewModelWith(fake)

        assertNull(viewModel.reportActionFor("p1", selfUserId = null), "unresolved self id → no action (fail-closed)")
        assertNull(viewModel.reportActionFor("gone", selfUserId = "self"), "post not in the loaded set → no action")
        assertNull(viewModel.reportActionFor("p1", selfUserId = "other"), "own post → no action")
        val action = viewModel.reportActionFor("p1", selfUserId = "self")
        assertTrue(action != null, "another author's loaded post → an action")
        action.invoke()
        assertEquals("p1", viewModel.reportingPostId.value, "the action opens the dialog targeting the tapped post")
    }

    // ---- mobile-post-deletion ----

    private val own = "own-uuid"

    private fun GlobalTimelineViewModel.contentIds(): List<String> =
        (uiState.value as? GlobalTimelineUiState.Content)?.posts?.map { it.id } ?: emptyList()

    @Test
    fun deleteActionFor_isOwnOnly_andFailClosed() {
        val viewModel =
            viewModelWith(
                FakeGlobalTimelineFlow(loadedWith(fakeGlobalPost(id = "mine", authorUserId = own), fakeGlobalPost(id = "theirs"))),
            )
        assertNull(viewModel.deleteActionFor("mine", selfUserId = null), "unresolved self id → no delete item")
        assertNull(viewModel.deleteActionFor("theirs", selfUserId = own), "another author's post → no delete item")
        assertNull(viewModel.deleteActionFor("gone", selfUserId = own), "post not in the loaded set → no delete item")
        assertNull(viewModel.reportActionFor("mine", selfUserId = own), "own post → no report item")
        assertNull(viewModel.blockActionFor("mine", selfUserId = own), "own post → no block item")
        val action = viewModel.deleteActionFor("mine", selfUserId = own)
        assertTrue(action != null, "own loaded post → a delete item")
        action.invoke()
        assertEquals("mine", viewModel.deleteTarget.value, "the item opens the dialog targeting the tapped post")
    }

    @Test
    fun deleteConfirmed_removesTheCardBeforeTheBackendAnswers_withNoRefetch() {
        val backend = FakePostDeleteBackend().apply { gate = CompletableDeferred() }
        val flow = FakeGlobalTimelineFlow(loadedWith(fakeGlobalPost(id = "a"), fakeGlobalPost(id = "mine", authorUserId = own)))
        val viewModel = viewModelWith(flow, deleteBackend = backend)
        viewModel.activateUiState()
        val loads = flow.loadInvocationCount

        viewModel.deleteActionFor("mine", own)!!.invoke()
        viewModel.onDeleteConfirmed()

        assertNull(viewModel.deleteTarget.value, "confirming closes the dialog")
        assertEquals(listOf("mine"), backend.requests, "exactly one DELETE")
        assertEquals(listOf("a"), viewModel.contentIds(), "the card leaves while the DELETE is still in flight")
        backend.gate!!.complete(Unit)
        assertEquals(listOf("a"), viewModel.contentIds())
        assertFalse(viewModel.deleteFailed.value)
        assertEquals(loads, flow.loadInvocationCount, "removal issues no timeline refetch")
    }

    @Test
    fun deleteFailure_restoresTheCardAtItsIndex_andRaisesTheOneShot() {
        val backend = FakePostDeleteBackend(HttpStatusCode.InternalServerError)
        val flow =
            FakeGlobalTimelineFlow(
                loadedWith(fakeGlobalPost(id = "a"), fakeGlobalPost(id = "mine", authorUserId = own), fakeGlobalPost(id = "b")),
            )
        val viewModel = viewModelWith(flow, deleteBackend = backend)
        viewModel.activateUiState()

        viewModel.deleteActionFor("mine", own)!!.invoke()
        viewModel.onDeleteConfirmed()

        assertEquals(listOf("a", "mine", "b"), viewModel.contentIds(), "a failed delete restores the card in place")
        assertTrue(viewModel.deleteFailed.value, "the failure snackbar one-shot is raised")
        viewModel.onDeleteMessageShown()
        assertFalse(viewModel.deleteFailed.value)
    }

    @Test
    fun deletingTheLastPost_projectsEmpty() {
        val viewModel = viewModelWith(FakeGlobalTimelineFlow(loadedWith(fakeGlobalPost(id = "mine", authorUserId = own))))
        viewModel.activateUiState()
        viewModel.deleteActionFor("mine", own)!!.invoke()
        viewModel.onDeleteConfirmed()
        assertEquals(GlobalTimelineUiState.Empty, viewModel.uiState.value)
    }

    @Test
    fun capCopy_isDecidedFromTheRawPage_soAPageEmptiedByDeletionIsEmpty_notHardLimit() {
        val hard = UpsellDto(hard = true)
        assertEquals(
            GlobalTimelineUiState.Empty,
            globalTimelineUiState(GlobalTimelineOutcome.Loaded(listOf(fakeGlobalPost(id = "mine")), null, hard), false, setOf("mine")),
        )
        assertEquals(
            GlobalTimelineUiState.HardLimit,
            globalTimelineUiState(GlobalTimelineOutcome.Loaded(emptyList(), null, hard), false, setOf("mine")),
        )
    }

    @Test
    fun deleteDismissed_issuesNoRequest() {
        val backend = FakePostDeleteBackend()
        val viewModel =
            viewModelWith(FakeGlobalTimelineFlow(loadedWith(fakeGlobalPost(id = "mine", authorUserId = own))), deleteBackend = backend)
        viewModel.deleteActionFor("mine", own)!!.invoke()
        viewModel.onDeleteDialogDismissed()
        viewModel.onDeleteConfirmed()
        assertNull(viewModel.deleteTarget.value)
        assertEquals(emptyList(), backend.requests, "Batal issues no DELETE")
    }

    // Activates the WhileSubscribed(5000) uiState share (on the Unconfined Main) so uiState.value reflects
    // the projected state in these synchronous tests; the collector is abandoned at test end (no runTest).
    private fun GlobalTimelineViewModel.activateUiState() {
        CoroutineScope(Dispatchers.Main).launch { uiState.collect {} }
    }

    // mobile-post-card-send-message: the card send action is authorship-gated + fail-closed like report/block, absent
    // without a bound ChatFlow, and opens the author's chat with the post's public display fields pending.
    @Test
    fun sendMessageActionFor_isFailClosed_andOpensTheAuthorsChatWithThePostPending() {
        val post = fakeGlobalPost(id = "p1", authorUserId = "other", editedAt = "2026-06-01T09:00:00Z", authorIsPremium = true)
        val chat = FakeChatFlow(createOutcome = CreateConversationOutcome.Ready("conv-1"))
        val viewModel = viewModelWith(FakeGlobalTimelineFlow(loadedWith(post)), chatFlow = chat)

        assertNull(viewModel.sendMessageActionFor("p1", selfUserId = null), "unresolved self id → no action (fail-closed)")
        assertNull(viewModel.sendMessageActionFor("gone", selfUserId = "self"), "post not in the loaded set → no action")
        assertNull(viewModel.sendMessageActionFor("p1", selfUserId = "other"), "own post → no action")
        val unbound = viewModelWith(FakeGlobalTimelineFlow(loadedWith(post)), chatFlow = null)
        assertNull(unbound.sendMessageActionFor("p1", selfUserId = "self"), "no ChatFlow bound → no action")

        viewModel.sendMessageActionFor("p1", selfUserId = "self")!!.invoke()
        assertEquals(listOf("other"), chat.createdRecipientIds, "create-or-return targets the post author")
        val snapshot =
            EmbeddedPostSnapshot(
                authorUsername = "dewi.kuliner",
                authorDisplayName = "Dewi Lestari",
                content = "Halo dari seluruh Indonesia",
                cityName = "Jakarta",
                createdAt = "2026-05-31T10:00:00Z",
                editedAt = "2026-06-01T09:00:00Z",
            )
        assertEquals(PostChatTarget("conv-1", PendingPostEmbed("p1", snapshot), authorIsPremium = true), viewModel.openChat.value)
        viewModel.onChatOpened()
        assertNull(viewModel.openChat.value, "the one-shot clears once the thread is pushed")

        chat.createOutcome = CreateConversationOutcome.Blocked
        viewModel.sendMessageActionFor("p1", selfUserId = "self")!!.invoke()
        assertEquals(TimelineChatMessage.BLOCKED, viewModel.chatMessage.value)
        viewModel.onChatMessageShown()
        assertNull(viewModel.chatMessage.value)
    }
}
