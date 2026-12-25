package id.nearyou.app.screens.home

import androidx.activity.ComponentDialog
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsEqualTo
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.chat.ChatFlow
import id.nearyou.app.chat.ConversationsFlow
import id.nearyou.app.chat.CreateConversationOutcome
import id.nearyou.app.chat.FakeChatFlow
import id.nearyou.app.chat.FakeChatRealtimeSubscriber
import id.nearyou.app.chat.FakeConversationsFlow
import id.nearyou.app.chat.ViewerIdProvider
import id.nearyou.app.data.block.BlockSubmitter
import id.nearyou.app.data.block.FakeBlockSubmitter
import id.nearyou.app.data.like.FakeLikeFlow
import id.nearyou.app.data.like.LikeFlow
import id.nearyou.app.data.post.FakePostDeleteBackend
import id.nearyou.app.data.post.PostChanges
import id.nearyou.app.data.post.PostDeleteRepository
import id.nearyou.app.data.profile.SelfProfileCache
import id.nearyou.app.data.report.FakeReportSubmitter
import id.nearyou.app.data.report.ReportSubmitter
import id.nearyou.app.image.FakeImagePicker
import id.nearyou.app.image.FakeImageUploadRepository
import id.nearyou.app.image.ImagePicker
import id.nearyou.app.image.ImageUploader
import id.nearyou.app.infra.supabaserealtime.ChatRealtimeSubscriber
import id.nearyou.app.location.FakeLocationPermissionController
import id.nearyou.app.location.LocationPermissionController
import id.nearyou.app.location.LocationPermissionStatus
import id.nearyou.app.notifications.FakeNotificationPermissionController
import id.nearyou.app.notifications.FakeNotificationPromptOneShot
import id.nearyou.app.notifications.FakeNotificationsFlow
import id.nearyou.app.notifications.NotificationPermissionController
import id.nearyou.app.notifications.NotificationPromptOneShot
import id.nearyou.app.notifications.NotificationsFlow
import id.nearyou.app.post.CreatePostFlow
import id.nearyou.app.post.FakeCreatePostFlow
import id.nearyou.app.post.FakePostDetailFlow
import id.nearyou.app.post.FakePostEditFlow
import id.nearyou.app.post.LikeOutcome
import id.nearyou.app.post.PostDetailFlow
import id.nearyou.app.post.PostEditFlow
import id.nearyou.app.profile.FakeProfileFlow
import id.nearyou.app.profile.ProfileFlow
import id.nearyou.app.push.fakeFcmTokenRegistrar
import id.nearyou.app.screens.post.POST_CONTENT_FIELD_TAG
import id.nearyou.app.screens.post.POST_CREATE_CLOSE_TAG
import id.nearyou.app.screens.routing.ChatThreadRoute
import id.nearyou.app.screens.routing.HomeRoute
import id.nearyou.app.screens.routing.PaywallEntry
import id.nearyou.app.screens.routing.PaywallRoute
import id.nearyou.app.screens.routing.PostCreationRoute
import id.nearyou.app.screens.routing.PostDetailRoute
import id.nearyou.app.screens.routing.TestNavHost
import id.nearyou.app.screens.timeline.FOLLOWING_TIMELINE_LIST_TAG
import id.nearyou.app.screens.timeline.FakeSelfUserId
import id.nearyou.app.screens.timeline.GLOBAL_POST_CARD_TAG
import id.nearyou.app.screens.timeline.GLOBAL_TIMELINE_LIST_TAG
import id.nearyou.app.screens.timeline.NEARBY_POST_CARD_TAG
import id.nearyou.app.screens.timeline.NEARBY_RADIUS_SLIDER_TAG
import id.nearyou.app.screens.timeline.NEARBY_TIMELINE_LIST_TAG
import id.nearyou.app.screens.username.FakeSelfUserIdProvider
import id.nearyou.app.screens.username.selfProfile
import id.nearyou.app.theme.NearYouTheme
import id.nearyou.app.timeline.FakeFollowingTimelineFlow
import id.nearyou.app.timeline.FakeGlobalTimelineFlow
import id.nearyou.app.timeline.FakeNearbyTimelineFlow
import id.nearyou.app.timeline.FollowingTimelineFlow
import id.nearyou.app.timeline.FollowingTimelineOutcome
import id.nearyou.app.timeline.GlobalTimelineFlow
import id.nearyou.app.timeline.GlobalTimelineOutcome
import id.nearyou.app.timeline.NearbyTimelineFlow
import id.nearyou.app.timeline.NearbyTimelineOutcome
import id.nearyou.app.timeline.UpsellDto
import id.nearyou.app.timeline.fakeFollowingPost
import id.nearyou.app.timeline.fakeGlobalPost
import id.nearyou.app.timeline.fakeNearbyPost
import id.nearyou.app.ui.components.DAILY_CAP_DIALOG_PREMIUM_TAG
import id.nearyou.app.ui.components.DAILY_CAP_DIALOG_TAG
import id.nearyou.app.ui.components.HARD_LIMIT_PREMIUM_TAG
import id.nearyou.app.ui.components.POST_CARD_LIKE_ACTION_TAG
import id.nearyou.app.ui.components.POST_CARD_REPLY_ACTION_TAG
import id.nearyou.app.ui.components.POST_CARD_SEND_ACTION_TAG
import id.nearyou.app.ui.components.RADIUS_UPSELL_DIALOG_PREMIUM_TAG
import id.nearyou.app.ui.components.RADIUS_UPSELL_DIALOG_TAG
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
import org.robolectric.shadows.ShadowDialog
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Canonical Bahasa Indonesia copy (byte-identical to shared/resources strings.xml).
private const val TAB_NEARBY = "Sekitar" // tab_nearby
private const val TAB_FOLLOWING = "Mengikuti" // tab_following
private const val TAB_GLOBAL = "Global" // tab_global
private const val FOLLOWING_PLACEHOLDER = "Kamu belum mengikuti siapa pun. Lihat Sekitar atau Global dulu."
private const val RADIUS_20 = "20 km" // radius_value_km
private const val CHANGE_RADIUS = "Ubah radius" // radius_change_cd
private const val RADIUS_UPSELL_BODY = "Pengguna gratis tetap di 20 km. Aktifkan Premium untuk memilih radius 10, 50, atau 100 km."
private const val ACTIVATE_PREMIUM = "Aktifkan Premium" // cta_activate_premium
private const val SEE_GLOBAL = "Lihat Global" // cta_see_global
private const val FAB_POST = "Posting" // cta_post — the home-level icon-only composer FAB contentDescription

