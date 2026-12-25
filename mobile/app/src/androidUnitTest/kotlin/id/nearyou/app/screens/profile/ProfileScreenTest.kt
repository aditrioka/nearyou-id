package id.nearyou.app.screens.profile

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.chat.ChatFlow
import id.nearyou.app.chat.ConversationsFlow
import id.nearyou.app.chat.CreateConversationOutcome
import id.nearyou.app.chat.FakeChatFlow
import id.nearyou.app.chat.FakeConversationsFlow
import id.nearyou.app.data.block.BlockSubmitter
import id.nearyou.app.data.block.FakeBlockSubmitter
import id.nearyou.app.data.like.FakeLikeFlow
import id.nearyou.app.data.like.LikeFlow
import id.nearyou.app.data.post.FakePostDeleteBackend
import id.nearyou.app.data.post.PostChanges
import id.nearyou.app.data.post.PostDeleteRepository
import id.nearyou.app.data.profile.FakeProfilePostsFlow
import id.nearyou.app.data.profile.ProfilePostsFlow
import id.nearyou.app.data.profile.ProfilePostsOutcome
import id.nearyou.app.data.report.FakeReportSubmitter
import id.nearyou.app.data.report.ReportSubmitter
import id.nearyou.app.followlist.FollowListTab
import id.nearyou.app.location.FakeLocationPermissionController
import id.nearyou.app.location.LocationPermissionController
import id.nearyou.app.location.LocationPermissionStatus
import id.nearyou.app.notifications.FakeNotificationsFlow
import id.nearyou.app.notifications.NotificationsFlow
import id.nearyou.app.profile.FakeProfileFlow
import id.nearyou.app.profile.ProfileFlow
import id.nearyou.app.profile.ProfileOutcome
import id.nearyou.app.profile.UserProfile
import id.nearyou.app.push.fakeFcmTokenRegistrar
import id.nearyou.app.screens.home.PostDetailTarget
import id.nearyou.app.screens.routing.HomeRoute
import id.nearyou.app.screens.routing.PostDetailRoute
import id.nearyou.app.screens.routing.ProfileRoute
import id.nearyou.app.screens.routing.TestNavHost
import id.nearyou.app.screens.shell.SHELL_NAV_PROFILE_TAG
import id.nearyou.app.theme.NearYouTheme
import id.nearyou.app.timeline.FakeNearbyTimelineFlow
import id.nearyou.app.timeline.GlobalPostDto
import id.nearyou.app.timeline.NearbyTimelineFlow
import id.nearyou.app.timeline.NearbyTimelineOutcome
import id.nearyou.app.timeline.fakeGlobalPost
import id.nearyou.app.ui.components.BarHeight
import id.nearyou.app.ui.components.POST_CARD_DELETE_ITEM_TAG
import id.nearyou.app.ui.components.POST_CARD_EDITED_LABEL_TAG
import id.nearyou.app.ui.components.POST_CARD_KEBAB_TAG
import id.nearyou.app.ui.components.POST_CARD_REPORT_ITEM_TAG
import id.nearyou.app.ui.components.TextTabRow
import id.nearyou.app.ui.components.assertSharedLabels
import kotlinx.coroutines.CompletableDeferred
import org.junit.runner.RunWith
import org.koin.compose.KoinContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.koin.mp.KoinPlatformTools
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val CITY = "Jakarta Selatan"
private const val LONG_NAME = "Raka Pratama Wijaya"
private const val OTHER_UUID = "11111111-1111-1111-1111-111111111111"

private class FakeSelfUserId(private val id: String? = "self-1") : SelfUserIdProvider {
    override suspend fun selfUserId(): String? = id
}

/** The header's "·" between city and join date (post cards carry their own meta separators). */
private val HEADER_SEPARATOR = hasText("·") and !hasAnyAncestor(hasTestTag(PROFILE_POST_CARD_TAG))

/** Every indeterminate progress indicator (the initial-load spinner and the refreshing pull indicator). */
private val INDETERMINATE =
    SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate)

