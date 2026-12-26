package id.nearyou.app.screens.guest

import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentDialog
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.WindowInsets
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.navigation3.runtime.NavKey
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import id.nearyou.app.ads.AdFeedController
import id.nearyou.app.ads.fakeAdFeedController
import id.nearyou.app.appeal.AppealSession
import id.nearyou.app.auth.AuthFlow
import id.nearyou.app.auth.FakeAuthFlow
import id.nearyou.app.chat.ChatFlow
import id.nearyou.app.chat.ConversationsFlow
import id.nearyou.app.chat.FakeChatFlow
import id.nearyou.app.chat.FakeConversationsFlow
import id.nearyou.app.data.guest.FakeGuestFeedFlow
import id.nearyou.app.data.guest.GuestFeedFlow
import id.nearyou.app.data.guest.GuestFeedOutcome
import id.nearyou.app.data.guest.fakeGuestPost
import id.nearyou.app.location.FakeLocationPermissionController
import id.nearyou.app.location.LocationPermissionController
import id.nearyou.app.notifications.FakeNotificationsFlow
import id.nearyou.app.notifications.NotificationsFlow
import id.nearyou.app.push.FcmTokenRegistrar
import id.nearyou.app.push.fakeFcmTokenRegistrar
import id.nearyou.app.screens.FakeSystemBack
import id.nearyou.app.screens.routing.GuestHomeRoute
import id.nearyou.app.screens.routing.PendingReturnDestination
import id.nearyou.app.screens.routing.PendingSignupIdentity
import id.nearyou.app.screens.routing.SignInRoute
import id.nearyou.app.screens.routing.TestNavHost
import id.nearyou.app.screens.shell.SHELL_NAV_CHAT_TAG
import id.nearyou.app.screens.shell.SHELL_NAV_HOME_TAG
import id.nearyou.app.screens.shell.SHELL_NAV_NOTIFICATIONS_TAG
import id.nearyou.app.screens.shell.SHELL_NAV_PROFILE_TAG
import id.nearyou.app.screens.shell.SHELL_NAV_SEARCH_TAG
import id.nearyou.app.screens.shell.SHELL_TOP_APP_BAR_TAG
import id.nearyou.app.screens.shell.SIDE_BAR_TAG
import id.nearyou.app.theme.NearYouTheme
import id.nearyou.app.ui.components.PAGE_COLUMN_TAG
import id.nearyou.app.ui.components.POST_CARD_IDENTITY_TAG
import id.nearyou.app.ui.components.POST_CARD_KEBAB_TAG
import id.nearyou.app.ui.components.POST_CARD_LIKE_ACTION_TAG
import id.nearyou.app.ui.components.POST_CARD_REPLY_ACTION_TAG
import id.nearyou.app.ui.components.POST_CARD_SEND_ACTION_TAG
import kotlinx.coroutines.CompletableDeferred
import org.junit.runner.RunWith
import org.koin.compose.KoinContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.koin.mp.KoinPlatformTools
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Canonical copy (byte-identical to strings.xml).
private const val LOGIN_FOR_MORE = "Login untuk lihat lebih banyak"
private const val LOGIN = "Masuk"
private const val LATER = "Nanti saja"
private const val RETRY = "Coba lagi"
private const val SIGNIN_CTA = "Masuk dengan Google"
private const val EMPTY = "Belum ada postingan baru. Cek lagi nanti ya."
private const val LIMIT_REACHED = "Kamu sudah mencapai batas baca untuk jam ini. Coba lagi sebentar lagi ya."
private const val NETWORK_LIMITED = "Terlalu banyak permintaan dari jaringan ini, coba WiFi lain atau login"
private const val ERROR_NETWORK = "Tidak bisa terhubung. Periksa koneksi internet kamu."
private const val TITLE_CREATE_POST = "Masuk untuk membuat postingan"

/** `mobile-guest-browse`, hosted in the real `appEntryProvider` so a login opens the real sign-in screen. */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h891dp")
@OptIn(ExperimentalTestApi::class)
class GuestHomeScreenTest {
    private val flow = FakeGuestFeedFlow(GuestFeedOutcome.Loaded((1..10).map { fakeGuestPost("p$it", "Postingan nomor $it") }))