/**
 * Render + interaction coverage of the `HomeScreen` Nearby/Following/Global **tab host**
 * (mobile-home-shell-redesign tasks 10.1 + the `mobile-home-tab-host` spec): the three **text-only**
 * labelled tabs, default-tab = Nearby, tapping a tab animating the swipeable `HorizontalPager`, swiping
 * the pager changing the selected feed, the **icon-only** home-level FAB (asserted via its
 * `contentDescription`) present on every page + pushing `PostCreationRoute` onto the ROOT back stack, the
 * live Following feed (+ its directive-empty "Lihat Global" CTA), the Nearby empty-state "lihat Global"
 * CTA animating to the Global page, and the no-re-fetch invariant (tab-tap AND swipe) across all three
 * feeds via the fakes' load counters. "Which feed is on
 * screen" is asserted via the feed list **test tags** ([NEARBY_TIMELINE_LIST_TAG] /
 * [GLOBAL_TIMELINE_LIST_TAG]) — the redundant headers are removed. In the Release-variant `*ScreenTest`
 * exclude (the `ui-test-manifest` host activity is debug-only).
 *
 * For the Nearby tab (gated on location), `waitUntil` polls the end state (the gate settles via the
 * GRANTED fake), per `feedback_robolectric_async_repo_screen_test_waituntil`.
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
// A realistic phone viewport (matching NearbyTimelineScreenTest / AppShellScreenTest) — the default tiny
// Robolectric screen clipped card content below the mobile-nearby-radius-slider header, mis-resolving
// center-taps onto the card's identity row.
@Config(sdk = [33], qualifiers = "w360dp-h891dp")
@OptIn(ExperimentalTestApi::class)
class HomeTabHostScreenTest {
    private lateinit var nearbyFake: FakeNearbyTimelineFlow
    private lateinit var followingFake: FakeFollowingTimelineFlow
    private lateinit var globalFake: FakeGlobalTimelineFlow

    private fun installKoin(
        nearbyOutcome: NearbyTimelineOutcome =
            NearbyTimelineOutcome.Loaded(listOf(fakeNearbyPost(content = "NEARBY_POST", authorIsPremium = true)), null, null),
        followingOutcome: FollowingTimelineOutcome =
            FollowingTimelineOutcome.Loaded(listOf(fakeFollowingPost(content = "FOLLOWING_POST")), null, null),
        globalOutcome: GlobalTimelineOutcome =
            GlobalTimelineOutcome.Loaded(listOf(fakeGlobalPost(content = "GLOBAL_POST", authorIsPremium = true)), null, null),
        likeOutcome: LikeOutcome = LikeOutcome.Liked,
        // mobile-post-card-send-message: bound only by the card-send case (unbound → no card send action).
        chatFlow: FakeChatFlow? = null,
        location: LocationPermissionStatus = LocationPermissionStatus.GRANTED,
        isPremium: Boolean = false,
        // Holds the self read back, so the tier stays unknown.
        tierGate: CompletableDeferred<Unit>? = null,
        createPostFlow: CreatePostFlow = FakeCreatePostFlow(),
    ) {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        nearbyFake = FakeNearbyTimelineFlow(nearbyOutcome)
        followingFake = FakeFollowingTimelineFlow(followingOutcome)
        globalFake = FakeGlobalTimelineFlow(globalOutcome)
        startKoin {
            modules(
                module {
                    single<NearbyTimelineFlow> { nearbyFake }
                    single<FollowingTimelineFlow> { followingFake }
                    single<GlobalTimelineFlow> { globalFake }
                    single<LikeFlow> { FakeLikeFlow(likeOutcome) }
                    // mobile-nearby-radius-slider: NearbyTimelineScreen now resolves the self-profile read.
                    single<ProfileFlow> { FakeProfileFlow(selfProfile(isPremium = isPremium)).apply { loadGate = tierGate } }
                    single<SelfUserIdProvider> { FakeSelfUserId() }
                    single<LocationPermissionController> {
                        FakeLocationPermissionController(current = location)
                    }
                    // The FAB appends PostCreationRoute, whose screen injects the CreatePostFlow seam plus
                    // (image-attached-posts) the image-attach + Premium-gate seams.
                    single<CreatePostFlow> { createPostFlow }
                    single<ImagePicker> { FakeImagePicker() }
                    single<ImageUploader> { FakeImageUploadRepository() }
                    single<ProfileFlow> { FakeProfileFlow(selfProfile(isPremium = isPremium)).apply { loadGate = tierGate } }
                    single<SelfUserIdProvider> { FakeSelfUserIdProvider("self-id") }
                    // The TestNavHost(HomeRoute) cases compose the AppShellScreen section shell, whose unread
                    // badge injects a NotificationsFlow (empty/0 fake — the badge is exercised in AppShellScreenTest).
                    single<ConversationsFlow> { FakeConversationsFlow() }
                    single<NotificationsFlow> { FakeNotificationsFlow() }
                    single { fakeFcmTokenRegistrar() }
                    // A card tap appends PostDetailRoute, whose screen injects the PostDetailFlow seam +
                    // (mobile-post-editing) the PostEditFlow seam for its refresh-on-resume + "Riwayat edit"
                    // + (mobile-content-report) the ReportSubmitter seam for the post/reply report dialog.
                    single<PostDetailFlow> { FakePostDetailFlow() }
                    single<PostEditFlow> { FakePostEditFlow() }
                    // post-detail-follow-and-self-avatar: PostDetailScreen reads the composer's self identity from this cache.
                    single { SelfProfileCache() }
                    single<ReportSubmitter> { FakeReportSubmitter() }
                    // + (mobile-block-from-content) the BlockSubmitter seam for the block kebabs.
                    single<BlockSubmitter> { FakeBlockSubmitter() }
                    single<PostDeleteRepository> { FakePostDeleteBackend().repository }
                    single { PostChanges() }
                    // A card's send action appends ChatThreadRoute, whose screen injects the chat seams.
                    if (chatFlow != null) {
                        single<ChatFlow> { chatFlow }
                        single<ChatRealtimeSubscriber> { FakeChatRealtimeSubscriber() }
                        single<ViewerIdProvider> { ViewerIdProvider { "self-id" } }
                        single<NotificationPermissionController> { FakeNotificationPermissionController() }
                        single<NotificationPromptOneShot> { FakeNotificationPromptOneShot() }
                    }
                },
            )
        }
    }

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    @Test
    fun tabHost_rendersThreeLabelledTextTabs() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { HomeScreen(onOpenComposer = {}) } } }
            waitForIdle()
            onNodeWithText(TAB_NEARBY, substring = true).assertExists()
            onNodeWithText(TAB_FOLLOWING).assertExists()
            onNodeWithText(TAB_GLOBAL).assertExists()
        }
    }

    // ---- the tab row (compact-shell-bars): the radius on Sekitar, and labels that are whole at every size ----

    /** The row on a 360 dp phone; [check] gets each label's layout, by its text. */
    private fun onTabRow(
        fontScale: Float,
        radiusKm: Int?,
        check: ComposeUiTest.(labels: Map<String, TextLayoutResult>) -> Unit,
    ) = runComposeUiTest {
        var selected by mutableStateOf(Tab.Nearby)
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                NearYouTheme { HomeFeedTabRow(selected = selected, onSelect = { selected = it }, radiusKm = radiusKm) }
            }
        }
        val labels =
            listOfNotNull(TAB_NEARBY, radiusKm?.let { "$it km" }, TAB_FOLLOWING, TAB_GLOBAL).associateWith { text ->
                val results = mutableListOf<TextLayoutResult>()
                val node = onNode(hasText(text), useUnmergedTree = true).fetchSemanticsNode()
                node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
                results.single()
            }
        check(labels)
    }

    private fun ComposeUiTest.assertWholeAtTheirSize(labels: Map<String, TextLayoutResult>) =
        labels.forEach { (text, layout) ->
            assertEquals(1, layout.lineCount, text)
            assertFalse(layout.isLineEllipsized(0), text)
            assertTrue(layout.getLineRight(0) <= layout.size.width, text)
            assertEquals(15.sp, layout.layoutInput.style.fontSize, text)
        }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun tabRow_atTheNormalFontSize_fitsASmallPhoneWithTheWidestRadius() =
        onTabRow(fontScale = 1f, radiusKm = 100) { labels ->
            assertWholeAtTheirSize(labels)
            onNodeWithTag(HOME_FEED_TAB_ROW_TAG).assertHeightIsEqualTo(48.dp)
            val tabs = listOf(TAB_NEARBY, TAB_FOLLOWING, TAB_GLOBAL).map { onNodeWithText(it, substring = true) }
            tabs.forEach { it.assertHeightIsEqualTo(48.dp).assertWidthIsAtLeast(48.dp) }
            assertEquals(360.dp, tabs.last().getUnclippedBoundsInRoot().right, "nothing is left to scroll to")
        }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun tabRow_atTheLargestFontSize_keepsWholeLabels_andScrollsToTheOpenTab() =
        onTabRow(fontScale = 2f, radiusKm = 20) { labels ->
            assertWholeAtTheirSize(labels)
            onNodeWithTag(HOME_FEED_TAB_ROW_TAG).assertHeightIsEqualTo(48.dp)
            val global = onNodeWithText(TAB_GLOBAL)
            assertTrue(global.getUnclippedBoundsInRoot().right > 360.dp, "precondition: the tabs do not fit together")
            global.performSemanticsAction(SemanticsActions.OnClick)
            waitForIdle()
            global.assertIsSelected()
            assertTrue(global.getUnclippedBoundsInRoot().run { left >= 0.dp && right <= 360.dp }, "Global is whole")
        }

    @Test
    fun underline_standsBetweenTwoTabs_whileThePagerDoes() =
        runComposeUiTest {
            var position by mutableFloatStateOf(0f)
            setContent { NearYouTheme { HomeFeedTabRow(selected = Tab.Nearby, onSelect = {}, position = { position }) } }

            fun middle(node: SemanticsNodeInteraction) = node.getUnclippedBoundsInRoot().run { (left + right) / 2 }

            fun line() = middle(onNodeWithTag(HOME_FEED_TAB_LINE_TAG))
            val nearby = middle(onNodeWithText(TAB_NEARBY))
            val following = middle(onNodeWithText(TAB_FOLLOWING))
            line().assertIsEqualTo(nearby, "at rest", tolerance = 1.dp)
            position = 0.5f
            waitForIdle()
            line().assertIsEqualTo((nearby + following) / 2, "half way", tolerance = 1.dp)
            position = 1f
            waitForIdle()
            line().assertIsEqualTo(following, "arrived", tolerance = 1.dp)
        }

    // mobile-design-system § "Bottom-bar icons and tab labels are readable in both states": these are the colors whose
    // contrast AppShellScreenTest measures.
    @Test
    fun tabLabels_useTheMeasuredColors() {
        lateinit var colors: ColorScheme
        runComposeUiTest {
            setContent {
                NearYouTheme {
                    colors = MaterialTheme.colorScheme
                    HomeFeedTabRow(selected = Tab.Nearby, onSelect = {}, radiusKm = 20)
                }
            }
            val drawn =
                listOf(TAB_NEARBY, RADIUS_20, TAB_FOLLOWING).map { text ->
                    val results = mutableListOf<TextLayoutResult>()
                    val node = onNode(hasText(text), useUnmergedTree = true).fetchSemanticsNode()
                    node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
                    results.single().layoutInput.style.color
                }
            assertEquals(listOf(colors.onSurface, colors.primary, colors.onSurfaceVariant), drawn)
        }
    }

    @Test
    fun tabWidths_shareTheRowByTheirRatio_butNeverCutALabel() {
        assertEquals(listOf(405, 300, 300), tabWidths(listOf(200, 100, 100), 1005))
        // Sekitar needs more than its share; the others split the rest.
        assertEquals(listOf(600, 200, 200), tabWidths(listOf(600, 150, 150), 1000))
        // Sekitar and Mengikuti both do.
        assertEquals(listOf(500, 320, 180), tabWidths(listOf(500, 320, 100), 1000))
        // They do not fit together: the row scrolls.
        assertEquals(listOf(700, 400, 200), tabWidths(listOf(700, 400, 200), 1000))
    }

    @Test
    fun sekitarTab_namesTheRadius_whicheverFeedIsOpen() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { HomeScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(RADIUS_20).fetchSemanticsNodes().isNotEmpty() }
            onNode(hasText(TAB_NEARBY) and hasText(RADIUS_20)).assertIsSelected()
            onNodeWithText(TAB_GLOBAL).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(GLOBAL_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNode(hasText(TAB_NEARBY) and hasText(RADIUS_20)).assertIsNotSelected()
        }
    }

    // A tap on Sekitar goes back to its feed; only the next one opens the sheet, and system back closes that again.
    @Test
    fun sekitarTab_opensTheRadiusSheet_onlyWhenItsFeedIsOpen() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { HomeScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(RADIUS_20).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(NEARBY_RADIUS_SLIDER_TAG).assertDoesNotExist()
            onNodeWithText(TAB_GLOBAL).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(GLOBAL_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            val sekitar = onNodeWithText(TAB_NEARBY)
            sekitar.performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            waitForIdle()
            onNodeWithTag(NEARBY_RADIUS_SLIDER_TAG).assertDoesNotExist()

            assertEquals(CHANGE_RADIUS, sekitar.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
            sekitar.performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_RADIUS_SLIDER_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(NEARBY_TIMELINE_LIST_TAG).assertExists()

            runOnUiThread { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_RADIUS_SLIDER_TAG).fetchSemanticsNodes().isEmpty() }
            onNodeWithTag(NEARBY_TIMELINE_LIST_TAG).assertExists()
        }
    }

    // On its way to another feed the pager still stands on Sekitar for a while.
    @Test
    fun sekitarTab_tappedOnTheWayToAnotherFeed_goesBack_andLeavesNoSheetForLater() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { HomeScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(RADIUS_20).fetchSemanticsNodes().isNotEmpty() }
            mainClock.autoAdvance = false
            onNodeWithText(TAB_FOLLOWING).performClick()
            repeat(3) { mainClock.advanceTimeByFrame() }
            onNodeWithText(TAB_NEARBY).assertIsSelected().performClick()
            mainClock.autoAdvance = true
            waitForIdle()
            onNodeWithText(TAB_NEARBY).assertIsSelected()
            onNodeWithTag(NEARBY_RADIUS_SLIDER_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun beforeTheTierIsKnown_theSheetOffersNoPremium() {
        installKoin(tierGate = CompletableDeferred())
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { HomeScreen(onOpenComposer = {}) } } }
            openRadiusSheet()
            waitForIdle()
            onNodeWithText(RADIUS_UPSELL_BODY).assertDoesNotExist()
            onNodeWithText(ACTIVATE_PREMIUM).assertDoesNotExist()
        }
    }

    @Test
    fun withoutLocationPermission_sekitarHasNoRadius_andOpensNoSheet() {
        installKoin(location = LocationPermissionStatus.DENIED)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { HomeScreen(onOpenComposer = {}) } } }
            waitForIdle()
            onNodeWithText(TAB_NEARBY).assertIsSelected().performClick()
            waitForIdle()
            onNodeWithText(RADIUS_20).assertDoesNotExist()
            onNodeWithTag(NEARBY_RADIUS_SLIDER_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun aPremiumViewersSelection_showsOnTheTab_andKeepsTheSheetOpen() {
        installKoin(isPremium = true)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { HomeScreen(onOpenComposer = {}) } } }
            openRadiusSheet()
            onNodeWithText(RADIUS_UPSELL_BODY).assertDoesNotExist()
            onNodeWithTag(NEARBY_RADIUS_SLIDER_TAG).performSemanticsAction(SemanticsActions.SetProgress) { it(2f) }
            waitUntil(timeoutMillis = 5_000) { nearbyFake.loadInvocationCount == 2 }
            onNode(hasText(TAB_NEARBY) and hasText("50 km")).assertIsSelected()
            onNodeWithTag(NEARBY_RADIUS_SLIDER_TAG).assert(hasStateDescription("50 km"))
        }
    }

    // The limit is visible before a drag. Closing the sheet comes first, so the paywall does not open under it.
    @Test
    fun theSheetOffersPremiumToAFreeViewer_andItsButtonClosesItAndOpensThePaywall() {
        installKoin()
        val activated = mutableListOf<PaywallEntry>()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { HomeScreen(onOpenComposer = {}, onActivatePremium = { activated += it }) } } }
            openRadiusSheet()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(RADIUS_UPSELL_BODY).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(ACTIVATE_PREMIUM).performSemanticsAction(SemanticsActions.OnClick)
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_RADIUS_SLIDER_TAG).fetchSemanticsNodes().isEmpty() }
            assertEquals(listOf(PaywallEntry.RADIUS_GATE), activated)
        }
    }

    private fun ComposeUiTest.openRadiusSheet() {
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(RADIUS_20).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText(TAB_NEARBY).performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_RADIUS_SLIDER_TAG).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun defaultTab_isNearby() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { HomeScreen(onOpenComposer = {}) } } }
            // Default authenticated tab = Nearby: the Nearby surface renders, Global does not.
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(GLOBAL_TIMELINE_LIST_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun tappingGlobalTab_animatesPagerToGlobalSurface() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { HomeScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(TAB_GLOBAL).performClick()
            // Tapping the tab animates the pager to the Global page → the Global surface renders.
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(GLOBAL_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(NEARBY_TIMELINE_LIST_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun swipingThePager_changesTheSelectedFeed() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { HomeScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            // Swipe-left advances Nearby (page 0) → Following (page 1): the live Following feed shows.
            onNodeWithTag(HOME_FEED_PAGER_TAG).performTouchInput { swipeLeft() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(FOLLOWING_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(FOLLOWING_TIMELINE_LIST_TAG).assertExists()
            // Swipe-right returns to Nearby (page 0).
            onNodeWithTag(HOME_FEED_PAGER_TAG).performTouchInput { swipeRight() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(FOLLOWING_TIMELINE_LIST_TAG).assertDoesNotExist()
        }
    }

    // keep-section-position: Beranda left between two feeds comes back at rest on the tab that was last at rest.
    @Test
    fun leavingInTheMiddleOfASwipe_comesBackOnTheTabLastAtRest_withoutAnOffset() {
        for (share in listOf(0.4f, 0.7f)) {
            installKoin()
            runComposeUiTest {
                var shown by mutableStateOf(true)
                setContent {
                    // As in AppShellScreen: the section leaves the composition, its saveable state stays.
                    val sections = rememberSaveableStateHolder()
                    if (shown) {
                        sections.SaveableStateProvider("home") { KoinContext { NearYouTheme { HomeScreen(onOpenComposer = {}) } } }
                    }
                }
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
                // Still dragging: the finger has not been lifted.
                onNodeWithTag(HOME_FEED_PAGER_TAG).performTouchInput {
                    down(centerRight)
                    repeat(10) { moveBy(Offset(-width * share / 10, 0f)) }
                }
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(FOLLOWING_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
                val dragged = onNodeWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNode().positionInRoot.x
                assertTrue(dragged < 0f, "precondition: the pager is between two feeds")

                shown = false
                waitForIdle()
                shown = true
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
                waitForIdle()

                onNodeWithText(TAB_NEARBY, substring = true).assertIsSelected()
                assertEquals(0f, onNodeWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNode().positionInRoot.x, "share=$share")
                onNodeWithTag(FOLLOWING_TIMELINE_LIST_TAG).assertDoesNotExist()
            }
        }
    }

    // mobile-following-timeline-screen — the Following tab now renders the LIVE feed (was a deferred
    // placeholder): selecting it shows the Following feed list and fires its fetch exactly once.
    @Test
    fun followingTab_showsLiveFeed_andFetchesOnce() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { HomeScreen(onOpenComposer = {}) } } }
            waitForIdle()
            onNodeWithText(TAB_FOLLOWING).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(FOLLOWING_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(FOLLOWING_TIMELINE_LIST_TAG).assertExists()
            onNodeWithText("FOLLOWING_POST").assertExists()
            assertEquals(1, followingFake.loadInvocationCount, "the live Following feed fetches once on first show")
        }
    }

    // mobile-following-timeline § "The empty-state CTA switches the Home pager to the Global tab" — the
    // Following directive empty state's "Lihat Global" CTA animates the pager to the Global page.
    @Test
    fun followingEmptyState_seeGlobalCta_switchesToGlobalTab() {
        installKoin(followingOutcome = FollowingTimelineOutcome.Loaded(emptyList(), null, null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { HomeScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(TAB_FOLLOWING).performClick()
            // The Following directive empty shows the placeholder copy + the "Lihat Global" CTA…
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(FOLLOWING_PLACEHOLDER).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(SEE_GLOBAL).performClick()
            // …which animates the pager to the Global page (the body renders the Global surface).
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(GLOBAL_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(GLOBAL_TIMELINE_LIST_TAG).assertExists()
        }
    }

    @Test
    fun nearbyEmptyState_seeGlobalCta_switchesToGlobalTab() {
        installKoin(nearbyOutcome = NearbyTimelineOutcome.Loaded(emptyList(), null, null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { HomeScreen(onOpenComposer = {}) } } }
            // Nearby (default) empty state shows the "lihat Global" CTA…
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(SEE_GLOBAL).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(SEE_GLOBAL).performClick()
            // …which animates the pager to the Global page (the body renders the Global surface).
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(GLOBAL_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(GLOBAL_TIMELINE_LIST_TAG).assertExists()
        }
    }

    @Test
    fun fab_isIconOnly_presentOnEachTab_andPushesComposerOntoRootStack() {
        installKoin()
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(HomeRoute, onBackStack = { backStack = it }) } }
            waitForIdle()
            // Icon-only FAB present on the default (Nearby) tab — asserted via its contentDescription
            // (no visible text label)…
            onNodeWithContentDescription(FAB_POST).assertExists()
            // …and still present after switching to the Global tab (one shared affordance).
            onNodeWithText(TAB_GLOBAL).performClick()
            waitForIdle()
            onNodeWithContentDescription(FAB_POST).assertExists()
            // Activating it appends PostCreationRoute to the ROOT back stack (above HomeRoute).
            onNodeWithContentDescription(FAB_POST).performClick()
            waitForIdle()
            assertTrue(
                backStack.last() == PostCreationRoute,
                "the FAB appends PostCreationRoute to the root back stack (was: ${backStack.toList()})",
            )
            onNodeWithTag(POST_CONTENT_FIELD_TAG).assertExists()
        }
    }

    // No re-fetch on tab TAP: each feed page composes directly under the tab host (NOT a per-tab
    // NavDisplay — design D1/D2), so each feed's viewModel { } binds to the host's persistent
    // ViewModelStore and survives the pager swapping the page away and back. The fakes' load counts stay 1.
    @Test
    fun switchingTabsAndReturning_doesNotReFetchAnyFeed() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { HomeScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, nearbyFake.loadInvocationCount, "Nearby loads once on first show")

            // Nearby → Following (live feed): the Following VM loads once.
            onNodeWithText(TAB_FOLLOWING).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(FOLLOWING_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, followingFake.loadInvocationCount, "Following loads once on first show")

            onNodeWithText(TAB_GLOBAL).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(GLOBAL_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, globalFake.loadInvocationCount, "Global loads once on first show")

            // Return to each tab in turn — none re-fetches (the HomeRoute-scoped VMs are retained).
            onNodeWithText(TAB_NEARBY, substring = true).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, nearbyFake.loadInvocationCount, "returning to Nearby must not re-fetch (VM retained)")

            onNodeWithText(TAB_FOLLOWING).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(FOLLOWING_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, followingFake.loadInvocationCount, "returning to Following must not re-fetch (VM retained)")

            onNodeWithText(TAB_GLOBAL).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(GLOBAL_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, globalFake.loadInvocationCount, "returning to Global must not re-fetch (VM retained)")
        }
    }

    // mobile-home-tab-host § "Swiping between feeds does not re-fetch" — swiping the pager (the gesture
    // surface) Nearby↔Global and back does NOT re-fetch either feed (the HomeRoute-scoped VMs survive).
    @Test
    fun swipingBetweenFeeds_doesNotReFetch() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { HomeScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, nearbyFake.loadInvocationCount)
            // Nearby → Following (live feed) → Global (two swipe-lefts): Following + Global load once each.
            onNodeWithTag(HOME_FEED_PAGER_TAG).performTouchInput { swipeLeft() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(FOLLOWING_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, followingFake.loadInvocationCount, "Following loads once on first show")
            onNodeWithTag(HOME_FEED_PAGER_TAG).performTouchInput { swipeLeft() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(GLOBAL_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, globalFake.loadInvocationCount, "Global loads once on first show")
            // Global → Following → Nearby (two swipe-rights): nothing is re-fetched.
            onNodeWithTag(HOME_FEED_PAGER_TAG).performTouchInput { swipeRight() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(FOLLOWING_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(HOME_FEED_PAGER_TAG).performTouchInput { swipeRight() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, nearbyFake.loadInvocationCount, "swiping back to Nearby must not re-fetch (VM retained)")
            assertEquals(1, followingFake.loadInvocationCount, "the Following VM survived the swipe too (no re-fetch)")
            assertEquals(1, globalFake.loadInvocationCount, "the Global VM survived the swipe too (no re-fetch)")
        }
    }

    // mobile-global-timeline § "Global feed load state is scoped to the HomeRoute NavEntry and survives
    // tab switch and the composer round-trip" — under the REAL TestNavHost(HomeRoute), switching to Global
    // then round-tripping through the composer (PostCreationRoute pushed ABOVE HomeRoute) must NOT re-fetch.
    @Test
    fun globalFeedVm_survivesComposerRoundTrip_underHomeRouteScope() {
        installKoin()
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(HomeRoute, onBackStack = { backStack = it }) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(TAB_GLOBAL).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(GLOBAL_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, globalFake.loadInvocationCount, "Global loads once on first show")

            onNodeWithContentDescription(FAB_POST).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_CONTENT_FIELD_TAG).fetchSemanticsNodes().isNotEmpty() }

            // Pop back to Home — still on the Global tab (selectedTab is rememberSaveable) and the
            // HomeRoute-scoped Global VM survived.
            runOnIdle { backStack.removeLastOrNull() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(GLOBAL_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(
                1,
                globalFake.loadInvocationCount,
                "returning from the composer must not re-fetch the Global feed (the HomeRoute-scoped VM is retained)",
            )
        }
    }

    // feed-refresh-on-post (#173, mobile-post-creation § "An off-screen Global feed refreshes when next shown,
    // Following never does"): a feed reload key change while Nearby is on screen re-fetches Nearby at once,
    // Global when its page is next shown, and NEVER Following (own posts never appear there).
    @Test
    fun feedReloadKeyChange_reFetchesNearbyNow_GlobalWhenShown_neverFollowing() {
        installKoin()
        runComposeUiTest {
            var feedReloadKey by mutableIntStateOf(0)
            setContent { KoinContext { NearYouTheme { HomeScreen(onOpenComposer = {}, feedReloadKey = feedReloadKey) } } }
            // Load all three feeds once (Nearby → Following → Global), then swipe back to Nearby.
            waitUntil(timeoutMillis = 5_000) { nearbyFake.loadInvocationCount == 1 }
            onNodeWithTag(HOME_FEED_PAGER_TAG).performTouchInput { swipeLeft() }
            waitUntil(timeoutMillis = 5_000) { followingFake.loadInvocationCount == 1 }
            onNodeWithTag(HOME_FEED_PAGER_TAG).performTouchInput { swipeLeft() }
            waitUntil(timeoutMillis = 5_000) { globalFake.loadInvocationCount == 1 }
            onNodeWithTag(HOME_FEED_PAGER_TAG).performTouchInput { swipeRight() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(FOLLOWING_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(HOME_FEED_PAGER_TAG).performTouchInput { swipeRight() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, nearbyFake.loadInvocationCount, "no re-fetch before the key changes")

            runOnIdle { feedReloadKey = 1 } // a successful post
            // waitForIdle (not just waitUntil) drives the recomposition that the external state write scheduled.
            waitForIdle()
            assertEquals(2, nearbyFake.loadInvocationCount, "the on-screen Nearby feed re-fetches once on the key change")
            assertEquals(1, globalFake.loadInvocationCount, "the off-screen Global feed is NOT read eagerly")

            onNodeWithTag(HOME_FEED_PAGER_TAG).performTouchInput { swipeLeft() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(FOLLOWING_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(HOME_FEED_PAGER_TAG).performTouchInput { swipeLeft() }
            waitUntil(timeoutMillis = 5_000) { globalFake.loadInvocationCount == 2 }
            waitForIdle()
            assertEquals(2, nearbyFake.loadInvocationCount, "Nearby re-fetched exactly once")
            assertEquals(1, followingFake.loadInvocationCount, "Following is never refreshed by a post")
            assertEquals(2, globalFake.loadInvocationCount, "Global re-fetched once when its page was shown")
        }
    }

    // #173: a Global feed shown for the FIRST time after posts were made loads exactly once — its fresh VM records
    // the current (non-zero) key instead of treating it as a change (no double read).
    @Test
    fun aGlobalFeedFirstShownAfterAPost_loadsExactlyOnce() {
        installKoin()
        runComposeUiTest {
            var feedReloadKey by mutableIntStateOf(0)
            setContent { KoinContext { NearYouTheme { HomeScreen(onOpenComposer = {}, feedReloadKey = feedReloadKey) } } }
            waitUntil(timeoutMillis = 5_000) { nearbyFake.loadInvocationCount == 1 }
            runOnIdle { feedReloadKey = 2 } // two posts before Global was ever shown
            waitForIdle()

            onNodeWithText(TAB_GLOBAL).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(GLOBAL_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            waitForIdle()
            assertEquals(1, globalFake.loadInvocationCount, "the first-shown Global feed reads once, not twice")
        }
    }

    // #173 under the REAL appEntryProvider: posting while the Global tab is on screen re-fetches Global on return.
    @Test
    fun successfulPostFromTheGlobalTab_reFetchesGlobalOnReturn() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(HomeRoute) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(TAB_GLOBAL).performClick()
            waitUntil(timeoutMillis = 5_000) { globalFake.loadInvocationCount == 1 }

            onNodeWithContentDescription(FAB_POST).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_CONTENT_FIELD_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_CONTENT_FIELD_TAG).performTextInput("halo")
            onNodeWithText(FAB_POST).performClick() // the composer CTA (same "Posting" copy) → Success

            waitUntil(timeoutMillis = 5_000) { globalFake.loadInvocationCount == 2 }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(GLOBAL_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            waitForIdle()
            assertEquals(2, globalFake.loadInvocationCount, "a successful post re-fetches the on-screen Global feed once")
            // The Global tab-tap animation may or may not compose the Following page in passing (0 or 1 loads),
            // but a post must never add a Following re-fetch on top of that.
            assertTrue(followingFake.loadInvocationCount <= 1, "Following is never refreshed by a post")
        }
    }

    // mobile-post-creation § "A post that arrives after the composer closed refreshes the feeds".
    @Test
    fun aPostThatArrivesAfterTheComposerClosed_reFetchesTheFeedOnce() = aLatePostReFetchesTheFeedOnce(whileClosing = false)

    // § "A post that arrives while the composer slides away refreshes the feeds": its screen reads no state any more, and
    // its ViewModel is not cleared yet.
    @Test
    fun aPostThatArrivesWhileTheComposerCloses_reFetchesTheFeedOnce() = aLatePostReFetchesTheFeedOnce(whileClosing = true)

    private fun aLatePostReFetchesTheFeedOnce(whileClosing: Boolean) {
        val gate = CompletableDeferred<Unit>()
        installKoin(createPostFlow = FakeCreatePostFlow(gate = gate))
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(HomeRoute) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithContentDescription(FAB_POST).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_CONTENT_FIELD_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_CONTENT_FIELD_TAG).performTextInput("halo")
            onNodeWithText(FAB_POST).performClick()
            waitForIdle()
            val closeButtonX = { onNodeWithTag(POST_CREATE_CLOSE_TAG).getUnclippedBoundsInRoot().left }
            val atRest = closeButtonX()
            if (whileClosing) mainClock.autoAdvance = false
            onNodeWithTag(POST_CREATE_CLOSE_TAG).performClick()
            if (whileClosing) {
                for (frame in 1..10) {
                    if (closeButtonX() > atRest) break
                    mainClock.advanceTimeByFrame()
                    waitForIdle()
                }
                assertTrue(closeButtonX() > atRest, "the composer is sliding away")
            } else {
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_CONTENT_FIELD_TAG).fetchSemanticsNodes().isEmpty() }
            }
            waitForIdle()
            assertEquals(1, nearbyFake.loadInvocationCount, "nothing has arrived yet")

            gate.complete(Unit)
            waitForIdle()
            if (whileClosing) {
                onNodeWithTag(POST_CONTENT_FIELD_TAG).assertExists("the answer came before the composer was gone")
                mainClock.autoAdvance = true
            }
            waitUntil(timeoutMillis = 5_000) { nearbyFake.loadInvocationCount == 2 }
            waitForIdle()
            assertEquals(2, nearbyFake.loadInvocationCount)
        }
    }

    // mobile-home-tab-host § "The tab host hoists onOpenPost, wired at the call site to a root-stack
    // PostDetailRoute push" — tapping a Nearby card under the REAL appEntryProvider appends a
    // PostDetailRoute (distanceM non-null, NO coordinates) ABOVE HomeRoute.
    @Test
    fun tappingNearbyCard_pushesPostDetailRouteOntoRootStack() {
        installKoin()
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(HomeRoute, onBackStack = { backStack = it }) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_POST_CARD_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(NEARBY_POST_CARD_TAG).performClick()
            waitForIdle()
            val top = backStack.last()
            assertTrue(top is PostDetailRoute, "tapping a Nearby card pushes PostDetailRoute (was: ${backStack.toList()})")
            assertEquals("NEARBY_POST", top.content)
            assertEquals(true, top.authorIsPremium, "the badge rides the route")
            assertEquals(12, top.likeCount, "the card's like count rides the route")
            assertTrue(top.distanceM != null, "a Nearby-origin route carries the card's distance")
            // mobile-timeline-card-redesign — the route carries the author DISPLAY identity (and,
            // structurally, no lat/lng/UUID: PostDetailRoute declares no such properties).
            assertEquals("raka.jkt", top.authorUsername)
            assertEquals("Raka Pratama", top.authorDisplayName)
            // mobile-inline-post-actions — the whole-card open keeps the autofocus flag at its default.
            assertEquals(false, top.focusReplyComposer, "a whole-card open pushes focusReplyComposer = false")
        }
    }

    // mobile-paywall-screen (#235) — the like-cap upsell dialog's "Aktifkan Premium" CTA, threaded
    // dialog → timeline screen → HomeScreen → AppShellScreen → appEntryProvider, pushes
    // PaywallRoute(entry = LIKE_CAP) onto the root stack (the host-push half of the MODIFIED cap-dialog
    // scenario; the screen-level callback firing is covered by NearbyTimelineScreenTest).
    @Test
    fun capDialogPremiumCta_pushesPaywallRouteLikeCapOntoRootStack() {
        installKoin(likeOutcome = LikeOutcome.RateLimited(retryAfterSeconds = 1_140))
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(HomeRoute, onBackStack = { backStack = it }) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_CARD_LIKE_ACTION_TAG).fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithTag(POST_CARD_LIKE_ACTION_TAG).onFirst().performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(DAILY_CAP_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(DAILY_CAP_DIALOG_PREMIUM_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.last() is PaywallRoute }
            val top = backStack.last()
            assertTrue(top is PaywallRoute, "the cap-dialog CTA pushes PaywallRoute (was: ${backStack.toList()})")
            assertEquals(PaywallEntry.LIKE_CAP, top.entry, "the cap-dialog entry-context is LIKE_CAP")
        }
    }

    // cap-upsell-parity — the radius upsell on the SAME Nearby surface names its own entry: under the REAL
    // appEntryProvider its CTA pushes PaywallRoute(RADIUS_GATE), NOT the like cap's LIKE_CAP.
    @Test
    fun radiusUpsellPremiumCta_pushesPaywallRouteRadiusGateOntoRootStack() {
        installKoin() // FakeProfileFlow's default self profile is Free → the radius gate fires.
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(HomeRoute, onBackStack = { backStack = it }) } }
            openRadiusSheet()
            onNodeWithTag(NEARBY_RADIUS_SLIDER_TAG).performSemanticsAction(SemanticsActions.SetProgress) { it(2f) }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(RADIUS_UPSELL_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(RADIUS_UPSELL_DIALOG_PREMIUM_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.last() is PaywallRoute }
            assertEquals(PaywallRoute(PaywallEntry.RADIUS_GATE), backStack.last())
            runOnUiThread { backStack.removeLastOrNull() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            waitForIdle()
            onNodeWithTag(NEARBY_RADIUS_SLIDER_TAG).assertDoesNotExist()
        }
    }

    // #516 — the read cap names its own entry: under the REAL appEntryProvider the hard read-cap state's CTA
    // (the start Nearby tab) pushes PaywallRoute(TIMELINE_CAP), with no host wiring beyond the Home path's
    // existing (PaywallEntry) -> Unit callback.
    @Test
    fun hardReadCapPremiumCta_pushesPaywallRouteTimelineCapOntoRootStack() {
        installKoin(nearbyOutcome = NearbyTimelineOutcome.Loaded(emptyList(), null, UpsellDto(hard = true)))
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(HomeRoute, onBackStack = { backStack = it }) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(HARD_LIMIT_PREMIUM_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(HARD_LIMIT_PREMIUM_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.last() is PaywallRoute }
            assertEquals(PaywallRoute(PaywallEntry.TIMELINE_CAP), backStack.last())
        }
    }

    // mobile-post-card-send-message — a Global card's "kirim pesan" under the REAL appEntryProvider resolves the
    // author's conversation and pushes ChatThreadRoute with the post pending (identity + embed from the projection).
    @Test
    fun globalCardSendAction_pushesTheAuthorsChatThreadWithThePostPending() {
        val chat = FakeChatFlow(createOutcome = CreateConversationOutcome.Ready("44444444-4444-4444-4444-444444444444"))
        installKoin(chatFlow = chat)
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(HomeRoute, onBackStack = { backStack = it }) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(TAB_GLOBAL).performClick()
            val globalSend = hasTestTag(POST_CARD_SEND_ACTION_TAG) and hasAnyAncestor(hasTestTag(GLOBAL_TIMELINE_LIST_TAG))
            waitUntil(timeoutMillis = 5_000) { onAllNodes(globalSend).fetchSemanticsNodes().isNotEmpty() }
            onNode(globalSend).performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.last() is ChatThreadRoute }
            val top = backStack.last() as ChatThreadRoute
            assertEquals(listOf("11111111-1111-1111-1111-111111111111"), chat.createdRecipientIds, "the post author")
            assertEquals("44444444-4444-4444-4444-444444444444", top.conversationId)
            assertEquals("dewi.kuliner", top.partnerUsername)
            assertEquals("Dewi Lestari", top.partnerDisplayName)
            assertEquals(true, top.partnerIsPremium, "the badge rides into the thread header")
            assertEquals("p1", top.pendingEmbed?.postId)
            assertEquals("GLOBAL_POST", top.pendingEmbed?.snapshot?.content)
            assertEquals(listOf(HomeRoute, top), backStack.toList(), "exactly one thread pushed above Home")
        }
    }

    // mobile-post-card-send-message — a non-Ready outcome shows its own copy on the feed's snackbar and pushes nothing.
    @Test
    fun globalCardSendAction_nonReadyOutcomes_showTheirCopy_andStayOnHome() {
        val cases =
            listOf(
                CreateConversationOutcome.Blocked to "Tidak dapat mengirim pesan ke user ini",
                CreateConversationOutcome.RecipientNotFound to "Pengguna tidak tersedia.",
                CreateConversationOutcome.NetworkError to "Gagal. Coba lagi.",
            )
        for ((outcome, copy) in cases) {
            installKoin(chatFlow = FakeChatFlow(createOutcome = outcome))
            lateinit var backStack: NavBackStack<NavKey>
            runComposeUiTest {
                setContent { KoinContext { TestNavHost(HomeRoute, onBackStack = { backStack = it }) } }
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
                onNodeWithText(TAB_GLOBAL).performClick()
                val globalSend = hasTestTag(POST_CARD_SEND_ACTION_TAG) and hasAnyAncestor(hasTestTag(GLOBAL_TIMELINE_LIST_TAG))
                waitUntil(timeoutMillis = 5_000) { onAllNodes(globalSend).fetchSemanticsNodes().isNotEmpty() }
                onNode(globalSend).performClick()
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(copy).fetchSemanticsNodes().isNotEmpty() }
                assertEquals(listOf<NavKey>(HomeRoute), backStack.toList(), "$outcome pushes no thread")
            }
        }
    }

    /** Shows the longest card message on [tab]'s feed at [fontScale] and hands its bounds to [check]. */
    private fun onAFeedMessage(
        tab: String,
        listTag: String,
        fontScale: Float,
        check: ComposeUiTest.(DpRect) -> Unit,
    ) {
        val copy = "Tidak dapat mengirim pesan ke user ini"
        installKoin(chatFlow = FakeChatFlow(createOutcome = CreateConversationOutcome.Blocked))
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    KoinContext { TestNavHost(HomeRoute) }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            // Sekitar is open already; a tap on it would open the radius sheet.
            if (tab != TAB_NEARBY) onNodeWithText(tab).performClick()
            val send = hasTestTag(POST_CARD_SEND_ACTION_TAG) and hasAnyAncestor(hasTestTag(listTag))
            waitUntil(timeoutMillis = 5_000) { onAllNodes(send).fetchSemanticsNodes().isNotEmpty() }
            onNode(send).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(copy).fetchSemanticsNodes().isNotEmpty() }
            waitForIdle()
            check(onNodeWithText(copy).getUnclippedBoundsInRoot())
        }
    }

    // mobile-home-tab-host § "A feed's snackbar stands above the composer button".
    @Test
    fun aFeedMessage_standsAboveTheComposerButton_onEachFeed_atEachFontSize() {
        val feeds =
            listOf(
                TAB_NEARBY to NEARBY_TIMELINE_LIST_TAG,
                TAB_FOLLOWING to FOLLOWING_TIMELINE_LIST_TAG,
                TAB_GLOBAL to GLOBAL_TIMELINE_LIST_TAG,
            )
        for ((tab, listTag) in feeds) {
            for (fontScale in listOf(1f, 1.3f, 2f)) {
                onAFeedMessage(tab, listTag, fontScale) { message ->
                    val button = onNodeWithContentDescription(FAB_POST).getUnclippedBoundsInRoot()
                    // The text ends at least 12 dp above the bottom edge of its own box, which must be above the button too.
                    assertTrue(button.top - message.bottom >= 12.dp, "$tab at $fontScale: ${message.bottom} is not above ${button.top}")
                    assertTrue(button.top - message.bottom < 48.dp, "$tab at $fontScale: the message floats too high")
                }
            }
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h1280dp-port-mdpi")
    fun aFeedMessage_onATablet_staysAtTheBottom() =
        onAFeedMessage(TAB_GLOBAL, GLOBAL_TIMELINE_LIST_TAG, fontScale = 1f) { message ->
            assertTrue(message.bottom > 1280.dp - 48.dp, "nothing stands below it: ${message.bottom}")
        }

    // mobile-global-timeline card delta — a Global card tap pushes PostDetailRoute with distanceM = null
    // (Global has no spatial filter), proving the host maps each tab's projection correctly.
    @Test
    fun tappingGlobalCard_pushesPostDetailRouteWithNullDistance() {
        installKoin()
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(HomeRoute, onBackStack = { backStack = it }) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(TAB_GLOBAL).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(GLOBAL_POST_CARD_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(GLOBAL_POST_CARD_TAG).performClick()
            waitForIdle()
            val top = backStack.last()
            assertTrue(top is PostDetailRoute, "tapping a Global card pushes PostDetailRoute (was: ${backStack.toList()})")
            assertEquals("GLOBAL_POST", top.content)
            assertEquals(null, top.distanceM, "a Global-origin route carries no distance")
            // mobile-timeline-card-redesign — identity rides the route from the Global projection too.
            assertEquals("dewi.kuliner", top.authorUsername)
            assertEquals("Dewi Lestari", top.authorDisplayName)
            assertEquals(true, top.authorIsPremium, "the badge rides the route too")
            assertEquals(12, top.likeCount, "and so does the like count")
            assertEquals(false, top.focusReplyComposer, "a whole-card open pushes focusReplyComposer = false")
        }
    }

    // mobile-home-tab-host § "The tab host hoists onOpenPost, wired at the call site to a root-stack
    // PostDetailRoute push" (reply-shortcut scenario, mobile-inline-post-actions) — tapping a Nearby
    // card's REPLY affordance under the REAL appEntryProvider pushes the SAME detail route with
    // focusReplyComposer = true, so the entry autofocuses the reply composer.
    @Test
    fun tappingNearbyReplyAffordance_pushesPostDetailRouteWithFocusReplyComposer() {
        installKoin()
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(HomeRoute, onBackStack = { backStack = it }) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_CARD_REPLY_ACTION_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_CARD_REPLY_ACTION_TAG).performClick()
            waitForIdle()
            val top = backStack.last()
            assertTrue(top is PostDetailRoute, "the reply shortcut pushes PostDetailRoute (was: ${backStack.toList()})")
            assertEquals("NEARBY_POST", top.content)
            assertEquals(true, top.focusReplyComposer, "the reply shortcut pushes focusReplyComposer = true")
            assertEquals("raka.jkt", top.authorUsername)
        }
    }

    // The Global feed's reply affordance pushes the same flagged route (distanceM = null on this surface).
    @Test
    fun tappingGlobalReplyAffordance_pushesTheFlaggedRouteWithNullDistance() {
        installKoin()
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(HomeRoute, onBackStack = { backStack = it }) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(TAB_GLOBAL).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_CARD_REPLY_ACTION_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_CARD_REPLY_ACTION_TAG).performClick()
            waitForIdle()
            val top = backStack.last()
            assertTrue(top is PostDetailRoute, "the Global reply shortcut pushes PostDetailRoute (was: ${backStack.toList()})")
            assertEquals("GLOBAL_POST", top.content)
            assertEquals(true, top.focusReplyComposer)
            assertEquals(null, top.distanceM, "a Global-origin route carries no distance")
        }
    }
}
