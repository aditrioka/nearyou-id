package id.nearyou.app.screens.followlist

import androidx.lifecycle.ViewModelStore
import id.nearyou.app.followlist.FakeFollowListFlow
import id.nearyou.app.followlist.FollowListOutcome
import id.nearyou.app.followlist.FollowListPage
import id.nearyou.app.followlist.FollowListTab
import id.nearyou.app.followlist.FollowListUser
import id.nearyou.app.profile.FakeProfileFlow
import id.nearyou.app.profile.FollowToggleOutcome
import id.nearyou.app.profile.ProfileOutcome
import id.nearyou.app.screens.profile.ProfileMessage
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
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FollowListViewModelTest {
    @BeforeTest
    fun setMainDispatcher() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun resetMainDispatcher() {
        Dispatchers.resetMain()
    }

    /** Creates the VM + activates a background collector so the `WhileSubscribed` uiState shares. */
    private fun TestScope.vm(
        flow: FakeFollowListFlow,
        initial: FollowListTab = FollowListTab.Followers,
        profileFlow: FakeProfileFlow = FakeProfileFlow(),
    ): FollowListViewModel {
        val viewModel = FollowListViewModel(flow, profileFlow, userId = "p1", initialTab = initial)
        backgroundScope.launch { viewModel.uiState.collect {} }
        return viewModel
    }

    /** The profile reads after the one of the lists' owner, which the VM makes once when it opens. */
    private fun FakeProfileFlow.rowReads(): List<String> {
        assertEquals("p1", loadedUserIds.first())
        return loadedUserIds.drop(1)
    }

    @Test
    fun `the owner's name is read once and shown`() =
        runTest {
            val owner = FakeProfileFlow.sampleProfile(userId = "p1").copy(displayName = "Sari Uji")
            val profile = FakeProfileFlow(profileOutcome = ProfileOutcome.Loaded(owner)).apply { loadGate = CompletableDeferred() }
            val flow = FakeFollowListFlow().apply { responder = { _, _ -> rows(FakeFollowListFlow.user("a")) } }
            val viewModel = vm(flow, profileFlow = profile)
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.ownerName)
            assertEquals(listOf("a"), viewModel.rowsOf(FollowListTab.Followers).map { it.userId }, "the lists do not wait for the name")
            profile.loadGate!!.complete(Unit)
            advanceUntilIdle()
            assertEquals("Sari Uji", viewModel.uiState.value.ownerName)
            viewModel.onTabRevealed(FollowListTab.Following)
            advanceUntilIdle()
            assertEquals(listOf("p1"), profile.loadedUserIds)
        }

    @Test
    fun `a failed read of the owner says nothing`() =
        runTest {
            for (outcome in listOf(ProfileOutcome.NetworkError, ProfileOutcome.NotFound)) {
                val flow = FakeFollowListFlow().apply { responder = { _, _ -> rows(FakeFollowListFlow.user("a")) } }
                val viewModel = vm(flow, profileFlow = FakeProfileFlow(profileOutcome = outcome))
                advanceUntilIdle()
                assertNull(viewModel.uiState.value.ownerName)
                assertNull(viewModel.uiState.value.message)
                assertEquals(1, viewModel.rowsOf(FollowListTab.Followers).size)
            }
        }

    @Test
    fun `init loads the initial tab and leaves the other tab loading until revealed`() =
        runTest {
            val flow = FakeFollowListFlow().apply { responder = { _, _ -> FakeFollowListFlow.page(listOf("a", "b"), null) } }
            val viewModel = vm(flow, initial = FollowListTab.Followers)
            advanceUntilIdle()
            val followers = assertIs<FollowListTabUiState.Content>(viewModel.uiState.value.followers)
            assertEquals(2, followers.users.size)
            assertEquals(FollowListTabUiState.Loading, viewModel.uiState.value.following)
            assertEquals(0, flow.callCount(FollowListTab.Following))
            assertEquals(FollowListTab.Followers, viewModel.initialTab)
        }

    @Test
    fun `onTabRevealed lazily loads the other tab exactly once`() =
        runTest {
            val flow = FakeFollowListFlow().apply { responder = { _, _ -> FakeFollowListFlow.page(listOf("a"), null) } }
            val viewModel = vm(flow, initial = FollowListTab.Followers)
            advanceUntilIdle()
            viewModel.onTabRevealed(FollowListTab.Following)
            advanceUntilIdle()
            assertIs<FollowListTabUiState.Content>(viewModel.uiState.value.following)
            assertEquals(1, flow.callCount(FollowListTab.Following))
            viewModel.onTabRevealed(FollowListTab.Following)
            advanceUntilIdle()
            assertEquals(1, flow.callCount(FollowListTab.Following))
        }

    @Test
    fun `initialTab Following deep-links the following tab as the loaded one`() =
        runTest {
            val flow = FakeFollowListFlow().apply { responder = { tab, _ -> FakeFollowListFlow.page(listOf(tab.name), null) } }
            val viewModel = vm(flow, initial = FollowListTab.Following)
            advanceUntilIdle()
            assertEquals(FollowListTab.Following, viewModel.initialTab)
            assertIs<FollowListTabUiState.Content>(viewModel.uiState.value.following)
            assertEquals(FollowListTabUiState.Loading, viewModel.uiState.value.followers)
        }

    @Test
    fun `load-more appends the next page and stops at a null cursor`() =
        runTest {
            val flow =
                FakeFollowListFlow().apply {
                    responder = { _, cursor ->
                        if (cursor == null) FakeFollowListFlow.page(listOf("a", "b"), "C1") else FakeFollowListFlow.page(listOf("c"), null)
                    }
                }
            val viewModel = vm(flow)
            advanceUntilIdle()
            viewModel.onLoadMore(FollowListTab.Followers)
            advanceUntilIdle()
            val content = assertIs<FollowListTabUiState.Content>(viewModel.uiState.value.followers)
            assertEquals(3, content.users.size)
            assertFalse(content.canLoadMore)
            val before = flow.callCount(FollowListTab.Followers)
            viewModel.onLoadMore(FollowListTab.Followers)
            advanceUntilIdle()
            assertEquals(before, flow.callCount(FollowListTab.Followers))
        }

    @Test
    fun `single-page list never offers load-more`() =
        runTest {
            val flow = FakeFollowListFlow().apply { responder = { _, _ -> FakeFollowListFlow.page(listOf("a"), null) } }
            val viewModel = vm(flow)
            advanceUntilIdle()
            assertFalse(assertIs<FollowListTabUiState.Content>(viewModel.uiState.value.followers).canLoadMore)
            viewModel.onLoadMore(FollowListTab.Followers)
            advanceUntilIdle()
            assertEquals(1, flow.callCount(FollowListTab.Followers))
        }

    @Test
    fun `no duplicate in-flight load-more`() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val flow =
                FakeFollowListFlow().apply {
                    responder = { _, cursor ->
                        if (cursor == null) {
                            FakeFollowListFlow.page(listOf("a"), "C1")
                        } else {
                            gate.await()
                            FakeFollowListFlow.page(listOf("b"), null)
                        }
                    }
                }
            val viewModel = vm(flow)
            advanceUntilIdle()
            viewModel.onLoadMore(FollowListTab.Followers)
            advanceUntilIdle()
            viewModel.onLoadMore(FollowListTab.Followers)
            advanceUntilIdle()
            assertEquals(2, flow.callCount(FollowListTab.Followers))
            gate.complete(Unit)
            advanceUntilIdle()
        }

    @Test
    fun `load-more failure retains the rows and the footer retries`() =
        runTest {
            val flow =
                FakeFollowListFlow().apply {
                    responder = { _, cursor ->
                        if (cursor == null) FakeFollowListFlow.page(listOf("a", "b"), "C1") else FollowListOutcome.NetworkError
                    }
                }
            val viewModel = vm(flow)
            advanceUntilIdle()
            viewModel.onLoadMore(FollowListTab.Followers)
            advanceUntilIdle()
            val failed = assertIs<FollowListTabUiState.Content>(viewModel.uiState.value.followers)
            assertEquals(2, failed.users.size)
            assertTrue(failed.loadMoreFailed)
            flow.responder = { _, cursor -> if (cursor == null) error("not expected") else FakeFollowListFlow.page(listOf("c"), null) }
            viewModel.onRetryLoadMore(FollowListTab.Followers)
            advanceUntilIdle()
            val after = assertIs<FollowListTabUiState.Content>(viewModel.uiState.value.followers)
            assertEquals(3, after.users.size)
            assertFalse(after.loadMoreFailed)
        }

    @Test
    fun `refresh replaces the rows and toggles isRefreshing`() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            var refreshStarted = false
            val flow =
                FakeFollowListFlow().apply {
                    responder = { _, _ ->
                        if (refreshStarted) {
                            gate.await()
                            FakeFollowListFlow.page(listOf("x"), null)
                        } else {
                            FakeFollowListFlow.page(listOf("a", "b"), null)
                        }
                    }
                }
            val viewModel = vm(flow)
            advanceUntilIdle()
            refreshStarted = true
            viewModel.onRefresh(FollowListTab.Followers)
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.followersRefreshing)
            assertIs<FollowListTabUiState.Content>(viewModel.uiState.value.followers)
            gate.complete(Unit)
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.followersRefreshing)
            val content = assertIs<FollowListTabUiState.Content>(viewModel.uiState.value.followers)
            assertEquals(listOf("x"), content.users.map { it.userId })
        }

    @Test
    fun `refresh failure keeps the prior rows`() =
        runTest {
            var fail = false
            val flow =
                FakeFollowListFlow().apply {
                    responder = { _, _ -> if (fail) FollowListOutcome.NetworkError else FakeFollowListFlow.page(listOf("a", "b"), null) }
                }
            val viewModel = vm(flow)
            advanceUntilIdle()
            fail = true
            viewModel.onRefresh(FollowListTab.Followers)
            advanceUntilIdle()
            val content = assertIs<FollowListTabUiState.Content>(viewModel.uiState.value.followers)
            assertEquals(2, content.users.size)
            assertFalse(viewModel.uiState.value.followersRefreshing)
        }

    @Test
    fun `constant 404 maps both tabs to NotFound`() =
        runTest {
            val flow = FakeFollowListFlow().apply { responder = { _, _ -> FollowListOutcome.NotFound } }
            val viewModel = vm(flow, initial = FollowListTab.Followers)
            advanceUntilIdle()
            assertEquals(FollowListTabUiState.NotFound, viewModel.uiState.value.followers)
            viewModel.onTabRevealed(FollowListTab.Following)
            advanceUntilIdle()
            assertEquals(FollowListTabUiState.NotFound, viewModel.uiState.value.following)
        }

    @Test
    fun `retry reloads after an initial-load error`() =
        runTest {
            var fail = true
            val flow =
                FakeFollowListFlow().apply {
                    responder = { _, _ -> if (fail) FollowListOutcome.NetworkError else FakeFollowListFlow.page(listOf("a"), null) }
                }
            val viewModel = vm(flow)
            advanceUntilIdle()
            assertEquals(FollowListTabUiState.Error, viewModel.uiState.value.followers)
            fail = false
            viewModel.onRetry(FollowListTab.Followers)
            advanceUntilIdle()
            assertIs<FollowListTabUiState.Content>(viewModel.uiState.value.followers)
        }

    @Test
    fun `refresh from a non-content state never flips to the loading skeleton`() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            var refreshing = false
            val flow =
                FakeFollowListFlow().apply {
                    responder = { _, _ ->
                        if (refreshing) {
                            gate.await()
                            FakeFollowListFlow.page(listOf("a"), null)
                        } else {
                            FollowListOutcome.Loaded(FollowListPage(emptyList(), null))
                        }
                    }
                }
            val viewModel = vm(flow)
            advanceUntilIdle()
            // Initial load resolved to Empty (zero rows), NOT the Loading skeleton.
            assertEquals(FollowListTabUiState.Empty, viewModel.uiState.value.followers)
            refreshing = true
            viewModel.onRefresh(FollowListTab.Followers)
            advanceUntilIdle()
            // Mid-refresh: the spinner is on, but the state stays Empty — it does NOT flip to Loading
            // (refresh drives isRefreshing, never isInitialLoad; the canonical no-skeleton-on-refresh rule).
            assertTrue(viewModel.uiState.value.followersRefreshing)
            assertEquals(FollowListTabUiState.Empty, viewModel.uiState.value.followers)
            gate.complete(Unit)
            advanceUntilIdle()
            assertIs<FollowListTabUiState.Content>(viewModel.uiState.value.followers)
        }

    // ---- inline follow toggle + return re-read (mobile-follow-list-inline-follow) ----

    private fun rows(vararg users: FollowListUser): FollowListOutcome = FollowListOutcome.Loaded(FollowListPage(users.toList(), null))

    private fun FollowListViewModel.rowsOf(tab: FollowListTab): List<FollowListUser> =
        when (val t = uiState.value.tab(tab)) {
            is FollowListTabUiState.Content -> t.users
            else -> emptyList()
        }

    private fun FollowListViewModel.followed(
        tab: FollowListTab,
        id: String,
    ): Boolean = rowsOf(tab).first { it.userId == id }.followedByViewer

    /** The Nav3 pop path: clearing the store the VM lives in runs onCleared → cancels viewModelScope. */
    private fun FollowListViewModel.popEntry() {
        ViewModelStore().apply {
            put("followList", this@popEntry)
            clear()
        }
    }

    @Test
    fun `toggle follows optimistically then settles on success`() =
        runTest {
            val profile = FakeProfileFlow(followOutcome = FollowToggleOutcome.Followed).apply { actionGate = CompletableDeferred() }
            val flow = FakeFollowListFlow().apply { responder = { _, _ -> rows(FakeFollowListFlow.user("a")) } }
            val viewModel = vm(flow, profileFlow = profile)
            advanceUntilIdle()
            viewModel.onToggleFollow(FollowListTab.Followers, "a")
            assertTrue(viewModel.followed(FollowListTab.Followers, "a"), "optimistic flip lands before the write resolves")
            assertEquals(setOf("a"), viewModel.uiState.value.followInFlight)
            profile.actionGate!!.complete(Unit)
            advanceUntilIdle()
            assertTrue(viewModel.followed(FollowListTab.Followers, "a"))
            assertEquals(emptySet(), viewModel.uiState.value.followInFlight)
            assertEquals("a", profile.followedUserId)
            assertNull(viewModel.uiState.value.message)
        }

    @Test
    fun `unfollow from the own following list keeps the row and flips it to not-followed`() =
        runTest {
            val profile = FakeProfileFlow(unfollowOutcome = FollowToggleOutcome.Unfollowed)
            val flow = FakeFollowListFlow().apply { responder = { _, _ -> rows(FakeFollowListFlow.user("a", followed = true)) } }
            val viewModel = vm(flow, initial = FollowListTab.Following, profileFlow = profile)
            advanceUntilIdle()
            viewModel.onToggleFollow(FollowListTab.Following, "a")
            advanceUntilIdle()
            assertEquals(listOf("a"), viewModel.rowsOf(FollowListTab.Following).map { it.userId }, "the row stays")
            assertFalse(viewModel.followed(FollowListTab.Following, "a"))
            assertEquals(1, profile.unfollowCalls)
        }

    @Test
    fun `network error reverts silently`() =
        runTest {
            val profile = FakeProfileFlow(followOutcome = FollowToggleOutcome.NetworkError)
            val flow = FakeFollowListFlow().apply { responder = { _, _ -> rows(FakeFollowListFlow.user("a")) } }
            val viewModel = vm(flow, profileFlow = profile)
            advanceUntilIdle()
            viewModel.onToggleFollow(FollowListTab.Followers, "a")
            advanceUntilIdle()
            assertFalse(viewModel.followed(FollowListTab.Followers, "a"))
            assertNull(viewModel.uiState.value.message)
            assertEquals(emptySet(), viewModel.uiState.value.followInFlight)
        }

    @Test
    fun `rate limit reverts with the follow-churn message and onMessageShown clears it`() =
        runTest {
            val profile = FakeProfileFlow(followOutcome = FollowToggleOutcome.RateLimited(retryAfterSeconds = 60))
            val flow = FakeFollowListFlow().apply { responder = { _, _ -> rows(FakeFollowListFlow.user("a")) } }
            val viewModel = vm(flow, profileFlow = profile)
            advanceUntilIdle()
            viewModel.onToggleFollow(FollowListTab.Followers, "a")
            advanceUntilIdle()
            assertFalse(viewModel.followed(FollowListTab.Followers, "a"))
            assertEquals(ProfileMessage.FOLLOW_RATE_LIMITED, viewModel.uiState.value.message)
            viewModel.onMessageShown()
            assertNull(viewModel.uiState.value.message)
        }

    @Test
    fun `constant 404 reverts with the user-unavailable message`() =
        runTest {
            val profile = FakeProfileFlow(followOutcome = FollowToggleOutcome.TargetGone)
            val flow = FakeFollowListFlow().apply { responder = { _, _ -> rows(FakeFollowListFlow.user("a")) } }
            val viewModel = vm(flow, profileFlow = profile)
            advanceUntilIdle()
            viewModel.onToggleFollow(FollowListTab.Followers, "a")
            advanceUntilIdle()
            assertFalse(viewModel.followed(FollowListTab.Followers, "a"))
            assertEquals(ProfileMessage.TARGET_UNAVAILABLE, viewModel.uiState.value.message)
        }

    @Test
    fun `a user present in both tabs flips in both`() =
        runTest {
            val profile = FakeProfileFlow(followOutcome = FollowToggleOutcome.Followed).apply { actionGate = CompletableDeferred() }
            val flow =
                FakeFollowListFlow().apply {
                    responder = { _, _ -> rows(FakeFollowListFlow.user("a"), FakeFollowListFlow.user("b")) }
                }
            val viewModel = vm(flow, profileFlow = profile)
            advanceUntilIdle()
            viewModel.onTabRevealed(FollowListTab.Following)
            advanceUntilIdle()
            viewModel.onToggleFollow(FollowListTab.Followers, "a")
            assertTrue(viewModel.followed(FollowListTab.Followers, "a"))
            assertTrue(viewModel.followed(FollowListTab.Following, "a"))
            assertFalse(viewModel.followed(FollowListTab.Following, "b"), "other rows untouched")
            profile.actionGate!!.complete(Unit)
            advanceUntilIdle()
            assertTrue(viewModel.followed(FollowListTab.Followers, "a"))
            assertTrue(viewModel.followed(FollowListTab.Following, "a"))
        }

    @Test
    fun `a second tap while the write is in flight is a no-op`() =
        runTest {
            val profile = FakeProfileFlow(followOutcome = FollowToggleOutcome.Followed).apply { actionGate = CompletableDeferred() }
            val flow = FakeFollowListFlow().apply { responder = { _, _ -> rows(FakeFollowListFlow.user("a")) } }
            val viewModel = vm(flow, profileFlow = profile)
            advanceUntilIdle()
            viewModel.onToggleFollow(FollowListTab.Followers, "a")
            viewModel.onToggleFollow(FollowListTab.Followers, "a")
            assertEquals(1, profile.followCalls)
            assertEquals(0, profile.unfollowCalls)
            profile.actionGate!!.complete(Unit)
            advanceUntilIdle()
            assertTrue(viewModel.followed(FollowListTab.Followers, "a"))
        }

    @Test
    fun `a page load landing mid-toggle keeps the optimistic value`() =
        runTest {
            val profile = FakeProfileFlow(followOutcome = FollowToggleOutcome.Followed).apply { actionGate = CompletableDeferred() }
            val flow = FakeFollowListFlow().apply { responder = { _, _ -> rows(FakeFollowListFlow.user("a")) } }
            val viewModel = vm(flow, profileFlow = profile)
            advanceUntilIdle()
            viewModel.onToggleFollow(FollowListTab.Followers, "a")
            // A refresh resolves with the pre-toggle server value while the follow is still in flight.
            viewModel.onRefresh(FollowListTab.Followers)
            advanceUntilIdle()
            assertTrue(viewModel.followed(FollowListTab.Followers, "a"), "no flicker back to the stale server value")
            profile.actionGate!!.complete(Unit)
            advanceUntilIdle()
            assertTrue(viewModel.followed(FollowListTab.Followers, "a"))
        }

    @Test
    fun `a self row exposes no toggle - onToggleFollow is a no-op`() =
        runTest {
            val profile = FakeProfileFlow()
            val flow = FakeFollowListFlow().apply { responder = { _, _ -> rows(FakeFollowListFlow.user("me", self = true)) } }
            val viewModel = vm(flow, profileFlow = profile)
            advanceUntilIdle()
            viewModel.onToggleFollow(FollowListTab.Followers, "me")
            advanceUntilIdle()
            assertEquals(0, profile.followCalls)
            assertEquals(0, profile.unfollowCalls)
            assertFalse(viewModel.followed(FollowListTab.Followers, "me"))
        }

    @Test
    fun `the toggle write completes when the entry is popped mid-flight`() =
        runTest {
            val profile = FakeProfileFlow(followOutcome = FollowToggleOutcome.Followed).apply { actionGate = CompletableDeferred() }
            val flow = FakeFollowListFlow().apply { responder = { _, _ -> rows(FakeFollowListFlow.user("a")) } }
            val viewModel = vm(flow, profileFlow = profile)
            advanceUntilIdle()
            viewModel.onToggleFollow(FollowListTab.Followers, "a")
            assertEquals(1, profile.followCalls)
            viewModel.popEntry()
            profile.actionGate!!.complete(Unit)
            advanceUntilIdle()
            assertEquals(1, profile.followsCompleted, "the write ran to completion under NonCancellable")
        }

    @Test
    fun `resume after a row tap re-reads that user once and patches it in both tabs`() =
        runTest {
            val profile =
                FakeProfileFlow(
                    profileOutcome = ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile(userId = "a", followedByViewer = true)),
                )
            val flow =
                FakeFollowListFlow().apply {
                    responder = {
                            _,
                            _,
                        ->
                        rows(FakeFollowListFlow.user("a"), FakeFollowListFlow.user("b"))
                    }
                }
            val viewModel = vm(flow, profileFlow = profile)
            advanceUntilIdle()
            viewModel.onTabRevealed(FollowListTab.Following)
            advanceUntilIdle()
            viewModel.onRowOpened("a")
            viewModel.onResumed()
            advanceUntilIdle()
            assertEquals(listOf("a"), profile.rowReads())
            assertTrue(viewModel.followed(FollowListTab.Followers, "a"))
            assertTrue(viewModel.followed(FollowListTab.Following, "a"))
            assertFalse(viewModel.followed(FollowListTab.Followers, "b"))
            // The marker is consumed — a second resume issues no read.
            viewModel.onResumed()
            advanceUntilIdle()
            assertEquals(1, profile.rowReads().size)
        }

    @Test
    fun `resume after a row tap removes a now-unresolvable user from both tabs`() =
        runTest {
            val profile = FakeProfileFlow(profileOutcome = ProfileOutcome.NotFound)
            val flow =
                FakeFollowListFlow().apply {
                    responder = {
                            _,
                            _,
                        ->
                        rows(FakeFollowListFlow.user("a"), FakeFollowListFlow.user("b"))
                    }
                }
            val viewModel = vm(flow, profileFlow = profile)
            advanceUntilIdle()
            viewModel.onTabRevealed(FollowListTab.Following)
            advanceUntilIdle()
            viewModel.onRowOpened("a")
            viewModel.onResumed()
            advanceUntilIdle()
            assertEquals(listOf("b"), viewModel.rowsOf(FollowListTab.Followers).map { it.userId })
            assertEquals(listOf("b"), viewModel.rowsOf(FollowListTab.Following).map { it.userId })
        }

    @Test
    fun `removing the only row leaves the tab in its empty state`() =
        runTest {
            val profile = FakeProfileFlow(profileOutcome = ProfileOutcome.NotFound)
            val flow = FakeFollowListFlow().apply { responder = { _, _ -> rows(FakeFollowListFlow.user("a")) } }
            val viewModel = vm(flow, profileFlow = profile)
            advanceUntilIdle()
            viewModel.onRowOpened("a")
            viewModel.onResumed()
            advanceUntilIdle()
            assertEquals(FollowListTabUiState.Empty, viewModel.uiState.value.followers)
        }

    @Test
    fun `resume re-read failure changes nothing`() =
        runTest {
            val profile = FakeProfileFlow(profileOutcome = ProfileOutcome.NetworkError)
            val flow = FakeFollowListFlow().apply { responder = { _, _ -> rows(FakeFollowListFlow.user("a", followed = true)) } }
            val viewModel = vm(flow, profileFlow = profile)
            advanceUntilIdle()
            val before = viewModel.uiState.value
            viewModel.onRowOpened("a")
            viewModel.onResumed()
            advanceUntilIdle()
            assertEquals(1, profile.rowReads().size)
            assertEquals(before, viewModel.uiState.value)
        }

    @Test
    fun `resume without an opened row issues no read`() =
        runTest {
            val profile = FakeProfileFlow()
            val flow = FakeFollowListFlow().apply { responder = { _, _ -> rows(FakeFollowListFlow.user("a")) } }
            val viewModel = vm(flow, profileFlow = profile)
            advanceUntilIdle()
            viewModel.onResumed()
            advanceUntilIdle()
            assertEquals(0, profile.rowReads().size)
        }

    @Test
    fun `a toggle cancels a pending re-read of the same user - a stale read cannot overwrite the settled value`() =
        runTest {
            // The re-read is answered with the pre-toggle server value (not followed) after the toggle settles.
            val profile =
                FakeProfileFlow(
                    profileOutcome = ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile(userId = "a", followedByViewer = false)),
                    followOutcome = FollowToggleOutcome.Followed,
                ).apply { loadGate = CompletableDeferred() }
            val flow = FakeFollowListFlow().apply { responder = { _, _ -> rows(FakeFollowListFlow.user("a")) } }
            val viewModel = vm(flow, profileFlow = profile)
            advanceUntilIdle()
            viewModel.onRowOpened("a")
            viewModel.onResumed()
            advanceUntilIdle()
            assertEquals(1, profile.rowReads().size)
            viewModel.onToggleFollow(FollowListTab.Followers, "a")
            advanceUntilIdle()
            assertTrue(viewModel.followed(FollowListTab.Followers, "a"))
            profile.loadGate!!.complete(Unit)
            advanceUntilIdle()
            assertTrue(viewModel.followed(FollowListTab.Followers, "a"), "the cancelled re-read must not revert the toggle")
        }

    @Test
    fun `a self row tap issues no return re-read`() =
        runTest {
            val profile = FakeProfileFlow()
            val flow = FakeFollowListFlow().apply { responder = { _, _ -> rows(FakeFollowListFlow.user("me", self = true)) } }
            val viewModel = vm(flow, profileFlow = profile)
            advanceUntilIdle()
            viewModel.onRowOpened("me")
            viewModel.onResumed()
            advanceUntilIdle()
            assertEquals(0, profile.rowReads().size)
        }

    @Test
    fun `the toggle acts on the tapped tab's value when the tabs disagree`() =
        runTest {
            // Followers holds a stale "not followed" for A; Following (the tab tapped) shows "Mengikuti".
            val profile = FakeProfileFlow(unfollowOutcome = FollowToggleOutcome.Unfollowed)
            val flow =
                FakeFollowListFlow().apply {
                    responder = { tab, _ -> rows(FakeFollowListFlow.user("a", followed = tab == FollowListTab.Following)) }
                }
            val viewModel = vm(flow, profileFlow = profile)
            advanceUntilIdle()
            viewModel.onTabRevealed(FollowListTab.Following)
            advanceUntilIdle()
            viewModel.onToggleFollow(FollowListTab.Following, "a")
            advanceUntilIdle()
            assertEquals(0, profile.followCalls, "the tapped row said Mengikuti, so the request is an unfollow")
            assertEquals("a", profile.unfollowedUserId)
            assertFalse(viewModel.followed(FollowListTab.Followers, "a"))
            assertFalse(viewModel.followed(FollowListTab.Following, "a"))
        }

    @Test
    fun `an older pending re-read stays cancellable after another row was re-read`() =
        runTest {
            val profile =
                FakeProfileFlow(
                    profileOutcome = ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile(followedByViewer = false)),
                    followOutcome = FollowToggleOutcome.Followed,
                ).apply { loadGate = CompletableDeferred() }
            val flow =
                FakeFollowListFlow().apply {
                    responder = {
                            _,
                            _,
                        ->
                        rows(FakeFollowListFlow.user("a"), FakeFollowListFlow.user("b"))
                    }
                }
            val viewModel = vm(flow, profileFlow = profile)
            advanceUntilIdle()
            viewModel.onRowOpened("a")
            viewModel.onResumed()
            viewModel.onRowOpened("b")
            viewModel.onResumed()
            advanceUntilIdle()
            assertEquals(2, profile.rowReads().size)
            viewModel.onToggleFollow(FollowListTab.Followers, "a")
            advanceUntilIdle()
            profile.loadGate!!.complete(Unit)
            advanceUntilIdle()
            assertTrue(viewModel.followed(FollowListTab.Followers, "a"), "A's stale read was cancelled by the toggle")
        }

    @Test
    fun `a failed toggle reverts in both tabs`() =
        runTest {
            val profile = FakeProfileFlow(followOutcome = FollowToggleOutcome.NetworkError).apply { actionGate = CompletableDeferred() }
            val flow = FakeFollowListFlow().apply { responder = { _, _ -> rows(FakeFollowListFlow.user("a")) } }
            val viewModel = vm(flow, profileFlow = profile)
            advanceUntilIdle()
            viewModel.onTabRevealed(FollowListTab.Following)
            advanceUntilIdle()
            viewModel.onToggleFollow(FollowListTab.Followers, "a")
            assertTrue(viewModel.followed(FollowListTab.Followers, "a"))
            assertTrue(viewModel.followed(FollowListTab.Following, "a"))
            profile.actionGate!!.complete(Unit)
            advanceUntilIdle()
            assertFalse(viewModel.followed(FollowListTab.Followers, "a"))
            assertFalse(viewModel.followed(FollowListTab.Following, "a"))
        }

    @Test
    fun `a rate-limited unfollow reverts to followed with the follow-churn message`() =
        runTest {
            val profile = FakeProfileFlow(unfollowOutcome = FollowToggleOutcome.RateLimited(retryAfterSeconds = 60))
            val flow = FakeFollowListFlow().apply { responder = { _, _ -> rows(FakeFollowListFlow.user("a", followed = true)) } }
            val viewModel = vm(flow, profileFlow = profile)
            advanceUntilIdle()
            viewModel.onToggleFollow(FollowListTab.Followers, "a")
            advanceUntilIdle()
            assertEquals("a", profile.unfollowedUserId)
            assertTrue(viewModel.followed(FollowListTab.Followers, "a"))
            assertEquals(ProfileMessage.FOLLOW_RATE_LIMITED, viewModel.uiState.value.message)
        }

    @Test
    fun `a removal that empties a tab with more pages fetches the next page`() =
        runTest {
            val profile = FakeProfileFlow(profileOutcome = ProfileOutcome.NotFound)
            val flow =
                FakeFollowListFlow().apply {
                    responder = {
                            _,
                            cursor,
                        ->
                        if (cursor == null) FakeFollowListFlow.page(listOf("a"), "C1") else FakeFollowListFlow.page(listOf("b"), null)
                    }
                }
            val viewModel = vm(flow, profileFlow = profile)
            advanceUntilIdle()
            viewModel.onRowOpened("a")
            viewModel.onResumed()
            advanceUntilIdle()
            assertEquals(listOf(FollowListTab.Followers to null, FollowListTab.Followers to "C1"), flow.calls)
            assertEquals(listOf("b"), viewModel.rowsOf(FollowListTab.Followers).map { it.userId })
        }
}
