package id.nearyou.app.screens.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.chat.ChatFlow
import id.nearyou.app.chat.ConversationDto
import id.nearyou.app.chat.ConversationListItemDto
import id.nearyou.app.chat.ConversationListOutcome
import id.nearyou.app.chat.ConversationsFlow
import id.nearyou.app.chat.FakeChatFlow
import id.nearyou.app.chat.FakeChatRealtimeSubscriber
import id.nearyou.app.chat.FakeConversationsFlow
import id.nearyou.app.chat.LastMessageDto
import id.nearyou.app.chat.PartnerProfileDto
import id.nearyou.app.chat.ViewerIdProvider
import id.nearyou.app.data.block.BlockSubmitter
import id.nearyou.app.data.block.FakeBlockSubmitter
import id.nearyou.app.data.report.FakeReportSubmitter
import id.nearyou.app.data.report.ReportSubmitter
import id.nearyou.app.followlist.FakeFollowListFlow
import id.nearyou.app.followlist.FollowListFlow
import id.nearyou.app.infra.supabaserealtime.ChatRealtimeSubscriber
import id.nearyou.app.notifications.FakeNotificationPermissionController
import id.nearyou.app.notifications.FakeNotificationPromptOneShot
import id.nearyou.app.notifications.NotificationPermissionController
import id.nearyou.app.notifications.NotificationPermissionStatus
import id.nearyou.app.notifications.NotificationPromptOneShot
import id.nearyou.app.post.FakePostEditFlow
import id.nearyou.app.post.PostEditFlow
import id.nearyou.app.push.fakeFcmTokenRegistrar
import id.nearyou.app.screens.routing.ChatThreadRoute
import id.nearyou.app.screens.routing.HomeRoute
import id.nearyou.app.screens.routing.NewMessageRoute
import id.nearyou.app.screens.routing.TestNavHost
import id.nearyou.app.screens.shell.SHELL_NAV_CHAT_TAG
import id.nearyou.app.screens.shell.ShellTestFakes
import id.nearyou.app.screens.timeline.NEARBY_TIMELINE_LIST_TAG
import id.nearyou.app.screens.username.FakeSelfUserIdProvider
import id.nearyou.app.theme.NearYouTheme
import id.nearyou.app.ui.components.LOAD_MORE_RETRY_TAG
import id.nearyou.app.ui.components.SEARCH_CLEAR_TAG
import id.nearyou.app.ui.components.SEARCH_FIELD_TAG
import id.nearyou.app.ui.components.localDateLabel
import id.nearyou.app.ui.components.localTimeLabel
import kotlinx.datetime.TimeZone
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.toLocalDateTime
import org.junit.runner.RunWith
import org.koin.compose.KoinContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.koin.mp.KoinPlatformTools
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

private const val TITLE = "Pesan"
private const val EMPTY = "Belum ada percakapan. Ketuk tombol Pesan baru untuk memulai."
private const val ERROR_NETWORK = "Tidak bisa terhubung. Periksa koneksi internet kamu."
private const val SESSION_REDIRECT = "Mengalihkan ke halaman masuk…"
private const val DELETED = "Akun Dihapus"
private const val RETRY = "Coba lagi"
private const val PARTNER_UUID = "11111111-1111-1111-1111-111111111111"

private const val PREMIUM_BADGE = "Akun Premium"
private const val CTA_BACK = "Kembali"
private const val CTA_CLOSE = "Tutup"
private const val REDACTED = "Pesan ini telah dihapus"
private const val SHARED_POST = "Postingan dibagikan"
private const val NEW_MESSAGE = "Pesan baru"

private fun item(
    id: String,
    displayName: String = "Dewi Lestari",
    lastMessage: LastMessageDto? = null,
    username: String = "dewi.kuliner",
    isPremium: Boolean = false,
    unread: Int = 0,
) = ConversationListItemDto(
    conversation = ConversationDto(id = id, createdAt = "2026-06-01T10:00:00Z", lastMessageAt = "2026-06-02T11:00:00Z"),
    partner = PartnerProfileDto(id = PARTNER_UUID, username = username, displayName = displayName, isPremium = isPremium),
    unreadCount = unread,
    lastMessage = lastMessage,
)