    /** Every account-only collaborator the composition asked for; asking is already the defect. */
    private val resolved = mutableListOf<String>()
    private var liveBackStack: List<NavKey> = emptyList()
    private val backStack get() = liveBackStack.toList()

    private fun installKoin() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        startKoin {
            modules(
                module {
                    single<GuestFeedFlow> { flow }
                    single<AuthFlow> { FakeAuthFlow(authenticated = false) }
                    single { PendingSignupIdentity() }
                    single { PendingReturnDestination() }
                    single { AppealSession() }
                    single<FcmTokenRegistrar> { fakeFcmTokenRegistrar().also { resolved += "push" } }
                    single<NotificationsFlow> { FakeNotificationsFlow().also { resolved += "notifications" } }
                    single<AdFeedController> { fakeAdFeedController(enabled = true).also { resolved += "ads" } }
                    single<ChatFlow> { FakeChatFlow().also { resolved += "chat" } }
                    // The signed-in shell reads the Pesan count through this; a guest never resolves it.
                    single<ConversationsFlow> { FakeConversationsFlow().also { resolved += "conversations" } }
                    single<LocationPermissionController> {
                        FakeLocationPermissionController().also { resolved += "location permission" }
                    }
                },
            )
        }
    }

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    private fun onGuestHome(
        fontScale: Float = 1f,
        block: ComposeUiTest.() -> Unit,
    ) {
        installKoin()
        runComposeUiTest {
            setContent {
                DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(fontScale)) {
                    KoinContext { TestNavHost(GuestHomeRoute, onBackStack = { liveBackStack = it }) }
                }
            }
            waitForIdle()
            block()
        }
    }

    // content-author-premium-badge
    @Test
    fun premiumAuthorsCard_hasTheBadge() {
        flow.outcome =
            GuestFeedOutcome.Loaded(listOf(fakeGuestPost("p1", "PREMIUM_POST", authorIsPremium = true), fakeGuestPost("p2", "FREE_POST")))
        onGuestHome {
            onNodeWithText("FREE_POST").assertExists()
            onAllNodesWithContentDescription("Akun Premium", useUnmergedTree = true).assertCountEquals(1)
            onNode(
                hasTestTag(GUEST_POST_CARD_TAG) and hasAnyDescendant(hasText("PREMIUM_POST")) and
                    hasAnyDescendant(hasContentDescription("Akun Premium")),
                useUnmergedTree = true,
            ).assertExists()
        }
    }

    private fun ComposeUiTest.assertGlobalAndBerandaSelected() {
        onNodeWithText("Global").assertIsSelected()
        onNodeWithTag(SHELL_NAV_HOME_TAG).assertIsSelected()
    }

    /**
     * Presses a button in the sheet. Robolectric never delivers a simulated touch to the window of a
     * `ModalBottomSheet`, so this runs the click action; the device run covers the touch.
     */
    private fun ComposeUiTest.pressInSheet(text: String) = onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick)

    private fun ComposeUiTest.assertSignInOpened() {
        waitForIdle()
        onNodeWithText(SIGNIN_CTA).assertExists()
        assertEquals(listOf(GuestHomeRoute, SignInRoute), backStack)
    }

    private fun ComposeUiTest.topOf(text: String) = onNodeWithText(text).fetchSemanticsNode().positionInRoot.y

    @Test
    fun firstOpen_loadsGlobalWithoutATap_andAsksForNothingElse() =
        onGuestHome {
            assertGlobalAndBerandaSelected()
            onNodeWithText("Postingan nomor 1").assertExists()
            assertEquals(1, flow.loadCount)
            assertEquals(emptyList(), resolved, "a guest starts no push, notification, ad, chat or permission work")
        }

    // The guest bar has the five signed-in sections and no badge, and the logo bar no action.
    @Test
    fun bottomBar_holdsFiveSectionsWithoutBadges_andTheLogoBarHasNoAction() =
        onGuestHome {
            val items =
                listOf(
                    SHELL_NAV_HOME_TAG to "Beranda",
                    SHELL_NAV_SEARCH_TAG to "Cari",
                    SHELL_NAV_NOTIFICATIONS_TAG to "Notifikasi",
                    SHELL_NAV_CHAT_TAG to "Pesan",
                    SHELL_NAV_PROFILE_TAG to "Profil",
                )
            items.forEach { (tag, name) -> onNodeWithTag(tag).assertContentDescriptionEquals(name) }
            val xs = items.map { (tag) -> onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.x }
            assertEquals(xs.sorted(), xs, "Beranda, Cari, Notifikasi, Pesan, Profil")
            // No badge text on any item: it would be the item's state description (the merged node screen readers read).
            items.forEach { (tag) ->
                assertEquals(null, onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription), tag)
            }
            onNodeWithTag(SHELL_TOP_APP_BAR_TAG).assertExists()
            onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag(SHELL_TOP_APP_BAR_TAG))).assertCountEquals(0)
        }

    // mobile-home-tab-host § "The bars hide while a feed is read", which the guest home shares.
    @Test
    fun theBarsHideWhileTheFeedIsRead() =
        onGuestHome {
            onNodeWithTag(GUEST_FEED_LIST_TAG).performTouchInput { swipeUp(endY = top, durationMillis = 500) }
            waitForIdle()
            onNodeWithText("Global").assertIsNotDisplayed()
            onNodeWithTag(SHELL_NAV_HOME_TAG).assertIsNotDisplayed()
            onNodeWithContentDescription("Posting").assertIsDisplayed()
            onNodeWithTag(GUEST_FEED_LIST_TAG).performTouchInput { swipeDown(startY = centerY, endY = bottom, durationMillis = 500) }
            waitForIdle()
            onNodeWithText("Global").assertIsDisplayed()
            onNodeWithTag(SHELL_NAV_HOME_TAG).assertIsDisplayed()
        }

    // section-back-to-home: the guest home has one section, so back leaves the app.
    @Test
    fun back_leavesTheApp() {
        installKoin()
        val systemBack = FakeSystemBack()
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides systemBack) {
                    KoinContext { TestNavHost(GuestHomeRoute) }
                }
            }
            waitForIdle()
            runOnUiThread { systemBack.back() }
            waitForIdle()
            assertEquals(1, systemBack.leftTheApp)
            assertGlobalAndBerandaSelected()
        }
    }

    @Test
    fun cardsOfferNoKebabOrSend() =
        onGuestHome {
            onAllNodesWithTag(POST_CARD_KEBAB_TAG, useUnmergedTree = true).assertCountEquals(0)
            onAllNodesWithTag(POST_CARD_SEND_ACTION_TAG, useUnmergedTree = true).assertCountEquals(0)
        }

    @Test
    fun everyGatedAction_opensTheSheetWithItsOwnTitle_andDoesNothingElse() = assertEveryGatedActionOpensItsSheet()

    // mobile-guest-browse, "The guest home on a tablet": the side bar has the items and the button of the phone.
    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun onATablet_theSideBarReplacesTheBars() =
        onGuestHome {
            val sideBar = hasAnyAncestor(hasTestTag(SIDE_BAR_TAG))
            onAllNodesWithTag(SHELL_NAV_HOME_TAG).assertCountEquals(1)
            onNode(hasTestTag(SHELL_NAV_HOME_TAG) and sideBar).assertIsSelected()
            onAllNodesWithContentDescription("Posting").assertCountEquals(1)
            onNode(hasContentDescription("Posting") and sideBar).assertExists()
            onNode(hasContentDescription("NearYouID") and sideBar).assertExists()
            onNodeWithTag(SHELL_TOP_APP_BAR_TAG).assertDoesNotExist()
            val column = onNodeWithTag(PAGE_COLUMN_TAG).fetchSemanticsNode().boundsInRoot
            assertEquals(380f to 980f, column.left to column.right)
        }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun onATablet_everyGatedActionDoesTheSame() = assertEveryGatedActionOpensItsSheet()

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun onATablet_theFeedReachesTheBottomEdge_andTheLoginButtonEndsAboveTheSystemNavigation() {
        val navigation = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 48)).build()
        installKoin()
        runComposeUiTest {
            setContent {
                DeviceConfigurationOverride(DeviceConfigurationOverride.WindowInsets(navigation)) {
                    KoinContext { TestNavHost(GuestHomeRoute) }
                }
            }
            waitForIdle()
            val list = onNodeWithTag(GUEST_FEED_LIST_TAG)
            assertEquals(800f, list.fetchSemanticsNode().boundsInRoot.bottom)
            list.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100_000f) }
            waitForIdle()
            val button = onNodeWithText(LOGIN_FOR_MORE).fetchSemanticsNode().boundsInRoot
            assertTrue(button.bottom <= 752f, "$button")
        }
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun onATablet_aMessageInTheFeedEndsAboveTheSystemNavigation() {
        flow.outcome = GuestFeedOutcome.Loaded(emptyList())
        val navigation = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 48)).build()
        installKoin()
        runComposeUiTest {
            setContent {
                DeviceConfigurationOverride(DeviceConfigurationOverride.WindowInsets(navigation)) {
                    KoinContext { TestNavHost(GuestHomeRoute) }
                }
            }
            waitForIdle()
            onNodeWithText(EMPTY).assertExists()
            assertEquals(752f, onNodeWithTag(GUEST_FEED_LIST_TAG).fetchSemanticsNode().boundsInRoot.bottom)
        }
    }

    private fun assertEveryGatedActionOpensItsSheet() =
        onGuestHome {
            val triggers: Map<String, () -> SemanticsNodeInteraction> =
                mapOf(
                    "Masuk untuk melihat postingan di sekitar kamu" to { onNodeWithText("Sekitar") },
                    "Masuk untuk melihat postingan dari yang kamu ikuti" to { onNodeWithText("Mengikuti") },
                    "Masuk untuk menyukai postingan" to
                        { onAllNodesWithTag(POST_CARD_LIKE_ACTION_TAG, useUnmergedTree = true).onFirst() },
                    "Masuk untuk membalas" to
                        { onAllNodesWithTag(POST_CARD_REPLY_ACTION_TAG, useUnmergedTree = true).onFirst() },
                    "Masuk untuk membuka postingan" to { onNodeWithText("Postingan nomor 1") },
                    "Masuk untuk melihat profil" to
                        { onAllNodesWithTag(POST_CARD_IDENTITY_TAG, useUnmergedTree = true).onFirst() },
                    TITLE_CREATE_POST to { onNodeWithContentDescription("Posting") },
                    "Masuk untuk mengirim pesan" to { onNodeWithTag(SHELL_NAV_CHAT_TAG) },
                    "Masuk untuk mencari" to { onNodeWithTag(SHELL_NAV_SEARCH_TAG) },
                    "Masuk untuk melihat notifikasi" to { onNodeWithTag(SHELL_NAV_NOTIFICATIONS_TAG) },
                    "Masuk untuk membuka profil kamu" to { onNodeWithTag(SHELL_NAV_PROFILE_TAG) },
                )
            assertEquals(GuestWallAction.entries.size, triggers.size)

            for ((title, trigger) in triggers) {
                onNodeWithText(title).assertDoesNotExist()
                trigger().performClick()
                waitForIdle()
                onNodeWithText(title).assertExists()
                pressInSheet(LATER)
                waitForIdle()
                onNodeWithText(title).assertDoesNotExist()
                assertGlobalAndBerandaSelected()
            }
            assertEquals(listOf<NavKey>(GuestHomeRoute), backStack)
            assertEquals(1, flow.loadCount)
            assertEquals(emptyList(), resolved)
        }

    @Test
    fun swipingSidewaysOverACard_isNotATapOnIt() =
        onGuestHome {
            onNodeWithText("Postingan nomor 1").performTouchInput { swipeRight() }
            onNodeWithText("Postingan nomor 1").performTouchInput { swipeLeft() }
            waitForIdle()
            onNodeWithText("Masuk untuk membuka postingan").assertDoesNotExist()
        }

    // Compose measures the speed of a finger against the list: a list that moves with the bars doubles it.
    @Test
    fun aFling_goesAsFarAsWithoutHidingBars() {
        val accessibility = RuntimeEnvironment.getApplication().getSystemService(AccessibilityManager::class.java)
        val tops =
            listOf(true, false).map { screenReaderOn ->
                shadowOf(accessibility).setTouchExplorationEnabled(screenReaderOn)
                var top = 0f
                onGuestHome {
                    onNodeWithTag(GUEST_FEED_LIST_TAG).performTouchInput {
                        down(center)
                        repeat(6) { moveBy(Offset(0f, -18f)) }
                        up()
                    }
                    waitForIdle()
                    top = topOf("Postingan nomor 2")
                }
                top
            }
        // The first touch event can still find the list one frame behind the bars, hence some room.
        assertEquals(tops[0], tops[1], absoluteTolerance = 30f)
    }

    // A thumb moves in an arc: it starts more sideways than vertical. The feed must still take it.
    @Test
    fun aSlantedThumbMovement_scrollsTheFeed() =
        onGuestHome {
            val before = topOf("Postingan nomor 3")
            onNodeWithTag(GUEST_FEED_LIST_TAG).performTouchInput {
                down(center)
                val slop = viewConfiguration.touchSlop
                moveBy(Offset(-1.2f * slop, -0.8f * slop))
                repeat(3) { moveBy(Offset(-0.5f * slop, -slop)) }
                up()
            }
            waitForIdle()
            assertTrue(topOf("Postingan nomor 3") < before)
        }

    @Test
    fun closingTheSheet_keepsThePostsAndTheScrollPosition() =
        onGuestHome {
            onNodeWithTag(GUEST_FEED_LIST_TAG).performScrollToNode(hasText("Postingan nomor 7"))
            waitForIdle()
            val top = topOf("Postingan nomor 7")
            val closings: List<() -> Unit> =
                listOf(
                    { pressInSheet(LATER) },
                    // The sheet is its own window, so the system back goes to its dispatcher.
                    { runOnUiThread { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() } },
                )
            for (close in closings) {
                onNodeWithContentDescription("Posting").performClick()
                waitForIdle()
                onNodeWithText(TITLE_CREATE_POST).assertExists()
                close()
                waitForIdle()
                onNodeWithText(TITLE_CREATE_POST).assertDoesNotExist()
                assertEquals(listOf<NavKey>(GuestHomeRoute), backStack)
                assertEquals(top, topOf("Postingan nomor 7"))
            }
            assertEquals(1, flow.loadCount)
        }

    @Test
    fun loginFromTheSheet_opensSignIn_andBackReturnsToTheLoadedFeedWithoutTheSheet() =
        onGuestHome {
            onNodeWithContentDescription("Posting").performClick()
            waitForIdle()
            pressInSheet(LOGIN)
            assertSignInOpened()

            onNodeWithContentDescription("Kembali").performClick()
            waitForIdle()
            assertEquals(listOf<NavKey>(GuestHomeRoute), backStack)
            onNodeWithText("Postingan nomor 1").assertExists()
            onNodeWithText(TITLE_CREATE_POST).assertDoesNotExist()
            assertEquals(1, flow.loadCount, "coming back must not use the hourly cap")
        }

    @Test
    fun endOfFeedButton_opensSignIn() =
        onGuestHome {
            onNodeWithTag(GUEST_FEED_LIST_TAG).performScrollToNode(hasText(LOGIN_FOR_MORE))
            onNodeWithText(LOGIN_FOR_MORE).performClick()
            assertSignInOpened()
        }

    // Mockup frame 21: one line, and never under the composer button, which floats above the list. Real text widths.
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun endOfFeedButton_isOneLine_andStaysBesideTheComposerButton() {
        for (fontScale in listOf(1f, 2f)) {
            onGuestHome(fontScale) {
                onNodeWithTag(GUEST_FEED_LIST_TAG).performScrollToNode(hasText(LOGIN_FOR_MORE))
                val login = onNodeWithText(LOGIN_FOR_MORE).getUnclippedBoundsInRoot()
                val composer = onNodeWithContentDescription("Posting").getUnclippedBoundsInRoot()
                assertTrue(composer.left - login.right >= 8.dp, "$login beside $composer at $fontScale")
                if (fontScale == 1f) assertEquals(48.dp, login.height, "one line")
            }
        }
    }

    private fun assertStateOffersLogin(
        outcome: GuestFeedOutcome,
        message: String,
        retryable: Boolean,
    ) {
        flow.outcome = outcome
        onGuestHome {
            onNodeWithText(message).assertExists()
            onAllNodesWithText(RETRY).assertCountEquals(if (retryable) 1 else 0)
            onNodeWithText(LOGIN).performClick()
            assertSignInOpened()
        }
    }

    @Test
    fun emptyState_offersLogin() = assertStateOffersLogin(GuestFeedOutcome.Loaded(emptyList()), EMPTY, retryable = false)

    @Test
    fun hourlyCap_offersLogin() = assertStateOffersLogin(GuestFeedOutcome.LimitReached, LIMIT_REACHED, retryable = false)

    @Test
    fun networkLimited_offersRetryAndLogin() = assertStateOffersLogin(GuestFeedOutcome.NetworkLimited, NETWORK_LIMITED, retryable = true)

    @Test
    fun error_offersRetryAndLogin() = assertStateOffersLogin(GuestFeedOutcome.Error, ERROR_NETWORK, retryable = true)

    @Test
    fun retryFromAnError_showsThePosts() {
        val page = flow.outcome
        flow.outcome = GuestFeedOutcome.Error
        onGuestHome {
            flow.outcome = page
            onNodeWithText(RETRY).performClick()
            waitForIdle()
            onNodeWithText("Postingan nomor 1").assertExists()
            assertEquals(2, flow.loadCount)
        }
    }

    @Test
    fun pullToRefresh_keepsThePostsUntilTheCapReplacesThem() =
        onGuestHome {
            val gate = CompletableDeferred<Unit>()
            flow.gate = gate
            flow.outcome = GuestFeedOutcome.LimitReached
            onNodeWithTag(GUEST_FEED_LIST_TAG).performTouchInput { swipeDown() }
            waitUntil(timeoutMillis = 5_000) { flow.loadCount == 2 }
            onNodeWithText("Postingan nomor 1").assertExists()

            gate.complete(Unit)
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(LIMIT_REACHED).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Postingan nomor 1").assertDoesNotExist()
        }

    // Neither state has a retry button, so the pull is the only way to load again.
    @Test
    fun pullToRefresh_worksFromTheEmptyState() = assertPullReloads(GuestFeedOutcome.Loaded(emptyList()))

    @Test
    fun pullToRefresh_worksFromTheCappedState() = assertPullReloads(GuestFeedOutcome.LimitReached)

    private fun assertPullReloads(outcome: GuestFeedOutcome) {
        val page = flow.outcome
        flow.outcome = outcome
        onGuestHome {
            flow.outcome = page
            onNodeWithTag(GUEST_FEED_LIST_TAG).performTouchInput { swipeDown() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Postingan nomor 1").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(2, flow.loadCount)
        }
    }

    // Recreation is simulated as in PostDetailScreenTest: leave and re-enter the same if-branch with the
    // saved values (the junit4 StateRestorationTester is not on this classpath).
    @Test
    fun theOpenSheetSurvivesRecreation() {
        installKoin()
        runComposeUiTest {
            var saved: Map<String, List<Any?>>? = null
            var registry: SaveableStateRegistry? = null
            var generation by mutableStateOf(0)
            setContent {
                if (generation != -1) {
                    val current = remember(generation) { SaveableStateRegistry(saved, canBeSaved = { true }) }
                    registry = current
                    CompositionLocalProvider(LocalSaveableStateRegistry provides current) {
                        KoinContext { NearYouTheme { GuestHomeScreen(onLogin = {}) } }
                    }
                }
            }
            waitForIdle()
            onNodeWithContentDescription("Posting").performClick()
            waitForIdle()
            runOnIdle { saved = registry!!.performSave() }
            runOnIdle { generation = -1 }
            waitForIdle()
            onNodeWithText(TITLE_CREATE_POST).assertDoesNotExist()
            runOnIdle { generation = 1 }
            waitForIdle()
            onNodeWithText(TITLE_CREATE_POST).assertExists()
        }
    }
}
