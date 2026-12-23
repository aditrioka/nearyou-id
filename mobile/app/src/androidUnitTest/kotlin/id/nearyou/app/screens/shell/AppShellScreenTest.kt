package id.nearyou.app.screens.shell

import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsSelected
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
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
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
import id.nearyou.app.notifications.fakeNotification
import id.nearyou.app.post.SinglePostApiClient
import id.nearyou.app.profile.FakeProfileFlow
import id.nearyou.app.profile.ProfileApiClient
import id.nearyou.app.profile.ProfileFlow
import id.nearyou.app.profile.ProfileOutcome
import id.nearyou.app.push.fakeFcmTokenRegistrar
import id.nearyou.app.screens.FakeSystemBack
import id.nearyou.app.screens.chat.CONVERSATION_LIST_HEADER_TAG
import id.nearyou.app.screens.chat.CONVERSATION_LIST_NEW_MESSAGE_TAG
import id.nearyou.app.screens.chat.CONVERSATION_ROW_TAG
import id.nearyou.app.screens.notifications.NOTIFICATIONS_LIST_TAG
import id.nearyou.app.screens.profile.PROFILE_FOLLOWERS_TAG
import id.nearyou.app.screens.profile.PROFILE_SETTINGS_TAG
import id.nearyou.app.screens.routing.FaqRoute
import id.nearyou.app.screens.routing.HomeRoute
import id.nearyou.app.screens.routing.TestNavHost
import id.nearyou.app.screens.timeline.FOLLOWING_TIMELINE_LIST_TAG
import id.nearyou.app.screens.timeline.GLOBAL_TIMELINE_LIST_TAG
import id.nearyou.app.screens.timeline.NEARBY_TIMELINE_LIST_TAG
import id.nearyou.app.theme.NearYouTheme
import id.nearyou.app.timeline.FakeFollowingTimelineFlow
import id.nearyou.app.timeline.FakeGlobalTimelineFlow
import id.nearyou.app.timeline.FakeNearbyTimelineFlow
import id.nearyou.app.timeline.FollowingTimelineOutcome
import id.nearyou.app.timeline.GlobalTimelineFlow
import id.nearyou.app.timeline.GlobalTimelineOutcome
import id.nearyou.app.timeline.NearbyTimelineFlow
import id.nearyou.app.timeline.NearbyTimelineOutcome
import id.nearyou.app.timeline.fakeFollowingPost
import id.nearyou.app.timeline.fakeGlobalPost
import id.nearyou.app.timeline.fakeNearbyPost
import id.nearyou.app.ui.components.SEARCH_FIELD_TAG
import id.nearyou.app.ui.components.assertSharedLabels
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.plugin
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import org.junit.runner.RunWith
import org.koin.compose.KoinContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.mp.KoinPlatformTools
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.pow
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Canonical Bahasa Indonesia copy (byte-identical to shared/resources strings.xml).
private const val SECTION_HOME = "Beranda" // section_home
private const val SECTION_NOTIFICATIONS = "Notifikasi" // section_notifications
private const val SECTION_PROFILE = "Profil" // section_profile
private const val SECTION_CHAT = "Pesan" // section_chat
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

/** WCAG 2.x AA contrast threshold for normal text (4.5:1) — the selected nav label must clear it. */
private const val MIN_LABEL_CONTRAST = 4.5