/**
 * Robolectric render coverage of the profile surface (`mobile-profile`). Covers self-vs-other rendering
 * (the follow toggle + kebab appear only for an other-user read), the name in the bar, the null-bio omission, the Premium
 * star, the tappable counts (→ follow-list navigation), the block confirmation modal (Batal → no call; confirm → navigate
 * back), the six-category report picker, the not-found state, the "Kirim pesan" action (other-user only;
 * Ready → onOpenChatThread with the display identity; Blocked → snackbar; disabled in flight; absent with no
 * ChatFlow bound), and the no-UUID-in-tree guard. Uses the commonTest [FakeProfileFlow] + [FakeChatFlow];
 * Release-excluded (the `*ScreenTest` host-activity convention).
 *
 * `@Suppress("DEPRECATION")`: keeps the v1 `runComposeUiTest` API the sibling screen tests use.
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h891dp")
@OptIn(ExperimentalTestApi::class)
class ProfileScreenTest {
    private lateinit var postsFake: FakeProfilePostsFlow
    private lateinit var deleteBackend: FakePostDeleteBackend

    private fun installKoin(
        outcome: ProfileOutcome,
        selfId: String? = "self-1",
        chat: ChatFlow? = null,
        posts: FakeProfilePostsFlow = FakeProfilePostsFlow(),
        // profile-post-tabs host tests: also bind the shell graph HomeRoute composes (the EditProfileScreenTest set).
        hostGraph: Boolean = false,
    ): FakeProfileFlow {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        val fake = FakeProfileFlow(profileOutcome = outcome)
        // A real read suspends, so the first ON_RESUME (delivered as the list enters composition) lands while
        // the initial read is in flight and is skipped, as on a device.
        postsFake = posts.apply { suspendLikeNetwork = true }
        deleteBackend = FakePostDeleteBackend()
        startKoin {
            modules(
                module {
                    single<ProfileFlow> { fake }
                    single<SelfUserIdProvider> { FakeSelfUserId(selfId) }
                    // profile-send-message: bound only by the "Kirim pesan" tests (the fail-safe resolution
                    // leaves the action absent otherwise).
                    if (chat != null) single<ChatFlow> { chat }
                    // profile-post-tabs: the list seams a loaded profile injects.
                    single<ProfilePostsFlow> { posts }
                    single<LikeFlow> { FakeLikeFlow() }
                    single<ReportSubmitter> { FakeReportSubmitter() }
                    single<BlockSubmitter> { FakeBlockSubmitter() }
                    single<PostDeleteRepository> { deleteBackend.repository }
                    single { PostChanges() }
                    if (hostGraph) {
                        single<NearbyTimelineFlow> { FakeNearbyTimelineFlow(NearbyTimelineOutcome.Loaded(emptyList(), null, null)) }
                        single<LocationPermissionController> {
                            FakeLocationPermissionController(current = LocationPermissionStatus.GRANTED)
                        }
                        single<ConversationsFlow> { FakeConversationsFlow() }
                        single<NotificationsFlow> { FakeNotificationsFlow() }
                        single { fakeFcmTokenRegistrar() }
                    }
                },
            )
        }
        return fake
    }

    private fun selfLoaded(profile: UserProfile = FakeProfileFlow.sampleProfile("self-1", isSelf = true)) = ProfileOutcome.Loaded(profile)

    private fun page(vararg posts: GlobalPostDto) = ProfilePostsOutcome.Loaded(posts.toList(), null)

    @Composable
    private fun SelfProfile(onOpenPost: (PostDetailTarget) -> Unit = {}) {
        KoinContext { NearYouTheme { ProfileScreen(targetUserId = null, onBack = null, onOpenPost = onOpenPost) } }
    }

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    @Composable
    private fun OtherProfile(onBack: () -> Unit = {}) {
        KoinContext { NearYouTheme { ProfileScreen(targetUserId = "u1", onBack = onBack) } }
    }

    @Test
    fun otherUserProfile_showsIdentityFollowToggleAndKebab() =
        runComposeUiTest {
            val fake =
                installKoin(ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile("u1", followedByViewer = false)), chat = FakeChatFlow())
            setContent { OtherProfile() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Raka Pratama").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Raka Pratama").assertExists()
            onNodeWithText("@raka.jkt").assertExists()
            onNodeWithTag(PROFILE_FOLLOW_TOGGLE_TAG).assertExists()
            onNodeWithTag(PROFILE_SEND_MESSAGE_TAG).assertExists()
            onNodeWithTag(PROFILE_ACTIONS_MENU_TAG).assertExists()
            // The settings gear is self-section-only — it must NOT appear on the other-user overlay.
            onNodeWithTag(PROFILE_SETTINGS_TAG).assertDoesNotExist()
            // So is "Edit Profil" (profile-edit): another user's profile is never editable.
            onNodeWithTag(PROFILE_EDIT_TAG).assertDoesNotExist()
            onNodeWithText("Edit Profil").assertDoesNotExist()
        }

    @Test
    fun selfProfile_showsNoFollowToggleOrKebab() =
        runComposeUiTest {
            installKoin(
                ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile("self-1", isSelf = true)),
                selfId = "self-1",
                chat = FakeChatFlow(),
            )
            setContent { KoinContext { NearYouTheme { ProfileScreen(targetUserId = null, onBack = null) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_FOLLOWERS_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PROFILE_FOLLOW_TOGGLE_TAG).assertDoesNotExist()
            onNodeWithTag(PROFILE_SEND_MESSAGE_TAG).assertDoesNotExist()
            onNodeWithTag(PROFILE_ACTIONS_MENU_TAG).assertDoesNotExist()
            // mobile-profile § "Suspension countdown is deferred": the self profile renders no suspension field.
            onNodeWithText("ditangguhkan", substring = true, ignoreCase = true).assertDoesNotExist()
            onNodeWithText("penangguhan", substring = true, ignoreCase = true).assertDoesNotExist()
        }

    @Test
    fun selfProfile_showsSettingsGear_thatInvokesOnSettings() =
        runComposeUiTest {
            var settingsOpened = 0
            installKoin(
                ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile("self-1", isSelf = true)),
                selfId = "self-1",
            )
            setContent {
                KoinContext {
                    NearYouTheme {
                        ProfileScreen(targetUserId = null, onBack = null, onSettings = { settingsOpened++ })
                    }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_SETTINGS_TAG).fetchSemanticsNodes().isNotEmpty() }
            // The self section carries the settings gear (the Settings surface's entry point, #288); tapping
            // it invokes onSettings (the shell wires this to a SettingsRoute push).
            onNodeWithTag(PROFILE_SETTINGS_TAG).assertExists()
            onNodeWithTag(PROFILE_SETTINGS_TAG).performClick()
            assertEquals(1, settingsOpened, "tapping the self-profile gear invokes onSettings")
        }

    // profile-edit: the self profile carries an "Edit Profil" button that invokes onEditProfile
    // (the host pushes EditProfileRoute).
    @Test
    fun selfProfile_showsEditProfilButton_thatInvokesOnEditProfile() =
        runComposeUiTest {
            var editOpened = 0
            installKoin(
                ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile("self-1", isSelf = true)),
                selfId = "self-1",
            )
            setContent {
                KoinContext {
                    NearYouTheme {
                        ProfileScreen(targetUserId = null, onBack = null, onEditProfile = { editOpened++ })
                    }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_EDIT_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Edit Profil").assertExists()
            onNodeWithTag(PROFILE_EDIT_TAG).performClick()
            assertEquals(1, editOpened, "tapping Edit Profil invokes onEditProfile")
        }

    /** A Premium viewer's own header, with a city and a joined date. */
    @Composable
    private fun LargeTextHeader() {
        val profile =
            FakeProfileFlow.sampleProfile("self-1", isSelf = true)
                .copy(displayName = LONG_NAME, isPremium = true, locationCity = CITY, joinedAt = "2026-12-14T03:00:00Z")
        Column {
            ProfileIdentity(profile) { SelfProfileActions(onEditProfile = {}, onSettings = {}) }
            ProfileDetails(profile, onOpenFollowList = { _, _ -> })
        }
    }

    // mobile-design-system § tab labels: the tabs of a profile and of the follow lists share one size.
    private fun assertTabLabels(
        fontScale: Float,
        check: (labels: List<TextLayoutResult>, sizes: List<Float>) -> Unit,
    ) = assertSharedLabels(
        names = listOf("Pengikut", "Mengikuti"),
        normalSize = 15f,
        width = 320.dp,
        fontScale = fontScale,
        content = { TextTabRow(labels = listOf("Pengikut", "Mengikuti"), selected = 0, onSelect = {}) },
        check = check,
    )

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun tabLabels_at200Percent_areWholeAtOneSharedSizeAboveTheNormalOne() =
        assertTabLabels(fontScale = 2f) { labels, sizes ->
            assertTrue(labels.none { it.isLineEllipsized(0) }, "every word is whole")
            assertTrue(sizes.all { it > 7.5f }, "7.5sp is the unscaled size at 2.0: $sizes")
        }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun tabLabels_keepTheirSizeAtTheNormalFontScale() =
        assertTabLabels(fontScale = 1f) { labels, sizes ->
            assertTrue(15f in sizes, "$sizes")
            assertTrue(labels.none { it.isLineEllipsized(0) })
        }

    private fun largeTextHeader(
        fontScale: Float,
        check: ComposeUiTest.() -> Unit,
    ) = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                NearYouTheme { Box(Modifier.width(320.dp)) { LargeTextHeader() } }
            }
        }
        check()
    }

    private fun SemanticsNodeInteraction.lines(): List<String> {
        val layouts = mutableListOf<TextLayoutResult>()
        fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        val layout = layouts.single()
        return List(layout.lineCount) { layout.layoutInput.text.substring(layout.getLineStart(it), layout.getLineEnd(it)).trim() }
    }

    private val countTags = listOf(PROFILE_STAT_POSTS_TAG, PROFILE_FOLLOWING_TAG, PROFILE_FOLLOWERS_TAG)

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun counts_shareOneLineInTheApprovedOrder_atTheNormalFontScale() =
        largeTextHeader(fontScale = 1f) {
            val bounds = countTags.map { onNodeWithTag(it).getUnclippedBoundsInRoot() }
            assertEquals(1, bounds.map { it.top }.distinct().size, "one line: $bounds")
            assertEquals(bounds.sortedBy { it.left }, bounds, "Postingan, Mengikuti, Pengikut")
        }

    // mobile-profile § "The profile header stays readable at large text sizes": "Postingan" broke inside the word.
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun counts_at200Percent_stayWholeBesideTheirLabels() =
        largeTextHeader(fontScale = 2f) {
            assertEquals(
                listOf(listOf("0 Postingan"), listOf("5 Mengikuti"), listOf("3 Pengikut")),
                countTags.map { onNodeWithTag(it).lines() },
            )
            countTags.forEach { assertTrue(onNodeWithTag(it).getUnclippedBoundsInRoot().right <= 304.dp, it) }
        }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun counts_areFullTouchTargets() =
        largeTextHeader(fontScale = 1f) {
            for (tag in listOf(PROFILE_FOLLOWING_TAG, PROFILE_FOLLOWERS_TAG)) {
                val target = onNodeWithTag(tag).fetchSemanticsNode().touchBoundsInRoot
                assertTrue(with(density) { target.height.toDp() } >= 48.dp, "$tag $target")
            }
        }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun premiumName_at200Percent_breaksOnlyBetweenWords_withTheStarBeside() =
        largeTextHeader(fontScale = 2f) {
            val name = onNodeWithText(LONG_NAME, useUnmergedTree = true)
            assertEquals(listOf("Raka Pratama", "Wijaya"), name.lines())
            assertStarBeside(name)
        }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun premiumStar_staysBesideTheNameAtTheNormalFontScale() =
        largeTextHeader(fontScale = 1f) {
            val name = onNodeWithText(LONG_NAME, useUnmergedTree = true)
            assertEquals(1, name.lines().size)
            assertStarBeside(name)
        }

    private fun ComposeUiTest.assertStarBeside(name: SemanticsNodeInteraction) {
        val star = onNodeWithContentDescription("Akun Premium", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(star.left >= name.getUnclippedBoundsInRoot().right, "$star")
        assertEquals(18.dp, star.width)
        onNodeWithText("Premium").assertDoesNotExist() // the star alone says it
    }

    /** The top of the city text and of the joined date, once both are one line. */
    private fun cityAndJoinedTops(
        fontScale: Float,
        check: (city: Dp, joined: Dp) -> Unit,
    ) = largeTextHeader(fontScale) {
        assertEquals(listOf("Gabung Des 2026"), onNodeWithTag(PROFILE_JOINED_TAG).lines(), "the joined date moves as a whole")
        check(onNodeWithText(CITY).getUnclippedBoundsInRoot().top, onNodeWithTag(PROFILE_JOINED_TAG).getUnclippedBoundsInRoot().top)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun joinedDate_at200Percent_movesBelowTheCityAsAWhole() =
        cityAndJoinedTops(fontScale = 2f) { city, joined -> assertTrue(joined > city, "$joined should be below $city") }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun joinedDate_sharesTheCityLineAtTheNormalFontScale() =
        cityAndJoinedTops(
            fontScale = 1f,
        ) { city, joined -> assertEquals(city, joined) }

    @Test
    fun nullBio_rendersNoBioRow() =
        runComposeUiTest {
            val profile = FakeProfileFlow.sampleProfile("u1").copy(bio = null)
            val fake = installKoin(ProfileOutcome.Loaded(profile))
            setContent { OtherProfile() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Raka Pratama").fetchSemanticsNodes().isNotEmpty() }
            // The default sample bio "halo" must be absent when bio is null.
            onAllNodesWithText("halo").assertCountEquals(0)
        }

    @Test
    fun premiumStar_reflectsIsPremium_withoutTheWord() {
        for (isPremium in listOf(true, false)) {
            runComposeUiTest {
                installKoin(ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile("u1", isPremium = isPremium)))
                setContent { OtherProfile() }
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Raka Pratama").fetchSemanticsNodes().isNotEmpty() }
                onAllNodesWithContentDescription("Akun Premium").assertCountEquals(if (isPremium) 1 else 0)
                onNodeWithText("Premium").assertDoesNotExist()
            }
        }
    }

    /** Enough posts to scroll the header away; their author has another name. */
    private fun manyPosts() =
        FakeProfilePostsFlow(userPosts = page(*Array(30) { fakeGlobalPost(id = "p$it", content = "POST_$it", authorUserId = "self-1") }))

    // mobile-profile § "The name shows once": in the header, in the bar once the header's name is gone, and back.
    @Test
    fun ownName_movesIntoTheBarAfterScrolling_andBack() =
        runComposeUiTest {
            installKoin(selfLoaded(), posts = manyPosts())
            setContent { SelfProfile() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("POST_0").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Profil").assertDoesNotExist()
            assertNameTop { it > BarHeight }

            onNodeWithTag(PROFILE_POSTS_LIST_TAG).performScrollToIndex(12)
            assertNameTop { it < BarHeight }
            onAllNodesWithTag(PROFILE_SETTINGS_TAG).assertCountEquals(1)

            onNodeWithTag(PROFILE_POSTS_LIST_TAG).performScrollToIndex(0)
            assertNameTop { it > BarHeight }
            onAllNodesWithTag(PROFILE_SETTINGS_TAG).assertCountEquals(1)
        }

    @Test
    fun anotherUsersBar_hasNoTitleAtTheTop_andTheirNameAfterScrolling() =
        runComposeUiTest {
            installKoin(ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile("u1")), posts = manyPosts())
            setContent { OtherProfile() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("POST_0").fetchSemanticsNodes().isNotEmpty() }
            assertNameTop { it > BarHeight }

            onNodeWithTag(PROFILE_POSTS_LIST_TAG).performScrollToIndex(12)
            assertNameTop { it < BarHeight }
            onNodeWithTag(PROFILE_BACK_TAG).assertIsDisplayed()
            onNodeWithContentDescription("Kembali").assertIsDisplayed()
            onNodeWithTag(PROFILE_ACTIONS_MENU_TAG).assertIsDisplayed()
        }

    /** The name is a heading, and exactly one node has it. */
    private fun ComposeUiTest.assertNameTop(check: (Dp) -> Boolean) {
        waitForIdle()
        val top = onNode(hasText("Raka Pratama") and isHeading()).getUnclippedBoundsInRoot().top
        assertTrue(check(top), "$top")
    }

    @Test
    fun settings_stayReachable_whenTheOwnProfileDoesNotLoad() =
        runComposeUiTest {
            var settingsOpened = 0
            installKoin(ProfileOutcome.NetworkError)
            setContent {
                KoinContext { NearYouTheme { ProfileScreen(targetUserId = null, onBack = null, onSettings = { settingsOpened++ }) } }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_ERROR_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Coba lagi").assertIsDisplayed()
            onNodeWithTag(PROFILE_SETTINGS_TAG).performClick()
            assertEquals(1, settingsOpened)
        }

    @Test
    @Config(qualifiers = "w320dp-h891dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun actions_at200Percent_keepTheirLabelsInsideTheScreen() =
        runComposeUiTest {
            installKoin(ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile("u1", followedByViewer = true)), chat = FakeChatFlow())
            setContent { CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) { OtherProfile() } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_FOLLOW_TOGGLE_TAG).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(listOf("Mengikuti"), onNodeWithTag(PROFILE_FOLLOW_TOGGLE_TAG).lines())
            for (tag in listOf(PROFILE_FOLLOW_TOGGLE_TAG, PROFILE_SEND_MESSAGE_TAG)) {
                val action = onNodeWithTag(tag).assertIsDisplayed().getUnclippedBoundsInRoot()
                assertTrue(action.left >= 16.dp && action.right <= 304.dp, "$tag $action")
            }
            assertEquals(36.dp, onNodeWithTag(PROFILE_SEND_MESSAGE_TAG).getUnclippedBoundsInRoot().width)
        }

    @Test
    fun counts_areTappable_navigateToFollowListAtTheMatchingTab() =
        runComposeUiTest {
            var navTarget: Pair<String, FollowListTab>? = null
            installKoin(ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile("u1")))
            setContent {
                KoinContext {
                    NearYouTheme {
                        ProfileScreen(
                            targetUserId = "u1",
                            onBack = {},
                            onOpenFollowList = { id, tab -> navTarget = id to tab },
                        )
                    }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_FOLLOWERS_TAG).fetchSemanticsNodes().isNotEmpty() }
            // A screen reader says the count, then what a tap does. A content description would replace the count.
            val taps = listOf(PROFILE_FOLLOWERS_TAG to "Lihat daftar pengikut", PROFILE_FOLLOWING_TAG to "Lihat daftar yang diikuti")
            for ((tag, tap) in taps) {
                val config = onNodeWithTag(tag).assert(hasClickAction()).fetchSemanticsNode().config
                assertEquals(tap, config[SemanticsActions.OnClick].label)
                assertFalse(SemanticsProperties.ContentDescription in config, tag)
            }
            // The follower count → the Followers tab for this profile's id; the following count → Following.
            onNodeWithTag(PROFILE_FOLLOWERS_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { navTarget != null }
            assertEquals("u1" to FollowListTab.Followers, navTarget)
            onNodeWithTag(PROFILE_FOLLOWING_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { navTarget == "u1" to FollowListTab.Following }
            assertEquals("u1" to FollowListTab.Following, navTarget)
        }

    @Test
    fun blockKebab_opensConfirmDialog_andConfirmNavigatesBack() =
        runComposeUiTest {
            var backCount = 0
            val fake = installKoin(ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile("u1")))
            setContent { OtherProfile(onBack = { backCount++ }) }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_ACTIONS_MENU_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PROFILE_ACTIONS_MENU_TAG).performClick()
            onNodeWithText("Blokir @raka.jkt").performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_BLOCK_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            // Confirm "Blokir" → block call fires + the screen navigates back (the one-shot).
            onNodeWithText("Blokir").performClick()
            waitUntil(timeoutMillis = 5_000) { backCount == 1 }
            assertEquals("u1", fake.blockedUserId)
            assertEquals(1, backCount)
        }

    @Test
    fun blockDialog_cancel_makesNoCallAndDoesNotNavigate() =
        runComposeUiTest {
            var backCount = 0
            val fake = installKoin(ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile("u1")))
            setContent { OtherProfile(onBack = { backCount++ }) }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_ACTIONS_MENU_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PROFILE_ACTIONS_MENU_TAG).performClick()
            onNodeWithText("Blokir @raka.jkt").performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_BLOCK_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Batal").performClick()
            waitForIdle()
            assertNull(fake.blockedUserId, "Batal issues no block call")
            assertEquals(0, backCount)
        }

    // Robolectric's default small screen: since the profile became a LazyColumn, the shared ReportDialog (an
    // OutlinedTextField in an AlertDialog) over it at phone height hits the documented Robolectric-only
    // never-settling measure pass (see the GlobalTimelineScreenTest NOTE). The device E2E covers phone height.
    @Test
    @Config(qualifiers = "w320dp-h470dp")
    fun reportKebab_opensPickerWithExactlyTheSixCategories() =
        runComposeUiTest {
            val fake = installKoin(ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile("u1")))
            setContent { OtherProfile() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_ACTIONS_MENU_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PROFILE_ACTIONS_MENU_TAG).performClick()
            onNodeWithText("Laporkan").performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_REPORT_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Spam").assertExists()
            onNodeWithText("Ujaran kebencian (SARA)").assertExists()
            onNodeWithText("Pelecehan").assertExists()
            onNodeWithText("Konten dewasa").assertExists()
            onNodeWithText("Misinformasi").assertExists()
            onNodeWithText("Lainnya").assertExists()
            // The internal-only classifications are never user-pickable.
            onAllNodesWithText("self_harm", substring = true).assertCountEquals(0)
            onAllNodesWithText("csam", substring = true).assertCountEquals(0)
        }

    @Test
    fun notFound_rendersTheNotFoundState() =
        runComposeUiTest {
            val fake = installKoin(ProfileOutcome.NotFound)
            setContent { OtherProfile() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_NOT_FOUND_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PROFILE_NOT_FOUND_TAG).assertExists()
        }

    // mobile-design-system § "A profile that failed to load can always be retried".
    @Test
    @Config(qualifiers = "w640dp-h280dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aProfileThatFailedToLoad_canBeRetriedOnALowScreenWithLargeText() =
        runComposeUiTest {
            val fake = installKoin(ProfileOutcome.NetworkError)
            setContent { CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) { OtherProfile() } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_ERROR_TAG).fetchSemanticsNodes().isNotEmpty() }
            val before = fake.loadCalls
            onNodeWithText("Coba lagi").assertIsNotDisplayed().performScrollTo().assertIsDisplayed().performClick()
            waitForIdle()
            assertEquals(before + 1, fake.loadCalls)
        }

    @Test
    fun noUserIdUuid_appearsInTheRenderedTree() =
        runComposeUiTest {
            // profile-post-tabs: also the listed posts' ids / author ids, and the raw joinedAt instant.
            val profile =
                FakeProfileFlow.sampleProfile(OTHER_UUID).copy(joinedAt = "2026-02-14T03:00:00Z", locationCity = "Jakarta Selatan")
            val posts =
                FakeProfilePostsFlow(
                    userPosts =
                        page(
                            fakeGlobalPost(id = "22222222-2222-2222-2222-222222222222", content = "THEIR_POST", authorUserId = OTHER_UUID),
                        ),
                )
            installKoin(ProfileOutcome.Loaded(profile), chat = FakeChatFlow(), posts = posts)
            setContent { OtherProfile() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("THEIR_POST").fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithText("11111111", substring = true).assertCountEquals(0)
            onAllNodesWithText("22222222", substring = true).assertCountEquals(0)
            onAllNodesWithText("2026-02-14T", substring = true).assertCountEquals(0)
            onNodeWithTag(PROFILE_JOINED_TAG).assertTextEquals("Gabung Feb 2026")
        }

    // profile-send-message — the other-user "Kirim pesan" action.

    @Composable
    private fun OtherProfileWithChat(onOpenChatThread: (String, String, String, Boolean) -> Unit = { _, _, _, _ -> }) {
        KoinContext { NearYouTheme { ProfileScreen(targetUserId = "u1", onBack = {}, onOpenChatThread = onOpenChatThread) } }
    }

    @Test
    fun sendMessage_shownAndEnabledOnOtherUserRead() =
        runComposeUiTest {
            installKoin(ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile("u1")), chat = FakeChatFlow())
            setContent { OtherProfileWithChat() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_SEND_MESSAGE_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PROFILE_SEND_MESSAGE_TAG).assert(hasClickAction()).assertIsEnabled()
            onNodeWithContentDescription("Kirim pesan").assertExists()
        }

    @Test
    fun sendMessage_ready_emitsOnOpenChatThreadWithTheProfileDisplayIdentity_andClearsTheOneShot() =
        runComposeUiTest {
            val chat = FakeChatFlow(createOutcome = CreateConversationOutcome.Ready("c1"))
            // A Premium partner: the flag rides along so the thread header can show the badge (#286).
            installKoin(ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile("u1", isPremium = true)), chat = chat)
            val opened = mutableListOf<List<Any>>()
            setContent {
                OtherProfileWithChat(onOpenChatThread = { id, username, name, premium -> opened += listOf(id, username, name, premium) })
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_SEND_MESSAGE_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PROFILE_SEND_MESSAGE_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { opened.isNotEmpty() }
            assertEquals(listOf(listOf<Any>("c1", "raka.jkt", "Raka Pratama", true)), opened)
            // The endpoint returns the SAME conversation id again: a second emission is only possible if the
            // screen cleared the one-shot (onChatOpened) after the first — an uncleared equal value never re-keys.
            waitForIdle()
            onNodeWithTag(PROFILE_SEND_MESSAGE_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { opened.size == 2 }
            assertEquals(listOf("u1", "u1"), chat.createdRecipientIds)
        }

    @Test
    fun sendMessage_blocked_showsTheSendBlockedSnackbar_andDoesNotOpenChat() =
        runComposeUiTest {
            installKoin(
                ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile("u1")),
                chat = FakeChatFlow(createOutcome = CreateConversationOutcome.Blocked),
            )
            var opened = 0
            setContent { OtherProfileWithChat(onOpenChatThread = { _, _, _, _ -> opened++ }) }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_SEND_MESSAGE_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PROFILE_SEND_MESSAGE_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText("Tidak dapat mengirim pesan ke user ini").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(0, opened)
        }

    @Test
    fun sendMessage_rendersDisabledWhileCreateOrReturnIsInFlight() =
        runComposeUiTest {
            val chat = FakeChatFlow(createGate = CompletableDeferred())
            installKoin(ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile("u1")), chat = chat)
            setContent { OtherProfileWithChat() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_SEND_MESSAGE_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PROFILE_SEND_MESSAGE_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { chat.createdRecipientIds.isNotEmpty() }
            onNodeWithTag(PROFILE_SEND_MESSAGE_TAG).assertIsNotEnabled()
            onNodeWithTag(PROFILE_SEND_MESSAGE_TAG).performClick()
            waitForIdle()
            assertEquals(1, chat.createdRecipientIds.size, "a tap while in flight issues no second call")
            chat.createGate?.complete(Unit)
        }

    @Test
    fun sendMessage_absentWhenNoChatFlowIsBound() =
        runComposeUiTest {
            installKoin(ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile("u1")))
            setContent { OtherProfile() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_FOLLOW_TOGGLE_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Raka Pratama").assertExists()
            onNodeWithTag(PROFILE_ACTIONS_MENU_TAG).assertExists()
            onNodeWithTag(PROFILE_SEND_MESSAGE_TAG).assertDoesNotExist()
        }

    // #498 — the self profile re-reads on every ON_RESUME, so a return from Settings after a username change
    // shows the new handle (it used to load once, in the VM's init). Drives a real LifecycleRegistry so the
    // screen's LifecycleEventEffect(ON_RESUME) fires on re-entry (the NearbyLocationGateScreenTest idiom).
    @Test
    fun selfProfile_reReadsOnResume_showingAChangedUsername() {
        val self = FakeProfileFlow.sampleProfile("self-1", isSelf = true)
        val fake = installKoin(ProfileOutcome.Loaded(self), selfId = "self-1")
        val owner =
            object : LifecycleOwner {
                val registry = LifecycleRegistry.createUnsafe(this)

                override val lifecycle: Lifecycle get() = registry
            }
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    KoinContext { NearYouTheme { ProfileScreen(targetUserId = null, onBack = null) } }
                }
            }
            owner.registry.currentState = Lifecycle.State.RESUMED
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("@raka.jkt").fetchSemanticsNodes().isNotEmpty() }

            // The username changes in Settings (pushed atop the shell), then the user comes back.
            fake.profileOutcome = ProfileOutcome.Loaded(self.copy(username = "newhandle"))
            owner.registry.currentState = Lifecycle.State.CREATED
            owner.registry.currentState = Lifecycle.State.RESUMED
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("@newhandle").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("@raka.jkt").assertDoesNotExist()
        }
    }

    // #498 — the production path back from Settings: the pushed SettingsRoute takes the Profil section out of
    // composition; popping re-composes ProfileScreen under the already-RESUMED owner, whose observer catch-up
    // delivers ON_RESUME to the retained VM (the store owner outlives the composition).
    @Test
    fun selfProfile_reReadsWhenRecomposedUnderAResumedOwner() =
        runComposeUiTest {
            val self = FakeProfileFlow.sampleProfile("self-1", isSelf = true)
            val fake = installKoin(ProfileOutcome.Loaded(self), selfId = "self-1")
            var shown by mutableStateOf(true)
            setContent { KoinContext { NearYouTheme { if (shown) ProfileScreen(targetUserId = null, onBack = null) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("@raka.jkt").fetchSemanticsNodes().isNotEmpty() }

            shown = false
            waitForIdle()
            fake.profileOutcome = ProfileOutcome.Loaded(self.copy(username = "newhandle"))
            shown = true
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("@newhandle").fetchSemanticsNodes().isNotEmpty() }
        }

    // ---- profile-post-tabs ----

    @Test
    fun selfProfile_showsBothTabs_startsOnPostingan_andReadsOnlyTheUserPosts() =
        runComposeUiTest {
            installKoin(
                selfLoaded(),
                posts = FakeProfilePostsFlow(userPosts = page(fakeGlobalPost(id = "p1", content = "MY_POST", authorUserId = "self-1"))),
            )
            setContent { SelfProfile() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("MY_POST").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PROFILE_TAB_POSTS_TAG).assertIsSelected()
            onNodeWithTag(PROFILE_TAB_LIKED_TAG).assertIsNotSelected()
            assertEquals(listOf<Pair<String, String?>>("self-1" to null), postsFake.userPostsCalls)
            assertEquals(emptyList(), postsFake.likedPostsCalls)
        }

    // timeline-card-edited-badge: the Postingan tab reuses the Global card model, so an edited post shows "Diedit".
    @Test
    fun postinganTab_showsTheDieditLabel_onlyOnTheEditedPost() =
        runComposeUiTest {
            installKoin(
                selfLoaded(),
                posts =
                    FakeProfilePostsFlow(
                        userPosts =
                            page(
                                fakeGlobalPost(
                                    id = "p1",
                                    content = "EDITED_POST",
                                    authorUserId = "self-1",
                                    editedAt = "2026-05-31T11:00:00Z",
                                ),
                                fakeGlobalPost(id = "p2", content = "PLAIN_POST", authorUserId = "self-1"),
                            ),
                    ),
            )
            setContent { SelfProfile() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("PLAIN_POST").fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithTag(POST_CARD_EDITED_LABEL_TAG, useUnmergedTree = true).assertCountEquals(1)
            onNode(
                hasTestTag(PROFILE_POST_CARD_TAG) and hasAnyDescendant(hasText("EDITED_POST")) and
                    hasAnyDescendant(hasTestTag(POST_CARD_EDITED_LABEL_TAG)),
                useUnmergedTree = true,
            ).assertExists()
        }

    // content-author-premium-badge: the tabs show each author's own flag, not the profile owner's.
    @Test
    fun disukaiTab_showsTheBadge_onlyOnThePremiumAuthorsPost() =
        runComposeUiTest {
            installKoin(
                selfLoaded(),
                posts =
                    FakeProfilePostsFlow(
                        likedPosts =
                            page(
                                fakeGlobalPost(id = "p1", content = "PREMIUM_POST", authorIsPremium = true),
                                fakeGlobalPost(id = "p2", content = "FREE_POST"),
                            ),
                    ),
            )
            setContent { SelfProfile() }
            waitForIdle()
            onNodeWithTag(PROFILE_TAB_LIKED_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("FREE_POST").fetchSemanticsNodes().isNotEmpty() }

            fun cardWithBadge(content: String) =
                onNode(
                    hasTestTag(PROFILE_POST_CARD_TAG) and hasAnyDescendant(hasText(content)) and
                        hasAnyDescendant(hasContentDescription("Akun Premium")),
                    useUnmergedTree = true,
                )
            cardWithBadge("PREMIUM_POST").assertExists()
            cardWithBadge("FREE_POST").assertDoesNotExist()
        }

    @Test
    fun selectingDisukai_readsTheLikedListOnce_andTabSwitchesRefetchNothing() =
        runComposeUiTest {
            installKoin(
                selfLoaded(),
                posts =
                    FakeProfilePostsFlow(
                        userPosts = page(fakeGlobalPost(id = "p1", content = "MY_POST", authorUserId = "self-1")),
                        likedPosts = page(fakeGlobalPost(id = "l1", content = "LIKED_POST")),
                    ),
            )
            setContent { SelfProfile() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("MY_POST").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PROFILE_TAB_LIKED_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("LIKED_POST").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("MY_POST").assertDoesNotExist()
            onNodeWithTag(PROFILE_TAB_POSTS_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("MY_POST").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PROFILE_TAB_LIKED_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("LIKED_POST").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(listOf<String?>(null), postsFake.likedPostsCalls, "Disukai is read exactly once")
            assertEquals(1, postsFake.userPostsCalls.size, "Postingan is not re-read on a tab switch")
        }

    @Test
    fun otherProfile_hasNoDisukaiTab_listsTheirPosts_andNeverReadsLikes() =
        runComposeUiTest {
            installKoin(
                ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile("u1")),
                posts = FakeProfilePostsFlow(userPosts = page(fakeGlobalPost(id = "p1", content = "THEIR_POST", authorUserId = "u1"))),
            )
            setContent { OtherProfile() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("THEIR_POST").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PROFILE_TAB_LIKED_TAG).assertDoesNotExist()
            onNodeWithText("Disukai").assertDoesNotExist()
            assertEquals(listOf<Pair<String, String?>>("u1" to null), postsFake.userPostsCalls)
            assertEquals(emptyList(), postsFake.likedPostsCalls)
        }

    @Test
    fun emptySelfList_showsItsCopyUnderTheHeader() =
        runComposeUiTest {
            installKoin(selfLoaded())
            setContent { SelfProfile() }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText("Kamu belum membuat postingan.").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Raka Pratama").assertExists()
        }

    @Test
    @Config(qualifiers = "w360dp-h800dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun anEmptyList_isCenteredInTheSpaceBelowTheTabs() =
        runComposeUiTest {
            installKoin(selfLoaded())
            setContent { SelfProfile() }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText("Kamu belum membuat postingan.").fetchSemanticsNodes().isNotEmpty()
            }
            waitForIdle()
            val state = onNodeWithTag(PROFILE_POSTS_STATE_TAG).getUnclippedBoundsInRoot()
            val above = state.top - onNodeWithTag(PROFILE_TAB_POSTS_TAG).getUnclippedBoundsInRoot().bottom
            val below = onNodeWithTag(PROFILE_POSTS_LIST_TAG).getUnclippedBoundsInRoot().bottom - state.bottom
            assertTrue(above > 40.dp, "there is room to center in: $above")
            assertTrue(abs((above - below).value) <= 1f, "above $above, below $below")
        }

    @Test
    @Config(qualifiers = "w360dp-h360dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aFailedList_canBeRetriedOnALowScreenWithLargeText() =
        runComposeUiTest {
            installKoin(selfLoaded(), posts = FakeProfilePostsFlow(userPosts = ProfilePostsOutcome.NetworkError))
            setContent { CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) { SelfProfile() } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_POSTS_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PROFILE_POSTS_LIST_TAG).performScrollToNode(hasText("Coba lagi"))
            onNodeWithText("Coba lagi").performScrollTo().assertIsDisplayed()
            postsFake.userPosts = page(fakeGlobalPost(id = "p1", content = "MY_POST", authorUserId = "self-1"))
            onNodeWithText("Coba lagi").performClick()
            waitUntil(timeoutMillis = 5_000) { postsFake.userPostsCalls.size == 2 }
        }

    @Test
    fun privateOtherList_showsThePrivateState_withTheFollowControl_andNoCards() =
        runComposeUiTest {
            installKoin(
                ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile("u1")),
                posts = FakeProfilePostsFlow(userPosts = ProfilePostsOutcome.Private),
            )
            setContent { OtherProfile() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Profil ini privat").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Ikuti untuk melihat postingannya.").assertExists()
            onNodeWithTag(PROFILE_FOLLOW_TOGGLE_TAG).assertExists()
            onAllNodesWithTag(PROFILE_POST_CARD_TAG).assertCountEquals(0)
        }

    @Test
    fun header_showsTheLocationJoinRow_andTheGroupedPostCount() =
        runComposeUiTest {
            val profile =
                FakeProfileFlow.sampleProfile("u1").copy(
                    postCount = 1204,
                    joinedAt = "2026-02-14T03:00:00Z",
                    locationCity = "Jakarta Selatan",
                )
            installKoin(ProfileOutcome.Loaded(profile))
            setContent { OtherProfile() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Jakarta Selatan").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PROFILE_LOCATION_ICON_TAG).assertExists()
            onNodeWithTag(PROFILE_JOINED_TAG).assertTextEquals("Gabung Feb 2026")
            onNodeWithTag(PROFILE_STAT_POSTS_TAG).assertTextEquals("1.204 Postingan")
            onAllNodes(HEADER_SEPARATOR).assertCountEquals(1)
        }

    @Test
    fun header_withNoLocation_hidesThePin_andKeepsTheJoinedPart() =
        runComposeUiTest {
            val profile = FakeProfileFlow.sampleProfile("u1").copy(joinedAt = "2026-02-14T03:00:00Z", locationCity = null)
            installKoin(ProfileOutcome.Loaded(profile))
            setContent { OtherProfile() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_JOINED_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PROFILE_LOCATION_ICON_TAG).assertDoesNotExist()
            onAllNodes(HEADER_SEPARATOR).assertCountEquals(0) // no dangling "·" before "Gabung"
        }

    // The Disukai half of the resume contract: ON_RESUME refreshes the SELECTED tab's list only.
    @Test
    fun resume_withDisukaiSelected_refreshesTheLikedList_andNotPostingan() {
        installKoin(
            selfLoaded(),
            posts =
                FakeProfilePostsFlow(
                    userPosts = page(fakeGlobalPost(id = "p1", content = "MY_POST", authorUserId = "self-1")),
                    likedPosts = page(fakeGlobalPost(id = "l1", content = "LIKED_POST")),
                ),
        )
        val owner =
            object : LifecycleOwner {
                val registry = LifecycleRegistry.createUnsafe(this)

                override val lifecycle: Lifecycle get() = registry
            }
        runComposeUiTest {
            setContent { CompositionLocalProvider(LocalLifecycleOwner provides owner) { SelfProfile() } }
            owner.registry.currentState = Lifecycle.State.RESUMED
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("MY_POST").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PROFILE_TAB_LIKED_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("LIKED_POST").fetchSemanticsNodes().isNotEmpty() }
            val userReads = postsFake.userPostsCalls.size
            val likedReads = postsFake.likedPostsCalls.size
            owner.registry.currentState = Lifecycle.State.CREATED
            owner.registry.currentState = Lifecycle.State.RESUMED
            waitUntil(timeoutMillis = 5_000) { postsFake.likedPostsCalls.size == likedReads + 1 }
            waitForIdle()
            assertEquals(userReads, postsFake.userPostsCalls.size, "the hidden Postingan tab is not re-read")
            onNodeWithText("LIKED_POST").assertExists() // the list stays mounted through the silent refresh
        }
    }

    // A bottom-nav round trip keeps the tab (keep-section-position) and counts as a resume: the shown list refreshes at
    // once, the other one the next time it is shown, and a plain tab switch reads nothing.
    @Test
    fun afterTheSectionReEnters_eachTabRefreshesOnceWhenItIsShown() =
        runComposeUiTest {
            val mine = fakeGlobalPost(id = "p1", content = "MY_POST", authorUserId = "self-1")
            val liked = fakeGlobalPost(id = "l1", content = "LIKED_POST")
            installKoin(selfLoaded(), posts = FakeProfilePostsFlow(userPosts = page(mine), likedPosts = page(liked)))
            var shown by mutableStateOf(true)
            setContent {
                // As in AppShellScreen: the section leaves the composition, its saveable state stays.
                val sections = rememberSaveableStateHolder()
                if (shown) sections.SaveableStateProvider("profil") { SelfProfile() }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("MY_POST").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PROFILE_TAB_LIKED_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("LIKED_POST").fetchSemanticsNodes().isNotEmpty() }
            val userReads = postsFake.userPostsCalls.size
            assertEquals(1, postsFake.likedPostsCalls.size)

            // A post is liked and one is written elsewhere, then the user comes back to Profil.
            postsFake.likedPosts = page(fakeGlobalPost(id = "l2", content = "NEW_LIKE"), liked)
            postsFake.userPosts = page(fakeGlobalPost(id = "p2", content = "NEW_POST", authorUserId = "self-1"), mine)
            shown = false
            waitForIdle()
            shown = true
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("NEW_LIKE").fetchSemanticsNodes().isNotEmpty() }
            waitForIdle()
            onNodeWithTag(PROFILE_TAB_LIKED_TAG).assertIsSelected()
            assertEquals(2, postsFake.likedPostsCalls.size, "the shown tab refreshes once on the return")
            assertEquals(userReads, postsFake.userPostsCalls.size, "the hidden one does not")

            onNodeWithTag(PROFILE_TAB_POSTS_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("NEW_POST").fetchSemanticsNodes().isNotEmpty() }
            waitForIdle()
            assertEquals(userReads + 1, postsFake.userPostsCalls.size, "it refreshes once when it is shown")

            for (tab in listOf(PROFILE_TAB_LIKED_TAG, PROFILE_TAB_POSTS_TAG)) {
                onNodeWithTag(tab).performClick()
                waitForIdle()
            }
            assertEquals(2, postsFake.likedPostsCalls.size, "a plain tab switch reads nothing")
            assertEquals(userReads + 1, postsFake.userPostsCalls.size)
        }

    @Test
    fun cardTap_inDisukai_opensPostDetailWithTheCardFields_andNoDistance() =
        runComposeUiTest {
            installKoin(
                selfLoaded(),
                posts =
                    FakeProfilePostsFlow(
                        userPosts = page(),
                        likedPosts = page(fakeGlobalPost(id = "l1", content = "LIKED_POST", cityName = "Medan")),
                    ),
            )
            var opened: PostDetailTarget? = null
            setContent { SelfProfile(onOpenPost = { opened = it }) }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_TAB_LIKED_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PROFILE_TAB_LIKED_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("LIKED_POST").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PROFILE_POST_CARD_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { opened != null }
            assertEquals("l1", opened?.postId)
            assertEquals("LIKED_POST", opened?.content)
            assertEquals("Medan", opened?.cityName)
            assertEquals(12, opened?.likeCount)
            assertNull(opened?.distanceM)
        }

    @Test
    fun ownPostKebab_deleteConfirmed_removesTheCard_withOneDelete_andReReadsTheHeaderOnce() =
        runComposeUiTest {
            val self = FakeProfileFlow.sampleProfile("self-1", isSelf = true).copy(postCount = 2)
            val fake =
                installKoin(
                    selfLoaded(self),
                    posts =
                        FakeProfilePostsFlow(
                            userPosts =
                                page(
                                    fakeGlobalPost(id = "mine", content = "MY_POST", authorUserId = "self-1"),
                                    fakeGlobalPost(id = "mine2", content = "MY_OTHER_POST", authorUserId = "self-1"),
                                ),
                        ),
                )
            var shown by mutableStateOf(true)
            setContent { KoinContext { NearYouTheme { if (shown) ProfileScreen(targetUserId = null, onBack = null) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_CARD_KEBAB_TAG).fetchSemanticsNodes().size == 2 }
            onNodeWithTag(PROFILE_STAT_POSTS_TAG).assertTextEquals("2 Postingan")
            onAllNodesWithTag(POST_CARD_KEBAB_TAG)[0].performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_CARD_DELETE_ITEM_TAG).fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithTag(POST_CARD_REPORT_ITEM_TAG).assertCountEquals(0) // self Postingan: delete only
            onNodeWithTag(POST_CARD_DELETE_ITEM_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_POST_DELETE_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            val profileReads = fake.loadCalls
            fake.profileOutcome = ProfileOutcome.Loaded(self.copy(postCount = 1)) // the server's count after the delete
            onNodeWithText("Hapus").performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("MY_POST").fetchSemanticsNodes().isEmpty() }
            assertEquals(listOf("mine"), deleteBackend.requests, "exactly one DELETE for the own post")
            onNodeWithText("MY_OTHER_POST").assertExists()
            // The confirmed delete silently re-reads the header once; the count shown is the re-read's.
            waitUntil(timeoutMillis = 5_000) { fake.loadCalls == profileReads + 1 }
            waitForIdle()
            assertEquals(profileReads + 1, fake.loadCalls, "exactly one header re-read")
            onNodeWithTag(PROFILE_STAT_POSTS_TAG).assertTextEquals("1 Postingan")
            onAllNodes(INDETERMINATE).assertCountEquals(0) // silent: no pull indicator, no Loading
            // Re-entering composition (a return from post detail) reads once for the resume, not again for the delete.
            shown = false
            waitForIdle()
            shown = true
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("MY_OTHER_POST").fetchSemanticsNodes().isNotEmpty() }
            waitForIdle()
            assertEquals(profileReads + 2, fake.loadCalls, "the resume re-read only; the handled delete does not re-fire")
        }

    @Test
    fun ownPostDeleteBatal_issuesNoDelete_andKeepsTheCard() =
        runComposeUiTest {
            installKoin(
                selfLoaded(),
                posts = FakeProfilePostsFlow(userPosts = page(fakeGlobalPost(id = "mine", content = "MY_POST", authorUserId = "self-1"))),
            )
            setContent { SelfProfile() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_CARD_KEBAB_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_CARD_KEBAB_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_CARD_DELETE_ITEM_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_CARD_DELETE_ITEM_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_POST_DELETE_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Batal").performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_POST_DELETE_DIALOG_TAG).fetchSemanticsNodes().isEmpty() }
            assertEquals(emptyList(), deleteBackend.requests, "Batal issues no DELETE")
            onNodeWithText("MY_POST").assertExists()
        }

    @Test
    fun listError_retryReRequestsTheFirstPage_andNotTheProfile() =
        runComposeUiTest {
            val fake = installKoin(selfLoaded(), posts = FakeProfilePostsFlow(userPosts = ProfilePostsOutcome.NetworkError))
            setContent { SelfProfile() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Coba lagi").fetchSemanticsNodes().isNotEmpty() }
            val profileReads = fake.loadCalls
            postsFake.userPosts = page(fakeGlobalPost(id = "p1", content = "MY_POST", authorUserId = "self-1"))
            onNodeWithText("Coba lagi").performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("MY_POST").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(listOf<Pair<String, String?>>("self-1" to null, "self-1" to null), postsFake.userPostsCalls)
            assertEquals(profileReads, fake.loadCalls, "the retry re-reads the list, not the profile header")
        }

    @Test
    fun cardTap_inTheSelfSection_opensPostDetailWithNoDistance() =
        runComposeUiTest {
            installKoin(
                selfLoaded(),
                posts = FakeProfilePostsFlow(userPosts = page(fakeGlobalPost(id = "p1", content = "MY_POST", authorUserId = "self-1"))),
            )
            var opened: PostDetailTarget? = null
            setContent { SelfProfile(onOpenPost = { opened = it }) }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_POST_CARD_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PROFILE_POST_CARD_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { opened != null }
            assertEquals("p1", opened?.postId)
            assertNull(opened?.distanceM)
        }

    // Both hosts under the real appEntryProvider: the shell's Profil section and an other-user ProfileRoute push
    // PostDetailRoute on a card tap.
    @Test
    fun cardTap_pushesPostDetailRoute_fromTheProfilSection() {
        installKoin(
            selfLoaded(),
            posts = FakeProfilePostsFlow(userPosts = page(fakeGlobalPost(id = "p1", content = "MY_POST", authorUserId = "self-1"))),
            hostGraph = true,
        )
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(HomeRoute, onBackStack = { backStack = it }) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(SHELL_NAV_PROFILE_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SHELL_NAV_PROFILE_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_POST_CARD_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PROFILE_POST_CARD_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.last() is PostDetailRoute }
            assertEquals("p1", (backStack.last() as PostDetailRoute).postId)
        }
    }

    @Test
    fun cardTap_pushesPostDetailRoute_fromAnOtherUserProfileRoute() {
        installKoin(
            ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile("u1")),
            posts = FakeProfilePostsFlow(userPosts = page(fakeGlobalPost(id = "p9", content = "THEIR_POST", authorUserId = "u1"))),
            hostGraph = true,
        )
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(HomeRoute, ProfileRoute("u1"), onBackStack = { backStack = it }) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_POST_CARD_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PROFILE_POST_CARD_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.last() is PostDetailRoute }
            assertEquals("p9", (backStack.last() as PostDetailRoute).postId)
            assertEquals(ProfileRoute("u1"), backStack[backStack.size - 2])
        }
    }
}
