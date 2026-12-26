package id.nearyou.app.screens.chat

import android.os.Looper
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTopPositionInRootIsEqualTo
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.chat.ChatFlow
import id.nearyou.app.chat.CreateConversationOutcome
import id.nearyou.app.chat.FakeChatFlow
import id.nearyou.app.chat.FakeChatRealtimeSubscriber
import id.nearyou.app.chat.ViewerIdProvider
import id.nearyou.app.data.block.BlockSubmitter
import id.nearyou.app.data.block.FakeBlockSubmitter
import id.nearyou.app.data.report.FakeReportSubmitter
import id.nearyou.app.data.report.ReportSubmitter
import id.nearyou.app.followlist.FakeFollowListFlow
import id.nearyou.app.followlist.FollowListFlow
import id.nearyou.app.followlist.FollowListOutcome
import id.nearyou.app.followlist.FollowListPage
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
import kotlinx.coroutines.CompletableDeferred
import org.junit.runner.RunWith
import org.koin.compose.KoinContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.koin.mp.KoinPlatformTools
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

private const val TITLE = "Pesan baru"
private const val EMPTY = "Kamu belum mengikuti siapa pun. Buka profil seseorang untuk mengikuti atau mengirim pesan."
private const val ERROR_NETWORK = "Tidak bisa terhubung. Periksa koneksi internet kamu."
private const val RETRY = "Coba lagi"
private const val SEND_BLOCKED = "Tidak dapat mengirim pesan ke user ini"
private const val PERSON_UUID = "22222222-2222-2222-2222-222222222222"