/** WCAG 2.x AA non-text/UI-component threshold (3:1) — the selected nav icon vs its pill must clear it. */
private const val MIN_ICON_CONTRAST = 3.0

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
 * 10.1 + the `mobile-home-tab-host` shell requirements): the four bottom-nav sections + section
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

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    // chat-bottom-nav-section: four sections in bar order, each with its Bahasa Indonesia label (stringResource reads: the
    // literals here are byte-identical to strings.xml). The item icons are drawables (ShellAndTimelineSourceGuardTest); M3
    // clears an icon's semantics when the item has a label, so the icon description is not in the tree to assert.
    @Test
    fun shell_rendersFourSectionsInOrder_andDefaultsToHome() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            val items =
                listOf(
                    SHELL_NAV_HOME_TAG to SECTION_HOME,
                    SHELL_NAV_NOTIFICATIONS_TAG to SECTION_NOTIFICATIONS,
                    SHELL_NAV_CHAT_TAG to SECTION_CHAT,
                    SHELL_NAV_PROFILE_TAG to SECTION_PROFILE,
                )
            items.forEach { (tag, label) -> onNodeWithTag(tag).assert(hasText(label)) }
            val xs = items.map { (tag) -> onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.x }
            assertEquals(xs.sorted(), xs, "the bar order is Beranda, Notifikasi, Pesan, Profil")
            // Default section = Home → its default feed (Nearby) renders (asserted via the feed list tag).
            onNodeWithTag(NEARBY_TIMELINE_LIST_TAG).assertExists()
        }
    }

    @Test
    fun selectingPesan_rendersTheListWithoutAppBarOrComposer() {
        installKoin(chats = FakeConversationsFlow(outcome = ConversationListOutcome.Loaded(listOf(chatItem("c1")), null)))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SHELL_NAV_CHAT_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNode(hasText(SECTION_CHAT) and hasAnyAncestor(hasTestTag(CONVERSATION_LIST_HEADER_TAG))).assertExists()
            onNodeWithTag(SEARCH_FIELD_TAG).assertExists()
            onNodeWithTag(NEARBY_TIMELINE_LIST_TAG).assertDoesNotExist()
            // No shell app bar (no logo, no search), and the only floating button is the new-message one.
            onNodeWithContentDescription(APP_NAME).assertDoesNotExist()
            onNodeWithTag(SHELL_SEARCH_ACTION_TAG).assertDoesNotExist()
            onNodeWithContentDescription(FAB_POST).assertDoesNotExist()
            onNodeWithTag(CONVERSATION_LIST_NEW_MESSAGE_TAG).assertExists()
        }
    }

    @Test
    fun homeAppBar_onlyActionIsSearch() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNode(hasTestTag(SHELL_SEARCH_ACTION_TAG) and hasAnyAncestor(hasTestTag(SHELL_TOP_APP_BAR_TAG))).assertExists()
            onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag(SHELL_TOP_APP_BAR_TAG))).assertCountEquals(1)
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
            SHELL_NAV_NOTIFICATIONS_TAG to NOTIFICATIONS_LIST_TAG,
            SHELL_NAV_CHAT_TAG to CONVERSATION_LIST_HEADER_TAG,
            SHELL_NAV_PROFILE_TAG to PROFILE_FOLLOWERS_TAG,
        )

    @Test
    fun backOnASection_selectsBeranda_reReadsOnlyItsOwnCount_andThenLeavesTheApp() {
        for ((navTag, bodyTag) in otherSections) {
            installKoin()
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
    fun homeAppBar_rendersSearchAction_invokesOnOpenSearch_andIsHomeOnly() {
        installKoin()
        runComposeUiTest {
            var searches = 0
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}, onOpenSearch = { searches++ }) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            // Home section (default): the brand app bar carries the search action; tapping fires onOpenSearch.
            onNodeWithTag(SHELL_SEARCH_ACTION_TAG).assertExists()
            onNodeWithTag(SHELL_SEARCH_ACTION_TAG).performClick()
            assertEquals(1, searches, "the Home app-bar search action invokes onOpenSearch")
            // Non-Home sections render no shell app bar → no search action.
            onNodeWithText(SECTION_PROFILE).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_FOLLOWERS_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SHELL_SEARCH_ACTION_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun selectingNotifikasi_swapsBodyToNotificationsScreen() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(SECTION_NOTIFICATIONS).performClick()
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
            onNodeWithText(SECTION_PROFILE).performClick()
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
            onNodeWithText(SECTION_PROFILE).performClick()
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
            onNodeWithText(SECTION_NOTIFICATIONS).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(NOTIF_COPY, substring = true).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithContentDescription(FAB_POST).assertDoesNotExist()
            // Profil section → FAB absent.
            onNodeWithText(SECTION_PROFILE).performClick()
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

    // chat-bottom-nav-section: four labels stay on one line at every font size, at one shared size.
    private fun assertNavLabels(
        barWidth: Dp,
        fontScale: Float,
        check: (labels: List<TextLayoutResult>, sizes: List<Float>) -> Unit,
    ) = assertSharedLabels(
        names = listOf(SECTION_HOME, SECTION_NOTIFICATIONS, SECTION_CHAT, SECTION_PROFILE),
        normalSize = 12f,
        width = barWidth,
        fontScale = fontScale,
        content = { SectionBar(selected = Section.Home, onSelect = {}) },
        check = check,
    )

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun navLabels_keepTheirSizeAtTheNormalFontScale() =
        assertNavLabels(barWidth = 320.dp, fontScale = 1f) { labels, sizes ->
            assertTrue(12f in sizes, "$sizes")
            assertTrue(labels.none { it.isLineEllipsized(0) })
        }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun navLabels_belowTheNormalFontScale_followTheSetting() =
        assertNavLabels(barWidth = 320.dp, fontScale = 0.85f) { labels, sizes ->
            assertTrue(12f in sizes, "the lower limit must not lift the labels back to their normal size: $sizes")
            assertTrue(labels.none { it.isLineEllipsized(0) })
        }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun navLabels_atTheLargestFontScale_shrinkToOneSharedSizeAboveTheNormalOne() =
        assertNavLabels(barWidth = 360.dp, fontScale = 2f) { labels, sizes ->
            assertTrue(sizes.all { it > 6f && it < 12f }, "12sp would wrap, 6sp is the unscaled size at 2.0: $sizes")
            assertTrue(labels.none { it.isLineEllipsized(0) }, "every word is whole")
        }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun navLabels_neverGoBelowTheNormalSize_andOnlyThenEndInAnEllipsis() =
        assertNavLabels(barWidth = 200.dp, fontScale = 2f) { labels, sizes ->
            assertTrue(6f in sizes, "12sp at 2.0, back at its unscaled size: $sizes")
            assertTrue(labels[1].isLineEllipsized(0), "Notifikasi does not fit 44dp even there")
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

    // mobile-design-system § "Selected nav item label is readable (WCAG contrast)" — the LITERAL scenario,
    // asserted by CONTRAST, not mere inequality. `secondary` is now a readable accent, so the override is a
    // deliberate brand-identity choice (selected nav = primary cobalt family) rather than a readability
    // band-aid; the selected LABEL stays `onSurface`. This reads the ACTUAL rendered selected-label color
    // (LocalContentColor in the label slot) and asserts it clears WCAG AA contrast (4.5:1) against BOTH the
    // surface and the surfaceContainer (the nav's possible backgrounds). A near-white-on-white selected
    // label scores ~1.1:1 and would FAIL here — which an inequality-only check would wrongly pass. Pairs
    // with the ShellAndTimelineSourceGuardTest source guard.
    @Test
    fun selectedNavLabel_hasReadableContrastAgainstTheNavBackground() {
        var selectedLabelColor = Color.Unspecified
        var surface = Color.Unspecified
        var surfaceContainer = Color.Unspecified
        runComposeUiTest {
            setContent {
                NearYouTheme {
                    surface = MaterialTheme.colorScheme.surface
                    surfaceContainer = MaterialTheme.colorScheme.surfaceContainer
                    NavigationBar {
                        NavigationBarItem(
                            selected = true,
                            onClick = {},
                            colors = nearYouNavigationBarItemColors(),
                            icon = {},
                            label = { selectedLabelColor = LocalContentColor.current },
                        )
                    }
                }
            }
            waitForIdle()
            assertTrue(selectedLabelColor != Color.Unspecified, "the selected label resolves a concrete content color")
            val vsSurface = wcagContrast(selectedLabelColor, surface)
            val vsContainer = wcagContrast(selectedLabelColor, surfaceContainer)
            assertTrue(
                vsSurface >= MIN_LABEL_CONTRAST,
                "selected nav label must be readable on the surface (WCAG contrast $vsSurface < $MIN_LABEL_CONTRAST)",
            )
            assertTrue(
                vsContainer >= MIN_LABEL_CONTRAST,
                "selected nav label must be readable on the surfaceContainer (WCAG contrast $vsContainer < $MIN_LABEL_CONTRAST)",
            )
        }
    }

    // mobile-design-system § "Selected nav icon uses the brand cobalt primary" — the override's selected
    // icon is the brand `primary` (cobalt #1E4FD6), NOT `onPrimaryContainer`, and it must still clear the
    // M3 non-text 3:1 contrast against its indicator pill (`primaryContainer`). Reads the ACTUAL rendered
    // icon-slot content color (LocalContentColor) so a future token change can't silently regress it.
    @Test
    fun selectedNavIcon_isBrandPrimary_andContrastsWithThePill() {
        var selectedIconColor = Color.Unspecified
        var primary = Color.Unspecified
        var indicatorPill = Color.Unspecified
        runComposeUiTest {
            setContent {
                NearYouTheme {
                    primary = MaterialTheme.colorScheme.primary
                    indicatorPill = MaterialTheme.colorScheme.primaryContainer
                    NavigationBar {
                        NavigationBarItem(
                            selected = true,
                            onClick = {},
                            colors = nearYouNavigationBarItemColors(),
                            icon = { selectedIconColor = LocalContentColor.current },
                            label = {},
                        )
                    }
                }
            }
            waitForIdle()
            assertEquals(primary, selectedIconColor, "the selected nav icon uses the brand cobalt primary")
            val vsPill = wcagContrast(selectedIconColor, indicatorPill)
            assertTrue(
                vsPill >= MIN_ICON_CONTRAST,
                "selected nav icon must contrast with the indicator pill (WCAG contrast $vsPill < $MIN_ICON_CONTRAST)",
            )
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
            onNodeWithText(SECTION_NOTIFICATIONS).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(NOTIF_COPY, substring = true).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(SECTION_HOME).performClick()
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
            onNodeWithText(SECTION_NOTIFICATIONS).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(NOTIF_COPY, substring = true).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, notifFake.loadInvocationCount, "the inbox loads once on first Notifikasi composition")

            // Notifikasi → Home → Notifikasi: the shell-scoped VM survived (no re-fetch).
            onNodeWithText(SECTION_HOME).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(SECTION_NOTIFICATIONS).performClick()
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
            onNodeWithText(SECTION_NOTIFICATIONS).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(NOTIF_EMPTY).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(SECTION_HOME).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }

            // A notification lands server-side; the app returns to the foreground and the re-read lights the badge.
            notifFake.outcome = NotificationsOutcome.Loaded(listOf(fakeNotification(type = "post_liked")), null)
            notifFake.unreadCountValue = 1
            owner.registry.currentState = Lifecycle.State.STARTED
            owner.registry.currentState = Lifecycle.State.RESUMED
            waitUntil(timeoutMillis = 5_000) {
                navBadge(SHELL_NAV_NOTIFICATIONS_TAG) == BADGE_CD
            }

            onNodeWithText(SECTION_NOTIFICATIONS).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(NOTIF_COPY, substring = true).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(NOTIF_EMPTY).assertDoesNotExist()
            assertEquals(2, notifFake.loadInvocationCount, "entering with a risen badge re-fetched once, no pull-to-refresh")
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

            onNodeWithText(SECTION_PROFILE).performClick()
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
            onNodeWithTag(SHELL_LOGO_LIGHT_TAG, useUnmergedTree = true).assertExists()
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
            onNodeWithTag(SHELL_LOGO_DARK_TAG, useUnmergedTree = true).assertExists()
            onNodeWithTag(SHELL_LOGO_LIGHT_TAG, useUnmergedTree = true).assertDoesNotExist()
        }
    }

    // mobile-home-tab-host § "Non-Home sections render no shell top app bar" — Notifikasi / Pesan / Profil keep
    // their in-body headers; the logo app bar and its search action leave composition.
    @Test
    fun nonHomeSections_renderNoShellTopAppBar() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SHELL_SEARCH_ACTION_TAG).assertExists()
            onNodeWithText(SECTION_NOTIFICATIONS).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(NOTIF_COPY, substring = true).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithContentDescription(APP_NAME).assertDoesNotExist()
            onNodeWithTag(SHELL_SEARCH_ACTION_TAG).assertDoesNotExist()
            onNodeWithTag(SHELL_NAV_CHAT_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_LIST_HEADER_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithContentDescription(APP_NAME).assertDoesNotExist()
            onNodeWithTag(SHELL_SEARCH_ACTION_TAG).assertDoesNotExist()
            onNodeWithText(SECTION_PROFILE).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_FOLLOWERS_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithContentDescription(APP_NAME).assertDoesNotExist()
            onNodeWithTag(SHELL_SEARCH_ACTION_TAG).assertDoesNotExist()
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
                onNodeWithTag(SHELL_LOGO_LIGHT_TAG, useUnmergedTree = true)
                    .getUnclippedBoundsInRoot().bottom
            val tabTop = onNodeWithText(TAB_SEKITAR).getUnclippedBoundsInRoot().top
            assertTrue(
                tabTop >= logoBottom,
                "the feed tab row must sit below the shell app bar (tabTop=$tabTop, logoBottom=$logoBottom)",
            )
        }
    }
}
