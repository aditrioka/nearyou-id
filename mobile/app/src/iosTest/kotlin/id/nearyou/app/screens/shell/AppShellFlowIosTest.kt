package id.nearyou.app.screens.shell

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.chat.ConversationDto
import id.nearyou.app.chat.ConversationListItemDto
import id.nearyou.app.chat.ConversationListOutcome
import id.nearyou.app.chat.ConversationsFlow
import id.nearyou.app.chat.FakeConversationsFlow
import id.nearyou.app.chat.PartnerProfileDto
import id.nearyou.app.location.FakeLocationPermissionController
import id.nearyou.app.location.LocationPermissionController
import id.nearyou.app.location.LocationPermissionStatus
import id.nearyou.app.notifications.FakeNotificationsFlow
import id.nearyou.app.notifications.NotificationsFlow
import id.nearyou.app.notifications.NotificationsOutcome
import id.nearyou.app.notifications.fakeNotification
import id.nearyou.app.profile.FakeProfileFlow
import id.nearyou.app.profile.ProfileFlow
import id.nearyou.app.profile.ProfileOutcome
import id.nearyou.app.screens.FakeSystemBack
import id.nearyou.app.screens.chat.CONVERSATION_LIST_HEADER_TAG
import id.nearyou.app.screens.chat.CONVERSATION_ROW_TAG
import id.nearyou.app.screens.isAtTop
import id.nearyou.app.screens.placeOf
import id.nearyou.app.screens.profile.PROFILE_FOLLOWERS_TAG
import id.nearyou.app.screens.scrollInto
import id.nearyou.app.screens.startFlowTestKoin
import id.nearyou.app.screens.stopFlowTestKoin
import id.nearyou.app.screens.timeline.GLOBAL_TIMELINE_LIST_TAG
import id.nearyou.app.screens.timeline.NEARBY_TIMELINE_LIST_TAG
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
import id.nearyou.app.timeline.fakeGlobalPost
import id.nearyou.app.timeline.fakeNearbyPost
import org.koin.compose.KoinContext
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Canonical Bahasa Indonesia copy (byte-identical to shared/resources strings.xml).
private const val SECTION_HOME = "Beranda"
private const val SECTION_NOTIFICATIONS = "Notifikasi"
private const val SECTION_PROFILE = "Profil"
private const val SECTION_CHAT = "Pesan"
private const val SECTION_SEARCH = "Cari"
private const val TAB_GLOBAL = "Global"
private const val CHAT_BADGE_CD = "3 percakapan belum dibaca" // chat_nav_unread_a11y, the Pesan item's state description
private const val NOTIF_COPY = "Seseorang menyukai postingan kamu"
private const val BADGE_CD = "Notifikasi belum dibaca" // notifications_badge, the Notifikasi item's state description

/** A nav item's screen-reader badge text: its `stateDescription` on the merged item node, the one VoiceOver reads. */
@OptIn(ExperimentalTestApi::class)
private fun ComposeUiTest.navBadge(tag: String): String? =
    onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

/** Fake self-id provider so the Profil section's live self profile resolves a target (mobile-profile). */
private class FakeSelfUserId(private val id: String? = "self-1") : SelfUserIdProvider {
    override suspend fun selfUserId(): String? = id
}

/**
 * iOS counterpart to the Robolectric `AppShellScreenTest` — the bottom-nav section shell run natively on
 * the iOS simulator (task 10.4). Covers the five sections + default Home, section switching swapping the
 * body, the Pesan list (chat-bottom-nav-section), the Profil placeholder, and both badges, reusing the commonTest fakes. "Which feed is on
 * screen" is asserted via the feed list test tag (the redundant headers are removed). See
 * `id.nearyou.app.screens.auth.SignInFlowIosTest` for the v1-API + iosTest-placement rationale; K/N-legal
 * fn names (no `,()#`).
 */
