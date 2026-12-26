package id.nearyou.app.screens.routing

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.WindowInsets
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import id.nearyou.app.chat.ChatFlow
import id.nearyou.app.chat.FakeChatFlow
import id.nearyou.app.chat.FakeConversationsFlow
import id.nearyou.app.data.profile.SelfProfileCache
import id.nearyou.app.followlist.FakeFollowListFlow
import id.nearyou.app.followlist.FollowListFlow
import id.nearyou.app.image.FakeImagePicker
import id.nearyou.app.image.FakeImageUploadRepository
import id.nearyou.app.image.ImagePicker
import id.nearyou.app.image.ImageUploader
import id.nearyou.app.notifications.FakeNotificationsFlow
import id.nearyou.app.notifications.NotificationArrivalSignal
import id.nearyou.app.notifications.NotificationsOutcome
import id.nearyou.app.post.CreatePostFlow
import id.nearyou.app.post.FakeCreatePostFlow
import id.nearyou.app.post.FakePostDetailFlow
import id.nearyou.app.post.FakePostEditFlow
import id.nearyou.app.post.PostDetailFlow
import id.nearyou.app.post.PostEditFlow
import id.nearyou.app.screens.isAtTop
import id.nearyou.app.screens.notifications.NOTIFICATIONS_LIST_TAG
import id.nearyou.app.screens.placeOf
import id.nearyou.app.screens.post.EDIT_POST_FIELD_TAG
import id.nearyou.app.screens.post.POST_CONTENT_FIELD_TAG
import id.nearyou.app.screens.post.POST_DETAIL_REPLY_FIELD_TAG
import id.nearyou.app.screens.scrollInto
import id.nearyou.app.screens.shell.SHELL_NAV_CHAT_TAG
import id.nearyou.app.screens.shell.SHELL_NAV_HOME_TAG
import id.nearyou.app.screens.shell.SHELL_NAV_NOTIFICATIONS_TAG
import id.nearyou.app.screens.shell.SHELL_NAV_PROFILE_TAG
import id.nearyou.app.screens.shell.SHELL_NAV_SEARCH_TAG
import id.nearyou.app.screens.shell.SHELL_TOP_APP_BAR_TAG
import id.nearyou.app.screens.shell.SIDE_BAR_BUTTON_TAG
import id.nearyou.app.screens.shell.SIDE_BAR_TAG
import id.nearyou.app.screens.shell.ShellTestFakes
import id.nearyou.app.screens.timeline.FOLLOWING_TIMELINE_LIST_TAG
import id.nearyou.app.screens.timeline.NEARBY_TIMELINE_LIST_TAG
import id.nearyou.app.timeline.FakeFollowingTimelineFlow
import id.nearyou.app.timeline.FakeNearbyTimelineFlow
import id.nearyou.app.timeline.NearbyTimelineOutcome
import id.nearyou.app.timeline.fakeNearbyPost
import id.nearyou.app.ui.components.PAGE_COLUMN_TAG
import id.nearyou.resources.theme.NearYouColorScheme
import org.junit.runner.RunWith
import org.koin.compose.KoinContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.koin.mp.KoinPlatformTools
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val LYING = "w1280dp-h800dp-land-mdpi"
private const val UPRIGHT = "w800dp-h1280dp-port-mdpi"