private fun last(
    content: String? = "Halo",
    isOwn: Boolean = false,
    isRedacted: Boolean = false,
    createdAt: String = "2026-06-02T10:59:00Z",
) = LastMessageDto(content = content, createdAt = createdAt, isOwn = isOwn, isRedacted = isRedacted)

private fun noMatches(query: String) = "Tidak ada percakapan dengan '$query'. Coba nama atau username lain."

private fun unreadDescription(count: Int) = "$count pesan belum dibaca"

/**
 * Render coverage of `ConversationListScreen` via the Robolectric CMP runner (task 12.4). The
 * outcome→state projection is covered purely by `ConversationListUiStateTest`; this suite verifies each
 * state renders, a row tap pushes the thread route with the partner display fields, the deleted-partner
 * placeholder, exactly one loading indicator, and no partner UUID in the tree.
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@OptIn(ExperimentalTestApi::class)
class ConversationListScreenTest {
    private lateinit var fake: FakeConversationsFlow

    // The hosted tests reach the list as the Pesan section under HomeRoute, so every test also binds the shell's fakes.
    private lateinit var shell: ShellTestFakes

    private fun installKoin(
        outcome: ConversationListOutcome = ConversationListOutcome.Loaded(emptyList(), null),
        suspendForever: Boolean = false,
    ) {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        fake = FakeConversationsFlow(outcome = outcome, suspendForever = suspendForever)
        shell = ShellTestFakes(conversations = fake)
        startKoin {
            modules(
                shell.module,
                module {
                    single<ConversationsFlow> { fake }
                    // The host test lands on the chat thread after a row tap.
                    single<ChatFlow> { FakeChatFlow() }
                    // The new-message host test lands on the list of followed people.
                    single<FollowListFlow> { FakeFollowListFlow() }
                    single<SelfUserIdProvider> { FakeSelfUserIdProvider() }
                    single<ChatRealtimeSubscriber> { FakeChatRealtimeSubscriber() }
                    single<ViewerIdProvider> { ViewerIdProvider { "viewer" } }
                    single<ReportSubmitter> { FakeReportSubmitter() }
                    single<BlockSubmitter> { FakeBlockSubmitter() }
                    single<PostEditFlow> { FakePostEditFlow() }
                    single<NotificationPermissionController> {
                        FakeNotificationPermissionController(NotificationPermissionStatus.GRANTED)
                    }
                    single<NotificationPromptOneShot> { FakeNotificationPromptOneShot(claimed = true) }
                    single { fakeFcmTokenRegistrar() }
                },
            )
        }
    }

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    @Test
    fun contentState_rendersRows_andTitle() {
        installKoin(ConversationListOutcome.Loaded(listOf(item("c1")), null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConversationListScreen(onOpenThread = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(TITLE).assertExists()
            onNodeWithText("Dewi Lestari").assertExists()
        }
    }

    // mobile-chat § "Empty chat lists show an icon and the next step".
    @Test
    fun emptyState_rendersEmptyCopy_andAButtonForANewMessage() {
        installKoin(ConversationListOutcome.Loaded(emptyList(), null))
        var newMessages = 0
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { ConversationListScreen(onOpenThread = {}, onNewMessage = { newMessages++ }) } }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(EMPTY).fetchSemanticsNodes().isNotEmpty() }
            // By its text: the round button is named by its content description.
            val button = onNodeWithText(NEW_MESSAGE)
            assertTrue(button.getUnclippedBoundsInRoot().top >= onNodeWithText(EMPTY).getUnclippedBoundsInRoot().bottom)
            button.performClick()
            assertEquals(1, newMessages)
        }
    }

    // mobile-chat § "The first conversation starts high on the screen", "The field is a full touch target".
    @Test
    @Config(qualifiers = "w360dp-h640dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun firstConversation_startsBelowA48dpBarAndTheSearchField() {
        installKoin(ConversationListOutcome.Loaded(listOf(item("c1", lastMessage = last())), null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConversationListScreen(onOpenThread = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(CONVERSATION_LIST_HEADER_TAG).assertHeightIsEqualTo(48.dp)
            onNodeWithTag(SEARCH_FIELD_TAG).assertHeightIsEqualTo(48.dp)
            // The avatar starts 9 dp below the row's top.
            val row = onNodeWithTag(CONVERSATION_ROW_TAG).getUnclippedBoundsInRoot()
            assertTrue(row.top + 9.dp <= 110.dp, "$row")
            assertEquals(62f, (row.bottom - row.top).value, 1f, "the 44 dp avatar and 9 dp on both sides")
        }
    }

    // mobile-chat § "A long name leaves the time whole"; the badge is on the second line.
    @Test
    @Config(qualifiers = "w360dp-h640dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aLongName_leavesTheBadgeAndTheTimeWhole_onItsLine() {
        val long = "Nama Panggilan yang Jauh Lebih Panjang daripada Layar"
        for (fontScale in listOf(1f, 2f)) {
            val conversation = item("c1", displayName = long, lastMessage = last(), isPremium = true, unread = 3)
            installKoin(ConversationListOutcome.Loaded(listOf(conversation), null))
            runComposeUiTest {
                setContent {
                    DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(fontScale)) {
                        KoinContext { NearYouTheme { ConversationListScreen(onOpenThread = {}) } }
                    }
                }
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
                val name = onNodeWithText(long, useUnmergedTree = true)
                assertTrue(name.textLayout().let { it.lineCount == 1 && it.isLineEllipsized(0) }, "precondition: the name is cut")
                val star = onNodeWithContentDescription(PREMIUM_BADGE, useUnmergedTree = true).getUnclippedBoundsInRoot()
                val time = onNodeWithTag(CONVERSATION_ROW_TIME_TAG, useUnmergedTree = true)
                assertFalse(time.textLayout().let { it.isLineEllipsized(0) || it.didOverflowHeight }, "the time is whole")
                val (nameAt, timeAt) = listOf(name, time).map { it.getUnclippedBoundsInRoot() }
                assertTrue(nameAt.right <= star.left && star.right <= timeAt.left && timeAt.right <= 346.dp, "$nameAt, $star, $timeAt")
                assertEquals(((nameAt.top + nameAt.bottom) / 2).value, ((timeAt.top + timeAt.bottom) / 2).value, 1f, "one line")
                val badge = onNodeWithTag(CONVERSATION_ROW_UNREAD_TAG, useUnmergedTree = true).getUnclippedBoundsInRoot()
                assertTrue(badge.top >= nameAt.bottom && badge.bottom - badge.top >= 20.dp, "$badge below $nameAt")
            }
        }
    }

    @Test
    fun errorState_showsNetworkCopyAndRetry_andRetryReInvokes() {
        installKoin(ConversationListOutcome.NetworkError)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConversationListScreen(onOpenThread = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(ERROR_NETWORK).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(RETRY).assertExists()
            assertEquals(1, fake.loadInvocationCount)
            onNodeWithText(RETRY).performClick()
            waitUntil(timeoutMillis = 5_000) { fake.loadInvocationCount == 2 }
        }
    }

    @Test
    fun sessionExpired_rendersRedirectNotice_noRetry() {
        installKoin(ConversationListOutcome.SessionExpired)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConversationListScreen(onOpenThread = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(SESSION_REDIRECT).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(RETRY).assertDoesNotExist()
        }
    }

    @Test
    fun rowTap_pushesThreadRouteWithDisplayFields_andLeaksNoPartnerUuid() {
        installKoin(ConversationListOutcome.Loaded(listOf(item("c1")), null))
        var tapped: ConversationRow? = null
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConversationListScreen(onOpenThread = { tapped = it }) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            // No partner UUID anywhere in the rendered tree.
            onNodeWithText(PARTNER_UUID, substring = true).assertDoesNotExist()
            onNodeWithTag(CONVERSATION_ROW_TAG).performClick()
            waitForIdle()
            assertEquals("c1", tapped?.conversationId)
            assertEquals("Dewi Lestari", tapped?.partnerDisplayName)
            assertEquals("dewi.kuliner", tapped?.partnerUsername)
        }
    }

    // Under the REAL appEntryProvider a row tap pushes the thread with the row's display identity AND its Premium flag
    // (the thread header badge, #286).
    // chat-bottom-nav-section: the list is the Pesan section of the HomeRoute shell; the thread pushes over the shell, and
    // popping it returns to Pesan (still selected). The push over the shell re-reads only the chat count.
    @Test
    fun rowTap_underHost_pushesTheThreadRouteWithThePartnerPremiumFlag() {
        installKoin(ConversationListOutcome.Loaded(listOf(item("c1", isPremium = true)), null))
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(HomeRoute, onBackStack = { backStack = it }) } }
            onNodeWithTag(SHELL_NAV_CHAT_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            val chatReads = fake.unreadCountCalls
            val notificationReads = shell.notifications.unreadCountInvocationCount
            onNodeWithTag(CONVERSATION_ROW_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.last() is ChatThreadRoute }
            assertEquals(
                listOf<NavKey>(HomeRoute, ChatThreadRoute("c1", "dewi.kuliner", "Dewi Lestari", partnerIsPremium = true)),
                backStack.toList(),
            )
            waitForIdle()
            assertEquals(chatReads + 1, fake.unreadCountCalls, "the push over the shell re-read the chat count")
            assertEquals(notificationReads, shell.notifications.unreadCountInvocationCount, "and not the notification count")

            runOnIdle { backStack.removeLastOrNull() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(NEARBY_TIMELINE_LIST_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun deletedPartner_rendersAkunDihapusPlaceholder() {
        // A blank display name (a stale/edge row) renders the chat_account_deleted placeholder, with no handle
        // or Premium badge beside it.
        installKoin(ConversationListOutcome.Loaded(listOf(item("c1", displayName = "", isPremium = true)), null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConversationListScreen(onOpenThread = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(DELETED).assertExists()
            onNodeWithText("@dewi.kuliner").assertDoesNotExist()
            onNodeWithContentDescription(PREMIUM_BADGE).assertDoesNotExist()
        }
    }

    // mobile-chat § "Deleted/shadow-banned partner renders the placeholder": the BACKEND mask shape
    // (displayName "Akun Dihapus", username "akun_dihapus") is a masked row — no "@akun_dihapus" handle, no badge.
    @Test
    fun backendMaskedPartner_rendersThePlaceholder_withoutTheMaskHandleOrBadge() {
        installKoin(
            ConversationListOutcome.Loaded(
                listOf(item("c1", displayName = "Akun Dihapus", username = "akun_dihapus", isPremium = true)),
                null,
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConversationListScreen(onOpenThread = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(DELETED).assertExists()
            onNodeWithText("@akun_dihapus").assertDoesNotExist()
            onNodeWithContentDescription(PREMIUM_BADGE).assertDoesNotExist()
            onNodeWithTag(CONVERSATION_ROW_TIME_TAG, useUnmergedTree = true).assertDoesNotExist()
        }
    }

    // mobile-chat § rows render the relative time of the last message (frame 2: "09.12" today, "Kemarin", the short
    // weekday for the rest of the week, then the date). The screen's clock is pinned, so the labels cannot flip if
    // the run crosses local midnight.
    @Test
    fun rowTime_isRelative_clockTimeToday_kemarin_weekday_thenTheDate() {
        val now = Instant.parse("2026-06-03T05:00:00Z")
        val clock =
            object : Clock {
                override fun now() = now
            }
        val today = now.toString()
        val yesterday = (now - 1.days).toString()
        val thisWeek = (now - 3.days).toString()
        val older = (now - 30.days).toString()
        installKoin(
            ConversationListOutcome.Loaded(
                listOf(
                    item("c1", lastMessage = last(createdAt = today)),
                    item("c2", lastMessage = last(createdAt = yesterday)),
                    item("c3", lastMessage = last(createdAt = thisWeek)),
                    item("c4", lastMessage = last(createdAt = older)),
                ),
                null,
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConversationListScreen(onOpenThread = {}, clock = clock) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().size == 4 }
            val weekday =
                listOf("Sen", "Sel", "Rab", "Kam", "Jum", "Sab", "Min")[
                    Instant.parse(thisWeek).toLocalDateTime(TimeZone.currentSystemDefault()).dayOfWeek.isoDayNumber - 1,
                ]
            assertEquals(
                listOf(localTimeLabel(today), "Kemarin", weekday, localDateLabel(older)),
                onAllNodesWithTag(CONVERSATION_ROW_TIME_TAG, useUnmergedTree = true).fetchSemanticsNodes().map { node ->
                    node.config[SemanticsProperties.Text].joinToString("") { it.text }
                },
            )
        }
    }

    // mobile-chat § "Conversation rows render partner display identity": the row shows the username and the
    // isPremium badge, not only the display name (#286).
    @Test
    fun contentRow_rendersUsernameAndThePremiumBadgeOnlyForPremiumPartners() {
        installKoin(
            ConversationListOutcome.Loaded(
                listOf(
                    item("c1", isPremium = true),
                    item("c2", displayName = "Raka Pratama", username = "raka.jkt", isPremium = false),
                ),
                null,
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConversationListScreen(onOpenThread = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().size == 2 }
            onNodeWithText("@dewi.kuliner").assertExists()
            onNodeWithText("@raka.jkt").assertExists()
            onAllNodesWithContentDescription(PREMIUM_BADGE).assertCountEquals(1)
        }
    }

    // chat-bottom-nav-section: a section body has no back arrow (nor the older "Tutup"), and its header is the title only.
    @Test
    fun sectionBody_hasNoBackNode_andATitleOnlyHeader() {
        installKoin(ConversationListOutcome.Loaded(listOf(item("c1")), null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConversationListScreen(onOpenThread = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithContentDescription(CTA_BACK).assertCountEquals(0)
            onAllNodesWithText(CTA_CLOSE).assertCountEquals(0)
            onNode(hasText(TITLE) and hasAnyAncestor(hasTestTag(CONVERSATION_LIST_HEADER_TAG))).assertExists()
            onAllNodes(hasAnyAncestor(hasTestTag(CONVERSATION_LIST_HEADER_TAG)) and hasClickAction()).assertCountEquals(0)
            onNodeWithTag(CONVERSATION_LIST_HEADER_TAG).assertHasNoClickAction()
        }
    }

    // --- chat-unread-badge (mockup frame 2 "badge jumlah belum dibaca") ---

    @Test
    fun unreadRow_showsTheCountBadge_withItsDescription_aPrimaryTime_andASemiboldPreview() {
        installKoin(ConversationListOutcome.Loaded(listOf(item("c1", lastMessage = last(), unread = 3)), null))
        var primary = Color.Unspecified
        var strong = Color.Unspecified
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        primary = MaterialTheme.colorScheme.primary
                        strong = MaterialTheme.colorScheme.onSurface
                        ConversationListScreen(onOpenThread = {})
                    }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(CONVERSATION_ROW_UNREAD_TAG, useUnmergedTree = true).assertContentDescriptionEquals(unreadDescription(3))
            onNode(hasText("3") and hasAnyAncestor(hasTestTag(CONVERSATION_ROW_UNREAD_TAG)), useUnmergedTree = true).assertExists()
            val time = onNodeWithTag(CONVERSATION_ROW_TIME_TAG, useUnmergedTree = true).textStyle()
            assertEquals(primary, time.color, "the unread time is primary")
            val preview = onNodeWithText("Halo", useUnmergedTree = true).textStyle()
            assertEquals(strong, preview.color, "the unread preview is onSurface")
            assertEquals(FontWeight.SemiBold, preview.fontWeight, "the unread preview is semibold")
        }
    }

    // The row is one spoken element, and VoiceOver gets only its first five text parts, so the decorative initials must
    // not be one of them. Read on the merged row, the node a screen reader gets.
    @Test
    fun unreadRow_speaksItsDescriptions_andNeitherTheInitialsNorTheNumber() {
        for (isPremium in listOf(true, false)) {
            installKoin(ConversationListOutcome.Loaded(listOf(item("c1", lastMessage = last(), isPremium = isPremium, unread = 3)), null))
            runComposeUiTest {
                setContent { KoinContext { NearYouTheme { ConversationListScreen(onOpenThread = {}) } } }
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
                val row = onNodeWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNode().config
                assertEquals(
                    listOfNotNull(PREMIUM_BADGE.takeIf { isPremium }, unreadDescription(3)),
                    row[SemanticsProperties.ContentDescription],
                )
                val texts = row[SemanticsProperties.Text].map { it.text }
                assertTrue("Dewi Lestari" in texts && "Halo" in texts, "$texts")
                assertTrue("DL" !in texts, "the avatar initials are decorative: $texts")
                assertTrue("3" !in texts, "the description already says the number: $texts")
            }
        }
    }

    @Test
    fun readRow_showsNoBadge_aMutedTime_andAMutedPreview() {
        installKoin(ConversationListOutcome.Loaded(listOf(item("c1", lastMessage = last(), unread = 0)), null))
        var muted = Color.Unspecified
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        muted = MaterialTheme.colorScheme.onSurfaceVariant
                        ConversationListScreen(onOpenThread = {})
                    }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(CONVERSATION_ROW_UNREAD_TAG, useUnmergedTree = true).assertDoesNotExist()
            val time = onNodeWithTag(CONVERSATION_ROW_TIME_TAG, useUnmergedTree = true).textStyle()
            assertEquals(muted, time.color, "a read row's time is onSurfaceVariant")
            val preview = onNodeWithText("Halo", useUnmergedTree = true).textStyle()
            assertEquals(muted, preview.color, "a read preview is onSurfaceVariant")
            assertNotEquals(FontWeight.SemiBold, preview.fontWeight, "a read preview has the normal weight")
        }
    }

    @Test
    fun countOver99_rendersTheOverflowLabel() {
        installKoin(ConversationListOutcome.Loaded(listOf(item("c1", unread = 100)), null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConversationListScreen(onOpenThread = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNode(hasText("99+") and hasAnyAncestor(hasTestTag(CONVERSATION_ROW_UNREAD_TAG)), useUnmergedTree = true).assertExists()
            onNodeWithTag(CONVERSATION_ROW_UNREAD_TAG, useUnmergedTree = true)
                .assertContentDescriptionEquals("Lebih dari 99 pesan belum dibaca")
        }
    }

    @Test
    fun countOf99_stillRendersTheExactCount() {
        installKoin(ConversationListOutcome.Loaded(listOf(item("c1", unread = 99)), null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConversationListScreen(onOpenThread = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNode(hasText("99") and hasAnyAncestor(hasTestTag(CONVERSATION_ROW_UNREAD_TAG)), useUnmergedTree = true).assertExists()
            onNodeWithTag(CONVERSATION_ROW_UNREAD_TAG, useUnmergedTree = true).assertContentDescriptionEquals(unreadDescription(99))
        }
    }

    @Test
    fun rowTap_clearsThatRowsBadge_andOpensTheThread() {
        installKoin(
            ConversationListOutcome.Loaded(
                listOf(item("c1", unread = 2), item("c2", displayName = "Raka Pratama", username = "raka.jkt", unread = 5)),
                null,
            ),
        )
        var tapped: ConversationRow? = null
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConversationListScreen(onOpenThread = { tapped = it }) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().size == 2 }
            onAllNodesWithTag(CONVERSATION_ROW_UNREAD_TAG, useUnmergedTree = true).assertCountEquals(2)
            onNodeWithText("Dewi Lestari").performClick()
            waitForIdle()
            assertEquals("c1", tapped?.conversationId)
            onAllNodesWithTag(CONVERSATION_ROW_UNREAD_TAG, useUnmergedTree = true).assertCountEquals(1)
            onNodeWithTag(CONVERSATION_ROW_UNREAD_TAG, useUnmergedTree = true).assertContentDescriptionEquals(unreadDescription(5))
            assertEquals(1, fake.loadInvocationCount, "the clear is local: no request")
        }
    }

    // The list forwards ON_RESUME to the VM: the first resume is the construction load, a return re-reads (the
    // AppShellScreenTest LifecycleRegistry idiom).
    @Test
    fun list_reReadsOnLifecycleResume_skippingTheFirstResume() {
        installKoin(ConversationListOutcome.Loaded(listOf(item("c1", unread = 2)), null))
        val owner = TestOwner()
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    KoinContext { NearYouTheme { ConversationListScreen(onOpenThread = {}) } }
                }
            }
            owner.registry.currentState = Lifecycle.State.RESUMED
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(CONVERSATION_ROW_UNREAD_TAG, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(1, fake.loadInvocationCount, "the construction load only: the first resume is skipped")

            // The partner's messages were read on another device; the user comes back to the list.
            fake.outcome = ConversationListOutcome.Loaded(listOf(item("c1", unread = 0)), null)
            owner.registry.currentState = Lifecycle.State.STARTED
            owner.registry.currentState = Lifecycle.State.RESUMED
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(CONVERSATION_ROW_UNREAD_TAG, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
            }
            assertEquals(2, fake.loadInvocationCount, "the return re-read page 1 once")
        }
    }

    // --- chat-list-preview-search (mockup frame 2 second line, search bar, new-message button) ---

    @Test
    fun secondLine_showsTheLastMessage_perKind_insteadOfTheHandle() {
        installKoin(
            ConversationListOutcome.Loaded(
                listOf(
                    item("c1", lastMessage = last("Nanti aku kabari")),
                    item("c2", lastMessage = last("Oke", isOwn = true)),
                    item("c3", lastMessage = last(content = null)),
                    item("c4", lastMessage = last(content = null, isOwn = true)),
                    item("c5", lastMessage = last(content = null, isOwn = true, isRedacted = true)),
                ),
                null,
            ),
        )
        runComposeUiTest {
            // Tall enough for the five rows: a LazyColumn composes only what fits.
            setContent {
                KoinContext {
                    NearYouTheme { Box(Modifier.requiredHeight(900.dp)) { ConversationListScreen(onOpenThread = {}) } }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().size == 5 }
            for (line in listOf("Nanti aku kabari", "Kamu: Oke", SHARED_POST, "Kamu: $SHARED_POST", REDACTED)) {
                onNodeWithText(line, useUnmergedTree = true).assertExists()
            }
            onNodeWithText("@dewi.kuliner", useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test
    fun rowWithoutAMessage_showsTheHandle_andNoTime() {
        installKoin(ConversationListOutcome.Loaded(listOf(item("c1", lastMessage = null)), null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConversationListScreen(onOpenThread = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("@dewi.kuliner", useUnmergedTree = true).assertExists()
            onNodeWithTag(CONVERSATION_ROW_TIME_TAG, useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test
    fun maskedPartner_keepsThePreview_withoutTheMaskHandle() {
        val masked = item("c1", displayName = DELETED, username = "akun_dihapus", lastMessage = last("Oke", isOwn = true))
        installKoin(ConversationListOutcome.Loaded(listOf(masked), null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConversationListScreen(onOpenThread = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Kamu: Oke", useUnmergedTree = true).assertExists()
            onNodeWithText("@akun_dihapus", useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test
    fun search_filtersTheList_namesTheTextWhenNothingMatches_andClearingRestoresIt() {
        installKoin()
        fake.responder = { query, _ ->
            when (query) {
                null -> ConversationListOutcome.Loaded(listOf(item("c1"), item("c2", displayName = "Rina Kusuma")), null)
                "rina" -> ConversationListOutcome.Loaded(listOf(item("c2", displayName = "Rina Kusuma")), null)
                else -> ConversationListOutcome.Loaded(emptyList(), null)
            }
        }
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConversationListScreen(onOpenThread = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().size == 2 }
            onNodeWithText("Cari percakapan", useUnmergedTree = true).assertExists()

            onNodeWithTag(SEARCH_FIELD_TAG).performTextInput("rina")
            onNodeWithTag(SEARCH_FIELD_TAG).performImeAction()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().size == 1 }
            onNodeWithText("Rina Kusuma", useUnmergedTree = true).assertExists()

            onNodeWithTag(SEARCH_FIELD_TAG).performTextReplacement("zzz")
            onNodeWithTag(SEARCH_FIELD_TAG).performImeAction()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(noMatches("zzz")).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(EMPTY).assertDoesNotExist()

            // The no-match state can be pulled too, and the pull keeps the search.
            onNodeWithTag(CONVERSATION_LIST_TAG).performTouchInput { swipeDown() }
            waitUntil(timeoutMillis = 5_000) { fake.calls.count { it == ("zzz" to null) } == 2 }

            onNodeWithTag(SEARCH_CLEAR_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().size == 2 }
        }
    }

    @Test
    fun failedFurtherPage_keepsTheRows_andTheFooterRetries() {
        installKoin()
        var answer: ConversationListOutcome = ConversationListOutcome.NetworkError
        fake.responder = { _, cursor ->
            if (cursor == null) ConversationListOutcome.Loaded(listOf(item("c1")), "page-2") else answer
        }
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConversationListScreen(onOpenThread = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(LOAD_MORE_RETRY_TAG).fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithTag(CONVERSATION_ROW_TAG).assertCountEquals(1)
            answer = ConversationListOutcome.Loaded(listOf(item("c2", displayName = "Raka Pratama")), null)
            onNodeWithTag(LOAD_MORE_RETRY_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().size == 2 }
            onNodeWithTag(LOAD_MORE_RETRY_TAG).assertDoesNotExist()
        }
    }

    // A long list: on a short one the measure pass scrolls back to fill the space and hides the bug (the trap
    // NotificationsScreenTest records). Asserted on UNCLIPPED positions.
    @Test
    fun aConversationThatMovedToTheTop_isVisibleAfterAReturn() {
        val rows = (1..20).map { item("c$it", displayName = "Orang $it") }
        installKoin(ConversationListOutcome.Loaded(rows, null))
        val owner = TestOwner()
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    KoinContext { NearYouTheme { ConversationListScreen(onOpenThread = {}) } }
                }
            }
            owner.registry.currentState = Lifecycle.State.RESUMED
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Orang 1", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            assertTrue(
                onAllNodesWithText("Orang 20", useUnmergedTree = true).fetchSemanticsNodes().isEmpty(),
                "precondition: the list overflows the viewport",
            )
            val listTop = onNodeWithTag(CONVERSATION_LIST_TAG).fetchSemanticsNode().positionInRoot.y

            fake.outcome = ConversationListOutcome.Loaded(listOf(rows.last()) + rows.dropLast(1), null)
            owner.registry.currentState = Lifecycle.State.STARTED
            owner.registry.currentState = Lifecycle.State.RESUMED
            waitUntil(timeoutMillis = 5_000) { fake.loadInvocationCount == 2 }
            waitForIdle()

            val moved = onAllNodesWithText("Orang 20", useUnmergedTree = true).fetchSemanticsNodes()
            assertTrue(moved.isNotEmpty(), "the moved row is composed (not scrolled off above the viewport)")
            assertTrue(moved.single().positionInRoot.y >= listTop, "the moved row sits inside the list, not above it")
        }
    }

    @Test
    fun lastRow_endsAboveTheNewMessageButton() {
        installKoin(ConversationListOutcome.Loaded((1..20).map { item("c$it", displayName = "Orang $it") }, null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConversationListScreen(onOpenThread = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(CONVERSATION_LIST_TAG).performScrollToIndex(20) // the footer, the last item
            waitForIdle()
            val last = onNode(hasTestTag(CONVERSATION_ROW_TAG) and hasText("Orang 20")).fetchSemanticsNode()
            val button = onNodeWithTag(CONVERSATION_LIST_NEW_MESSAGE_TAG).fetchSemanticsNode()
            assertTrue(last.positionInRoot.y + last.size.height <= button.positionInRoot.y, "the button covers the last row")
        }
    }

    @Test
    fun newMessageButton_isDescribed_andOpensThePeopleListUnderHost() {
        installKoin(ConversationListOutcome.Loaded(listOf(item("c1")), null))
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(HomeRoute, onBackStack = { backStack = it }) } }
            onNodeWithTag(SHELL_NAV_CHAT_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithContentDescription(NEW_MESSAGE).assertExists()
            onNodeWithTag(CONVERSATION_LIST_NEW_MESSAGE_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.last() == NewMessageRoute }
            assertEquals(listOf<NavKey>(HomeRoute, NewMessageRoute), backStack.toList())
        }
    }

    @Test
    fun initialLoad_showsExactlyOneLoadingIndicator() {
        installKoin(suspendForever = true)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConversationListScreen(onOpenThread = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            // Exactly one loading list/skeleton is mounted (no double indicator).
            assertEquals(1, onAllNodesWithTag(CONVERSATION_LIST_TAG).fetchSemanticsNodes().size)
        }
    }
}

private class TestOwner : LifecycleOwner {
    val registry = LifecycleRegistry.createUnsafe(this)

    override val lifecycle: Lifecycle get() = registry
}

// The style a Text node resolved to: M3 Text merges its color/fontWeight arguments into the laid-out style.
private fun SemanticsNodeInteraction.textStyle(): TextStyle = textLayout().layoutInput.style

private fun SemanticsNodeInteraction.textLayout(): TextLayoutResult {
    val results = mutableListOf<TextLayoutResult>()
    fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
    return results.first()
}
