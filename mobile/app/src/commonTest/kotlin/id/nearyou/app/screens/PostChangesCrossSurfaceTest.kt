package id.nearyou.app.screens

import androidx.lifecycle.ViewModelStore
import id.nearyou.app.data.block.FakeBlockSubmitter
import id.nearyou.app.data.like.FakeLikeFlow
import id.nearyou.app.data.post.FakePostDeleteBackend
import id.nearyou.app.data.post.PostChange
import id.nearyou.app.data.post.PostChanges
import id.nearyou.app.data.profile.SelfProfileCache
import id.nearyou.app.data.report.FakeReportSubmitter
import id.nearyou.app.post.FakePostDetailFlow
import id.nearyou.app.post.FakePostEditFlow
import id.nearyou.app.post.PostRefreshOutcome
import id.nearyou.app.post.RepliesOutcome
import id.nearyou.app.post.ReplyDeleteOutcome
import id.nearyou.app.post.fakeReply
import id.nearyou.app.profile.FakeProfileFlow
import id.nearyou.app.screens.post.PostDetailViewModel
import id.nearyou.app.screens.routing.PostDetailRoute
import id.nearyou.app.screens.timeline.FakeSelfUserId
import id.nearyou.app.screens.timeline.FollowingTimelineViewModel
import id.nearyou.app.screens.timeline.GlobalTimelineViewModel
import id.nearyou.app.screens.timeline.NearbyTimelineViewModel
import id.nearyou.app.screens.username.FakeSelfUserIdProvider
import id.nearyou.app.timeline.FakeFollowingTimelineFlow
import id.nearyou.app.timeline.FakeGlobalTimelineFlow
import id.nearyou.app.timeline.FakeNearbyTimelineFlow
import id.nearyou.app.timeline.FollowingTimelineOutcome
import id.nearyou.app.timeline.GlobalTimelineOutcome
import id.nearyou.app.timeline.NearbyTimelineOutcome
import id.nearyou.app.timeline.fakeFollowingPost
import id.nearyou.app.timeline.fakeGlobalPost
import id.nearyou.app.timeline.fakeNearbyPost
import id.nearyou.distance.LatLng
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `mobile-post-card` § "Feed cards follow what happened to their post on another screen": the three Beranda feeds
 * apply [PostChanges] to the rows they hold, with no refetch. The likes and edits are recorded by the repositories
 * (`PostDetailApiTest`, `PostEditRepositoryTest`); the fresh read and the replies by post detail.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PostChangesCrossSurfaceTest {
    private data class Row(val content: String, val editedAt: String?, val liked: Boolean, val likes: Int?, val replies: Int)

    private val postChanges = PostChanges()

    @BeforeTest
    fun setMainDispatcher() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun resetMainDispatcher() = Dispatchers.resetMain()

    private fun global(flow: FakeGlobalTimelineFlow) =
        GlobalTimelineViewModel(
            flow,
            FakeLikeFlow(),
            FakeReportSubmitter(),
            FakeSelfUserId("self"),
            FakeBlockSubmitter(),
            FakePostDeleteBackend().repository,
            postChanges,
        )

    private fun nearby(flow: FakeNearbyTimelineFlow) =
        NearbyTimelineViewModel(
            flow,
            FakeLikeFlow(),
            FakeProfileFlow(),
            FakeSelfUserId("self"),
            FakeReportSubmitter(),
            FakeBlockSubmitter(),
            FakePostDeleteBackend().repository,
            postChanges,
        )

    private fun following(flow: FakeFollowingTimelineFlow) =
        FollowingTimelineViewModel(
            flow,
            FakeLikeFlow(),
            FakeReportSubmitter(),
            FakeSelfUserId("self"),
            FakeBlockSubmitter(),
            postChanges,
        )

    private fun GlobalTimelineViewModel.rows() =
        (outcome.value as GlobalTimelineOutcome.Loaded).posts.map {
            Row(it.content, it.editedAt, it.likedByViewer, it.likeCount, it.replyCount)
        }

    private fun detail(
        flow: FakePostDetailFlow = FakePostDetailFlow(),
        editFlow: FakePostEditFlow = FakePostEditFlow(),
        likeCount: Int? = 12,
    ) = PostDetailViewModel(
        PostDetailRoute(
            postId = "p1",
            content = "halo",
            cityName = "Jakarta",
            distanceM = null,
            createdAtIso = "2026-06-06T10:00:00Z",
            likedByViewer = false,
            likeCount = likeCount,
            replyCount = if (likeCount == null) 0 else 2,
            authorUsername = "raka.jkt",
            authorDisplayName = "Raka Pratama",
        ),
        flow,
        editFlow,
        FakeSelfUserIdProvider("self"),
        FakeReportSubmitter(),
        FakeBlockSubmitter(),
        FakePostDeleteBackend().repository,
        postChanges,
        FakeProfileFlow(),
        SelfProfileCache(),
    )

    @Test
    fun aChange_reachesAllThreeFeeds_onlyItsOwnPost_withNoRefetch() =
        runTest {
            val nearbyFlow =
                FakeNearbyTimelineFlow(
                    NearbyTimelineOutcome.Loaded(
                        listOf(fakeNearbyPost("p1", content = "halo"), fakeNearbyPost("p2", content = "lain")),
                        null,
                        upsell = null,
                        anchor = LatLng(-6.2, 106.8),
                    ),
                )
            val followingFlow =
                FakeFollowingTimelineFlow(
                    FollowingTimelineOutcome.Loaded(
                        listOf(fakeFollowingPost("p1", content = "halo"), fakeFollowingPost("p2", content = "lain")),
                        null,
                        null,
                    ),
                )
            val globalFlow =
                FakeGlobalTimelineFlow(
                    GlobalTimelineOutcome.Loaded(
                        listOf(fakeGlobalPost("p1", content = "halo"), fakeGlobalPost("p2", content = "lain")),
                        null,
                        null,
                    ),
                )
            val nearby = nearby(nearbyFlow)
            val following = following(followingFlow)
            val global = global(globalFlow)
            advanceUntilIdle()

            postChanges.record(PostChange("p1", likedByViewer = true))
            postChanges.record(PostChange("p1", replyCount = 3))
            postChanges.record(PostChange("p1", content = "baru", editedAt = "2026-06-06T10:05:00Z"))
            // The same like again (the card's own tap is recorded too) must not count twice.
            postChanges.record(PostChange("p1", likedByViewer = true))
            advanceUntilIdle()

            val expected = listOf(Row("baru", "2026-06-06T10:05:00Z", true, 13, 3), Row("lain", null, false, 12, 2))
            assertEquals(
                expected,
                (nearby.outcome.value as NearbyTimelineOutcome.Loaded).posts.map {
                    Row(it.content, it.editedAt, it.likedByViewer, it.likeCount, it.replyCount)
                },
            )
            assertEquals(
                expected,
                (following.outcome.value as FollowingTimelineOutcome.Loaded).posts.map {
                    Row(it.content, it.editedAt, it.likedByViewer, it.likeCount, it.replyCount)
                },
            )
            assertEquals(expected, global.rows())
            assertEquals(
                listOf(1, 1, 1),
                listOf(nearbyFlow.loadInvocationCount, followingFlow.loadInvocationCount, globalFlow.loadInvocationCount),
            )
        }

    @Test
    fun aRefresh_winsOverOlderChanges_butNotOverOneMadeWhileItRan() =
        runTest {
            val flow = FakeGlobalTimelineFlow(GlobalTimelineOutcome.Loaded(listOf(fakeGlobalPost("p1", content = "halo")), null, null))
            val feed = global(flow)
            postChanges.record(PostChange("p1", replyCount = 3))
            advanceUntilIdle()
            flow.outcome = GlobalTimelineOutcome.Loaded(listOf(fakeGlobalPost("p1", content = "halo", replyCount = 9)), null, null)

            feed.reload()
            advanceUntilIdle()
            assertEquals(9, feed.rows().single().replies, "the older change is not applied again")

            val gate = CompletableDeferred<Unit>()
            flow.firstPageGate = gate
            feed.reload()
            postChanges.record(PostChange("p1", likedByViewer = true))
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(Row("halo", null, true, 13, 9), feed.rows().single(), "a page asked for before the like keeps the like")
        }

    @Test
    fun postDetail_bringsItsFreshRead_andTheViewersReplies_toTheFeed() =
        runTest {
            val feed =
                global(FakeGlobalTimelineFlow(GlobalTimelineOutcome.Loaded(listOf(fakeGlobalPost("p1", content = "halo")), null, null)))
            val detail =
                detail(
                    FakePostDetailFlow(repliesOutcome = RepliesOutcome.Loaded(listOf(fakeReply("mine", authorId = "self")), null)),
                    FakePostEditFlow(
                        refreshOutcome =
                            PostRefreshOutcome.Loaded(
                                "baru",
                                editedAt = "2026-06-06T10:05:00Z",
                                isAuthor = false,
                                likedByViewer = false,
                                likeCount = 20,
                                replyCount = 5,
                            ),
                    ),
                )
            detail.refreshPost()
            advanceUntilIdle()
            assertEquals(Row("baru", "2026-06-06T10:05:00Z", false, 20, 5), feed.rows().single())

            detail.onSubmitReply("hai")
            advanceUntilIdle()
            assertEquals(6, feed.rows().single().replies)

            detail.onDeleteReplyClicked("mine")
            detail.onDeleteReplyConfirmed()
            advanceUntilIdle()
            assertEquals(5, feed.rows().single().replies)
        }

    @Test
    fun aReplyStillOnItsWay_whenPostDetailCloses_stillReachesTheFeed() =
        runTest {
            val feed = global(FakeGlobalTimelineFlow(GlobalTimelineOutcome.Loaded(listOf(fakeGlobalPost("p1")), null, null)))
            val gate = CompletableDeferred<Unit>()
            val detail = detail(FakePostDetailFlow(replyGate = gate))
            detail.onSubmitReply("hai")
            ViewModelStore().apply {
                put("postDetail", detail)
                clear()
            }
            assertEquals(2, feed.rows().single().replies)

            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(3, feed.rows().single().replies)
        }

    @Test
    fun aWriteThatIsNotConfirmed_neverReachesTheFeed() =
        runTest {
            val feed =
                global(FakeGlobalTimelineFlow(GlobalTimelineOutcome.Loaded(listOf(fakeGlobalPost("p1", content = "halo")), null, null)))
            val likeGate = CompletableDeferred<Unit>()
            val deleteGate = CompletableDeferred<Unit>()
            val detail =
                detail(
                    FakePostDetailFlow(
                        repliesOutcome = RepliesOutcome.Loaded(listOf(fakeReply("mine", authorId = "self")), null),
                        deleteOutcome = ReplyDeleteOutcome.NetworkError,
                        toggleGate = likeGate,
                        deleteGate = deleteGate,
                    ),
                    FakePostEditFlow(
                        refreshOutcome = PostRefreshOutcome.Loaded("halo", null, isAuthor = false, likeCount = 12, replyCount = 2),
                    ),
                )
            advanceUntilIdle()
            detail.onToggleLike()
            detail.onDeleteReplyClicked("mine")
            detail.onDeleteReplyConfirmed()
            // A fresh read that lands while both writes are in flight.
            detail.refreshPost()
            advanceUntilIdle()
            deleteGate.complete(Unit)
            advanceUntilIdle()

            assertEquals(Row("halo", null, false, 12, 2), feed.rows().single())
        }

    @Test
    fun aLikeMadeElsewhere_isNotUndone_byPostDetailsOlderLikeState() =
        runTest {
            val feed =
                global(FakeGlobalTimelineFlow(GlobalTimelineOutcome.Loaded(listOf(fakeGlobalPost("p1", content = "halo")), null, null)))
            val fresh = PostRefreshOutcome.Loaded("halo", null, isAuthor = false, likedByViewer = true, likeCount = 13, replyCount = 2)
            val editFlow = FakePostEditFlow(refreshOutcome = fresh)
            val detail = detail(editFlow = editFlow)
            // Liked on the author's profile, then back to post detail, which still shows its own "not liked".
            postChanges.record(PostChange("p1", likedByViewer = true))
            detail.refreshPost()
            advanceUntilIdle()
            assertEquals(Row("halo", null, true, 13, 2), feed.rows().single())

            // An answer from before an unlike and an edit that were confirmed while it was on its way.
            val gate = CompletableDeferred<Unit>()
            editFlow.refreshGate = gate
            detail.refreshPost()
            // The read that the edit itself starts does not answer here.
            editFlow.refreshGate = CompletableDeferred()
            postChanges.record(PostChange("p1", likedByViewer = false))
            postChanges.record(PostChange("p1", content = "baru"))
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(Row("baru", null, false, 12, 2), feed.rows().single())
        }

    @Test
    fun aReplyFromAnEntryWithoutCounts_neverWritesAPlaceholderCount() =
        runTest {
            val feed =
                global(FakeGlobalTimelineFlow(GlobalTimelineOutcome.Loaded(listOf(fakeGlobalPost("p1", replyCount = 20)), null, null)))
            detail(likeCount = null).onSubmitReply("hai")
            advanceUntilIdle()
            assertEquals(20, feed.rows().single().replies)
        }

    @Test
    fun aDeleteThatFails_isNotCounted_whenAnotherOneSucceeds() =
        runTest {
            val feed =
                global(FakeGlobalTimelineFlow(GlobalTimelineOutcome.Loaded(listOf(fakeGlobalPost("p1", replyCount = 2)), null, null)))
            val replies = RepliesOutcome.Loaded(listOf(fakeReply("a", authorId = "self"), fakeReply("b", authorId = "self")), null)
            val pending = CompletableDeferred<Unit>()
            val flow = FakePostDetailFlow(repliesOutcome = replies, deleteGate = pending)
            val detail = detail(flow)
            detail.onDeleteReplyClicked("a")
            detail.onDeleteReplyConfirmed()
            flow.deleteGate = null
            detail.onDeleteReplyClicked("b")
            detail.onDeleteReplyConfirmed()
            advanceUntilIdle()
            assertEquals(1, feed.rows().single().replies, "only the confirmed delete counts, not the one still pending")
        }

    @Test
    fun aPageThatWasOnItsWay_takesTheChange_inEveryFeed() =
        runTest {
            val first = NearbyTimelineOutcome.Loaded(listOf(fakeNearbyPost("p1")), "c1", upsell = null, anchor = LatLng(-6.2, 106.8))
            val nearbyFlow =
                FakeNearbyTimelineFlow(first, loadMorePages = listOf(first.copy(posts = listOf(fakeNearbyPost("p2")), nextCursor = null)))
            val nearby = nearby(nearbyFlow)
            val following =
                following(
                    FakeFollowingTimelineFlow(
                        FollowingTimelineOutcome.Loaded(listOf(fakeFollowingPost("p1")), "c1", null),
                        loadMorePages = listOf(FollowingTimelineOutcome.Loaded(listOf(fakeFollowingPost("p2")), null, null)),
                    ).apply { onLoadMore = { postChanges.record(PostChange("p2", replyCount = 7)) } },
                )
            val global =
                global(
                    FakeGlobalTimelineFlow(
                        GlobalTimelineOutcome.Loaded(listOf(fakeGlobalPost("p1")), "c1", null),
                        loadMorePages = listOf(GlobalTimelineOutcome.Loaded(listOf(fakeGlobalPost("p2")), null, null)),
                    ).apply { onLoadMore = { postChanges.record(PostChange("p2", replyCount = 7)) } },
                )
            advanceUntilIdle()
            val more = CompletableDeferred<Unit>()
            nearbyFlow.loadMoreGate = more
            nearby.onLoadMore()
            following.onLoadMore()
            global.onLoadMore()
            more.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf(2, 7), (nearby.outcome.value as NearbyTimelineOutcome.Loaded).posts.map { it.replyCount })
            assertEquals(listOf(2, 7), (following.outcome.value as FollowingTimelineOutcome.Loaded).posts.map { it.replyCount })
            assertEquals(listOf(2, 7), global.rows().map { it.replies })

            val refresh = CompletableDeferred<Unit>()
            nearbyFlow.firstPageGate = refresh
            nearby.reload()
            postChanges.record(PostChange("p1", replyCount = 9))
            refresh.complete(Unit)
            advanceUntilIdle()
            assertEquals(9, (nearby.outcome.value as NearbyTimelineOutcome.Loaded).posts.first().replyCount)
        }

    private fun read(
        content: String,
        editedAt: String?,
    ) = PostRefreshOutcome.Loaded(content, editedAt = editedAt, isAuthor = true)

    private fun PostDetailViewModel.text() = uiState.value.content to uiState.value.editedAtIso

    // mobile-post-editing § "Post-detail follows a save that ends after the editor was closed"
    @Test
    fun aSaveThatEndsAfterTheRead_reachesPostDetail_andOnlyThatPost() =
        runTest {
            val editFlow = FakePostEditFlow(refreshOutcome = read("lama", null))
            val detail = detail(editFlow = editFlow)
            backgroundScope.launch { detail.uiState.collect {} }
            detail.refreshPost()
            advanceUntilIdle()
            assertEquals("lama" to null, detail.text())
            assertEquals(1, editFlow.refreshCount, "its own read starts no other one")

            postChanges.record(PostChange("p2", content = "postingan lain"))
            postChanges.record(PostChange("p1", likedByViewer = true))
            advanceUntilIdle()
            assertEquals(1, editFlow.refreshCount)

            editFlow.refreshOutcome = read("baru", "2026-06-07T00:00:00Z")
            postChanges.record(PostChange("p1", content = "baru"))
            advanceUntilIdle()

            assertEquals("baru" to "2026-06-07T00:00:00Z", detail.text())
            assertEquals(2, editFlow.refreshCount)
        }

    @Test
    fun aSaveThatEndsAfterTheRead_showsAlsoWhenTheNextReadFails() =
        runTest {
            val editFlow = FakePostEditFlow(refreshOutcome = read("lama", null))
            val detail = detail(editFlow = editFlow)
            backgroundScope.launch { detail.uiState.collect {} }
            detail.refreshPost()
            advanceUntilIdle()

            editFlow.refreshOutcome = PostRefreshOutcome.Unavailable
            postChanges.record(PostChange("p1", content = "baru"))
            advanceUntilIdle()

            assertEquals("baru" to null, detail.text())
        }

    @Test
    fun aReadThatOverlapsTheSave_doesNotBringTheOldTextBack() =
        runTest {
            val overlapping = CompletableDeferred<Unit>()
            val next = CompletableDeferred<Unit>()
            val editFlow = FakePostEditFlow(refreshOutcome = read("lama", null), refreshGate = overlapping)
            val detail = detail(editFlow = editFlow)
            backgroundScope.launch { detail.uiState.collect {} }
            detail.refreshPost()
            editFlow.refreshGate = next
            postChanges.record(PostChange("p1", content = "baru"))
            overlapping.complete(Unit)
            advanceUntilIdle()
            assertEquals("baru" to null, detail.text())

            editFlow.refreshOutcome = read("baru", "2026-06-07T00:00:00Z")
            next.complete(Unit)
            advanceUntilIdle()
            assertEquals("baru" to "2026-06-07T00:00:00Z", detail.text())
        }

    @Test
    fun twoOpenPagesOfOnePost_bothShowTheLabel_whicheverReadsFirst() =
        runTest {
            for (firstAnswer in 0..1) {
                val gates = List(2) { CompletableDeferred<Unit>() }
                val pages =
                    gates.map { gate ->
                        detail(editFlow = FakePostEditFlow(refreshOutcome = read("baru", "2026-06-07T00:00:00Z"), refreshGate = gate))
                    }
                pages.forEach { page -> backgroundScope.launch { page.uiState.collect {} } }
                postChanges.record(PostChange("p1", content = "baru"))
                gates[firstAnswer].complete(Unit)
                advanceUntilIdle()
                gates[1 - firstAnswer].complete(Unit)
                advanceUntilIdle()
                assertEquals(List(2) { "baru" to "2026-06-07T00:00:00Z" }, pages.map { it.text() }, "page $firstAnswer answered first")
            }
        }
}
