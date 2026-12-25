package id.nearyou.app.screens.routing

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import id.nearyou.app.chat.ChatFlow
import id.nearyou.app.chat.ConversationDto
import id.nearyou.app.chat.ConversationListItemDto
import id.nearyou.app.chat.ConversationListOutcome
import id.nearyou.app.chat.CreateConversationOutcome
import id.nearyou.app.chat.FakeChatFlow
import id.nearyou.app.chat.FakeChatRealtimeSubscriber
import id.nearyou.app.chat.FakeConversationsFlow
import id.nearyou.app.chat.LastMessageDto
import id.nearyou.app.chat.PartnerProfileDto
import id.nearyou.app.chat.ThreadPartner
import id.nearyou.app.chat.ThreadPartnerOutcome
import id.nearyou.app.chat.ViewerIdProvider
import id.nearyou.app.followlist.FakeFollowListFlow
import id.nearyou.app.followlist.FollowListFlow
import id.nearyou.app.infra.supabaserealtime.ChatRealtimeSubscriber
import id.nearyou.app.notifications.FakeNotificationPermissionController
import id.nearyou.app.notifications.FakeNotificationPromptOneShot
import id.nearyou.app.notifications.FakeNotificationsFlow
import id.nearyou.app.notifications.NotificationPermissionController
import id.nearyou.app.notifications.NotificationPermissionStatus
import id.nearyou.app.notifications.NotificationPromptOneShot
import id.nearyou.app.post.FakePostEditFlow
import id.nearyou.app.post.PostEditFlow
import id.nearyou.app.push.PushTapNavSignal
import id.nearyou.app.push.PushTapRouting
import id.nearyou.app.screens.FakeSystemBack
import id.nearyou.app.screens.chat.CHAT_THREAD_BACK_TAG
import id.nearyou.app.screens.chat.CHAT_THREAD_INPUT_TAG
import id.nearyou.app.screens.chat.CHAT_THREAD_MENU_TAG
import id.nearyou.app.screens.chat.CHAT_THREAD_SEND_TAG
import id.nearyou.app.screens.chat.CONVERSATION_LIST_NEW_MESSAGE_TAG
import id.nearyou.app.screens.chat.CONVERSATION_LIST_TAG
import id.nearyou.app.screens.chat.CONVERSATION_ROW_TAG
import id.nearyou.app.screens.chat.CONVERSATION_ROW_UNREAD_TAG
import id.nearyou.app.screens.chat.NEW_MESSAGE_ROW_TAG
import id.nearyou.app.screens.shell.SHELL_NAV_CHAT_TAG
import id.nearyou.app.screens.shell.SHELL_NAV_HOME_TAG
import id.nearyou.app.screens.shell.SIDE_BAR_BUTTON_TAG
import id.nearyou.app.screens.shell.ShellTestFakes
import id.nearyou.app.ui.components.PAGE_COLUMN_TAG
import org.junit.runner.RunWith
import org.koin.compose.KoinContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.koin.mp.KoinPlatformTools
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val ACTOR = "11111111-1111-1111-1111-111111111111"