/**
 * Render coverage of [NewMessageScreen] (`mobile-chat` § "A new-message button starts a conversation with a followed
 * person"). The load and pick logic is covered by `NewMessageViewModelTest`; this suite verifies each state renders, a
 * pick under the real `appEntryProvider` swaps the screen for the thread, and no user id is on screen.
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@OptIn(ExperimentalTestApi::class)
class NewMessageScreenTest {
    private val people = FakeFollowListFlow()
    private val chat = FakeChatFlow()

    private fun installKoin() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        startKoin {
            modules(
                // The host tests open this screen above the HomeRoute shell, which a back or a pick reveals.
                ShellTestFakes().module,
                module {
                    single<SelfUserIdProvider> { FakeSelfUserIdProvider() }
                    single<FollowListFlow> { people }
                    single<ChatFlow> { chat }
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

    private var openedThreads = 0

    private fun ComposeUiTest.showScreen(onBack: () -> Unit = {}) {
        installKoin()
        setContent { KoinContext { NearYouTheme { NewMessageScreen(onBack = onBack, onOpenThread = { openedThreads++ }) } } }
    }

    private fun ComposeUiTest.waitForRows(count: Int) =
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEW_MESSAGE_ROW_TAG).fetchSemanticsNodes().size == count }

    private fun ComposeUiTest.waitForText(text: String) =
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    @Test
    fun followedPeople_areListed_withoutTheirUserId() {
        val person = FakeFollowListFlow.user(PERSON_UUID).copy(username = "rina_jkt", displayName = "Rina Kusuma")
        people.responder = { _, _ -> FollowListOutcome.Loaded(FollowListPage(listOf(person), null)) }
        runComposeUiTest {
            showScreen()
            waitForRows(1)
            onNodeWithText(TITLE).assertExists()
            onNodeWithText("Rina Kusuma", useUnmergedTree = true).assertExists()
            onNodeWithText("@rina_jkt", useUnmergedTree = true).assertExists()
            onNodeWithText(PERSON_UUID, substring = true, useUnmergedTree = true).assertDoesNotExist()
        }
    }

    // The compact bar: the first person stands directly below its line.
    @Test
    @Config(qualifiers = "w360dp-h640dp-mdpi")
    fun theFirstPerson_isDirectlyBelowThe48dpBar() {
        people.responder = { _, _ -> FollowListOutcome.Loaded(FollowListPage(listOf(FakeFollowListFlow.user(PERSON_UUID)), null)) }
        runComposeUiTest {
            showScreen()
            waitForRows(1)
            onNodeWithTag(NEW_MESSAGE_ROW_TAG).assertTopPositionInRootIsEqualTo(49.dp)
        }
    }

    @Test
    fun followingNobody_showsTheEmptyCopy() =
        runComposeUiTest {
            showScreen()
            waitForText(EMPTY)
        }

    @Test
    fun failedLoad_showsTheError_andRetryLoadsThePeople() {
        people.responder = { _, _ -> FollowListOutcome.NetworkError }
        runComposeUiTest {
            showScreen()
            waitForText(ERROR_NETWORK)
            people.responder = { _, _ -> FakeFollowListFlow.page(listOf("u1"), null) }
            onNodeWithText(RETRY).performClick()
            waitForRows(1)
        }
    }

    @Test
    fun pullToRefresh_readsThePeopleAgain() {
        people.responder = { _, _ -> FakeFollowListFlow.page(listOf("u1"), null) }
        runComposeUiTest {
            showScreen()
            waitForRows(1)
            people.responder = { _, _ -> FakeFollowListFlow.page(listOf("u1", "u2"), null) }
            onNodeWithTag(NEW_MESSAGE_LIST_TAG).performTouchInput { swipeDown() }
            waitForRows(2)
        }
    }

    @Test
    fun failedFurtherPage_keepsThePeople_andTheFooterRetries() {
        var answer: FollowListOutcome = FollowListOutcome.NetworkError
        people.responder = { _, cursor -> if (cursor == null) FakeFollowListFlow.page(listOf("u1"), "page-2") else answer }
        runComposeUiTest {
            showScreen()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(LOAD_MORE_RETRY_TAG).fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithTag(NEW_MESSAGE_ROW_TAG).assertCountEquals(1)
            answer = FakeFollowListFlow.page(listOf("u2"), null)
            onNodeWithTag(LOAD_MORE_RETRY_TAG).performClick()
            waitForRows(2)
        }
    }

    @Test
    fun refusedConversation_showsTheSendMessageCopy_andStaysOnTheList() {
        people.responder = { _, _ -> FakeFollowListFlow.page(listOf("u1"), null) }
        chat.createOutcome = CreateConversationOutcome.Blocked
        runComposeUiTest {
            showScreen()
            waitForRows(1)
            onNodeWithTag(NEW_MESSAGE_ROW_TAG).performClick()
            waitForText(SEND_BLOCKED)
            onAllNodesWithTag(NEW_MESSAGE_ROW_TAG).assertCountEquals(1)
            assertEquals(0, openedThreads)
        }
    }

    @Test
    fun backArrow_invokesOnBack() {
        var backCount = 0
        runComposeUiTest {
            showScreen(onBack = { backCount++ })
            waitForText(EMPTY)
            onNodeWithTag(NEW_MESSAGE_BACK_TAG).assertContentDescriptionEquals("Kembali")
            onNodeWithTag(NEW_MESSAGE_BACK_TAG).performClick()
            waitForIdle()
            assertEquals(1, backCount)
        }
    }

    // Under the REAL appEntryProvider, opened from the Pesan section: a pick replaces this screen with the thread, and back
    // from the thread returns to Pesan (still selected).
    @Test
    fun pick_underHost_replacesTheScreenWithTheThread() {
        val person = FakeFollowListFlow.user("u1", premium = true).copy(username = "rina_jkt", displayName = "Rina Kusuma")
        people.responder = { _, _ -> FollowListOutcome.Loaded(FollowListPage(listOf(person), null)) }
        chat.createOutcome = CreateConversationOutcome.Ready("conv-1")
        installKoin()
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(HomeRoute, onBackStack = { backStack = it }) } }
            onNodeWithTag(SHELL_NAV_CHAT_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_LIST_NEW_MESSAGE_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(CONVERSATION_LIST_NEW_MESSAGE_TAG).performClick()
            waitForRows(1)
            onNodeWithTag(NEW_MESSAGE_ROW_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.last() is ChatThreadRoute }
            assertEquals(
                listOf(HomeRoute, ChatThreadRoute("conv-1", "rina_jkt", "Rina Kusuma", partnerIsPremium = true)),
                backStack.toList(),
            )
            runOnIdle { backStack.removeLastOrNull() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_LIST_HEADER_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(NEARBY_TIMELINE_LIST_TAG).assertDoesNotExist()
        }
    }

    // The frozen clock keeps the closed screen on display for the second tap.
    @Test
    fun secondBackTap_doesNotCloseTheList() {
        people.responder = { _, _ -> FakeFollowListFlow.page(listOf("u1"), null) }
        installKoin()
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(HomeRoute, NewMessageRoute, onBackStack = { backStack = it }) } }
            waitForRows(1)
            mainClock.autoAdvance = false
            onNodeWithTag(NEW_MESSAGE_BACK_TAG).performClick()
            onNodeWithTag(NEW_MESSAGE_BACK_TAG).performClick()
            assertEquals(listOf<NavKey>(HomeRoute), backStack.toList())
        }
    }

    // The answer and the back land in one frame, so the screen acts on the answer after it was closed.
    @Test
    fun answerInTheFrameOfABack_opensNoThread_andKeepsTheList() {
        people.responder = { _, _ -> FakeFollowListFlow.page(listOf("u1"), null) }
        chat.createOutcome = CreateConversationOutcome.Ready("conv-1")
        val gate = CompletableDeferred<Unit>()
        chat.createGate = gate
        installKoin()
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(HomeRoute, NewMessageRoute, onBackStack = { backStack = it }) } }
            waitForRows(1)
            onNodeWithTag(NEW_MESSAGE_ROW_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { chat.createdRecipientIds.isNotEmpty() }
            mainClock.autoAdvance = false
            gate.complete(Unit)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(NewMessageRoute, backStack.last(), "precondition: the answer is in, and not acted on yet")
            runOnUiThread { backStack.removeLastOrNull() }
            repeat(5) {
                mainClock.advanceTimeByFrame()
                shadowOf(Looper.getMainLooper()).idle()
            }
            assertEquals(listOf<NavKey>(HomeRoute), backStack.toList())
        }
    }
}
