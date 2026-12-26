package id.nearyou.app.screens

import id.nearyou.app.data.block.FakeBlockSubmitter
import id.nearyou.app.data.like.FakeLikeFlow
import id.nearyou.app.data.post.FakePostDeleteBackend
import id.nearyou.app.data.post.PostChanges
import id.nearyou.app.data.profile.FakeProfilePostsFlow
import id.nearyou.app.data.profile.ProfilePostsOutcome
import id.nearyou.app.data.profile.SelfProfileCache
import id.nearyou.app.data.report.FakeReportSubmitter
import id.nearyou.app.post.FakePostDetailFlow
import id.nearyou.app.post.FakePostEditFlow
import id.nearyou.app.post.PostRefreshOutcome
import id.nearyou.app.profile.FakeProfileFlow
import id.nearyou.app.screens.post.PostDetailViewModel
import id.nearyou.app.screens.profile.ProfilePostsSource
import id.nearyou.app.screens.profile.ProfilePostsUiState
import id.nearyou.app.screens.profile.ProfilePostsViewModel
import id.nearyou.app.screens.routing.PostDetailRoute
import id.nearyou.app.screens.search.SearchUiState
import id.nearyou.app.screens.search.SearchViewModel
import id.nearyou.app.screens.timeline.FakeSelfUserId
import id.nearyou.app.screens.timeline.GlobalTimelineUiState
import id.nearyou.app.screens.timeline.GlobalTimelineViewModel
import id.nearyou.app.screens.username.FakeSelfUserIdProvider
import id.nearyou.app.screens.username.selfProfile
import id.nearyou.app.search.FakeSearchFlow
import id.nearyou.app.search.SearchOutcome
import id.nearyou.app.search.fakeSearchHit
import id.nearyou.app.timeline.FakeGlobalTimelineFlow
import id.nearyou.app.timeline.GlobalTimelineOutcome
import id.nearyou.app.timeline.fakeGlobalPost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `mobile-post-deletion` § "Every post-listing surface drops session-deleted posts": a delete from
 * post-detail removes the post from the Global feed AND the search results through the ONE shared
 * repository's session-deleted set — with no timeline or search refetch.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PostDeletionCrossSurfaceTest {
    @AfterTest
    fun resetMainDispatcher() {
        Dispatchers.resetMain()
    }

    @Test
    fun aPostDetailDelete_dropsThePostFromTheFeedAndSearch_withNoRefetch() =
        runTest {
            Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
            val backend = FakePostDeleteBackend()

            val timeline =
                FakeGlobalTimelineFlow(
                    GlobalTimelineOutcome.Loaded(
                        listOf(fakeGlobalPost(id = "mine", authorUserId = "self"), fakeGlobalPost(id = "other")),
                        null,
                        null,
                    ),
                )
            val global =
                GlobalTimelineViewModel(
                    timeline,
                    FakeLikeFlow(),
                    FakeReportSubmitter(),
                    FakeSelfUserId("self"),
                    FakeBlockSubmitter(),
                    backend.repository,
                    PostChanges(),
                )
            backgroundScope.launch { global.uiState.collect {} }

            val searchFlow =
                FakeSearchFlow(SearchOutcome.Results(listOf(fakeSearchHit(postId = "mine"), fakeSearchHit(postId = "other")), null))
            val search =
                SearchViewModel(
                    searchFlow,
                    FakeProfileFlow(selfProfile(isPremium = true)),
                    FakeSelfUserIdProvider("self"),
                    MutableStateFlow(false),
                    backend.repository.deletedPostIds,
                )
            backgroundScope.launch { search.uiState.collect {} }
            search.onQueryChange("jakarta")
            search.onSubmit()

            val detail =
                PostDetailViewModel(
                    PostDetailRoute(
                        postId = "mine",
                        content = "halo",
                        cityName = "Jakarta Selatan",
                        distanceM = null,
                        createdAtIso = "2026-06-06T10:00:00Z",
                        likedByViewer = false,
                        replyCount = 0,
                        authorUsername = "self.user",
                        authorDisplayName = "Self",
                    ),
                    FakePostDetailFlow(),
                    FakePostEditFlow(
                        refreshOutcome = PostRefreshOutcome.Loaded("halo", editedAt = null, isAuthor = true, authorUserId = "self"),
                    ),
                    FakeSelfUserIdProvider("self"),
                    FakeReportSubmitter(),
                    FakeBlockSubmitter(),
                    backend.repository,
                    PostChanges(),
                    FakeProfileFlow(),
                    SelfProfileCache(),
                )
            backgroundScope.launch { detail.uiState.collect {} }
            detail.refreshPost()
            advanceUntilIdle()

            val timelineLoads = timeline.loadInvocationCount
            val searchCalls = searchFlow.invocationCount
            assertEquals(listOf("mine", "other"), (global.uiState.value as GlobalTimelineUiState.Content).posts.map { it.id })

            detail.onDeletePostClicked()
            detail.onDeletePostConfirmed()
            advanceUntilIdle()

            assertTrue(detail.uiState.value.postDeletedPopBack, "post-detail pops back")
            assertEquals(listOf("other"), (global.uiState.value as GlobalTimelineUiState.Content).posts.map { it.id })
            assertEquals(listOf("other"), (search.uiState.value.surface as SearchUiState.Results).hits.map { it.postId })
            assertEquals(timelineLoads, timeline.loadInvocationCount, "no timeline refetch")
            assertEquals(searchCalls, searchFlow.invocationCount, "no search re-query")
        }

    // profile-post-tabs: the profile Postingan and Disukai lists drop a post deleted elsewhere, with no refetch.
    @Test
    fun aDeleteElsewhere_dropsThePostFromBothProfileLists_withNoRefetch() =
        runTest {
            Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
            val backend = FakePostDeleteBackend()
            val lists =
                FakeProfilePostsFlow(
                    userPosts =
                        ProfilePostsOutcome.Loaded(
                            listOf(fakeGlobalPost(id = "P", authorUserId = "self"), fakeGlobalPost(id = "A")),
                            null,
                        ),
                    likedPosts =
                        ProfilePostsOutcome.Loaded(
                            listOf(fakeGlobalPost(id = "P", authorUserId = "self"), fakeGlobalPost(id = "B")),
                            null,
                        ),
                )

            fun listVm(source: ProfilePostsSource) =
                ProfilePostsViewModel(
                    source,
                    lists,
                    FakeLikeFlow(),
                    FakeReportSubmitter(),
                    FakeSelfUserId("self"),
                    FakeBlockSubmitter(),
                    backend.repository,
                    viewerFollows = flowOf(null),
                ).also { vm -> backgroundScope.launch { vm.uiState.collect {} } }
            val postingan = listVm(ProfilePostsSource.Authored("self"))
            val disukai = listVm(ProfilePostsSource.Liked)
            advanceUntilIdle()
            val userCalls = lists.userPostsCalls.size
            val likedCalls = lists.likedPostsCalls.size

            backend.repository.delete("P") // e.g. from post-detail or the Global feed
            advanceUntilIdle()

            assertEquals(listOf("A"), (postingan.uiState.value as ProfilePostsUiState.Content).posts.map { it.id })
            assertEquals(listOf("B"), (disukai.uiState.value as ProfilePostsUiState.Content).posts.map { it.id })
            assertEquals(userCalls, lists.userPostsCalls.size, "no Postingan refetch")
            assertEquals(likedCalls, lists.likedPostsCalls.size, "no Disukai refetch")
        }
}
