package id.nearyou.app.screens.shell

import android.os.Looper
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTopPositionInRootIsEqualTo
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import id.nearyou.app.auth.InMemoryTokenStore
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.auth.SessionInvalidator
import id.nearyou.app.chat.ConversationDto
import id.nearyou.app.chat.ConversationListItemDto
import id.nearyou.app.chat.ConversationListOutcome
import id.nearyou.app.chat.ConversationsApiClient
import id.nearyou.app.chat.ConversationsFlow
import id.nearyou.app.chat.FakeConversationsFlow
import id.nearyou.app.chat.PartnerProfileDto
import id.nearyou.app.data.block.BlockSubmitter
import id.nearyou.app.data.block.FakeBlockSubmitter
import id.nearyou.app.data.like.FakeLikeFlow
import id.nearyou.app.data.like.LikeFlow
import id.nearyou.app.data.post.FakePostDeleteBackend
import id.nearyou.app.data.post.PostDeleteRepository
import id.nearyou.app.data.profile.FakeProfilePostsFlow
import id.nearyou.app.data.profile.ProfilePostsFlow
import id.nearyou.app.data.profile.ProfilePostsOutcome
import id.nearyou.app.data.report.FakeReportSubmitter
import id.nearyou.app.data.report.ReportSubmitter
import id.nearyou.app.location.FakeLocationPermissionController
import id.nearyou.app.location.LocationPermissionController
import id.nearyou.app.location.LocationPermissionStatus
import id.nearyou.app.network.HttpClientFactory
import id.nearyou.app.notifications.FakeNotificationsFlow
import id.nearyou.app.notifications.NotificationArrivalSignal
import id.nearyou.app.notifications.NotificationsApiClient
import id.nearyou.app.notifications.NotificationsFlow
import id.nearyou.app.notifications.NotificationsOutcome
import id.nearyou.app.notifications.NotificationsRepository
import id.nearyou.app.notifications.agedNotification
import id.nearyou.app.notifications.fakeNotification
import id.nearyou.app.post.SinglePostApiClient
import id.nearyou.app.profile.FakeProfileFlow
import id.nearyou.app.profile.ProfileApiClient
import id.nearyou.app.profile.ProfileFlow
import id.nearyou.app.profile.ProfileOutcome
import id.nearyou.app.push.FakeFcmTokenProvider
import id.nearyou.app.push.fakeFcmTokenRegistrar
import id.nearyou.app.screens.FakeSystemBack
import id.nearyou.app.screens.ScrollPlace
import id.nearyou.app.screens.chat.CONVERSATION_LIST_HEADER_TAG
import id.nearyou.app.screens.chat.CONVERSATION_LIST_NEW_MESSAGE_TAG
import id.nearyou.app.screens.chat.CONVERSATION_LIST_TAG
import id.nearyou.app.screens.chat.CONVERSATION_ROW_TAG
import id.nearyou.app.screens.home.HOME_FEED_PAGER_TAG
import id.nearyou.app.screens.home.HOME_FEED_TAB_ROW_TAG
import id.nearyou.app.screens.home.Tab
import id.nearyou.app.screens.isAtTop
import id.nearyou.app.screens.notifications.NOTIFICATIONS_LIST_TAG
import id.nearyou.app.screens.placeOf
import id.nearyou.app.screens.profile.PROFILE_FOLLOWERS_TAG
import id.nearyou.app.screens.profile.PROFILE_POSTS_LIST_TAG
import id.nearyou.app.screens.profile.PROFILE_POSTS_STATE_TAG
import id.nearyou.app.screens.profile.PROFILE_SETTINGS_TAG
import id.nearyou.app.screens.profile.PROFILE_TAB_LIKED_TAG
import id.nearyou.app.screens.routing.FaqRoute
import id.nearyou.app.screens.routing.HomeRoute
import id.nearyou.app.screens.routing.TestNavHost
import id.nearyou.app.screens.routing.popUnlessLast
import id.nearyou.app.screens.routing.replaceAll
import id.nearyou.app.screens.scrollInto
import id.nearyou.app.screens.search.SEARCH_RESULT_LIST_TAG
import id.nearyou.app.screens.timeline.FOLLOWING_TIMELINE_LIST_TAG
import id.nearyou.app.screens.timeline.GLOBAL_TIMELINE_LIST_TAG
import id.nearyou.app.screens.timeline.NEARBY_TIMELINE_LIST_TAG
import id.nearyou.app.search.FakeSearchFlow
import id.nearyou.app.search.SearchFlow
import id.nearyou.app.search.SearchOutcome
import id.nearyou.app.search.fakeSearchHit
import id.nearyou.app.theme.NearYouTheme
import id.nearyou.app.timeline.FakeFollowingTimelineFlow
import id.nearyou.app.timeline.FakeGlobalTimelineFlow
import id.nearyou.app.timeline.FakeNearbyTimelineFlow
import id.nearyou.app.timeline.FollowingTimelineOutcome
import id.nearyou.app.timeline.GlobalTimelineFlow
import id.nearyou.app.timeline.GlobalTimelineOutcome
import id.nearyou.app.timeline.NearbyTimelineFlow
import id.nearyou.app.timeline.NearbyTimelineOutcome
import id.nearyou.app.timeline.UpsellDto
import id.nearyou.app.timeline.fakeFollowingPost
import id.nearyou.app.timeline.fakeGlobalPost
import id.nearyou.app.timeline.fakeNearbyPost
import id.nearyou.app.ui.components.SEARCH_FIELD_TAG
import id.nearyou.app.ui.components.TOP_BAR_LOGO_DARK_TAG
import id.nearyou.app.ui.components.TOP_BAR_LOGO_LIGHT_TAG
import id.nearyou.app.ui.components.rememberHidingBars
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.plugin
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import org.junit.runner.RunWith
import org.koin.compose.KoinContext
import org.koin.core.context.loadKoinModules
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.mp.KoinPlatformTools
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.math.pow
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

// Canonical Bahasa Indonesia copy (byte-identical to shared/resources strings.xml).
private const val SECTION_HOME = "Beranda" // section_home
private const val SECTION_NOTIFICATIONS = "Notifikasi" // section_notifications
private const val SECTION_PROFILE = "Profil" // section_profile
private const val SECTION_CHAT = "Pesan" // section_chat
private const val SECTION_SEARCH = "Cari" // section_search
private const val CHAT_LOADING = "Memuat percakapan…" // chat_list_loading

/**
 * A nav item's screen-reader badge text: its `stateDescription` in the merged tree, the node TalkBack and VoiceOver read.
 * M3 clears the icon slot's semantics when the item has a label, so a description on the badge itself never reaches them.
 */
@OptIn(ExperimentalTestApi::class)
private fun ComposeUiTest.navBadge(tag: String): String? =
    onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

private const val CHAT_OVERFLOW_A11Y = "Lebih dari 99 percakapan belum dibaca" // chat_nav_unread_overflow_a11y

private fun chatA11y(count: Int) = "$count percakapan belum dibaca" // chat_nav_unread_a11y

private fun chatItem(
    id: String,
    displayName: String = "Dewi Lestari",
    username: String = "dewi.kuliner",
    unread: Int = 0,
    isPremium: Boolean = false,
) = ConversationListItemDto(
    conversation = ConversationDto(id = id, createdAt = "2026-06-01T10:00:00Z", lastMessageAt = "2026-06-02T11:00:00Z"),
    partner = PartnerProfileDto(id = "partner-$id", username = username, displayName = displayName, isPremium = isPremium),
    unreadCount = unread,
)

private const val TAB_FOLLOWING = "Mengikuti" // tab_following
private const val TAB_GLOBAL = "Global" // tab_global
private const val READ_CAP_NOTICE = "Kamu lagi aktif-aktifnya! Premium membuka akses baca tanpa batas." // timeline_limit_soft

/** Fake self-id provider so the Profil section's live self [id.nearyou.app.screens.profile.ProfileScreen]
 *  resolves a target id without a real token (mobile-profile). */
private class FakeSelfUserId(private val id: String? = "self-1") : SelfUserIdProvider {
    override suspend fun selfUserId(): String? = id
}

private const val FAB_POST = "Posting" // cta_post — the Home-section icon-only composer FAB contentDescription
private const val NOTIF_COPY = "Seseorang menyukai postingan kamu" // notif_post_liked — proves the screen rendered
private const val BADGE_CD = "Notifikasi belum dibaca" // notifications_badge, the Notifikasi item's state description
private const val NOTIF_EMPTY = "Belum ada notifikasi" // notifications_empty — the stale inbox STG-45 reloads
private const val APP_NAME = "NearYouID" // app_name — the shell app-bar logo contentDescription
private const val TAB_SEKITAR = "Sekitar" // tab_nearby — the Home section's default feed tab label

/** WCAG 2.x AA contrast threshold for normal text (4.5:1); icons need 3:1. */
private const val MIN_LABEL_CONTRAST = 4.5