/**
 * The tablet layout: `mobile-app-scaffold` § "A tablet window shows pages in one column" and `mobile-home-tab-host` § "A
 * side bar replaces the bottom bar on a tablet". One dp is one px here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = LYING)
@OptIn(ExperimentalTestApi::class)
class AppNavHostTest {
    private val fakes =
        ShellTestFakes(
            nearby =
                FakeNearbyTimelineFlow(
                    NearbyTimelineOutcome.Loaded((1..30).map { fakeNearbyPost(id = "n$it", content = "NEARBY_$it") }, null, null),
                ),
            following = FakeFollowingTimelineFlow(),
            notifications = FakeNotificationsFlow(outcome = NotificationsOutcome.Loaded(emptyList(), null), unreadCountValue = 0L),
            conversations = FakeConversationsFlow(),
        )
    private val pushes = NotificationArrivalSignal()
    private lateinit var backStack: NavBackStack<NavKey>

    private val post =
        PostDetailRoute(
            postId = "p1",
            content = "POST_DETAIL",
            cityName = "Bandung",
            distanceM = null,
            createdAtIso = "2026-06-01T10:00:00Z",
            likedByViewer = false,
            replyCount = 0,
        )
    private val draft = EditPostRoute("p1", "isi lama")

    @BeforeTest
    fun setUp() {
        startKoin {
            modules(
                fakes.module,
                module {
                    single { pushes }
                    single { SelfProfileCache() }
                    single<PostDetailFlow> { FakePostDetailFlow() }
                    single<PostEditFlow> { FakePostEditFlow() }
                    single<FollowListFlow> { FakeFollowListFlow() }
                    single<ChatFlow> { FakeChatFlow() }
                    single<CreatePostFlow> { FakeCreatePostFlow() }
                    single<ImagePicker> { FakeImagePicker() }
                    single<ImageUploader> { FakeImageUploadRepository() }
                },
            )
        }
    }

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    private fun onHost(
        vararg start: NavKey = arrayOf(HomeRoute),
        block: ComposeUiTest.() -> Unit,
    ) = runComposeUiTest {
        setContent { KoinContext { TestNavHost(*start, onBackStack = { backStack = it }) } }
        waitForIdle()
        block()
    }

    private fun ComposeUiTest.change(action: () -> Unit) {
        runOnUiThread {
            action()
            Snapshot.sendApplyNotifications()
        }
        if (mainClock.autoAdvance) waitForIdle()
    }

    private fun ComposeUiTest.tap(tag: String) {
        onNodeWithTag(tag).performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.awaitTag(tag: String) = waitUntil(timeoutMillis = 5_000) { count(tag) > 0 }

    private fun ComposeUiTest.count(tag: String) = onAllNodesWithTag(tag).fetchSemanticsNodes().size

    /** Start and width of every page that is on the screen. */
    private fun ComposeUiTest.columns(): List<Pair<Float, Int>> =
        onAllNodesWithTag(PAGE_COLUMN_TAG).fetchSemanticsNodes().map { it.positionInRoot.x to it.size.width }

    private fun ComposeUiTest.badge(tag: String): String? =
        onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    // --- the column

    @Test
    fun aTablet_showsEveryPageInTheMiddleColumn() =
        onHost {
            assertEquals(listOf(380f to 600), columns())
            change { backStack.add(post) }
            assertEquals(listOf(380f to 600), columns())
        }

    /** The window as pixels. `captureToImage` waits for a frame that Robolectric never draws. */
    private fun ComposeUiTest.picture(): Bitmap {
        val view = (onRoot().fetchSemanticsNode().root as ViewRootForTest).view
        val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        runOnIdle { view.draw(Canvas(picture)) }
        return picture
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theButton_isWhiteOnTheBrandColor() =
        onHost {
            val button = onNodeWithTag(SIDE_BAR_BUTTON_TAG).fetchSemanticsNode().boundsInRoot
            val row = picture().run { (button.left.toInt()..button.right.toInt()).map { getPixel(it, button.center.y.toInt()) } }
            assertTrue(NearYouColorScheme.light.primary.toArgb() in row && NearYouColorScheme.light.onPrimary.toArgb() in row)
        }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theColumn_hasALineOnBothSides_onlyBesideASideBar() =
        onHost {
            // A line lies directly outside the column. Both places are compared with the surface next to them.
            val lineAt = { x: Int -> picture().run { getPixel(x, 700) != getPixel(x + if (x < 640) -9 else 9, 700) } }
            assertEquals(listOf(true, true), listOf(379, 980).map(lineAt))
            change { backStack.replaceAll(FaqRoute) }
            assertEquals(listOf(false, false), listOf(339, 940).map(lineAt))
        }

    @Test
    @Config(qualifiers = UPRIGHT)
    fun anUprightTablet_usesTheSameColumn() = onHost { assertEquals(listOf(140f to 600), columns()) }

    // FaqRoute stands in for the sign-in screen, as in AppShellScreenTest: a stack without HomeRoute.
    @Test
    fun withoutASession_theColumnIsInTheMiddleOfTheWindow_withoutASideBar() =
        onHost(FaqRoute) {
            assertEquals(listOf(340f to 600), columns())
            onNodeWithTag(SIDE_BAR_TAG).assertDoesNotExist()
        }

    @Test
    @Config(qualifiers = "w411dp-h914dp-port-mdpi")
    fun aPhone_keepsItsLayout() =
        onHost {
            assertEquals(listOf(0f to 411), columns())
            onNodeWithTag(SIDE_BAR_TAG).assertDoesNotExist()
            onNodeWithTag(SHELL_TOP_APP_BAR_TAG).assertExists()
        }

    @Test
    @Config(qualifiers = "w914dp-h411dp-land-mdpi")
    fun aPhoneInLandscape_keepsItsLayout() =
        onHost {
            assertEquals(listOf(0f to 914), columns())
            onNodeWithTag(SIDE_BAR_TAG).assertDoesNotExist()
        }

    @Test
    fun aResizedWindow_keepsThePageAndWhatWasTyped() =
        runComposeUiTest {
            var window by mutableStateOf(DpSize(1280.dp, 800.dp))
            setContent {
                val real = LocalWindowInfo.current
                val resized =
                    remember(real) {
                        object : WindowInfo by real {
                            override val containerSize get() = IntSize(window.width.value.toInt(), window.height.value.toInt())
                        }
                    }
                CompositionLocalProvider(LocalWindowInfo provides resized) {
                    Box(Modifier.size(window)) { KoinContext { TestNavHost(HomeRoute, onBackStack = { backStack = it }) } }
                }
            }
            waitForIdle()
            change { backStack.add(post) }
            onNodeWithTag(POST_DETAIL_REPLY_FIELD_TAG).performTextInput("halo")
            for ((size, sideBars) in listOf(DpSize(400.dp, 800.dp) to 0, DpSize(1280.dp, 800.dp) to 1)) {
                change { window = size }
                assertEquals(sideBars, count(SIDE_BAR_TAG), "$size")
                assertEquals<List<NavKey>>(listOf(HomeRoute, post), backStack.toList())
                onNodeWithTag(POST_DETAIL_REPLY_FIELD_TAG).assertTextContains("halo")
            }
        }

    // --- the side bar

    @Test
    fun theSideBar_takesOverFromTheBarsOfAPhone() =
        onHost {
            val inSideBar = hasAnyAncestor(hasTestTag(SIDE_BAR_TAG))
            onNode(hasContentDescription("NearYouID") and inSideBar).assertExists()
            val items =
                listOf(
                    SHELL_NAV_HOME_TAG to "Beranda",
                    SHELL_NAV_SEARCH_TAG to "Cari",
                    SHELL_NAV_NOTIFICATIONS_TAG to "Notifikasi",
                    SHELL_NAV_CHAT_TAG to "Pesan",
                    SHELL_NAV_PROFILE_TAG to "Profil",
                    SIDE_BAR_BUTTON_TAG to "Posting",
                )
            items.forEach { (tag, name) -> onNode(hasTestTag(tag) and inSideBar).assertContentDescriptionEquals(name) }
            val ys = items.map { (tag) -> onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.y }
            assertEquals(ys.sorted(), ys)
            onNodeWithTag(SHELL_NAV_HOME_TAG).assertIsSelected()
            // No bottom bar and no second button (one node each, all in the side bar), and no logo bar.
            onAllNodesWithContentDescription("Posting").assertCountEquals(1)
            onNodeWithTag(SHELL_TOP_APP_BAR_TAG).assertDoesNotExist()
        }

    @Test
    fun everyItem_isBigEnough_andFits_atTheLargestFont() {
        RuntimeEnvironment.setFontScale(2f)
        onHost {
            val bar = onNodeWithTag(SIDE_BAR_TAG).fetchSemanticsNode().boundsInRoot
            for (tag in listOf(SHELL_NAV_HOME_TAG, SHELL_NAV_PROFILE_TAG, SIDE_BAR_BUTTON_TAG)) {
                val item = onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
                assertTrue(item.width >= 48 && item.height >= 48, "$tag: $item")
                assertTrue(item.left >= bar.left && item.right <= bar.right && item.bottom <= bar.bottom, "$tag: $item in $bar")
            }
        }
    }

    @Test
    fun theSideBar_standsStill_andNoPageMovesSideways_whileAPageOpensAndCloses() =
        onHost {
            mainClock.autoAdvance = false
            val bar = onNodeWithTag(SIDE_BAR_TAG).fetchSemanticsNode().boundsInRoot
            for (step in listOf({ backStack.add(post) }, { backStack.popUnlessLast() })) {
                change { step() }
                var both = 0
                repeat(20) {
                    mainClock.advanceTimeByFrame()
                    assertEquals(bar, onNodeWithTag(SIDE_BAR_TAG).fetchSemanticsNode().boundsInRoot)
                    assertEquals(setOf(380f to 600), columns().toSet())
                    if (columns().size == 2) both++
                }
                assertTrue(both > 3, "both pages were on the screen for $both frames")
                assertEquals(1, columns().size, "done within 20 frames")
            }
            onNodeWithTag(SHELL_NAV_HOME_TAG).assertIsSelected()
        }

    @Test
    fun aSection_closesEveryPageAboveTheShell() =
        onHost {
            change { backStack.addAll(listOf(post, FaqRoute)) }
            tap(SHELL_NAV_NOTIFICATIONS_TAG)
            assertEquals<List<NavKey>>(listOf(HomeRoute), backStack.toList())
            awaitTag(NOTIFICATIONS_LIST_TAG)
            onNodeWithTag(SHELL_NAV_NOTIFICATIONS_TAG).assertIsSelected()
        }

    @Test
    fun theSelectedSection_bringsBackTheFeedAsItWas_andThenScrollsToTheTop() =
        onHost {
            val left = scrollInto(NEARBY_TIMELINE_LIST_TAG, 7)
            change { backStack.add(post) }
            tap(SHELL_NAV_HOME_TAG)
            assertEquals<List<NavKey>>(listOf(HomeRoute), backStack.toList())
            assertEquals(left, placeOf(NEARBY_TIMELINE_LIST_TAG))
            tap(SHELL_NAV_HOME_TAG)
            assertTrue(isAtTop(NEARBY_TIMELINE_LIST_TAG))
        }

    @Test
    fun aDraft_isNotLostToATap() =
        onHost {
            // The paywall, or any page over the draft, does not free the bar either.
            val stacks =
                listOf(
                    listOf(PostCreationRoute, FaqRoute),
                    listOf(EditProfileRoute, FaqRoute),
                    listOf(post, draft),
                    listOf(post, draft, FaqRoute),
                )
            for (stack in stacks) {
                change {
                    backStack.replaceAll(HomeRoute)
                    backStack.addAll(stack)
                }
                for (tag in listOf(SHELL_NAV_NOTIFICATIONS_TAG, SHELL_NAV_HOME_TAG, SIDE_BAR_BUTTON_TAG)) {
                    onNodeWithTag(tag).assertIsNotEnabled()
                    tap(tag)
                }
                assertEquals(listOf<NavKey>(HomeRoute) + stack, backStack.toList())
            }
            change { backStack.popUnlessLast() }
            onNodeWithTag(EDIT_POST_FIELD_TAG).assertExists()
            change { backStack.popUnlessLast() }
            onNodeWithTag(SHELL_NAV_NOTIFICATIONS_TAG).assertIsEnabled()
        }

    @Test
    fun theButton_followsTheSection_andOpensOneCopy() =
        onHost {
            tap(SHELL_NAV_CHAT_TAG)
            onNodeWithTag(SIDE_BAR_BUTTON_TAG).assertContentDescriptionEquals("Pesan baru")
            mainClock.autoAdvance = false
            repeat(2) { onNodeWithTag(SIDE_BAR_BUTTON_TAG).performClick() }
            assertEquals<List<NavKey>>(listOf(HomeRoute, NewMessageRoute), backStack.toList())
            change { backStack.popUnlessLast() }
            mainClock.autoAdvance = true
            tap(SHELL_NAV_PROFILE_TAG)
            onNodeWithTag(SIDE_BAR_BUTTON_TAG).assertContentDescriptionEquals("Posting")
        }

    @Test
    fun theFeedTabs_stayWhileAFeedIsRead() =
        onHost {
            val tab = onNodeWithText("Global").fetchSemanticsNode().positionInRoot
            val list = onNodeWithTag(NEARBY_TIMELINE_LIST_TAG)
            // A finger, not `scrollInto`: only a drag tells the bars that a feed is read.
            list.performTouchInput { swipeUp(endY = top, durationMillis = 500) }
            waitForIdle()
            assertTrue(list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value() > 0f)
            assertEquals(tab, onNodeWithText("Global").fetchSemanticsNode().positionInRoot)
        }

    @Test
    fun aFeed_reachesTheBottomEdge_andItsLastPostEndsAboveTheSystemNavigation() =
        runComposeUiTest {
            val navigationBar = Insets.of(0, 0, 0, 48)
            val navigation = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.navigationBars(), navigationBar).build()
            setContent {
                DeviceConfigurationOverride(DeviceConfigurationOverride.WindowInsets(navigation)) {
                    KoinContext { TestNavHost(HomeRoute) }
                }
            }
            waitForIdle()
            val list = onNodeWithTag(NEARBY_TIMELINE_LIST_TAG)
            assertEquals(800f, list.fetchSemanticsNode().boundsInRoot.bottom)
            list.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100_000f) }
            waitForIdle()
            val lastPost = onNodeWithText("NEARBY_30").fetchSemanticsNode().boundsInRoot
            assertTrue(lastPost.bottom <= 752f, "$lastPost")
            // Only the posts run on behind the system navigation: a message and the other sections end above it.
            onNodeWithText("Mengikuti").performClick()
            waitForIdle()
            assertEquals(752f, onNodeWithTag(FOLLOWING_TIMELINE_LIST_TAG).fetchSemanticsNode().boundsInRoot.bottom)
            onNodeWithTag(SHELL_NAV_NOTIFICATIONS_TAG).performClick()
            waitForIdle()
            assertEquals(752f, onNodeWithTag(NOTIFICATIONS_LIST_TAG).fetchSemanticsNode().boundsInRoot.bottom)
        }

    @Test
    fun badges_followAPush_whileAPageIsOpen() =
        onHost {
            change { backStack.add(post) }
            assertEquals(null, badge(SHELL_NAV_NOTIFICATIONS_TAG))
            fakes.notifications.unreadCountValue = 2
            fakes.conversations.unreadCount = 3
            pushes.onPushReceived()
            waitUntil(timeoutMillis = 5_000) { badge(SHELL_NAV_NOTIFICATIONS_TAG) != null && badge(SHELL_NAV_CHAT_TAG) != null }
            assertEquals("Notifikasi belum dibaca", badge(SHELL_NAV_NOTIFICATIONS_TAG))
            assertEquals("3 percakapan belum dibaca", badge(SHELL_NAV_CHAT_TAG))
        }

    @Test
    fun comingBackToTheApp_readsTheCountsOnce_alsoWithAPageOpen() {
        val owner =
            object : LifecycleOwner {
                val registry = LifecycleRegistry.createUnsafe(this)

                override val lifecycle: Lifecycle get() = registry
            }
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    KoinContext { TestNavHost(HomeRoute, onBackStack = { backStack = it }) }
                }
            }
            runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
            waitForIdle()
            for (open in listOf(false, true)) {
                if (open) change { backStack.add(post) }
                val reads = fakes.notifications.unreadCountInvocationCount
                runOnUiThread {
                    owner.registry.currentState = Lifecycle.State.STARTED
                    owner.registry.currentState = Lifecycle.State.RESUMED
                }
                waitForIdle()
                assertEquals(reads + 1, fakes.notifications.unreadCountInvocationCount, "page open: $open")
            }
        }
    }

    /** A rotation recreates the Android activity: saved state and ViewModels come back, the composition does not. */
    private fun onRotatingHost(block: ComposeUiTest.(rotate: () -> Unit) -> Unit) =
        runComposeUiTest {
            var saved: Map<String, List<Any?>>? = null
            lateinit var registry: SaveableStateRegistry
            var shown by mutableStateOf(true)
            setContent {
                if (shown) {
                    registry = remember { SaveableStateRegistry(restoredValues = saved, canBeSaved = { true }) }
                    CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                        KoinContext { TestNavHost(HomeRoute, onBackStack = { backStack = it }) }
                    }
                }
            }
            waitForIdle()
            block {
                runOnIdle { saved = registry.performSave() }
                runOnIdle { shown = false }
                waitForIdle()
                runOnIdle { shown = true }
                waitForIdle()
            }
        }

    @Test
    fun aRotationWithAPageOpen_keepsTheBadgesAndTheSection() {
        fakes.notifications.unreadCountValue = 2
        onRotatingHost { rotate ->
            tap(SHELL_NAV_PROFILE_TAG)
            change { backStack.add(post) }
            rotate()
            assertEquals<List<NavKey>>(listOf(HomeRoute, post), backStack.toList())
            onNodeWithTag(SHELL_NAV_PROFILE_TAG).assertIsSelected()
            assertEquals("Notifikasi belum dibaca", badge(SHELL_NAV_NOTIFICATIONS_TAG))
        }
    }

    // The side bar opens the composer over any page, so Beranda may learn of the new post much later.
    @Test
    fun aPostWrittenOverAPage_isInTheFeed_alsoAfterARotation() =
        onRotatingHost { rotate ->
            val reads = fakes.nearby.loadInvocationCount
            change { backStack.add(post) }
            tap(SIDE_BAR_BUTTON_TAG)
            onNodeWithTag(POST_CONTENT_FIELD_TAG).performTextInput("halo")
            onNodeWithText("Posting").performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.toList() == listOf(HomeRoute, post) }
            rotate()
            change { backStack.popUnlessLast() }
            waitUntil(timeoutMillis = 5_000) { fakes.nearby.loadInvocationCount == reads + 1 }
        }

    @Test
    fun anotherSessionRestoredToAPage_doesNotShowTheOldBadges() {
        fakes.notifications.unreadCountValue = 2
        onHost {
            waitUntil(timeoutMillis = 5_000) { badge(SHELL_NAV_NOTIFICATIONS_TAG) != null }
            change { backStack.replaceAll(FaqRoute) }
            change { backStack.restoreAfterReauth(post) }
            assertEquals(null, badge(SHELL_NAV_NOTIFICATIONS_TAG))
            change { backStack.popUnlessLast() }
            waitUntil(timeoutMillis = 5_000) { badge(SHELL_NAV_NOTIFICATIONS_TAG) != null }
        }
    }

    @Test
    fun anotherSession_startsOnBeranda() =
        onHost {
            tap(SHELL_NAV_PROFILE_TAG)
            change { backStack.replaceAll(FaqRoute) }
            onNodeWithTag(SIDE_BAR_TAG).assertDoesNotExist()
            change { backStack.replaceAll(HomeRoute) }
            onNodeWithTag(SHELL_NAV_HOME_TAG).assertIsSelected()
            awaitTag(NEARBY_TIMELINE_LIST_TAG)
        }
}
