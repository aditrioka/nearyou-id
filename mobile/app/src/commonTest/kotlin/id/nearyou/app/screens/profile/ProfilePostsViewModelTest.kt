package id.nearyou.app.screens.profile

import id.nearyou.app.chat.FakeChatFlow
import id.nearyou.app.data.block.FakeBlockSubmitter
import id.nearyou.app.data.like.FakeLikeFlow
import id.nearyou.app.data.post.FakePostDeleteBackend
import id.nearyou.app.data.profile.FakeProfilePostsFlow
import id.nearyou.app.data.profile.ProfilePostsOutcome
import id.nearyou.app.data.report.FakeReportSubmitter
import id.nearyou.app.post.LikeOutcome
import id.nearyou.app.profile.FakeProfileFlow
import id.nearyou.app.profile.FollowToggleOutcome
import id.nearyou.app.profile.ProfileOutcome
import id.nearyou.app.screens.timeline.FakeSelfUserId
import id.nearyou.app.timeline.GlobalPostDto
import id.nearyou.app.timeline.fakeGlobalPost
import io.ktor.http.HttpStatusCode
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
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [ProfilePostsViewModel] (`mobile-profile-post-tabs`): load / load-more / resume refresh / follow-driven
 * re-read / kebab gates / own-post delete. Main is an [UnconfinedTestDispatcher], so the VM coroutines run
 * eagerly against the (non-suspending unless gated) fake.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProfilePostsViewModelTest {
    private val self = "self-uuid"
    private val other = "other-uuid"

    @BeforeTest
    fun setMainDispatcher() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun resetMainDispatcher() {
        Dispatchers.resetMain()
    }

    private fun vm(
        flow: FakeProfilePostsFlow,
        source: ProfilePostsSource = ProfilePostsSource.Authored(self),
        deleteBackend: FakePostDeleteBackend = FakePostDeleteBackend(),
        blockSubmitter: FakeBlockSubmitter = FakeBlockSubmitter(),
        likeFlow: FakeLikeFlow = FakeLikeFlow(),
        viewerFollows: MutableStateFlow<Boolean?> = MutableStateFlow(null),
        initialResumeEpoch: Int = 0,
        chatFlow: FakeChatFlow? = null,
    ) = ProfilePostsViewModel(
        source = source,
        flow = flow,
        likeFlow = likeFlow,
        reportSubmitter = FakeReportSubmitter(),
        selfUserIdProvider = FakeSelfUserId(self),
        blockSubmitter = blockSubmitter,
        postDeleteRepository = deleteBackend.repository,
        viewerFollows = viewerFollows,
        initialResumeEpoch = initialResumeEpoch,
        chatFlow = chatFlow,
    ).also { it.activateUiState() }

    private fun loaded(
        vararg posts: GlobalPostDto,
        next: String? = null,
    ) = ProfilePostsOutcome.Loaded(posts.toList(), next)

    private fun ProfilePostsViewModel.ids(): List<String> =
        (uiState.value as? ProfilePostsUiState.Content)?.posts?.map { it.id } ?: emptyList()

    private fun page(
        prefix: String,
        count: Int,
    ) = List(count) { fakeGlobalPost(id = "$prefix$it", authorUserId = other) }

    // ---- load ----

    @Test
    fun authoredLoadsTheUsersFirstPageOnce_andNeverTheLikedList() {
        val flow = FakeProfilePostsFlow(userPosts = loaded(fakeGlobalPost(id = "p1")))
        val viewModel = vm(flow, ProfilePostsSource.Authored("u1"))
        assertEquals(listOf<Pair<String, String?>>("u1" to null), flow.userPostsCalls)
        assertTrue(flow.likedPostsCalls.isEmpty(), "a Postingan list never reads the liked list")
        assertEquals(listOf("p1"), viewModel.ids())
    }

    @Test
    fun likedLoadsTheLikedFirstPageOnce() {
        val flow = FakeProfilePostsFlow(likedPosts = loaded(fakeGlobalPost(id = "p1")))
        val viewModel = vm(flow, ProfilePostsSource.Liked)
        assertEquals(listOf<String?>(null), flow.likedPostsCalls)
        assertTrue(flow.userPostsCalls.isEmpty())
        assertEquals(listOf("p1"), viewModel.ids())
    }

    @Test
    fun anErrorProjectsError_andReloadReRequestsTheListOnly() {
        val flow = FakeProfilePostsFlow(userPosts = ProfilePostsOutcome.NetworkError)
        val viewModel = vm(flow)
        assertEquals(ProfilePostsUiState.Error, viewModel.uiState.value)
        flow.userPosts = loaded(fakeGlobalPost(id = "p1"))
        viewModel.reload()
        assertEquals(2, flow.userPostsCalls.size, "retry re-requests the list's first page")
        assertEquals(listOf("p1"), viewModel.ids())
    }

    @Test
    fun aPrivateReadProjectsPrivate() {
        val viewModel = vm(FakeProfilePostsFlow(userPosts = ProfilePostsOutcome.Private), ProfilePostsSource.Authored(other))
        assertEquals(ProfilePostsUiState.Private, viewModel.uiState.value)
    }

    // ---- load-more ----

    @Test
    fun scrollingToTheEndLoadsTheNextPage_andAppendsIt() {
        val flow = FakeProfilePostsFlow(userPosts = ProfilePostsOutcome.Loaded(page("a", 30), "c2"))
        flow.userPostsQueue += ProfilePostsOutcome.Loaded(page("a", 30), "c2")
        flow.userPostsQueue += ProfilePostsOutcome.Loaded(page("b", 5), null)
        val viewModel = vm(flow, ProfilePostsSource.Authored("u1"))

        viewModel.onLoadMore()

        assertEquals(listOf<Pair<String, String?>>("u1" to null, "u1" to "c2"), flow.userPostsCalls, "exactly one next-page read with c2")
        assertEquals(page("a", 30).map { it.id } + page("b", 5).map { it.id }, viewModel.ids())
        viewModel.onLoadMore()
        assertEquals(2, flow.userPostsCalls.size, "nothing is requested past the end")
    }

    // ---- refresh ----

    @Test
    fun aResumeRefreshKeepsTheListMounted_andShowsTheNewPost() {
        val flow = FakeProfilePostsFlow(likedPosts = loaded(fakeGlobalPost(id = "old")))
        val viewModel = vm(flow, ProfilePostsSource.Liked)
        val gate = CompletableDeferred<Unit>()
        flow.gate = gate
        flow.likedPosts = loaded(fakeGlobalPost(id = "new"), fakeGlobalPost(id = "old"))

        viewModel.refresh()

        assertEquals(listOf("old"), viewModel.ids(), "the content stays mounted while the refresh is in flight")
        assertFalse(viewModel.isRefreshing.value, "a resume refresh shows no indicator")
        gate.complete(Unit)
        assertEquals(listOf("new", "old"), viewModel.ids())
    }

    @Test
    fun aResumeAfterPagingKeepsTheLoadedPages_butAPullStillResets() {
        val flow = FakeProfilePostsFlow(userPosts = ProfilePostsOutcome.Loaded(page("a", 30), null))
        flow.userPostsQueue += ProfilePostsOutcome.Loaded(page("a", 30), "c2")
        flow.userPostsQueue += ProfilePostsOutcome.Loaded(page("b", 5), null)
        val viewModel = vm(flow)
        viewModel.onLoadMore()
        assertEquals(35, viewModel.ids().size)

        viewModel.refresh()

        assertEquals(2, flow.userPostsCalls.size, "no list request on resume once a page was appended")
        assertEquals(35, viewModel.ids().size, "the 35 posts stay listed")

        viewModel.reload()
        assertEquals(3, flow.userPostsCalls.size, "pull-to-refresh still re-reads page 1")
        assertEquals(30, viewModel.ids().size, "and resets paging")
        viewModel.refresh()
        assertEquals(4, flow.userPostsCalls.size, "after the reset a resume refreshes again")
    }

    @Test
    fun onShown_refreshesOncePerNewerResumeEpoch_andANewListStartsCurrent() {
        val flow = FakeProfilePostsFlow(likedPosts = loaded(fakeGlobalPost(id = "old")))
        val viewModel = vm(flow, ProfilePostsSource.Liked, initialResumeEpoch = 2)
        viewModel.onShown(2)
        assertEquals(1, flow.likedPostsCalls.size, "a list created at the current epoch is already fresh")

        flow.likedPosts = loaded(fakeGlobalPost(id = "new"), fakeGlobalPost(id = "old"))
        viewModel.onShown(3)
        assertEquals(2, flow.likedPostsCalls.size, "shown at a newer epoch: one silent re-read")
        assertEquals(listOf("new", "old"), viewModel.ids())
        assertFalse(viewModel.isRefreshing.value, "the resume re-read shows no indicator")

        viewModel.onShown(3)
        viewModel.onShown(1)
        assertEquals(2, flow.likedPostsCalls.size, "the same or an older epoch never re-reads")
    }

    @Test
    fun aResumeDuringTheInitialLoadIsSkipped() {
        val flow = FakeProfilePostsFlow(userPosts = loaded(fakeGlobalPost(id = "p1")))
        val gate = CompletableDeferred<Unit>()
        flow.gate = gate
        val viewModel = vm(flow)
        viewModel.refresh() // the first ON_RESUME lands while page 1 is still loading
        gate.complete(Unit)
        assertEquals(1, flow.userPostsCalls.size, "exactly one page-1 read: the in-flight read is already fresh")
        assertEquals(listOf("p1"), viewModel.ids())
    }

    @Test
    fun loadMoreDuringASilentRefreshIssuesNoRead() {
        val flow = FakeProfilePostsFlow(userPosts = ProfilePostsOutcome.Loaded(page("a", 30), "c2"))
        val viewModel = vm(flow)
        val gate = CompletableDeferred<Unit>()
        flow.gate = gate

        viewModel.refresh() // silent: no indicator, but a read is in flight
        viewModel.onLoadMore()

        assertEquals(listOf<Pair<String, String?>>(self to null, self to null), flow.userPostsCalls, "no page-2 read")
        gate.complete(Unit)
        assertEquals(30, viewModel.ids().size, "no stale page appended onto the fresh page 1")
    }

    @Test
    fun aFailedSilentRefreshKeepsTheLoadedList_butAFailedPullShowsTheError() {
        val flow = FakeProfilePostsFlow(userPosts = loaded(fakeGlobalPost(id = "p1")))
        val viewModel = vm(flow)
        flow.userPosts = ProfilePostsOutcome.NetworkError

        viewModel.refresh()
        assertEquals(listOf("p1"), viewModel.ids(), "a failed resume refresh changes nothing")

        viewModel.reload()
        assertIs<ProfilePostsUiState.Error>(viewModel.uiState.value, "a failed pull still surfaces the error")
    }

    @Test
    fun aPullRequestedInFlightRunsOnceItLands_neverInParallel() {
        val flow = FakeProfilePostsFlow(userPosts = loaded(fakeGlobalPost(id = "p1")))
        val viewModel = vm(flow)
        val gate = CompletableDeferred<Unit>()
        flow.gate = gate

        viewModel.reload()
        assertTrue(viewModel.isRefreshing.value)
        viewModel.reload()
        viewModel.reload()
        assertEquals(2, flow.userPostsCalls.size, "one read at a time")

        gate.complete(Unit)
        assertEquals(3, flow.userPostsCalls.size, "the queued re-read runs once, after the in-flight one")
    }

    @Test
    fun aPullQueuedBehindASilentRead_keepsItsIndicator_andSurfacesItsFailure() {
        val flow = FakeProfilePostsFlow(userPosts = loaded(fakeGlobalPost(id = "p1")))
        val viewModel = vm(flow)
        val gate = CompletableDeferred<Unit>()
        flow.gate = gate

        viewModel.refresh() // a silent resume read is in flight
        viewModel.reload() // the user pulls meanwhile
        assertTrue(viewModel.isRefreshing.value, "the queued pull shows its indicator at once")

        flow.gate = null
        flow.userPosts = ProfilePostsOutcome.NetworkError
        gate.complete(Unit)
        assertEquals(3, flow.userPostsCalls.size, "the queued pull ran after the silent read")
        assertIs<ProfilePostsUiState.Error>(viewModel.uiState.value, "the queued pull surfaces its failure")
        assertFalse(viewModel.isRefreshing.value)
    }

    @Test
    fun aFailedFollowDrivenReload_keepsThePagesAndThePagingGuard() {
        val follows = MutableStateFlow<Boolean?>(false)
        val flow = FakeProfilePostsFlow(userPosts = ProfilePostsOutcome.Loaded(page("a", 30), null))
        flow.userPostsQueue += ProfilePostsOutcome.Loaded(page("a", 30), "c2")
        flow.userPostsQueue += ProfilePostsOutcome.Loaded(page("b", 5), null)
        val viewModel = vm(flow, ProfilePostsSource.Authored(other), viewerFollows = follows)
        viewModel.onLoadMore()
        assertEquals(35, viewModel.ids().size)

        flow.userPosts = ProfilePostsOutcome.NetworkError
        follows.value = true // a settled follow change re-reads silently, and that read fails
        assertEquals(3, flow.userPostsCalls.size)
        assertEquals(35, viewModel.ids().size, "the failed silent read keeps both pages")

        viewModel.refresh()
        assertEquals(3, flow.userPostsCalls.size, "the next resume is still skipped while the pages are loaded")
    }

    // ---- follow-driven re-read ----

    @Test
    fun followingAPrivateUserReloadsOnlyOnceTheFollowSettles() {
        val follows = MutableStateFlow<Boolean?>(false)
        val flow = FakeProfilePostsFlow(userPosts = ProfilePostsOutcome.Private)
        val viewModel = vm(flow, ProfilePostsSource.Authored(other), viewerFollows = follows)
        assertEquals(ProfilePostsUiState.Private, viewModel.uiState.value)
        flow.userPosts = loaded(fakeGlobalPost(id = "x1", authorUserId = other), fakeGlobalPost(id = "x2", authorUserId = other))

        follows.value = null // the follow POST is in flight
        assertEquals(1, flow.userPostsCalls.size, "no list request while the follow is in flight")
        follows.value = true // settled as followed
        assertEquals(2, flow.userPostsCalls.size, "the list is re-read once the follow settles")
        assertEquals(listOf("x1", "x2"), viewModel.ids())

        follows.value = null
        follows.value = true // a failed unfollow that settled back: no change, no read
        assertEquals(2, flow.userPostsCalls.size)
        flow.userPosts = ProfilePostsOutcome.Private
        follows.value = false // unfollow settled → re-gated
        assertEquals(3, flow.userPostsCalls.size)
        assertEquals(ProfilePostsUiState.Private, viewModel.uiState.value)
    }

    // End to end through the real ProfileViewModel: the list follows the SETTLED follow, never the optimistic flip.
    @Test
    fun followingAPrivateUser_throughTheProfileViewModel_reloadsOnlyOnceTheFollowSettles() {
        val profileFlow =
            FakeProfileFlow(
                profileOutcome = ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile(other, followedByViewer = false)),
                followOutcome = FollowToggleOutcome.Followed,
            )
        val profile = ProfileViewModel(profileFlow, FakeSelfUserId(self), other, null)
        CoroutineScope(Dispatchers.Main).launch { profile.uiState.collect {} }
        val lists = FakeProfilePostsFlow(userPosts = ProfilePostsOutcome.Private)
        val postingan =
            ProfilePostsViewModel(
                ProfilePostsSource.Authored(other),
                lists,
                FakeLikeFlow(),
                FakeReportSubmitter(),
                FakeSelfUserId(self),
                FakeBlockSubmitter(),
                FakePostDeleteBackend().repository,
                viewerFollows = profile.settledFollowedByViewer,
            ).also { it.activateUiState() }
        assertEquals(ProfilePostsUiState.Private, postingan.uiState.value)
        lists.userPosts = loaded(fakeGlobalPost(id = "x1", authorUserId = other), fakeGlobalPost(id = "x2", authorUserId = other))

        profileFlow.actionGate = CompletableDeferred()
        profile.onToggleFollow()
        assertTrue(profile.uiState.value.followedByViewer, "the header flips optimistically")
        assertEquals(1, lists.userPostsCalls.size, "no list request while the follow is in flight")

        profileFlow.actionGate!!.complete(Unit)
        assertEquals(2, lists.userPostsCalls.size, "one re-read once the follow settles")
        assertEquals(listOf("x1", "x2"), postingan.ids())
    }

    @Test
    fun theFirstFollowValueNeverReloads() {
        val follows = MutableStateFlow<Boolean?>(null)
        val flow = FakeProfilePostsFlow(userPosts = loaded(fakeGlobalPost(id = "p1")))
        vm(flow, ProfilePostsSource.Authored(other), viewerFollows = follows)
        follows.value = true // the profile loaded after the list was created
        assertEquals(1, flow.userPostsCalls.size, "the first settled value is only recorded")
    }

    // ---- kebab gates ----

    @Test
    fun noKebabActionBeforeTheSelfIdResolves() {
        val viewModel =
            vm(FakeProfilePostsFlow(likedPosts = loaded(fakeGlobalPost(id = "p1", authorUserId = other))), ProfilePostsSource.Liked)
        assertNull(viewModel.deleteActionFor("p1", selfUserId = null))
        assertNull(viewModel.reportActionFor("p1", selfUserId = null))
        assertNull(viewModel.blockActionFor("p1", selfUserId = null))
    }

    @Test
    fun selfPostinganOffersOnlyDelete() {
        val viewModel = vm(FakeProfilePostsFlow(userPosts = loaded(fakeGlobalPost(id = "mine", authorUserId = self))))
        assertNotNull(viewModel.deleteActionFor("mine", self))
        assertNull(viewModel.reportActionFor("mine", self))
        assertNull(viewModel.blockActionFor("mine", self))
    }

    @Test
    fun anotherUsersPostinganOffersOnlyReport() {
        val viewModel =
            vm(
                FakeProfilePostsFlow(userPosts = loaded(fakeGlobalPost(id = "theirs", authorUserId = other))),
                ProfilePostsSource.Authored(other),
            )
        assertNull(viewModel.deleteActionFor("theirs", self))
        assertNotNull(viewModel.reportActionFor("theirs", self))
        assertNull(viewModel.blockActionFor("theirs", self), "blocking the owner stays on the profile header kebab")
    }

    @Test
    fun disukaiOffersDeleteOnOwnPosts_andReportPlusBlockOnOthers() {
        val viewModel =
            vm(
                FakeProfilePostsFlow(
                    likedPosts = loaded(fakeGlobalPost(id = "P1", authorUserId = self), fakeGlobalPost(id = "P2", authorUserId = other)),
                ),
                ProfilePostsSource.Liked,
            )
        assertNotNull(viewModel.deleteActionFor("P1", self))
        assertNull(viewModel.reportActionFor("P1", self))
        assertNull(viewModel.blockActionFor("P1", self))
        assertNull(viewModel.deleteActionFor("P2", self))
        assertNotNull(viewModel.reportActionFor("P2", self))
        assertNotNull(viewModel.blockActionFor("P2", self))
        assertNull(viewModel.deleteActionFor("gone", self), "a post not in the loaded set → no action")
    }

    @Test
    fun aConfirmedBlockInDisukaiDropsEveryPostByTheAuthor() {
        val blocker = FakeBlockSubmitter()
        val viewModel =
            vm(
                FakeProfilePostsFlow(
                    likedPosts =
                        loaded(
                            fakeGlobalPost(id = "a1", authorUserId = other),
                            fakeGlobalPost(id = "s1", authorUserId = self),
                            fakeGlobalPost(id = "a2", authorUserId = other),
                        ),
                ),
                ProfilePostsSource.Liked,
                blockSubmitter = blocker,
            )
        viewModel.blockActionFor("a1", self)!!.invoke()
        viewModel.onBlockConfirmed()
        assertEquals(other, blocker.lastUserId)
        assertEquals(listOf("s1"), viewModel.ids())
    }

    // ---- delete ----

    @Test
    fun confirmingRemovesTheCardBeforeTheServerAnswers_withOneDelete() {
        val backend = FakePostDeleteBackend().apply { gate = CompletableDeferred() }
        val flow =
            FakeProfilePostsFlow(
                userPosts = loaded(fakeGlobalPost(id = "a", authorUserId = self), fakeGlobalPost(id = "P", authorUserId = self)),
            )
        val viewModel = vm(flow, deleteBackend = backend)

        viewModel.deleteActionFor("P", self)!!.invoke()
        viewModel.onDeleteConfirmed()

        assertEquals(listOf("P"), backend.requests, "exactly one DELETE")
        assertEquals(listOf("a"), viewModel.ids(), "the card leaves while the DELETE is in flight")
        assertFalse(viewModel.headerStale.value, "the header is not stale before the server answers")
        backend.gate!!.complete(Unit)
        assertEquals(listOf("a"), viewModel.ids())
        assertTrue(viewModel.headerStale.value, "a confirmed delete flags the header for one re-read")
        viewModel.onHeaderRefreshRequested()
        assertFalse(viewModel.headerStale.value, "consumed once handled")
        assertEquals(1, flow.userPostsCalls.size, "removal issues no list refetch")
    }

    @Test
    fun aFailedDeleteRestoresTheCardAtItsIndex_withTheOneShot() {
        val backend = FakePostDeleteBackend(HttpStatusCode.InternalServerError)
        val viewModel =
            vm(
                FakeProfilePostsFlow(
                    userPosts =
                        loaded(
                            fakeGlobalPost(id = "a", authorUserId = self),
                            fakeGlobalPost(id = "P", authorUserId = self),
                            fakeGlobalPost(id = "b", authorUserId = self),
                        ),
                ),
                deleteBackend = backend,
            )
        viewModel.deleteActionFor("P", self)!!.invoke()
        viewModel.onDeleteConfirmed()
        assertEquals(listOf("a", "P", "b"), viewModel.ids())
        assertTrue(viewModel.deleteFailed.value)
        assertFalse(viewModel.headerStale.value, "a failed delete never signals a header re-read")
        viewModel.onDeleteMessageShown()
        assertFalse(viewModel.deleteFailed.value)
    }

    @Test
    fun cancellingIssuesNoRequest() {
        val backend = FakePostDeleteBackend()
        val viewModel = vm(FakeProfilePostsFlow(userPosts = loaded(fakeGlobalPost(id = "P", authorUserId = self))), deleteBackend = backend)
        viewModel.deleteActionFor("P", self)!!.invoke()
        viewModel.onDeleteDialogDismissed()
        viewModel.onDeleteConfirmed()
        assertNull(viewModel.deleteTarget.value)
        assertEquals(emptyList(), backend.requests)
        assertEquals(listOf("P"), viewModel.ids())
    }

    @Test
    fun deletingTheLastPostProjectsEmpty() {
        val viewModel = vm(FakeProfilePostsFlow(userPosts = loaded(fakeGlobalPost(id = "P", authorUserId = self))))
        viewModel.deleteActionFor("P", self)!!.invoke()
        viewModel.onDeleteConfirmed()
        assertEquals(ProfilePostsUiState.Empty, viewModel.uiState.value)
    }

    // ---- like ----

    @Test
    fun likeFlipsInTheRetainedOutcome_andACapRaisesTheOneShot() {
        val likeFlow = FakeLikeFlow(LikeOutcome.Liked)
        val viewModel = vm(FakeProfilePostsFlow(userPosts = loaded(fakeGlobalPost(id = "p1", likedByViewer = false))), likeFlow = likeFlow)
        viewModel.toggleLike("p1", currentlyLiked = false)
        val content = assertIs<ProfilePostsUiState.Content>(viewModel.uiState.value)
        assertTrue(content.posts.single().likedByViewer)
        assertEquals(13, content.posts.single().likeCount, "the count follows the like")

        likeFlow.outcome = LikeOutcome.RateLimited(retryAfterSeconds = 60)
        viewModel.toggleLike("p1", currentlyLiked = true)
        assertEquals(60L, viewModel.likeCapRetryAfterSeconds.value)
    }

    private fun ProfilePostsViewModel.activateUiState() {
        CoroutineScope(Dispatchers.Main).launch { uiState.collect {} }
    }

    // ---- mobile-post-card-send-message: the card send action per list surface ----

    @Test
    fun sendActionFollowsAuthorshipOnEveryListSurface() {
        val chat = FakeChatFlow()
        val selfPostingan = vm(FakeProfilePostsFlow(userPosts = loaded(fakeGlobalPost(id = "mine", authorUserId = self))), chatFlow = chat)
        assertNull(selfPostingan.sendMessageActionFor("mine", self), "self Postingan → no send action (own posts)")
        assertNull(selfPostingan.sendMessageActionFor("mine", selfUserId = null), "unresolved self id → no action")

        val otherPostingan =
            vm(
                FakeProfilePostsFlow(userPosts = loaded(fakeGlobalPost(id = "theirs", authorUserId = other))),
                ProfilePostsSource.Authored(other),
                chatFlow = chat,
            )
        assertNotNull(otherPostingan.sendMessageActionFor("theirs", self), "another user's Postingan → the owner's card has one")

        val disukai =
            vm(
                FakeProfilePostsFlow(
                    likedPosts =
                        loaded(
                            fakeGlobalPost(id = "P1", authorUserId = self),
                            fakeGlobalPost(id = "P2", authorUserId = other, authorIsPremium = true),
                        ),
                ),
                ProfilePostsSource.Liked,
                chatFlow = chat,
            )
        assertNull(disukai.sendMessageActionFor("P1", self), "Disukai: own liked post → none")
        disukai.sendMessageActionFor("P2", self)!!.invoke()
        assertEquals(listOf(other), chat.createdRecipientIds, "Disukai: another author's post → their chat")
        assertEquals("P2", disukai.openChat.value?.embed?.postId)
        assertEquals(true, disukai.openChat.value?.authorIsPremium, "the chat starts with the author's badge")

        val unbound =
            vm(
                FakeProfilePostsFlow(userPosts = loaded(fakeGlobalPost(id = "theirs", authorUserId = other))),
                ProfilePostsSource.Authored(other),
            )
        assertNull(unbound.sendMessageActionFor("theirs", self), "no ChatFlow bound → no action")
    }
}