/** WCAG relative-luminance contrast ratio between two sRGB [Color]s (1.0 = none … 21.0 = black/white). */
private fun wcagContrast(
    a: Color,
    b: Color,
): Double {
    fun linear(channel: Float): Double {
        val c = channel.toDouble()
        return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    fun luminance(color: Color): Double = 0.2126 * linear(color.red) + 0.7152 * linear(color.green) + 0.0722 * linear(color.blue)
    val la = luminance(a)
    val lb = luminance(b)
    return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
}

/**
 * Render + interaction coverage of the `AppShellScreen` section shell (mobile-home-shell-redesign tasks
 * 10.1 + the `mobile-home-tab-host` shell requirements): the five bottom-nav sections + section
 * switching swapping the body, the icon-only composer FAB on the Home section only (asserted via its
 * `contentDescription`), the Profil placeholder, the Notifikasi badge show-at-`count>0` / hide-at-`0`,
 * the Notifikasi section rendering `NotificationsScreen`, the no-re-fetch-on-section-switch invariant via
 * the fakes' counters, and the Profil-section-issues-no-fetch guard via a recording MockEngine. "Which
 * feed is on screen" is asserted via the feed list test tag ([NEARBY_TIMELINE_LIST_TAG]) — the redundant
 * headers are removed. In the Release-variant `*ScreenTest` exclude (the `ui-test-manifest` host activity
 * is debug-only).
 *
 * The Nearby tab (the Home default) is gated on location; a GRANTED fake settles the gate and `waitUntil`
 * polls the end state (per `feedback_robolectric_async_repo_screen_test_waituntil`).
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@OptIn(ExperimentalTestApi::class)
class AppShellScreenTest {
    private lateinit var nearbyFake: FakeNearbyTimelineFlow
    private lateinit var followingFake: FakeFollowingTimelineFlow
    private lateinit var globalFake: FakeGlobalTimelineFlow
    private lateinit var notifFake: FakeNotificationsFlow
    private lateinit var chatFake: FakeConversationsFlow

    private fun installKoin(
        nearbyOutcome: NearbyTimelineOutcome =
            NearbyTimelineOutcome.Loaded(listOf(fakeNearbyPost(content = "NEARBY_POST")), null, null),
        followingOutcome: FollowingTimelineOutcome =
            FollowingTimelineOutcome.Loaded(listOf(fakeFollowingPost(content = "FOLLOWING_POST")), null, null),
        globalOutcome: GlobalTimelineOutcome =
            GlobalTimelineOutcome.Loaded(listOf(fakeGlobalPost(content = "GLOBAL_POST")), null, null),
        notifOutcome: NotificationsOutcome = NotificationsOutcome.Loaded(listOf(fakeNotification(type = "post_liked")), null),
        unreadCount: Long? = 0L,
        chats: FakeConversationsFlow = FakeConversationsFlow(),
        extra: Module = module { },
    ) {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        val fakes =
            ShellTestFakes(
                nearby = FakeNearbyTimelineFlow(nearbyOutcome),
                following = FakeFollowingTimelineFlow(followingOutcome),
                global = FakeGlobalTimelineFlow(globalOutcome),
                notifications = FakeNotificationsFlow(outcome = notifOutcome, unreadCountValue = unreadCount),
                conversations = chats,
            )
        nearbyFake = fakes.nearby
        followingFake = fakes.following
        globalFake = fakes.global
        notifFake = fakes.notifications
        chatFake = fakes.conversations
        startKoin { modules(fakes.module, extra) }
    }

    private lateinit var ownPosts: FakeProfilePostsFlow

    /** Every list longer than the screen, its rows named after it (see [placeOf]); Notifikasi has read rows and no badge. */
    private fun installLongLists() {
        val posts = { name: String -> (1..30).map { fakeGlobalPost(id = "$name$it", content = "${name}_$it") } }
        ownPosts =
            FakeProfilePostsFlow(
                userPosts = ProfilePostsOutcome.Loaded(posts("OWN"), null),
                likedPosts = ProfilePostsOutcome.Loaded(posts("LIKED"), null),
            )
        installKoin(
            nearbyOutcome = NearbyTimelineOutcome.Loaded((1..30).map { fakeNearbyPost(id = "n$it", content = "NEARBY_$it") }, null, null),
            followingOutcome =
                FollowingTimelineOutcome.Loaded((1..30).map { fakeFollowingPost(id = "f$it", content = "FOLLOWING_$it") }, null, null),
            globalOutcome = GlobalTimelineOutcome.Loaded(posts("GLOBAL"), null, null),
            chats = FakeConversationsFlow(outcome = ConversationListOutcome.Loaded(longChatList, null)),
            extra = module { single<ProfilePostsFlow> { ownPosts } },
        )
        notifFake.serve((1..60).map { agedNotification(it, readAt = "2026-06-01T00:00:00Z") })
    }

    private val longChatList = (1..30).map { chatItem("c$it", displayName = "CHAT_$it") }

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    // The bar shows icons only, so a section's name is the item's content description (byte-identical to strings.xml).
    @Test
    fun shell_rendersFiveSectionsInOrder_andDefaultsToHome() {
        installKoin()
        runComposeUiTest {
            openShell()
            val items =
                listOf(
                    SHELL_NAV_HOME_TAG to SECTION_HOME,
                    SHELL_NAV_SEARCH_TAG to SECTION_SEARCH,
                    SHELL_NAV_NOTIFICATIONS_TAG to SECTION_NOTIFICATIONS,
                    SHELL_NAV_CHAT_TAG to SECTION_CHAT,
                    SHELL_NAV_PROFILE_TAG to SECTION_PROFILE,
                )
            items.forEach { (tag, name) ->
                onNodeWithTag(tag).assertContentDescriptionEquals(name)
                onNodeWithText(name).assertDoesNotExist()
            }
            val xs = items.map { (tag) -> onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.x }
            assertEquals(xs.sorted(), xs, "the bar order is Beranda, Cari, Notifikasi, Pesan, Profil")
            onNodeWithTag(SHELL_NAV_HOME_TAG).assertIsSelected()
        }
    }

    @Test
    fun selectingPesan_rendersTheListWithoutAppBarOrComposer() {
        installKoin(chats = FakeConversationsFlow(outcome = ConversationListOutcome.Loaded(listOf(chatItem("c1")), null)))
        runComposeUiTest {
            openShell()
            openSection(SHELL_NAV_CHAT_TAG, CONVERSATION_ROW_TAG)
            onNode(hasText(SECTION_CHAT) and hasAnyAncestor(hasTestTag(CONVERSATION_LIST_HEADER_TAG))).assertExists()
            onNodeWithTag(SEARCH_FIELD_TAG).assertExists()
            onNodeWithTag(NEARBY_TIMELINE_LIST_TAG).assertDoesNotExist()
            // No logo bar, and the only floating button is the new-message one.
            onNodeWithTag(SHELL_TOP_APP_BAR_TAG).assertDoesNotExist()
            onNodeWithContentDescription(FAB_POST).assertDoesNotExist()
            onNodeWithTag(CONVERSATION_LIST_NEW_MESSAGE_TAG).assertExists()
        }
    }

    @Test
    fun logoBar_hasNoAction() {
        installKoin()
        runComposeUiTest {
            openShell()
            onNodeWithTag(SHELL_TOP_APP_BAR_TAG).assertExists()
            onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag(SHELL_TOP_APP_BAR_TAG))).assertCountEquals(0)
        }
    }

    // mobile-search: Cari is a section, not a pushed screen, and opening it does not open the keyboard.
    @Test
    fun selectingCari_rendersTheSearchField_withoutFocus() {
        installKoin(extra = module { single<SearchFlow> { FakeSearchFlow() } })
        runComposeUiTest {
            openShell()
            openSection(SHELL_NAV_SEARCH_TAG, SEARCH_FIELD_TAG)
            onNodeWithTag(SEARCH_FIELD_TAG).assertIsNotFocused()
            onNodeWithTag(SHELL_NAV_SEARCH_TAG).assertIsSelected()
            onNodeWithContentDescription(APP_NAME).assertDoesNotExist()
            onNodeWithContentDescription(FAB_POST).assertDoesNotExist()
        }
    }

    @Test
    fun cari_keepsItsQueryAndPosition_andATapOnItScrollsToTheTop() {
        val search = FakeSearchFlow(SearchOutcome.Results((1..30).map { fakeSearchHit(postId = "s$it", content = "HIT_$it") }, null))
        installKoin(extra = module { single<SearchFlow> { search } })
        runComposeUiTest {
            openShell()
            openSection(SHELL_NAV_SEARCH_TAG, SEARCH_FIELD_TAG)
            onNodeWithTag(SEARCH_FIELD_TAG).performTextInput("kopi")
            onNodeWithTag(SEARCH_FIELD_TAG).performImeAction()
            awaitTag(SEARCH_RESULT_LIST_TAG)
            onNodeWithTag(SEARCH_RESULT_LIST_TAG).performScrollToIndex(12)
            val searches = search.invocationCount

            openSection(SHELL_NAV_HOME_TAG, NEARBY_TIMELINE_LIST_TAG)
            openSection(SHELL_NAV_SEARCH_TAG, SEARCH_RESULT_LIST_TAG)

            onNodeWithTag(SEARCH_FIELD_TAG).assert(hasText("kopi"))
            onNodeWithText("HIT_13").assertIsDisplayed()
            onNodeWithText("HIT_1").assertDoesNotExist()
            assertEquals(searches, search.invocationCount, "the section comes back without a new search")

            openSection(SHELL_NAV_SEARCH_TAG, SEARCH_RESULT_LIST_TAG)
            onNodeWithText("HIT_1").assertIsDisplayed()

            onNodeWithTag(SEARCH_RESULT_LIST_TAG).performScrollToIndex(12)
            onNodeWithTag(SEARCH_FIELD_TAG).performTextReplacement("sate")
            onNodeWithTag(SEARCH_FIELD_TAG).performImeAction()
            waitForIdle()
            onNodeWithText("HIT_1").assertIsDisplayed()
        }
    }

    // mobile-design-system § "List states share one centered look": ListStatesTest proves that a state stands in the
    // middle of the space it gets; this one, that it gets all the space.
    @Test
    fun aFeedWithoutPosts_getsAllTheSpaceBetweenTheTabsAndTheBottomBar() {
        installKoin(
            nearbyOutcome = NearbyTimelineOutcome.Loaded(emptyList(), null, null),
            globalOutcome = GlobalTimelineOutcome.NetworkError,
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            for ((tab, list) in listOf("Sekitar" to NEARBY_TIMELINE_LIST_TAG, "Global" to GLOBAL_TIMELINE_LIST_TAG)) {
                onNode(hasText(tab, substring = true) and hasAnyAncestor(hasTestTag(HOME_FEED_TAB_ROW_TAG))).performClick()
                awaitTag(list)
                waitForIdle()
                val space = onNodeWithTag(list).getUnclippedBoundsInRoot()
                assertEquals(onNodeWithTag(HOME_FEED_TAB_ROW_TAG).getUnclippedBoundsInRoot().bottom.value, space.top.value, 1f, tab)
                assertEquals(onNodeWithTag(SHELL_NAV_HOME_TAG).getUnclippedBoundsInRoot().top.value, space.bottom.value, 1f, tab)
            }
        }
    }

    private fun assertPesanBadge(
        count: Int,
        text: String?,
        description: String?,
    ) {
        installKoin(chats = FakeConversationsFlow().apply { unreadCount = count })
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            // The screen-reader text lives on the item (the merged node TalkBack and VoiceOver read); the number is the
            // badge's visible text inside the icon slot, whose semantics M3 clears, so it is found in the unmerged tree.
            assertEquals(description, navBadge(SHELL_NAV_CHAT_TAG))
            if (text != null) {
                onNode(hasText(text) and hasAnyAncestor(hasTestTag(SHELL_NAV_CHAT_TAG)), useUnmergedTree = true).assertExists()
            }
        }
    }

    @Test
    fun pesanBadge_readsTheCount() = assertPesanBadge(2, "2", chatA11y(2))

    @Test
    fun pesanBadge_reads99At99() = assertPesanBadge(99, "99", chatA11y(99))

    @Test
    fun pesanBadge_isAbsentAtZero() = assertPesanBadge(0, null, null)

    @Test
    fun pesanBadge_reads99PlusAbove99() = assertPesanBadge(100, "99+", CHAT_OVERFLOW_A11Y)

    @Test
    fun pesanBadge_staysWhilePesanIsSelected() {
        installKoin(chats = FakeConversationsFlow().apply { unreadCount = 3 })
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SHELL_NAV_CHAT_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_LIST_HEADER_TAG).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(chatA11y(3), navBadge(SHELL_NAV_CHAT_TAG))
        }
    }

    @Test
    fun pesanRowTapAndNewMessage_callTheHoistedPushes() {
        installKoin(
            chats = FakeConversationsFlow(outcome = ConversationListOutcome.Loaded(listOf(chatItem("c1", isPremium = true)), null)),
        )
        var opened: List<Any>? = null
        var newMessages = 0
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        AppShellScreen(
                            onOpenComposer = {},
                            onOpenChatThread = { id, username, displayName, premium ->
                                opened = listOf(id, username, displayName, premium)
                            },
                            onNewMessage = { newMessages++ },
                        )
                    }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SHELL_NAV_CHAT_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(CONVERSATION_ROW_TAG).performClick()
            waitForIdle()
            assertEquals(listOf<Any>("c1", "dewi.kuliner", "Dewi Lestari", true), opened)
            onNodeWithTag(CONVERSATION_LIST_NEW_MESSAGE_TAG).performClick()
            waitForIdle()
            assertEquals(1, newMessages)
            // Nothing is pushed inside the shell: the list is still the body.
            onNodeWithTag(CONVERSATION_LIST_HEADER_TAG).assertExists()
        }
    }

    @Test
    fun pesanSurvivesASectionSwitch_withoutSkeleton_andKeepsTheSearch() {
        val rina = chatItem("c1", displayName = "Rina Kusuma", username = "rina_jkt")
        val dewi = chatItem("c2")
        val chats = FakeConversationsFlow()
        chats.responder = { query, _ -> ConversationListOutcome.Loaded(if (query == "rina") listOf(rina) else listOf(rina, dewi), null) }
        installKoin(chats = chats)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SHELL_NAV_CHAT_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Dewi Lestari").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SHELL_NAV_HOME_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            // The return's re-read is held: a kept ViewModel shows its rows meanwhile, a recreated one its skeleton.
            val held = CompletableDeferred<Unit>()
            chats.responder = { query, _ ->
                held.await()
                ConversationListOutcome.Loaded(if (query == "rina") listOf(rina) else listOf(rina, dewi), null)
            }
            onNodeWithTag(SHELL_NAV_CHAT_TAG).performClick()
            // waitForIdle runs the Robolectric main looper, where the re-read starts; a waitUntil poll would not.
            waitForIdle()
            assertEquals(2, chats.loadInvocationCount, "precondition: the return's re-read is in flight")
            onNodeWithText(CHAT_LOADING).assertDoesNotExist()
            onNodeWithText("Dewi Lestari").assertExists()
            held.complete(Unit)
            waitForIdle()
            assertEquals(2, chats.loadInvocationCount, "the first load and the return's silent re-read")

            onNodeWithTag(SEARCH_FIELD_TAG).performTextInput("rina")
            onNodeWithTag(SEARCH_FIELD_TAG).performImeAction()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Dewi Lestari").fetchSemanticsNodes().isEmpty() }
            onNodeWithTag(SHELL_NAV_HOME_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SHELL_NAV_CHAT_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Rina Kusuma").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SEARCH_FIELD_TAG).assert(hasText("rina"))
            onNodeWithText("Dewi Lestari").assertDoesNotExist()
        }
    }

    @Test
    fun leavingASection_reReadsOnlyItsOwnCount() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            val chatReads = chatFake.unreadCountCalls
            val notificationReads = notifFake.unreadCountInvocationCount

            onNodeWithTag(SHELL_NAV_CHAT_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_LIST_HEADER_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SHELL_NAV_PROFILE_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_FOLLOWERS_TAG).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(chatReads + 1, chatFake.unreadCountCalls, "leaving Pesan re-reads the chat count")
            assertEquals(notificationReads, notifFake.unreadCountInvocationCount, "and not the notification count")

            onNodeWithTag(SHELL_NAV_NOTIFICATIONS_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(NOTIF_COPY, substring = true).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SHELL_NAV_HOME_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(notificationReads + 1, notifFake.unreadCountInvocationCount, "leaving Notifikasi re-reads its count")
            assertEquals(chatReads + 1, chatFake.unreadCountCalls, "and not the chat count")
        }
    }

    // section-back-to-home: system back on a section selects Beranda, on Beranda it leaves the app.
    private val systemBack = FakeSystemBack()

    /** Runs [action] and applies its state writes at once: with the test clock paused nothing else does. */
    private fun ComposeUiTest.onUi(action: () -> Unit) =
        runOnUiThread {
            action()
            Snapshot.sendApplyNotifications()
        }

    private fun ComposeUiTest.pressBack() {
        onUi { systemBack.back() }
        waitForIdle()
    }

    private fun ComposeUiTest.awaitTag(tag: String) =
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }

    /** Each section but Beranda, with a node only its body has. */
    private val otherSections =
        listOf(
            SHELL_NAV_SEARCH_TAG to SEARCH_FIELD_TAG,
            SHELL_NAV_NOTIFICATIONS_TAG to NOTIFICATIONS_LIST_TAG,
            SHELL_NAV_CHAT_TAG to CONVERSATION_LIST_HEADER_TAG,
            SHELL_NAV_PROFILE_TAG to PROFILE_FOLLOWERS_TAG,
        )

    @Test
    fun backOnASection_selectsBeranda_reReadsOnlyItsOwnCount_andThenLeavesTheApp() {
        for ((navTag, bodyTag) in otherSections) {
            installKoin(extra = module { single<SearchFlow> { FakeSearchFlow() } })
            val left = systemBack.leftTheApp
            runComposeUiTest {
                setContent {
                    CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides systemBack) {
                        KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } }
                    }
                }
                awaitTag(NEARBY_TIMELINE_LIST_TAG)
                onNodeWithTag(navTag).performClick()
                awaitTag(bodyTag)
                val notificationReads = notifFake.unreadCountInvocationCount
                val chatReads = chatFake.unreadCountCalls

                pressBack()
                onNodeWithTag(SHELL_NAV_HOME_TAG).assertIsSelected()
                awaitTag(NEARBY_TIMELINE_LIST_TAG)
                onNodeWithTag(bodyTag).assertDoesNotExist()
                assertEquals(left, systemBack.leftTheApp, "$navTag: the first back stays in the app")
                assertEquals(
                    notificationReads + if (navTag == SHELL_NAV_NOTIFICATIONS_TAG) 1 else 0,
                    notifFake.unreadCountInvocationCount,
                    "$navTag: notification count reads",
                )
                assertEquals(chatReads + if (navTag == SHELL_NAV_CHAT_TAG) 1 else 0, chatFake.unreadCountCalls, "$navTag: chat count reads")

                pressBack()
                assertEquals(left + 1, systemBack.leftTheApp, "$navTag: back on Beranda leaves the app")
            }
        }
    }

    @Test
    fun backOnBeranda_leavesTheAppFromAnotherFeedTab() {
        installKoin()
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides systemBack) {
                    KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } }
                }
            }
            awaitTag(NEARBY_TIMELINE_LIST_TAG)
            onNodeWithText(TAB_GLOBAL).performClick()
            awaitTag(GLOBAL_TIMELINE_LIST_TAG)
            pressBack()
            assertEquals(1, systemBack.leftTheApp)
            onNodeWithText(TAB_GLOBAL).assertIsSelected()
        }
    }

    // Under the real host: a pushed screen takes back first, also while it slides in over the still composed shell.
    @Test
    fun backWithAPushedScreen_closesItFirst_whileItOpensAndAfter() {
        for (midway in listOf(true, false)) {
            installKoin()
            onProfilUnderTheHost { backStack ->
                mainClock.autoAdvance = false
                onUi { backStack.add(FaqRoute) }
                mainClock.advanceTimeBy(if (midway) 100 else 2_000)
                onUi { systemBack.back() }
                mainClock.autoAdvance = true
                waitForIdle()
                assertEquals(listOf<NavKey>(HomeRoute), backStack.toList(), "midway=$midway: the pushed screen closed")
                onNodeWithTag(SHELL_NAV_PROFILE_TAG).assertIsSelected()
                assertEquals(0, systemBack.leftTheApp)
            }
        }
    }

    @Test
    fun backWhileAPushedScreenCloses_selectsBeranda() {
        installKoin()
        onProfilUnderTheHost { backStack ->
            onUi { backStack.add(FaqRoute) }
            waitForIdle()
            mainClock.autoAdvance = false
            onUi { systemBack.back() }
            mainClock.advanceTimeBy(100)
            onUi { systemBack.back() }
            mainClock.autoAdvance = true
            waitForIdle()
            assertEquals(listOf<NavKey>(HomeRoute), backStack.toList())
            onNodeWithTag(SHELL_NAV_HOME_TAG).assertIsSelected()
            assertEquals(0, systemBack.leftTheApp)
        }
    }

    private fun onProfilUnderTheHost(block: ComposeUiTest.(NavBackStack<NavKey>) -> Unit) =
        runComposeUiTest {
            lateinit var backStack: NavBackStack<NavKey>
            setContent {
                CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides systemBack) {
                    KoinContext { TestNavHost(HomeRoute, onBackStack = { backStack = it }) }
                }
            }
            awaitTag(NEARBY_TIMELINE_LIST_TAG)
            onNodeWithTag(SHELL_NAV_PROFILE_TAG).performClick()
            awaitTag(PROFILE_FOLLOWERS_TAG)
            block(backStack)
        }

    // keep-section-position: a section returns as it was left.

    /** Each section but Beranda, with the list that keeps its position. */
    private val sectionLists =
        listOf(
            SHELL_NAV_NOTIFICATIONS_TAG to NOTIFICATIONS_LIST_TAG,
            SHELL_NAV_CHAT_TAG to CONVERSATION_LIST_TAG,
            SHELL_NAV_PROFILE_TAG to PROFILE_POSTS_LIST_TAG,
        )

    private fun ComposeUiTest.openShell() {
        setContent {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides systemBack) {
                KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } }
            }
        }
        awaitTag(NEARBY_TIMELINE_LIST_TAG)
    }

    private fun ComposeUiTest.openSection(
        navTag: String,
        listTag: String,
    ) {
        onNodeWithTag(navTag).performClick()
        awaitTag(listTag)
        waitForIdle()
    }

    private fun ComposeUiTest.openFeed(
        tab: String,
        listTag: String,
    ) {
        onNodeWithText(tab, substring = true).performClick()
        awaitTag(listTag)
        waitForIdle()
    }

    private fun feedReads() = listOf(nearbyFake.loadInvocationCount, followingFake.loadInvocationCount, globalFake.loadInvocationCount)

    /** Every request the sections can make on their own, so a test can say that there was none. */
    private fun allReads() =
        feedReads() + notifFake.loadInvocationCount + notifFake.loadMoreCalls.size + chatFake.loadInvocationCount +
            ownPosts.userPostsCalls.size + ownPosts.likedPostsCalls.size

    @Test
    fun beranda_keepsItsFeedTabAndPosition_withoutARequest() {
        installLongLists()
        runComposeUiTest {
            openShell()
            openFeed(TAB_GLOBAL, GLOBAL_TIMELINE_LIST_TAG)
            val left = scrollInto(GLOBAL_TIMELINE_LIST_TAG, 12)
            val reads = feedReads()

            openSection(SHELL_NAV_NOTIFICATIONS_TAG, NOTIFICATIONS_LIST_TAG)
            openSection(SHELL_NAV_HOME_TAG, GLOBAL_TIMELINE_LIST_TAG)

            onNodeWithText(TAB_GLOBAL).assertIsSelected()
            assertEquals(left, placeOf(GLOBAL_TIMELINE_LIST_TAG))
            assertEquals(reads, feedReads())
        }
    }

    @Test
    fun everyFeed_keepsItsOwnPosition() {
        installLongLists()
        runComposeUiTest {
            openShell()
            val nearby = scrollInto(NEARBY_TIMELINE_LIST_TAG, 7)
            openFeed(TAB_FOLLOWING, FOLLOWING_TIMELINE_LIST_TAG)
            val following = scrollInto(FOLLOWING_TIMELINE_LIST_TAG, 18)
            openFeed(TAB_GLOBAL, GLOBAL_TIMELINE_LIST_TAG)
            val global = scrollInto(GLOBAL_TIMELINE_LIST_TAG, 12)

            openSection(SHELL_NAV_CHAT_TAG, CONVERSATION_LIST_TAG)
            openSection(SHELL_NAV_HOME_TAG, GLOBAL_TIMELINE_LIST_TAG)

            assertEquals(global, placeOf(GLOBAL_TIMELINE_LIST_TAG))
            openFeed(TAB_SEKITAR, NEARBY_TIMELINE_LIST_TAG)
            assertEquals(nearby, placeOf(NEARBY_TIMELINE_LIST_TAG))
            openFeed(TAB_FOLLOWING, FOLLOWING_TIMELINE_LIST_TAG)
            assertEquals(following, placeOf(FOLLOWING_TIMELINE_LIST_TAG))
        }
    }

    @Test
    fun aPushedScreen_keepsTheFeedsThatWereNotOpen() {
        installLongLists()
        runComposeUiTest {
            lateinit var backStack: NavBackStack<NavKey>
            setContent { KoinContext { TestNavHost(HomeRoute, onBackStack = { backStack = it }) } }
            awaitTag(NEARBY_TIMELINE_LIST_TAG)
            val nearby = scrollInto(NEARBY_TIMELINE_LIST_TAG, 7)
            openFeed(TAB_GLOBAL, GLOBAL_TIMELINE_LIST_TAG)
            val global = scrollInto(GLOBAL_TIMELINE_LIST_TAG, 12)

            onUi { backStack.add(FaqRoute) }
            waitForIdle()
            onNodeWithTag(GLOBAL_TIMELINE_LIST_TAG).assertDoesNotExist()
            onUi { backStack.popUnlessLast() }
            awaitTag(GLOBAL_TIMELINE_LIST_TAG)
            waitForIdle()

            assertEquals(global, placeOf(GLOBAL_TIMELINE_LIST_TAG))
            openFeed(TAB_SEKITAR, NEARBY_TIMELINE_LIST_TAG)
            assertEquals(nearby, placeOf(NEARBY_TIMELINE_LIST_TAG))
        }
    }

    /**
     * Global with two loaded pages, left at item [index] for Nearby; then the user publishes a post and selects Global.
     * [noticeBefore] and [noticeAfter]: the feed has the soft read cap's notice above its posts before / after the reload.
     */
    private fun globalAfterAnOwnPost(
        index: Int,
        noticeBefore: Boolean = false,
        noticeAfter: Boolean = false,
        check: ComposeUiTest.(global: FakeGlobalTimelineFlow, left: ScrollPlace) -> Unit,
    ) {
        val posts = { rows: IntRange -> rows.map { fakeGlobalPost(id = "g$it", content = "GLOBAL_$it") } }
        val notice = { shown: Boolean -> UpsellDto(soft = true).takeIf { shown } }
        val global =
            FakeGlobalTimelineFlow(
                GlobalTimelineOutcome.Loaded(posts(1..30), "after 30", notice(noticeBefore)),
                loadMorePages = listOf(posts(31..60), posts(30..59)).map { GlobalTimelineOutcome.Loaded(it, null, null) },
            )
        installKoin(extra = module { single<GlobalTimelineFlow> { global } })
        runComposeUiTest {
            var ownPosts by mutableIntStateOf(0)
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}, feedReloadKey = ownPosts) } } }
            awaitTag(NEARBY_TIMELINE_LIST_TAG)
            openFeed(TAB_GLOBAL, GLOBAL_TIMELINE_LIST_TAG)
            scrollInto(GLOBAL_TIMELINE_LIST_TAG, 28)
            assertEquals(1, global.loadMoreCalls.size, "precondition: two loaded pages")
            onNodeWithTag(GLOBAL_TIMELINE_LIST_TAG).performScrollToIndex(0)
            val left = if (index == 0) placeOf(GLOBAL_TIMELINE_LIST_TAG) else scrollInto(GLOBAL_TIMELINE_LIST_TAG, index)
            openFeed(TAB_SEKITAR, NEARBY_TIMELINE_LIST_TAG)

            global.outcome =
                GlobalTimelineOutcome.Loaded(
                    listOf(fakeGlobalPost(id = "own", content = "OWN_1")) + posts(1..29),
                    "after 29",
                    notice(noticeAfter),
                )
            val answer = CompletableDeferred<Unit>()
            global.firstPageGate = answer
            ownPosts++
            waitForIdle()
            openFeed(TAB_GLOBAL, GLOBAL_TIMELINE_LIST_TAG)
            // As on a device: the feed is on screen with its old rows while the reload is on its way.
            runOnIdle { answer.complete(Unit) }
            waitForIdle()

            assertEquals(2, global.loadInvocationCount, "the first page is loaded again")
            check(global, left)
        }
    }

    @Test
    fun anOwnPost_keepsTheOtherFeed_withinItsFirstPage() =
        globalAfterAnOwnPost(index = 12) { _, left -> assertEquals(left, placeOf(GLOBAL_TIMELINE_LIST_TAG)) }

    // The feed with and without the notice is one list. As two, the reload would start a new one at the top.
    @Test
    fun anOwnPost_thatBringsTheReadCapNotice_keepsTheOtherFeed() =
        globalAfterAnOwnPost(index = 12, noticeAfter = true) { _, left ->
            assertEquals(left, placeOf(GLOBAL_TIMELINE_LIST_TAG))
            onNodeWithTag(GLOBAL_TIMELINE_LIST_TAG).performScrollToIndex(0)
            onNodeWithText(READ_CAP_NOTICE).assertIsDisplayed()
        }

    @Test
    fun anOwnPost_thatTakesTheReadCapNoticeAway_keepsTheOtherFeed() =
        globalAfterAnOwnPost(index = 12, noticeBefore = true) { _, left ->
            assertEquals(left, placeOf(GLOBAL_TIMELINE_LIST_TAG))
            onNodeWithTag(GLOBAL_TIMELINE_LIST_TAG).performScrollToIndex(0)
            onNodeWithText(READ_CAP_NOTICE).assertDoesNotExist()
        }

    @Test
    fun anOwnPost_thatBringsTheReadCapNotice_showsBothAtTheTop() =
        globalAfterAnOwnPost(index = 0, noticeAfter = true) { _, _ ->
            assertTrue(isAtTop(GLOBAL_TIMELINE_LIST_TAG))
            onNodeWithText(READ_CAP_NOTICE).assertIsDisplayed()
            assertEquals("OWN_1", placeOf(GLOBAL_TIMELINE_LIST_TAG).row)
        }

    // Accepted limit (design D7): the feed ends at the last row of its first page and loads on from there.
    @Test
    fun anOwnPost_bringsTheOtherFeed_toTheEndOfItsFirstPage_whenItWasFurtherDown() =
        globalAfterAnOwnPost(index = 45) { global, left ->
            assertEquals("GLOBAL_46", left.row, "precondition: past the first page")
            assertEquals("GLOBAL_29", placeOf(GLOBAL_TIMELINE_LIST_TAG).row)
            assertEquals(listOf("after 30", "after 29"), global.loadMoreCalls)
            assertEquals(left, scrollInto(GLOBAL_TIMELINE_LIST_TAG, 46))
        }

    // The end of the old rows is also the end of the new ones, so the user does not arrive there by scrolling.
    @Test
    fun anOwnPost_whileTheOtherFeedIsAtItsVeryEnd_stillLoadsTheNextPage() =
        globalAfterAnOwnPost(index = 59) { global, _ ->
            assertEquals(listOf("after 30", "after 29"), global.loadMoreCalls)
        }

    @Test
    fun notifikasiPesanAndProfil_keepTheirPosition() {
        for ((navTag, listTag) in sectionLists) {
            installLongLists()
            runComposeUiTest {
                openShell()
                openSection(navTag, listTag)
                val left = scrollInto(listTag, 12)
                openSection(SHELL_NAV_HOME_TAG, NEARBY_TIMELINE_LIST_TAG)
                openSection(navTag, listTag)
                assertEquals(left, placeOf(listTag))
            }
        }
    }

    @Test
    fun aNewConversationWhileAway_isShownAtTheTop_orAboveAKeptPosition() {
        for (scrolled in listOf(false, true)) {
            installLongLists()
            runComposeUiTest {
                openShell()
                openSection(SHELL_NAV_CHAT_TAG, CONVERSATION_LIST_TAG)
                val left = if (scrolled) scrollInto(CONVERSATION_LIST_TAG, 12) else placeOf(CONVERSATION_LIST_TAG)
                openSection(SHELL_NAV_HOME_TAG, NEARBY_TIMELINE_LIST_TAG)

                val new = chatItem("new", displayName = "CHAT_99", unread = 1)
                chatFake.outcome = ConversationListOutcome.Loaded(listOf(new) + longChatList, null)
                openSection(SHELL_NAV_CHAT_TAG, CONVERSATION_LIST_TAG)

                assertEquals(2, chatFake.loadInvocationCount, "precondition: the return's re-read landed")
                assertEquals(if (scrolled) left else left.copy(row = "CHAT_99"), placeOf(CONVERSATION_LIST_TAG), "scrolled=$scrolled")
                onNodeWithTag(CONVERSATION_LIST_TAG).performScrollToIndex(0)
                onNodeWithText("CHAT_99").assertExists()
            }
        }
    }

    @Test
    fun aNotificationWhileAway_keepsAUserInTheSecondPageOnTheirRow() {
        installLongLists()
        val signal = NotificationArrivalSignal()
        loadKoinModules(module { single { signal } })
        runComposeUiTest {
            openShell()
            openSection(SHELL_NAV_NOTIFICATIONS_TAG, NOTIFICATIONS_LIST_TAG)
            onNodeWithTag(NOTIFICATIONS_LIST_TAG).performScrollToIndex(20)
            waitForIdle()
            val left = scrollInto(NOTIFICATIONS_LIST_TAG, 33)
            assertEquals("NOTIF_33", left.row, "precondition: in the second page")
            openSection(SHELL_NAV_HOME_TAG, NEARBY_TIMELINE_LIST_TAG)

            val history = (1..60).map { agedNotification(it, readAt = "2026-06-01T00:00:00Z") }
            notifFake.serve(listOf(agedNotification(0)) + history)
            notifFake.unreadCountValue = 1
            signal.onPushReceived()
            waitUntil(timeoutMillis = 5_000) { navBadge(SHELL_NAV_NOTIFICATIONS_TAG) == BADGE_CD }
            openSection(SHELL_NAV_NOTIFICATIONS_TAG, NOTIFICATIONS_LIST_TAG)

            assertEquals(2, notifFake.loadInvocationCount, "precondition: the badge reloaded the list")
            assertEquals(left, placeOf(NOTIFICATIONS_LIST_TAG))
            assertEquals(BADGE_CD, navBadge(SHELL_NAV_NOTIFICATIONS_TAG), "the badge says that something is new above")
            onNodeWithTag(NOTIFICATIONS_LIST_TAG).performScrollToIndex(1)
            assertEquals("NOTIF_0", placeOf(NOTIFICATIONS_LIST_TAG).row)
        }
    }

    @Test
    fun hiddenSections_areNotComposed_andDoNoWork() {
        installLongLists()
        runComposeUiTest {
            openShell()
            scrollInto(NEARBY_TIMELINE_LIST_TAG, 12)
            val notificationReads = notifFake.unreadCountInvocationCount
            val chatReads = chatFake.unreadCountCalls
            for ((navTag, listTag) in sectionLists) {
                openSection(navTag, listTag)
                scrollInto(listTag, 12)
            }
            val reads = allReads()
            mainClock.advanceTimeBy(60_000)
            waitForIdle()

            for (hidden in listOf(NEARBY_TIMELINE_LIST_TAG, NOTIFICATIONS_LIST_TAG, CONVERSATION_LIST_TAG)) {
                onNodeWithTag(hidden).assertDoesNotExist()
            }
            assertEquals(reads, allReads())
            assertEquals(emptyList(), notifFake.markReadIds)
            assertEquals(notificationReads + 1, notifFake.unreadCountInvocationCount, "read once, on leaving Notifikasi")
            assertEquals(chatReads + 1, chatFake.unreadCountCalls, "read once, on leaving Pesan")
        }
    }

    @Test
    fun aConfigurationChange_keepsTheHiddenSections() {
        installLongLists()
        runComposeUiTest {
            var saved: Map<String, List<Any?>>? = null
            lateinit var registry: SaveableStateRegistry
            var shown by mutableStateOf(true)
            setContent {
                if (shown) {
                    registry = remember { SaveableStateRegistry(restoredValues = saved, canBeSaved = { true }) }
                    CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                        KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } }
                    }
                }
            }
            awaitTag(NEARBY_TIMELINE_LIST_TAG)
            openFeed(TAB_GLOBAL, GLOBAL_TIMELINE_LIST_TAG)
            val left = scrollInto(GLOBAL_TIMELINE_LIST_TAG, 12)
            openSection(SHELL_NAV_NOTIFICATIONS_TAG, NOTIFICATIONS_LIST_TAG)

            runOnIdle { saved = registry.performSave() }
            runOnIdle { shown = false }
            waitForIdle()
            runOnIdle { shown = true }
            awaitTag(NOTIFICATIONS_LIST_TAG)
            openSection(SHELL_NAV_HOME_TAG, GLOBAL_TIMELINE_LIST_TAG)

            onNodeWithText(TAB_GLOBAL).assertIsSelected()
            assertEquals(left, placeOf(GLOBAL_TIMELINE_LIST_TAG))
        }
    }

    // Compose finds saved state by a key that includes the hash of the holder's key. The hash of an enum differs per
    // process, so with an enum key Android would restore nothing after it ended the process. No test here can end one.
    @Test
    fun savedSectionsAndFeeds_haveKeysThatSurviveTheProcess() {
        installLongLists()
        runComposeUiTest {
            val registry = SaveableStateRegistry(restoredValues = null, canBeSaved = { true })
            setContent {
                CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                    KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } }
                }
            }
            awaitTag(NEARBY_TIMELINE_LIST_TAG)
            openFeed(TAB_GLOBAL, GLOBAL_TIMELINE_LIST_TAG)
            openSection(SHELL_NAV_PROFILE_TAG, PROFILE_POSTS_LIST_TAG)

            val keys = runOnIdle { registry.performSave() }.values.flatMap(::keysIn)

            assertTrue(keys.containsAll(listOf(Section.Home.name, Section.Profil.name, Tab.Nearby.name, Tab.Global.name)), "$keys")
            assertEquals(emptyList(), keys.filterNot { it is String })
        }
    }

    /** The keys of all maps inside a saved value. */
    private fun keysIn(saved: Any?): List<Any?> =
        when (saved) {
            is Map<*, *> -> saved.keys.toList() + saved.values.flatMap(::keysIn)
            is Iterable<*> -> saved.flatMap(::keysIn)
            else -> emptyList()
        }

    // FaqRoute stands in for the sign-in screen: what counts is that HomeRoute leaves the stack and comes back.
    @Test
    fun aNewSession_startsOnNearbyAtTheTop() {
        installLongLists()
        runComposeUiTest {
            lateinit var backStack: NavBackStack<NavKey>
            setContent { KoinContext { TestNavHost(HomeRoute, onBackStack = { backStack = it }) } }
            awaitTag(NEARBY_TIMELINE_LIST_TAG)
            scrollInto(NEARBY_TIMELINE_LIST_TAG, 7)
            openFeed(TAB_GLOBAL, GLOBAL_TIMELINE_LIST_TAG)
            scrollInto(GLOBAL_TIMELINE_LIST_TAG, 12)
            openSection(SHELL_NAV_PROFILE_TAG, PROFILE_POSTS_LIST_TAG)

            onUi { backStack.replaceAll(FaqRoute) }
            waitForIdle()
            onUi { backStack.replaceAll(HomeRoute) }
            awaitTag(NEARBY_TIMELINE_LIST_TAG)
            waitForIdle()

            onNodeWithTag(SHELL_NAV_HOME_TAG).assertIsSelected()
            onNodeWithText(TAB_SEKITAR, substring = true).assertIsSelected()
            assertTrue(isAtTop(NEARBY_TIMELINE_LIST_TAG))
            openFeed(TAB_GLOBAL, GLOBAL_TIMELINE_LIST_TAG)
            assertTrue(isAtTop(GLOBAL_TIMELINE_LIST_TAG))
        }
    }

    @Test
    fun back_returnsToBerandaAsItWasLeft() {
        installLongLists()
        runComposeUiTest {
            openShell()
            openFeed(TAB_GLOBAL, GLOBAL_TIMELINE_LIST_TAG)
            val left = scrollInto(GLOBAL_TIMELINE_LIST_TAG, 12)
            openSection(SHELL_NAV_NOTIFICATIONS_TAG, NOTIFICATIONS_LIST_TAG)

            pressBack()
            awaitTag(GLOBAL_TIMELINE_LIST_TAG)

            onNodeWithText(TAB_GLOBAL).assertIsSelected()
            assertEquals(left, placeOf(GLOBAL_TIMELINE_LIST_TAG))
        }
    }

    @Test
    fun profil_returnsOnDisukai_withoutALoadingState() {
        installLongLists()
        runComposeUiTest {
            openShell()
            openSection(SHELL_NAV_PROFILE_TAG, PROFILE_POSTS_LIST_TAG)
            // The header fills this small screen, so the tab row has to be scrolled into view.
            onNodeWithTag(PROFILE_POSTS_LIST_TAG).performScrollToNode(hasTestTag(PROFILE_TAB_LIKED_TAG))
            onNodeWithTag(PROFILE_TAB_LIKED_TAG).performClick()
            waitForIdle()
            val left = scrollInto(PROFILE_POSTS_LIST_TAG, 12)
            assertTrue(left.row.startsWith("LIKED"), "precondition: ${left.row}")
            openSection(SHELL_NAV_HOME_TAG, NEARBY_TIMELINE_LIST_TAG)

            ownPosts.gate = CompletableDeferred() // the return's refresh does not land
            openSection(SHELL_NAV_PROFILE_TAG, PROFILE_POSTS_LIST_TAG)

            assertEquals(left, placeOf(PROFILE_POSTS_LIST_TAG))
            onNodeWithTag(PROFILE_POSTS_LIST_TAG).performScrollToNode(hasTestTag(PROFILE_TAB_LIKED_TAG))
            onNodeWithTag(PROFILE_TAB_LIKED_TAG).assertIsSelected()
            onNodeWithTag(PROFILE_POSTS_STATE_TAG).assertDoesNotExist()
        }
    }

    // A tap on the open section scrolls it to the top.
    @Test
    fun aTapOnTheOpenSection_scrollsItToTheTop_withoutARequest() {
        for ((navTag, listTag) in sectionLists) {
            installLongLists()
            runComposeUiTest {
                openShell()
                openSection(navTag, listTag)
                repeat(2) {
                    scrollInto(listTag, 12)
                    val reads = allReads()
                    openSection(navTag, listTag)
                    assertTrue(isAtTop(listTag), "$navTag: tap ${it + 1}")
                    assertEquals(reads, allReads(), navTag)
                }
                assertEquals(emptyList(), notifFake.markReadIds)
            }
        }
    }

    @Test
    fun aTapOnBeranda_scrollsOnlyTheOpenFeed() {
        installLongLists()
        runComposeUiTest {
            openShell()
            val nearby = scrollInto(NEARBY_TIMELINE_LIST_TAG, 7)
            openFeed(TAB_GLOBAL, GLOBAL_TIMELINE_LIST_TAG)
            scrollInto(GLOBAL_TIMELINE_LIST_TAG, 12)
            val reads = allReads()

            openSection(SHELL_NAV_HOME_TAG, GLOBAL_TIMELINE_LIST_TAG)

            onNodeWithText(TAB_GLOBAL).assertIsSelected()
            assertTrue(isAtTop(GLOBAL_TIMELINE_LIST_TAG))
            assertEquals(reads, allReads())
            openFeed(TAB_SEKITAR, NEARBY_TIMELINE_LIST_TAG)
            assertEquals(nearby, placeOf(NEARBY_TIMELINE_LIST_TAG))
        }
    }

    // A second feed can be in the composition: during a swipe, or prepared by the pager. It must not hear the tap.
    @Test
    fun aTapOnBeranda_leavesASecondComposedFeedAlone() {
        installLongLists()
        runComposeUiTest {
            openShell()
            openFeed(TAB_FOLLOWING, FOLLOWING_TIMELINE_LIST_TAG)
            val following = scrollInto(FOLLOWING_TIMELINE_LIST_TAG, 18)
            openFeed(TAB_SEKITAR, NEARBY_TIMELINE_LIST_TAG)
            scrollInto(NEARBY_TIMELINE_LIST_TAG, 7)
            onNodeWithTag(HOME_FEED_PAGER_TAG).performTouchInput {
                down(centerRight)
                repeat(10) { moveBy(Offset(-width * 0.04f, 0f)) }
            }
            awaitTag(FOLLOWING_TIMELINE_LIST_TAG)
            onNodeWithText(TAB_SEKITAR, substring = true).assertIsSelected()

            // The finger is still down on the pager, so the item's action stands in for a second finger.
            onNodeWithTag(SHELL_NAV_HOME_TAG).performSemanticsAction(SemanticsActions.OnClick)
            waitForIdle()

            assertTrue(isAtTop(NEARBY_TIMELINE_LIST_TAG))
            onNodeWithTag(HOME_FEED_PAGER_TAG).performTouchInput {
                repeat(10) { moveBy(Offset(-width * 0.04f, 0f)) }
                up()
            }
            waitForIdle()
            onNodeWithText(TAB_FOLLOWING).assertIsSelected()
            assertEquals(following, placeOf(FOLLOWING_TIMELINE_LIST_TAG))
        }
    }

    @Test
    fun aTapThatOpensASection_doesNotScrollIt() {
        installLongLists()
        runComposeUiTest {
            openShell()
            openSection(SHELL_NAV_CHAT_TAG, CONVERSATION_LIST_TAG)
            val left = scrollInto(CONVERSATION_LIST_TAG, 12)
            repeat(3) { openSection(SHELL_NAV_NOTIFICATIONS_TAG, NOTIFICATIONS_LIST_TAG) }

            openSection(SHELL_NAV_CHAT_TAG, CONVERSATION_LIST_TAG)

            assertEquals(left, placeOf(CONVERSATION_LIST_TAG))
        }
    }

    @Test
    fun aTapOnAnOpenEmptySection_doesNothing() {
        installKoin(notifOutcome = NotificationsOutcome.Loaded(emptyList(), null))
        runComposeUiTest {
            openShell()
            onNodeWithTag(SHELL_NAV_NOTIFICATIONS_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(NOTIF_EMPTY).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SHELL_NAV_NOTIFICATIONS_TAG).performClick()
            waitForIdle()
            onNodeWithText(NOTIF_EMPTY).assertExists()
            assertEquals(1, notifFake.loadInvocationCount)
        }
    }

    // chat-bottom-nav-section design D6: the shell forwards its Pesan count, so a rise re-reads the open list.
    @Test
    fun aChatCountRiseWhilePesanIsOpen_reReadsTheList() {
        val signal = NotificationArrivalSignal()
        val chats =
            FakeConversationsFlow(outcome = ConversationListOutcome.Loaded(listOf(chatItem("c1", unread = 1)), null)).apply {
                unreadCount = 1
            }
        installKoin(chats = chats, extra = module { single { signal } })
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SHELL_NAV_CHAT_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Dewi Lestari").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, chats.loadInvocationCount)

            chats.outcome =
                ConversationListOutcome.Loaded(
                    listOf(chatItem("c2", displayName = "Rina Kusuma", username = "rina_jkt", unread = 1), chatItem("c1", unread = 1)),
                    null,
                )
            chats.unreadCount = 2
            signal.onPushReceived()

            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Rina Kusuma").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(2, chats.loadInvocationCount, "one silent re-read")
            onNodeWithText(CHAT_LOADING).assertDoesNotExist()
        }
    }

    // The twin of aBadgeLitWhileAway_reloadsTheNotifikasiListOnEntry: the entry's resume re-read and the count report
    // race, and the list is read exactly once more.
    @Test
    fun aChatCountRisenWhileAway_reReadsOnceOnEnteringPesan() {
        val signal = NotificationArrivalSignal()
        val chats = FakeConversationsFlow(outcome = ConversationListOutcome.Loaded(emptyList(), null)).apply { unreadCount = 0 }
        installKoin(chats = chats, extra = module { single { signal } })
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SHELL_NAV_CHAT_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_LIST_HEADER_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SHELL_NAV_HOME_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }

            chats.outcome = ConversationListOutcome.Loaded(listOf(chatItem("c1", unread = 1)), null)
            chats.unreadCount = 1
            signal.onPushReceived()
            waitUntil(timeoutMillis = 5_000) {
                navBadge(SHELL_NAV_CHAT_TAG) == chatA11y(1)
            }

            onNodeWithTag(SHELL_NAV_CHAT_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Dewi Lestari").fetchSemanticsNodes().isNotEmpty() }
            waitForIdle()
            assertEquals(2, chats.loadInvocationCount, "the first load and exactly one read on entry")
        }
    }

    @Test
    fun selectingNotifikasi_swapsBodyToNotificationsScreen() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SHELL_NAV_NOTIFICATIONS_TAG).performClick()
            // The NotificationsScreen rendered (its row copy shows); the Home feed is gone.
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(NOTIF_COPY, substring = true).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(NEARBY_TIMELINE_LIST_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun selectingProfil_swapsBodyToSelfProfile() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SHELL_NAV_PROFILE_TAG).performClick()
            // The live self profile renders (mobile-profile) — its follower count node appears; the Home
            // feed is gone. (The old "Profil segera hadir." placeholder is removed.)
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_FOLLOWERS_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(NEARBY_TIMELINE_LIST_TAG).assertDoesNotExist()
        }
    }

    // mobile-settings (#288) — the self-profile section's settings gear is the Settings surface's entry
    // point: tapping it invokes the hoisted onOpenSettings (the appEntryProvider wires this to a
    // SettingsRoute push). Targets the gear by test tag (the "Profil" header title now collides with the
    // bottom-nav "Profil" label while the section is active, so text lookups would be ambiguous).
    @Test
    fun profilSection_settingsGear_invokesOnOpenSettings() {
        installKoin()
        runComposeUiTest {
            var settingsOpens = 0
            setContent {
                KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}, onOpenSettings = { settingsOpens++ }) } }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SHELL_NAV_PROFILE_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_SETTINGS_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PROFILE_SETTINGS_TAG).performClick()
            assertEquals(1, settingsOpens, "the Profil section's settings gear invokes onOpenSettings (→ SettingsRoute push)")
        }
    }

    // mobile-following-timeline-screen — the Home section's Following tab now renders the LIVE feed
    // (was a deferred placeholder) under the shell.
    @Test
    fun homeSection_followingTab_showsLiveFeed() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(TAB_FOLLOWING).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(FOLLOWING_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(FOLLOWING_TIMELINE_LIST_TAG).assertExists()
            onNodeWithText("FOLLOWING_POST").assertExists()
            assertEquals(1, followingFake.loadInvocationCount, "the live Following feed fetches once on first show")
        }
    }

    @Test
    fun fab_isIconOnly_onHomeSectionOnly() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            // Home section → icon-only FAB present (asserted via contentDescription; no visible text label).
            onNodeWithContentDescription(FAB_POST).assertExists()
            // Notifikasi section → FAB absent.
            onNodeWithTag(SHELL_NAV_NOTIFICATIONS_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(NOTIF_COPY, substring = true).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithContentDescription(FAB_POST).assertDoesNotExist()
            // Profil section → FAB absent.
            onNodeWithTag(SHELL_NAV_PROFILE_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_FOLLOWERS_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithContentDescription(FAB_POST).assertDoesNotExist()
        }
    }

    @Test
    fun badge_shownWhenUnreadCountPositive() {
        installKoin(unreadCount = 4)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) {
                navBadge(SHELL_NAV_NOTIFICATIONS_TAG) == BADGE_CD
            }
            assertEquals(
                BADGE_CD,
                navBadge(SHELL_NAV_NOTIFICATIONS_TAG),
                "the unread badge is shown when count > 0",
            )
        }
    }

    // Nothing in the bar is text but a badge, so a large font must not make it taller or an item too small to hit.
    @Test
    fun bottomBar_isAsHighAtTheLargestFont_andEveryItemIsBigEnough() {
        for (fontScale in listOf(1f, 2f)) {
            runComposeUiTest {
                setContent {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                        NearYouTheme {
                            Box(Modifier.width(320.dp).testTag("bar")) {
                                SectionBar(Section.Home, onSelect = {}, bars = rememberHidingBars(), chatUnreadCount = 120)
                            }
                        }
                    }
                }
                onNodeWithTag("bar").assertHeightIsEqualTo(48.dp)
                listOf(SHELL_NAV_HOME_TAG, SHELL_NAV_SEARCH_TAG, SHELL_NAV_NOTIFICATIONS_TAG, SHELL_NAV_CHAT_TAG, SHELL_NAV_PROFILE_TAG)
                    .forEach { onNodeWithTag(it).assertHeightIsEqualTo(48.dp).assertWidthIsAtLeast(48.dp) }
            }
        }
    }

    @Test
    fun badge_hiddenWhenUnreadCountZero() {
        installKoin(unreadCount = 0)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(
                null,
                navBadge(SHELL_NAV_NOTIFICATIONS_TAG),
                "the unread badge is absent when count == 0",
            )
        }
    }

    // mobile-notifications-live-unread-badge — the shell forwards ON_RESUME to the VM: the first resume (the
    // shell's first composition) is covered by the construction read, a background → foreground return
    // re-reads. Drives a real LifecycleRegistry (the ProfileScreenTest / NearbyLocationGateScreenTest idiom).
    @Test
    fun badge_reReadsOnLifecycleResume_skippingTheFirstResume() {
        installKoin(unreadCount = 4)
        val owner =
            object : LifecycleOwner {
                val registry = LifecycleRegistry.createUnsafe(this)

                override val lifecycle: Lifecycle get() = registry
            }
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } }
                }
            }
            owner.registry.currentState = Lifecycle.State.RESUMED
            waitUntil(timeoutMillis = 5_000) {
                navBadge(SHELL_NAV_NOTIFICATIONS_TAG) == BADGE_CD
            }
            assertEquals(1, notifFake.unreadCountInvocationCount, "the construction read only — the first resume is skipped")

            // The user read everything elsewhere, backgrounded the app, and came back.
            notifFake.unreadCountValue = 0
            owner.registry.currentState = Lifecycle.State.STARTED
            owner.registry.currentState = Lifecycle.State.RESUMED
            waitUntil(timeoutMillis = 5_000) {
                navBadge(SHELL_NAV_NOTIFICATIONS_TAG) == null
            }
            assertEquals(2, notifFake.unreadCountInvocationCount, "the foreground return re-read the count once")
        }
    }

    // mobile-design-system § "Bottom-bar icons and tab labels are readable in both states".
    @Test
    fun barColors_areReadableOnTheirBackground() {
        for (dark in listOf(false, true)) {
            lateinit var colors: ColorScheme
            runComposeUiTest {
                setContent { NearYouTheme(darkTheme = dark) { colors = MaterialTheme.colorScheme } }
                waitForIdle()
            }
            // The icons and the open tab, the other tabs, the radius.
            listOf(colors.onSurface, colors.onSurfaceVariant, colors.primary).forEach {
                val contrast = wcagContrast(it, colors.surface)
                assertTrue(contrast >= MIN_LABEL_CONTRAST, "dark=$dark: $contrast < $MIN_LABEL_CONTRAST")
            }
        }
    }

    @Test
    fun returningToHomeSection_doesNotReFetchTheFeeds() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, nearbyFake.loadInvocationCount, "Nearby loads once on first show")

            // Home → Notifikasi → Home: the Home feeds are not torn down + re-fetched.
            onNodeWithTag(SHELL_NAV_NOTIFICATIONS_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(NOTIF_COPY, substring = true).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SHELL_NAV_HOME_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, nearbyFake.loadInvocationCount, "returning to Home must not re-fetch the Nearby feed (VM retained)")
        }
    }

    @Test
    fun returningToNotifikasiSection_doesNotReFetch() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }

            // First Notifikasi entry loads the inbox once.
            onNodeWithTag(SHELL_NAV_NOTIFICATIONS_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(NOTIF_COPY, substring = true).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, notifFake.loadInvocationCount, "the inbox loads once on first Notifikasi composition")

            // Notifikasi → Home → Notifikasi: the shell-scoped VM survived (no re-fetch).
            onNodeWithTag(SHELL_NAV_HOME_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SHELL_NAV_NOTIFICATIONS_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(NOTIF_COPY, substring = true).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, notifFake.loadInvocationCount, "returning to Notifikasi must not re-fetch (the shell-scoped VM is retained)")
        }
    }

    // STG-45 (b), the STG-7 staging-smoke reproduction: the inbox was visited while empty, a notification
    // arrived while the user was on Home (the resume re-read lit the badge), and opening Notifikasi still showed
    // "Belum ada notifikasi" until a manual pull-to-refresh. The shell forwards its count, so the rise reloads.
    @Test
    fun aBadgeLitWhileAway_reloadsTheNotifikasiListOnEntry() {
        installKoin(notifOutcome = NotificationsOutcome.Loaded(emptyList(), null), unreadCount = 0)
        val owner =
            object : LifecycleOwner {
                val registry = LifecycleRegistry.createUnsafe(this)

                override val lifecycle: Lifecycle get() = registry
            }
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } }
                }
            }
            owner.registry.currentState = Lifecycle.State.RESUMED
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SHELL_NAV_NOTIFICATIONS_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(NOTIF_EMPTY).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SHELL_NAV_HOME_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }

            // A notification lands server-side; the app returns to the foreground and the re-read lights the badge.
            notifFake.outcome = NotificationsOutcome.Loaded(listOf(fakeNotification(type = "post_liked")), null)
            notifFake.unreadCountValue = 1
            owner.registry.currentState = Lifecycle.State.STARTED
            owner.registry.currentState = Lifecycle.State.RESUMED
            waitUntil(timeoutMillis = 5_000) {
                navBadge(SHELL_NAV_NOTIFICATIONS_TAG) == BADGE_CD
            }

            onNodeWithTag(SHELL_NAV_NOTIFICATIONS_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(NOTIF_COPY, substring = true).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(NOTIF_EMPTY).assertDoesNotExist()
            assertEquals(2, notifFake.loadInvocationCount, "entering with a risen badge re-fetched once, no pull-to-refresh")
        }
    }

    // mobile-home-tab-host § "A sideways swipe on a section opens nothing": the lifted finger opened the row.
    @Test
    fun aSidewaysSwipeOnARow_opensNothing_andATapStillDoes() {
        installKoin(chats = FakeConversationsFlow(outcome = ConversationListOutcome.Loaded(listOf(chatItem("c1")), null)))
        val opened = mutableListOf<String>()
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme { AppShellScreen(onOpenComposer = {}, onOpenChatThread = { id, _, _, _ -> opened += id }) }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SHELL_NAV_NOTIFICATIONS_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(NOTIF_COPY, substring = true).fetchSemanticsNodes().isNotEmpty() }
            val notification = onNode(hasText(NOTIF_COPY, substring = true) and hasClickAction())
            listOf(80.dp, (-80).dp).forEach { dx -> notification.performTouchInput { swipe(center, center + Offset(dx.toPx(), 0f)) } }
            waitForIdle()
            notification.performTouchInput {
                down(center)
                listOf(80.dp, (-80).dp).forEach { moveBy(Offset(it.toPx(), 0f)) }
                up()
            }
            waitForIdle()
            assertEquals(emptyList(), notifFake.markReadIds.toList(), "a swipe is not a tap, not even back to where it began")
            notification.performClick()
            waitUntil(timeoutMillis = 5_000) { notifFake.markReadIds.size == 1 }

            onNodeWithTag(SHELL_NAV_CHAT_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(CONVERSATION_ROW_TAG).performTouchInput { swipe(center, center + Offset(80.dp.toPx(), 0f)) }
            waitForIdle()
            assertEquals(emptyList(), opened)
            onNodeWithTag(CONVERSATION_ROW_TAG).performClick()
            waitForIdle()
            assertEquals(listOf("c1"), opened)
        }
    }

    // A thumb moves in an arc: it starts more sideways than vertical. The list must still take it.
    @Test
    fun aSlantedThumbMovement_stillScrollsTheList_andOpensNothing() {
        installKoin()
        notifFake.serve((1..60).map { agedNotification(it) })
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            openSection(SHELL_NAV_NOTIFICATIONS_TAG, NOTIFICATIONS_LIST_TAG)
            assertEquals("NOTIF_1", placeOf(NOTIFICATIONS_LIST_TAG).row, "precondition: at the top")
            onNodeWithTag(NOTIFICATIONS_LIST_TAG).performTouchInput {
                down(center)
                // First past the touch slop sideways only, then mostly up.
                val slop = viewConfiguration.touchSlop
                moveBy(Offset(-1.2f * slop, -0.8f * slop))
                repeat(5) { moveBy(Offset(-0.5f * slop, -40.dp.toPx())) }
                up()
            }
            waitForIdle()
            assertNotEquals("NOTIF_1", placeOf(NOTIFICATIONS_LIST_TAG).row)
            assertEquals(emptyList(), notifFake.markReadIds.toList())
        }
    }

    // ---- the bars hide while a feed is read (compact-shell-bars) ----

    /** Drags the list by [distance] beyond the touch slop (negative = down the list) and lifts the finger at rest. */
    private fun ComposeUiTest.dragList(
        listTag: String,
        distance: Dp,
        lift: Boolean = true,
    ) {
        onNodeWithTag(listTag).performTouchInput {
            down(center)
            val direction = if (distance > 0.dp) 1 else -1
            moveBy(Offset(0f, direction * viewConfiguration.touchSlop))
            repeat(8) { moveBy(Offset(0f, distance.toPx() / 8)) }
            // No speed is left for a fling.
            advanceEventTime(500)
            if (lift) up()
        }
        waitForIdle()
    }

    private fun ComposeUiTest.assertBarsShown() {
        onNodeWithTag(SHELL_TOP_APP_BAR_TAG).assertIsDisplayed().assertTopPositionInRootIsEqualTo(0.dp)
        onNodeWithText(TAB_GLOBAL).assertIsDisplayed().assertTopPositionInRootIsEqualTo(48.dp)
        val window = onRoot().getUnclippedBoundsInRoot().bottom
        assertEquals(window, onNodeWithTag(SHELL_NAV_HOME_TAG).assertIsDisplayed().getUnclippedBoundsInRoot().bottom)
    }

    private fun ComposeUiTest.assertBarsHidden() {
        onNodeWithTag(SHELL_TOP_APP_BAR_TAG).assertIsNotDisplayed()
        onNodeWithText(TAB_GLOBAL).assertIsNotDisplayed()
        onNodeWithTag(SHELL_NAV_HOME_TAG).assertIsNotDisplayed()
    }

    @Test
    fun scrollingDown_hidesTheBars_andGivesTheirRoomToTheFeed() {
        installLongLists()
        runComposeUiTest {
            openShell()
            assertBarsShown()
            dragList(NEARBY_TIMELINE_LIST_TAG, (-130).dp)
            assertBarsHidden()
            val window = onRoot().getUnclippedBoundsInRoot()
            assertEquals(window, onNodeWithTag(NEARBY_TIMELINE_LIST_TAG).getUnclippedBoundsInRoot())
            val composer = onNodeWithContentDescription(FAB_POST).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertEquals(window.bottom - 16.dp, composer.bottom)
        }
    }

    // The list's viewport moves with the bars. The post under the finger must still move exactly as far as the finger.
    @Test
    fun postsFollowTheFinger_whileTheBarsMove() {
        installLongLists()
        runComposeUiTest {
            openShell()
            val post = onNodeWithText("NEARBY_2")
            val start = post.getUnclippedBoundsInRoot().top
            dragList(NEARBY_TIMELINE_LIST_TAG, (-40).dp, lift = false)
            assertEquals((start - 40.dp).value, post.getUnclippedBoundsInRoot().top.value, 1f)
            assertEquals(-40f, onNodeWithTag(SHELL_TOP_APP_BAR_TAG).getUnclippedBoundsInRoot().top.value, 1f)
            assertEquals(48f - 40f, onNodeWithText(TAB_GLOBAL).getUnclippedBoundsInRoot().top.value, 1f)
        }
    }

    @Test
    fun scrollingUp_bringsTheBarsBack_beforeTheListMoves() {
        installLongLists()
        runComposeUiTest {
            openShell()
            onNodeWithTag(NEARBY_TIMELINE_LIST_TAG).performScrollToIndex(12)
            dragList(NEARBY_TIMELINE_LIST_TAG, (-200).dp)
            assertBarsHidden()
            val before = placeOf(NEARBY_TIMELINE_LIST_TAG)
            dragList(NEARBY_TIMELINE_LIST_TAG, 96.dp)
            assertBarsShown()
            assertEquals(before.row, placeOf(NEARBY_TIMELINE_LIST_TAG).row)
        }
    }

    @Test
    fun halfHiddenBars_finishInTheLastDirection() {
        installLongLists()
        runComposeUiTest {
            openShell()
            dragList(NEARBY_TIMELINE_LIST_TAG, (-30).dp)
            assertBarsHidden()
            dragList(NEARBY_TIMELINE_LIST_TAG, 30.dp)
            assertBarsShown()
        }
    }

    @Test
    fun theBarsReturn_onAnotherFeed_onATapOnBeranda_andOnAnotherSection() {
        installLongLists()
        runComposeUiTest {
            openShell()
            dragList(NEARBY_TIMELINE_LIST_TAG, (-130).dp)
            assertBarsHidden()
            onNodeWithTag(HOME_FEED_PAGER_TAG).performTouchInput { swipeLeft() }
            awaitTag(FOLLOWING_TIMELINE_LIST_TAG)
            waitForIdle()
            assertBarsShown()

            dragList(FOLLOWING_TIMELINE_LIST_TAG, (-30).dp, lift = false)
            // The bar is half visible under the finger that is still down.
            onNodeWithTag(SHELL_NAV_HOME_TAG).performSemanticsAction(SemanticsActions.OnClick)
            waitForIdle()
            assertBarsShown()
            onNodeWithTag(FOLLOWING_TIMELINE_LIST_TAG).performTouchInput { up() }
            waitForIdle()

            dragList(FOLLOWING_TIMELINE_LIST_TAG, (-130).dp)
            onNodeWithTag(SHELL_NAV_CHAT_TAG).performSemanticsAction(SemanticsActions.OnClick)
            awaitTag(CONVERSATION_LIST_TAG)
            onNodeWithTag(SHELL_NAV_CHAT_TAG).assertIsDisplayed()
        }
    }

    @Test
    fun theBarsReturn_whenTheFeedShowsNoList() {
        installLongLists()
        runComposeUiTest {
            openShell()
            openFeed(TAB_GLOBAL, GLOBAL_TIMELINE_LIST_TAG)
            // A refresh that fails while the viewer reads on: the error takes the list's place.
            val answer = CompletableDeferred<Unit>()
            globalFake.firstPageGate = answer
            globalFake.outcome = GlobalTimelineOutcome.NetworkError
            onNodeWithTag(GLOBAL_TIMELINE_LIST_TAG).performTouchInput { swipeDown() }
            waitUntil(timeoutMillis = 5_000) { globalFake.loadInvocationCount == 2 }
            dragList(GLOBAL_TIMELINE_LIST_TAG, (-130).dp)
            assertBarsHidden()
            answer.complete(Unit)
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("GLOBAL_", substring = true).fetchSemanticsNodes().isEmpty() }
            waitForIdle()
            assertBarsShown()
        }
    }

    @Test
    @Config(sdk = [33], qualifiers = "w360dp-h891dp")
    fun aShortFeed_keepsTheBars() {
        installKoin()
        runComposeUiTest {
            openShell()
            dragList(NEARBY_TIMELINE_LIST_TAG, (-130).dp)
            assertBarsShown()
        }
    }

    @Test
    fun aScreenReader_keepsTheBars() {
        installLongLists()
        val accessibility = RuntimeEnvironment.getApplication().getSystemService(AccessibilityManager::class.java)
        shadowOf(accessibility).setTouchExplorationEnabled(true)
        runComposeUiTest {
            openShell()
            dragList(NEARBY_TIMELINE_LIST_TAG, (-130).dp)
            assertBarsShown()
        }
    }

    @Test
    fun theOtherSections_keepTheirBar() {
        for ((navTag, listTag) in sectionLists) {
            installLongLists()
            runComposeUiTest {
                openShell()
                openSection(navTag, listTag)
                dragList(listTag, (-130).dp)
                onNodeWithTag(navTag).assertIsDisplayed()
            }
        }
    }

    // #753: with hidden bars too, a sideways movement opens nothing and an arc still scrolls.
    @Test
    fun withHiddenBars_aSidewaysSwipeOpensNothing_andASlantedOneScrolls() {
        installLongLists()
        val opened = mutableListOf<String>()
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}, onOpenPost = { opened += it.postId }) } }
            }
            awaitTag(NEARBY_TIMELINE_LIST_TAG)
            dragList(NEARBY_TIMELINE_LIST_TAG, (-130).dp)
            assertBarsHidden()
            onNodeWithTag(NEARBY_TIMELINE_LIST_TAG).performTouchInput { swipe(center, center + Offset(80.dp.toPx(), 0f)) }
            waitForIdle()
            val before = placeOf(NEARBY_TIMELINE_LIST_TAG)
            onNodeWithTag(NEARBY_TIMELINE_LIST_TAG).performTouchInput {
                down(center)
                val slop = viewConfiguration.touchSlop
                moveBy(Offset(-0.8f * slop, -1.2f * slop))
                repeat(5) { moveBy(Offset(-0.5f * slop, -40.dp.toPx())) }
                up()
            }
            waitForIdle()
            assertNotEquals(before, placeOf(NEARBY_TIMELINE_LIST_TAG))
            assertEquals(emptyList(), opened)
        }
    }

    // mobile-fcm-token-registration: iOS has no token without permission, which can appear while the app is away.
    @Test
    fun pushToken_isAskedAgainOnResume_onlyWhileThereWasNone() {
        val tokens = FakeFcmTokenProvider(token = null)
        val outcomes = mutableListOf<String>()
        installKoin(extra = module { single { fakeFcmTokenRegistrar(tokens) { outcomes += it } } })
        val owner =
            object : LifecycleOwner {
                val registry = LifecycleRegistry.createUnsafe(this)

                override val lifecycle: Lifecycle get() = registry
            }

        fun comeBack() {
            owner.registry.currentState = Lifecycle.State.STARTED
            owner.registry.currentState = Lifecycle.State.RESUMED
        }
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } }
                }
            }
            owner.registry.currentState = Lifecycle.State.RESUMED
            waitUntil(timeoutMillis = 5_000) { outcomes.size == 1 }
            assertTrue("no_token" in outcomes.single(), "$outcomes")
            tokens.token = "tok-1"
            comeBack()
            comeBack() // e.g. a system prompt answered while the first registration is still on its way
            // The request answers off the main thread; its outcome lands on the main looper.
            waitUntil(timeoutMillis = 5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                outcomes.size == 2
            }
            assertTrue("registered" in outcomes.last().substringAfter("outcome="), "$outcomes")
            comeBack()
            waitForIdle()
            assertEquals(2, tokens.currentTokenCalls, "a registered device is left alone")
        }
    }

    // mobile-profile: selecting Profil renders the live self profile via the ProfileFlow seam (faked
    // here) — its profile read does NOT touch the shared notifications HttpClient. A recording MockEngine
    // backs the shell's real NotificationsRepository; selecting Profil captures NO new request on it (the
    // section does not trigger a notifications fetch). Nearby/Global stay fakes (no feed fetch for Profil).
    @Test
    fun profilSection_issuesNoNotificationsFetch() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        val recordedPaths = mutableListOf<String>()
        val jsonHeaders = headersOf("Content-Type", "application/json")
        val httpClient =
            HttpClientFactory.create(
                installTimeouts = false,
                apiBaseUrl = "http://test.local",
                tokenStore = InMemoryTokenStore(),
                sessionInvalidator = SessionInvalidator(InMemoryTokenStore()),
                engine =
                    MockEngine {
                        respond("""{"count":0}""", HttpStatusCode.OK, jsonHeaders)
                    },
                installLogging = false,
                nowMillis = { 0L },
            )
        // Record on the calling (main) thread as each request is sent, not in the MockEngine handler: the handler
        // runs on an IO thread, so a record there can land after the asserts below, making the baseline miss the
        // composition request (a false failure) or the "no new request" guard pass vacuously (#607 sweep).
        httpClient.plugin(HttpSend).intercept { request ->
            recordedPaths += request.url.build().encodedPath
            execute(request)
        }
        nearbyFake = FakeNearbyTimelineFlow(NearbyTimelineOutcome.Loaded(emptyList(), null, null))
        globalFake = FakeGlobalTimelineFlow(GlobalTimelineOutcome.Loaded(emptyList(), null, null))
        startKoin {
            modules(
                module {
                    single<NearbyTimelineFlow> { nearbyFake }
                    single<GlobalTimelineFlow> { globalFake }
                    single<LikeFlow> { FakeLikeFlow() }
                    single<ReportSubmitter> { FakeReportSubmitter() }
                    single<BlockSubmitter> { FakeBlockSubmitter() }
                    single<PostDeleteRepository> { FakePostDeleteBackend().repository }
                    // The shell's real notifications graph over the recording MockEngine (the badge's
                    // unread-count request is captured here). The deep-link resolution clients reuse the
                    // recording client; they are not exercised by these shell tests.
                    // A fake: the Pesan badge read must not add a path to the recorded notifications client.
                    single<ConversationsFlow> { FakeConversationsFlow() }
                    single<NotificationsFlow> {
                        NotificationsRepository(
                            NotificationsApiClient(httpClient),
                            SinglePostApiClient(httpClient),
                            ProfileApiClient(httpClient),
                            ConversationsApiClient(httpClient),
                        )
                    }
                    // The Profil section's profile read goes through this fake ProfileFlow (NOT the
                    // recording HttpClient), so selecting Profil adds no path to recordedPaths.
                    single<ProfileFlow> {
                        FakeProfileFlow(profileOutcome = ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile(isSelf = true)))
                    }
                    single<SelfUserIdProvider> { FakeSelfUserId() }
                    // profile-post-tabs: the Profil section's Postingan list reads through this fake seam.
                    single<ProfilePostsFlow> { FakeProfilePostsFlow() }
                    single { fakeFcmTokenRegistrar() }
                    single<LocationPermissionController> {
                        FakeLocationPermissionController(current = LocationPermissionStatus.GRANTED)
                    }
                },
            )
        }
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            // Baseline AFTER the one-shot badge unread-count request (fired from the shell VM's init on composition).
            waitUntil(timeoutMillis = 30_000) { recordedPaths.isNotEmpty() }
            val pathsAfterCompose = recordedPaths.toList()

            onNodeWithTag(SHELL_NAV_PROFILE_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_FOLLOWERS_TAG).fetchSemanticsNodes().isNotEmpty() }

            assertEquals(
                pathsAfterCompose,
                recordedPaths.toList(),
                "selecting Profil captures NO new request on the notifications HttpClient (its profile read uses the ProfileFlow seam)",
            )
        }
    }

    // ---- the Home-section centered brand-logo app bar (mobile-timeline-card-redesign, mockup 1/19) ----

    // mobile-home-tab-host § "Home section shows the centered brand-logo app bar" — the shell Scaffold's
    // topBar renders the logo with the app-name contentDescription (light scheme → light asset tag).
    @Test
    fun homeSection_showsTheCenteredBrandLogoAppBar() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithContentDescription(APP_NAME).assertExists()
            onNodeWithTag(TOP_BAR_LOGO_LIGHT_TAG, useUnmergedTree = true).assertExists()
        }
    }

    // mobile-home-tab-host § "Logo asset follows the active scheme" — under the night configuration
    // (isSystemInDarkTheme() = true, the SignInScreen idiom NearYouTheme also defaults to) the dark
    // logo variant renders.
    @Test
    @Config(sdk = [33], qualifiers = "night")
    fun homeSection_underTheDarkScheme_usesTheDarkLogoAsset() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(TOP_BAR_LOGO_DARK_TAG, useUnmergedTree = true).assertExists()
            onNodeWithTag(TOP_BAR_LOGO_LIGHT_TAG, useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test
    fun otherSections_renderNoLogoBar() {
        installKoin(extra = module { single<SearchFlow> { FakeSearchFlow() } })
        runComposeUiTest {
            openShell()
            onNodeWithTag(SHELL_TOP_APP_BAR_TAG).assertExists()
            otherSections.forEach { (navTag, bodyTag) ->
                openSection(navTag, bodyTag)
                onNodeWithTag(SHELL_TOP_APP_BAR_TAG).assertDoesNotExist()
            }
        }
    }

    // mobile-design-system § "The feed surface applies the system-bar inset exactly once under the
    // shell app bar" — the tab row sits flush BELOW the app-bar logo (no nested Scaffold re-adds a
    // status-bar-height gap; the single shell Scaffold positions both).
    @Test
    fun feedTabRow_sitsBelowTheShellAppBar_insetsAppliedOnce() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            val logoBottom =
                onNodeWithTag(TOP_BAR_LOGO_LIGHT_TAG, useUnmergedTree = true)
                    .getUnclippedBoundsInRoot().bottom
            val tabTop = onNodeWithText(TAB_SEKITAR, substring = true).getUnclippedBoundsInRoot().top
            assertTrue(
                tabTop >= logoBottom,
                "the feed tab row must sit below the shell app bar (tabTop=$tabTop, logoBottom=$logoBottom)",
            )
        }
    }
}