@Suppress("DEPRECATION")
@OptIn(ExperimentalTestApi::class)
class AppShellFlowIosTest {
    private fun installKoin(
        unreadCount: Long? = 0L,
        chatUnreadCount: Int? = 0,
    ) {
        startFlowTestKoin(
            module {
                single<ConversationsFlow> {
                    FakeConversationsFlow(
                        outcome =
                            ConversationListOutcome.Loaded(
                                listOf(
                                    ConversationListItemDto(
                                        conversation =
                                            ConversationDto(
                                                id = "c1",
                                                createdAt = "2026-06-01T10:00:00Z",
                                                lastMessageAt = "2026-06-02T11:00:00Z",
                                            ),
                                        partner =
                                            PartnerProfileDto(
                                                id = "p1",
                                                username = "dewi",
                                                displayName = "Dewi Lestari",
                                                isPremium = false,
                                            ),
                                        unreadCount = 1,
                                    ),
                                ),
                                null,
                            ),
                    ).apply { this.unreadCount = chatUnreadCount }
                }
                single<NearbyTimelineFlow> {
                    FakeNearbyTimelineFlow(NearbyTimelineOutcome.Loaded(listOf(fakeNearbyPost(content = "NEARBY_POST")), null, null))
                }
                // The way from Sekitar to Global passes Mengikuti, which is then composed too.
                single<FollowingTimelineFlow> { FakeFollowingTimelineFlow(FollowingTimelineOutcome.Loaded(emptyList(), null, null)) }
                single<GlobalTimelineFlow> {
                    FakeGlobalTimelineFlow(
                        GlobalTimelineOutcome.Loaded((1..30).map { fakeGlobalPost(id = "g$it", content = "GLOBAL_$it") }, null, null),
                    )
                }
                single<NotificationsFlow> {
                    FakeNotificationsFlow(
                        outcome = NotificationsOutcome.Loaded(listOf(fakeNotification(type = "post_liked")), null),
                        unreadCountValue = unreadCount,
                    )
                }
                single<ProfileFlow> {
                    FakeProfileFlow(profileOutcome = ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile(isSelf = true)))
                }
                single<SelfUserIdProvider> { FakeSelfUserId() }
                single<LocationPermissionController> {
                    FakeLocationPermissionController(current = LocationPermissionStatus.GRANTED)
                }
            },
        )
    }

    @AfterTest
    fun tearDown() = stopFlowTestKoin()

    @Test
    fun shell_rendersFiveSectionsInOrder_andDefaultsToHome() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            val items =
                listOf(
                    SHELL_NAV_HOME_TAG to SECTION_HOME,
                    SHELL_NAV_SEARCH_TAG to SECTION_SEARCH,
                    SHELL_NAV_NOTIFICATIONS_TAG to SECTION_NOTIFICATIONS,
                    SHELL_NAV_CHAT_TAG to SECTION_CHAT,
                    SHELL_NAV_PROFILE_TAG to SECTION_PROFILE,
                )
            items.forEach { (tag, name) -> onNodeWithTag(tag).assertContentDescriptionEquals(name) }
            val xs = items.map { (tag) -> onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.x }
            assertEquals(xs.sorted(), xs)
            onNodeWithTag(NEARBY_TIMELINE_LIST_TAG).assertExists()
        }
    }

    @Test
    fun selectingPesan_rendersTheConversationListAndKeepsTheBadge() {
        installKoin(chatUnreadCount = 3)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { navBadge(SHELL_NAV_CHAT_TAG) == CHAT_BADGE_CD }
            onNodeWithTag(SHELL_NAV_CHAT_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(CONVERSATION_LIST_HEADER_TAG).assertExists()
            onNodeWithTag(NEARBY_TIMELINE_LIST_TAG).assertDoesNotExist()
            assertEquals(CHAT_BADGE_CD, navBadge(SHELL_NAV_CHAT_TAG))
        }
    }

    @Test
    fun selectingNotifikasi_rendersNotificationsScreen() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SHELL_NAV_NOTIFICATIONS_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(NOTIF_COPY, substring = true).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(NEARBY_TIMELINE_LIST_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun selectingProfil_showsSelfProfile() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SHELL_NAV_PROFILE_TAG).performClick()
            // The live self profile renders (mobile-profile) — its follower count node appears.
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_FOLLOWERS_TAG).fetchSemanticsNodes().isNotEmpty() }
        }
    }

    // keep-section-position: the saved state, the pager and the scroll helper run on another Compose version here.
    @Test
    fun beranda_keepsItsFeedTabAndPosition_andATapOnItScrollsToTheTop() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(TAB_GLOBAL).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(GLOBAL_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            waitForIdle()
            val left = scrollInto(GLOBAL_TIMELINE_LIST_TAG, 12)

            onNodeWithTag(SHELL_NAV_PROFILE_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_FOLLOWERS_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(GLOBAL_TIMELINE_LIST_TAG).assertDoesNotExist()
            onNodeWithTag(SHELL_NAV_HOME_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(GLOBAL_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            waitForIdle()

            onNodeWithText(TAB_GLOBAL).assertIsSelected()
            assertEquals(left, placeOf(GLOBAL_TIMELINE_LIST_TAG))

            onNodeWithTag(SHELL_NAV_HOME_TAG).performClick()
            waitForIdle()
            onNodeWithText(TAB_GLOBAL).assertIsSelected()
            assertTrue(isAtTop(GLOBAL_TIMELINE_LIST_TAG))
        }
    }

    // section-back-to-home: iOS has no system back, and the edge swipe arrives as the same event.
    @Test
    fun backOnProfil_isNotHandled() {
        installKoin()
        val systemBack = FakeSystemBack()
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides systemBack) {
                    KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } }
                }
            }
            onNodeWithTag(SHELL_NAV_PROFILE_TAG).performClick()
            // The shell updates its back handler when Profil composes, so an earlier event would test Beranda's.
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_FOLLOWERS_TAG).fetchSemanticsNodes().isNotEmpty() }
            runOnUiThread { systemBack.back() }
            waitForIdle()
            onNodeWithTag(SHELL_NAV_PROFILE_TAG).assertIsSelected()
            assertEquals(1, systemBack.leftTheApp)
        }
    }

    @Test
    fun badge_shownWhenUnreadCountPositive() {
        installKoin(unreadCount = 4)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AppShellScreen(onOpenComposer = {}) } } }
            waitUntil(timeoutMillis = 5_000) { navBadge(SHELL_NAV_NOTIFICATIONS_TAG) == BADGE_CD }
        }
    }
}