/** `mobile-chat` § "Pesan shows the list and the conversation side by side on a wide tablet". One dp is one px here. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w1280dp-h800dp-land-mdpi")
@OptIn(ExperimentalTestApi::class)
class ConversationPanesTest {
    private val dewi = item("c1", "Dewi Lestari", "dewi.kuliner", unread = 2)
    private val raka = item("c2", "Raka Pratama", "raka.jkt", unread = 1)
    private val conversations = FakeConversationsFlow(ConversationListOutcome.Loaded(listOf(dewi, raka), null)).apply { unreadCount = 2 }
    private val notifications = FakeNotificationsFlow()
    private val people = FakeFollowListFlow()
    private val pushTaps = PushTapNavSignal()
    private val partner = ThreadPartner("partner-c1", "dewi.kuliner", "Dewi Lestari", isPremium = false, locationCity = null)
    private val chat = FakeChatFlow(partnerOutcomes = listOf(ThreadPartnerOutcome.Loaded(partner), ThreadPartnerOutcome.Unavailable))
    private val systemBack = FakeSystemBack()
    private lateinit var backStack: NavBackStack<NavKey>

    private fun item(
        id: String,
        name: String,
        username: String,
        unread: Int = 0,
    ) = ConversationListItemDto(
        conversation = ConversationDto(id = id, createdAt = "2026-06-01T10:00:00Z", lastMessageAt = "2026-06-02T11:00:00Z"),
        partner = PartnerProfileDto(id = "partner-$id", username = username, displayName = name, isPremium = false),
        unreadCount = unread,
    )

    private fun thread(item: ConversationListItemDto) =
        ChatThreadRoute(item.conversation.id, item.partner.username, item.partner.displayName, item.partner.isPremium)

    @BeforeTest
    fun setUp() {
        startKoin {
            modules(
                ShellTestFakes(notifications = notifications, conversations = conversations).module,
                module {
                    single<ChatFlow> { chat }
                    single<FollowListFlow> { people }
                    single { pushTaps }
                    single<ChatRealtimeSubscriber> { FakeChatRealtimeSubscriber() }
                    single<ViewerIdProvider> { ViewerIdProvider { "self-1" } }
                    single<PostEditFlow> { FakePostEditFlow() }
                    single<NotificationPermissionController> {
                        FakeNotificationPermissionController(
                            NotificationPermissionStatus.GRANTED,
                            NotificationPermissionStatus.GRANTED,
                            false,
                        )
                    }
                    single<NotificationPromptOneShot> { FakeNotificationPromptOneShot(claimed = true) }
                },
            )
        }
    }

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    private fun onPesan(
        host: @Composable (app: @Composable () -> Unit) -> Unit = { it() },
        block: ComposeUiTest.() -> Unit,
    ) = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides systemBack) {
                KoinContext { host { TestNavHost(HomeRoute, onBackStack = { backStack = it }) } }
            }
        }
        tap(SHELL_NAV_CHAT_TAG)
        block()
    }

    private fun ComposeUiTest.tap(
        tag: String,
        index: Int = 0,
    ) {
        onAllNodesWithTag(tag)[index].performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.change(action: () -> Unit) {
        runOnUiThread {
            action()
            Snapshot.sendApplyNotifications()
        }
        waitForIdle()
    }

    private fun ComposeUiTest.count(tag: String) = onAllNodesWithTag(tag).fetchSemanticsNodes().size

    private fun ComposeUiTest.bounds(tag: String) = onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    /** Which rows of the list are marked. */
    private fun ComposeUiTest.marked(): List<Boolean> =
        onAllNodesWithTag(CONVERSATION_ROW_TAG).fetchSemanticsNodes().map {
            it.config.getOrNull(SemanticsProperties.Selected) == true
        }

    /** The thread at the right of the list, by the partner's name in its bar. */
    private fun ComposeUiTest.assertThread(name: String) =
        assertTrue(onAllNodesWithText(name).fetchSemanticsNodes().any { it.boundsInRoot.left >= 481f }, "the thread of $name")

    private fun stack(): List<NavKey> = backStack.toList()

    @Test
    fun withoutAnOpenConversation_theRightSideSaysWhatToDo() =
        onPesan {
            assertEquals(80f to 1280f, bounds(PAGE_COLUMN_TAG).let { it.left to it.right })
            assertEquals(80f to 480f, bounds(CONVERSATION_LIST_TAG).let { it.left to it.right })
            assertEquals(481f to 1280f, bounds(CONVERSATION_PANE_EMPTY_TAG).let { it.left to it.right })
            onNodeWithTag(CONVERSATION_PANE_EMPTY_TAG).assertExists()
            onNode(hasText("Pilih percakapan. Isinya tampil di sini.")).assertExists()
            assertEquals(listOf(false, false), marked())
            onNodeWithTag(CONVERSATION_LIST_NEW_MESSAGE_TAG).assertDoesNotExist()
            onNodeWithTag(SIDE_BAR_BUTTON_TAG).assertContentDescriptionEquals("Pesan baru")
        }

    @Test
    fun aRow_opensBesideTheList_andAnotherRowReplacesIt() =
        onPesan {
            tap(CONVERSATION_ROW_TAG, 0)
            assertEquals(listOf(HomeRoute, thread(dewi)), stack())
            assertThread("Dewi Lestari")
            onNodeWithTag(CHAT_THREAD_BACK_TAG).assertDoesNotExist()
            assertTrue(bounds(CHAT_THREAD_INPUT_TAG).left >= 481f)
            assertEquals(80f to 480f, bounds(CONVERSATION_LIST_TAG).let { it.left to it.right })
            assertEquals(listOf(true, false), marked())

            tap(CONVERSATION_ROW_TAG, 1)
            assertEquals(listOf(HomeRoute, thread(raka)), stack())
            assertThread("Raka Pratama")
            assertEquals(listOf(false, true), marked())
            assertEquals(1, count(PAGE_COLUMN_TAG))
        }

    @Test
    fun aScreenReader_readsTheSideBar_thenTheList_thenTheConversation() =
        onPesan {
            tap(CONVERSATION_ROW_TAG, 0)

            /** What is read as one: the outermost group around a node. */
            fun group(tag: String) =
                generateSequence(onNodeWithTag(tag).fetchSemanticsNode()) { it.parent }
                    .last { it.config.getOrNull(SemanticsProperties.IsTraversalGroup) == true }

            fun sides(tag: String) = group(tag).boundsInRoot.let { it.left to it.right }
            assertEquals(0f to 80f, sides(SIDE_BAR_BUTTON_TAG))
            assertEquals(-1f, group(SIDE_BAR_BUTTON_TAG).config.getOrNull(SemanticsProperties.TraversalIndex))
            assertEquals(80f to 480f, sides(CONVERSATION_LIST_TAG))
            assertEquals(481f to 1280f, sides(CHAT_THREAD_INPUT_TAG))
        }

    @Test
    fun theOpenRow_changesNothing_andKeepsWhatWasTyped() =
        onPesan {
            tap(CONVERSATION_ROW_TAG, 0)
            onNodeWithTag(CHAT_THREAD_INPUT_TAG).performTextInput("halo")
            tap(CONVERSATION_ROW_TAG, 0)
            assertEquals(listOf(HomeRoute, thread(dewi)), stack())
            onNodeWithTag(CHAT_THREAD_INPUT_TAG).assertTextContains("halo")
        }

    @Test
    fun back_closesTheConversation_andThenGoesToBeranda() =
        onPesan {
            tap(CONVERSATION_ROW_TAG, 0)
            change { systemBack.back() }
            assertEquals(listOf<NavKey>(HomeRoute), stack())
            onNodeWithTag(CONVERSATION_PANE_EMPTY_TAG).assertExists()
            assertEquals(listOf(false, false), marked())
            change { systemBack.back() }
            onNodeWithTag(SHELL_NAV_HOME_TAG).assertIsSelected()
            assertEquals(0, systemBack.leftTheApp)
        }

    @Test
    fun theListAndTheCount_areReadAgain_whenTheConversationIsRead_getsAMessage_andCloses() =
        onPesan {
            // The server marks a conversation read only after the thread asked for it.
            chat.onMarkRead = {
                conversations.outcome = ConversationListOutcome.Loaded(listOf(dewi.copy(unreadCount = 0), raka), null)
                conversations.unreadCount = 1
            }
            tap(CONVERSATION_ROW_TAG, 0)
            waitUntil(timeoutMillis = 5_000) { countOnPesan() == "1 percakapan belum dibaca" }
            val unread = onAllNodesWithTag(CONVERSATION_ROW_UNREAD_TAG, useUnmergedTree = true).fetchSemanticsNodes().size
            assertEquals(1, unread, "only Raka's row is unread")

            val sent = LastMessageDto("sampai nanti", createdAt = "2026-06-02T12:00:00Z", isOwn = true, isRedacted = false)
            conversations.outcome =
                ConversationListOutcome.Loaded(listOf(dewi.copy(unreadCount = 0, lastMessage = sent), raka), null)
            onNodeWithTag(CHAT_THREAD_INPUT_TAG).performTextInput("sampai nanti")
            tap(CHAT_THREAD_SEND_TAG)
            onNodeWithText("Kamu: sampai nanti", useUnmergedTree = true).assertExists()
            val reads = conversations.loadInvocationCount
            change { systemBack.back() }
            assertTrue(conversations.loadInvocationCount > reads, "closed")
        }

    private fun ComposeUiTest.countOnPesan(): String? =
        onNodeWithTag(SHELL_NAV_CHAT_TAG).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    @Test
    fun aPageOverTheConversation_standsAlone_andBothColumnsComeBack() =
        onPesan {
            tap(CONVERSATION_ROW_TAG, 0)
            onNodeWithTag(CHAT_THREAD_INPUT_TAG).performTextInput("halo")
            tap(CHAT_THREAD_MENU_TAG)
            onNodeWithText("Lihat profil").performClick()
            waitForIdle()
            assertEquals(listOf(HomeRoute, thread(dewi), ProfileRoute("partner-c1")), stack())
            assertEquals(380f to 980f, bounds(PAGE_COLUMN_TAG).let { it.left to it.right })
            assertEquals(0, count(CONVERSATION_LIST_TAG) + count(CHAT_THREAD_INPUT_TAG))
            change { backStack.popUnlessLast() }
            assertEquals(listOf(true, false), marked())
            onNodeWithTag(CHAT_THREAD_INPUT_TAG).assertTextContains("halo")
        }

    @Test
    fun aThreadFromAnotherSection_standsInTheOneColumn() =
        onPesan {
            tap(SHELL_NAV_HOME_TAG)
            change { backStack.add(thread(dewi)) }
            assertEquals(380f to 980f, bounds(PAGE_COLUMN_TAG).let { it.left to it.right })
            tap(CHAT_THREAD_BACK_TAG)
            assertEquals(listOf<NavKey>(HomeRoute), stack())
        }

    @Test
    fun aPersonFromPesanBaru_replacesTheOpenConversation() {
        val stack = NavBackStack<NavKey>(HomeRoute, thread(dewi))
        stack.openConversation(thread(raka))
        assertEquals(listOf(HomeRoute, thread(raka)), stack.toList())
        // The person whose conversation is open: no second copy of it, in one column too.
        stack.openConversation(thread(raka))
        assertEquals(listOf(HomeRoute, thread(raka)), stack.toList())
        // From a page over the conversation, the page stays where it is.
        val over = NavBackStack<NavKey>(HomeRoute, thread(dewi), FaqRoute)
        over.openConversation(thread(raka))
        assertEquals(listOf(HomeRoute, thread(dewi), FaqRoute, thread(raka)), over.toList())
    }

    @Test
    fun pesanBaru_opensTheConversationBesideTheList() {
        people.responder = { _, _ -> FakeFollowListFlow.page(listOf("u1"), null) }
        chat.createOutcome = CreateConversationOutcome.Ready("c3")
        onPesan {
            tap(CONVERSATION_ROW_TAG, 0)
            tap(SIDE_BAR_BUTTON_TAG)
            assertEquals(0, count(CONVERSATION_LIST_TAG), "the page of its own")
            tap(NEW_MESSAGE_ROW_TAG)
            assertEquals(listOf("c3"), stack().drop(1).map { (it as ChatThreadRoute).conversationId })
            assertEquals(1, count(CONVERSATION_LIST_TAG))
            assertThread("User u1")
        }
    }

    @Test
    fun aTappedPushNotification_replacesTheOpenConversation() =
        onPesan(
            host = { app ->
                val shown = remember { mutableStateOf(false) }
                app()
                SideEffect { shown.value = true }
                if (shown.value) PushTapNavigationEffect(backStack)
            },
        ) {
            tap(CONVERSATION_ROW_TAG, 0)
            for (id in listOf("c1", "c2")) {
                change { pushTaps.offer(PushTapRouting("chat_message", "message", "m1", ACTOR, """{"conversation_id":"$id"}""")) }
                waitUntil(timeoutMillis = 5_000) { pushTaps.pending.value == null }
                assertEquals(listOf(id), stack().drop(1).map { (it as ChatThreadRoute).conversationId })
                assertEquals(1, count(CONVERSATION_LIST_TAG))
            }
        }

    @Test
    fun comingBackToTheApp_readsTheCountsOnce_besideAConversation() {
        val owner =
            object : LifecycleOwner {
                val registry = LifecycleRegistry.createUnsafe(this)

                override val lifecycle: Lifecycle get() = registry
            }
        owner.registry.currentState = Lifecycle.State.RESUMED
        onPesan(host = { app -> CompositionLocalProvider(LocalLifecycleOwner provides owner, content = app) }) {
            tap(CONVERSATION_ROW_TAG, 0)
            val reads = notifications.unreadCountInvocationCount
            change {
                owner.registry.currentState = Lifecycle.State.STARTED
                owner.registry.currentState = Lifecycle.State.RESUMED
            }
            assertEquals(reads + 1, notifications.unreadCountInvocationCount)
        }
    }

    @Test
    fun aResizedWindow_keepsTheConversationAndWhatWasTyped() {
        var width by mutableStateOf(1280.dp)
        onPesan(
            host = { app ->
                val real = LocalWindowInfo.current
                val resized =
                    remember(real) {
                        object : WindowInfo by real {
                            override val containerSize get() = IntSize(width.value.toInt(), 800)
                        }
                    }
                CompositionLocalProvider(LocalWindowInfo provides resized) { Box(Modifier.width(width)) { app() } }
            },
        ) {
            tap(CONVERSATION_ROW_TAG, 0)
            onNodeWithTag(CHAT_THREAD_INPUT_TAG).performTextInput("halo")
            for ((size, lists) in listOf(800.dp to 0, 400.dp to 0, 1280.dp to 1)) {
                change { width = size }
                assertEquals(lists, count(CONVERSATION_LIST_TAG), "the list at $size")
                assertEquals(1 - lists, count(CHAT_THREAD_BACK_TAG), "the back button at $size")
                assertEquals(listOf(HomeRoute, thread(dewi)), stack())
                onNodeWithTag(CHAT_THREAD_INPUT_TAG).assertTextContains("halo")
            }
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h1280dp-port-mdpi")
    fun aNarrowerTablet_showsOneColumn() =
        onPesan {
            assertEquals(140f to 740f, bounds(CONVERSATION_LIST_TAG).let { it.left to it.right })
            tap(CONVERSATION_ROW_TAG, 0)
            assertEquals(0, count(CONVERSATION_LIST_TAG))
            onNodeWithTag(CHAT_THREAD_BACK_TAG).assertExists()
        }
}
