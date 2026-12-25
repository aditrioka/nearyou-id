package id.nearyou.app.screens.chat

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTopPositionInRootIsEqualTo
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import id.nearyou.app.chat.ChatFlow
import id.nearyou.app.chat.ChatMessageDto
import id.nearyou.app.chat.ChatThreadOutcome
import id.nearyou.app.chat.ConversationDto
import id.nearyou.app.chat.ConversationListItemDto
import id.nearyou.app.chat.ConversationListOutcome
import id.nearyou.app.chat.ConversationsFlow
import id.nearyou.app.chat.FakeChatFlow
import id.nearyou.app.chat.FakeChatRealtimeSubscriber
import id.nearyou.app.chat.FakeConversationsFlow
import id.nearyou.app.chat.PartnerProfileDto
import id.nearyou.app.chat.SendOutcome
import id.nearyou.app.chat.ViewerIdProvider
import id.nearyou.app.data.block.BlockSubmitter
import id.nearyou.app.data.block.FakeBlockSubmitter
import id.nearyou.app.data.post.FakePostDeleteBackend
import id.nearyou.app.data.post.PostChanges
import id.nearyou.app.data.post.PostDeleteRepository
import id.nearyou.app.data.report.FakeReportSubmitter
import id.nearyou.app.data.report.ReportSubmitter
import id.nearyou.app.infra.revenuecat.OfferingsResult
import id.nearyou.app.infra.revenuecat.PurchaseController
import id.nearyou.app.infra.supabaserealtime.ChatRealtimeSubscriber
import id.nearyou.app.notifications.FakeNotificationPermissionController
import id.nearyou.app.notifications.FakeNotificationPromptOneShot
import id.nearyou.app.notifications.NotificationPermissionController
import id.nearyou.app.notifications.NotificationPermissionStatus
import id.nearyou.app.notifications.NotificationPromptOneShot
import id.nearyou.app.post.FakePostEditFlow
import id.nearyou.app.post.PostEditFlow
import id.nearyou.app.push.fakeFcmTokenRegistrar
import id.nearyou.app.screens.paywall.FakePurchaseController
import id.nearyou.app.screens.routing.ChatThreadRoute
import id.nearyou.app.screens.routing.ConversationPickerRoute
import id.nearyou.app.screens.routing.PaywallEntry
import id.nearyou.app.screens.routing.PaywallRoute
import id.nearyou.app.screens.routing.TestNavHost
import id.nearyou.app.theme.NearYouTheme
import id.nearyou.app.ui.components.DAILY_CAP_DIALOG_CLOSE_TAG
import id.nearyou.app.ui.components.DAILY_CAP_DIALOG_PREMIUM_TAG
import id.nearyou.app.ui.components.DAILY_CAP_DIALOG_TAG
import id.nearyou.app.ui.components.LOAD_MORE_RETRY_TAG
import org.junit.runner.RunWith
import org.koin.compose.KoinContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.koin.mp.KoinPlatformTools
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

private const val POST_ID = "11111111-1111-1111-1111-777777777777"
private const val SHARE_FAILED = "Gagal membagikan. Coba lagi." // chat_share_failed
private const val SHARE_BLOCKED = "Tidak dapat membagikan ke user ini." // chat_share_blocked

// chat_cap_upsell with the cap dialog's 3600s countdown ("1 j 0 mnt").
private const val CHAT_CAP_1H =
    "Kamu sudah mengirim 50 pesan hari ini. Upgrade ke Premium untuk chat tanpa batas, atau tunggu reset dalam 1 j 0 mnt."

/**
 * cap-upsell-parity (`mobile-chat-embedded-posts` § The conversation picker): a share is a chat send, so the
 * Free 50/day cap's `429` shows the shared frame-18 cap dialog — NOT the generic failed snackbar — and its
 * "Aktifkan Premium" opens the paywall as `CHAT_CAP`. A blocked or failed share shows its message for its full time.
 * The results themselves are covered by `ConversationPickerViewModelTest`.
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@OptIn(ExperimentalTestApi::class)
class ConversationPickerScreenTest {
    private fun installKoin(
        sendOutcome: SendOutcome,
        partnerIsPremium: Boolean = false,
        nextCursor: String? = null,
        furtherPage: () -> ConversationListOutcome = { ConversationListOutcome.Loaded(emptyList(), null) },
        // chat-thread-header-menu: the thread a share opens (its history, and the notification prompt's state).
        threadHistory: List<ChatMessageDto> = emptyList(),
        notificationStatus: NotificationPermissionStatus = NotificationPermissionStatus.GRANTED,
        promptClaimed: Boolean = true,
    ) {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        val row =
            ConversationListItemDto(
                conversation = ConversationDto(id = "conv-1", createdAt = "2026-06-01T09:00:00Z", lastMessageAt = null),
                partner = PartnerProfileDto(id = "ignored", username = "raka", displayName = "Raka", isPremium = partnerIsPremium),
            )
        startKoin {
            modules(
                module {
                    single<ConversationsFlow> {
                        FakeConversationsFlow().apply {
                            responder = { _, cursor ->
                                if (cursor == null) ConversationListOutcome.Loaded(listOf(row), nextCursor) else furtherPage()
                            }
                        }
                    }
                    single<ChatFlow> {
                        FakeChatFlow(historyOutcomes = listOf(ChatThreadOutcome.Loaded(threadHistory, null)), sendOutcome = sendOutcome)
                    }
                    // The host-push test navigates onward to PaywallRoute (Unconfigured fail-soft state).
                    single<PurchaseController> { FakePurchaseController(OfferingsResult.Unavailable) }
                    // The successful-share host test lands on the chat thread.
                    single<ChatRealtimeSubscriber> { FakeChatRealtimeSubscriber() }
                    single<ViewerIdProvider> { ViewerIdProvider { "viewer" } }
                    single<ReportSubmitter> { FakeReportSubmitter() }
                    single<BlockSubmitter> { FakeBlockSubmitter() }
                    single<PostEditFlow> { FakePostEditFlow() }
                    // The thread a share opens shows the shared post card, which reads the delete seam.
                    single<PostDeleteRepository> { FakePostDeleteBackend().repository }
                    single { PostChanges() }
                    single<NotificationPermissionController> { FakeNotificationPermissionController(notificationStatus) }
                    single<NotificationPromptOneShot> { FakeNotificationPromptOneShot(claimed = promptClaimed) }
                    single { fakeFcmTokenRegistrar() }
                },
            )
        }
    }

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    // The picker reuses the conversation-list row (frame 2), so it shows the same partner identity: the display
    // name over the @handle.
    @Test
    @Config(qualifiers = "w360dp-h640dp-mdpi")
    fun pickerRow_showsTheConversationListIdentity_directlyBelowThe48dpBar() {
        installKoin(SendOutcome.NetworkError)
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        ConversationPickerScreen(postId = POST_ID, onBack = {}, onSelectConversation = { _, _, _, _ -> })
                    }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_PICKER_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Raka").assertExists()
            onNodeWithText("@raka").assertExists()
            onNodeWithTag(CONVERSATION_PICKER_ROW_TAG).assertTopPositionInRootIsEqualTo(49.dp)
        }
    }

    @Test
    fun rateLimitedShare_showsChatCapDialog_notTheFailedSnackbar() {
        installKoin(SendOutcome.RateLimited(retryAfterSeconds = 3_600))
        var activated = 0
        var navigated = 0
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        ConversationPickerScreen(
                            postId = POST_ID,
                            onBack = {},
                            onSelectConversation = { _, _, _, _ -> navigated++ },
                            onActivatePremium = { activated++ },
                        )
                    }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_PICKER_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(CONVERSATION_PICKER_ROW_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(DAILY_CAP_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(CHAT_CAP_1H).assertExists()
            onNodeWithText(SHARE_FAILED).assertDoesNotExist()
            assertEquals(0, navigated, "a capped share never opens the thread")
            onNodeWithTag(DAILY_CAP_DIALOG_PREMIUM_TAG).performClick()
            waitForIdle()
            assertEquals(1, activated, "the CTA opens the paywall via the host")
            onNodeWithTag(DAILY_CAP_DIALOG_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun failedShare_showsItsMessageForItsFullTime_onEveryTry() = assertShareMessage(SendOutcome.NetworkError, SHARE_FAILED)

    @Test
    fun blockedShare_showsItsMessageForItsFullTime_onEveryTry() = assertShareMessage(SendOutcome.Blocked, SHARE_BLOCKED)

    /** Still there after a second: a message whose effect was cancelled is in the tree only while it fades out. */
    private fun assertShareMessage(
        outcome: SendOutcome,
        message: String,
    ) {
        installKoin(outcome)
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        ConversationPickerScreen(postId = POST_ID, onBack = {}, onSelectConversation = { _, _, _, _ -> })
                    }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_PICKER_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            mainClock.autoAdvance = false
            onNodeWithTag(CONVERSATION_PICKER_ROW_TAG).performClick()
            mainClock.advanceTimeBy(1_000)
            onNodeWithText(message).assertExists()

            mainClock.advanceTimeBy(6_000)
            onNodeWithText(message).assertDoesNotExist()

            // The result was cleared too, so the same failure later on shows its message again.
            mainClock.advanceTimeBy(1_000)
            onNodeWithTag(CONVERSATION_PICKER_ROW_TAG).performClick()
            mainClock.advanceTimeBy(1_000)
            onNodeWithText(message).assertExists()
        }
    }

    @Test
    fun chatCapDialog_tutupDismissesWithoutOpeningThePaywall() {
        installKoin(SendOutcome.RateLimited(retryAfterSeconds = 3_600))
        var activated = 0
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        ConversationPickerScreen(
                            postId = POST_ID,
                            onBack = {},
                            onSelectConversation = { _, _, _, _ -> },
                            onActivatePremium = { activated++ },
                        )
                    }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_PICKER_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(CONVERSATION_PICKER_ROW_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(DAILY_CAP_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(DAILY_CAP_DIALOG_CLOSE_TAG).performClick()
            waitForIdle()
            onNodeWithTag(DAILY_CAP_DIALOG_TAG).assertDoesNotExist()
            assertEquals(0, activated, "Tutup only dismisses")
        }
    }

    // mobile-chat-embedded-posts: a failed further page keeps the rows; the footer retry appends it.
    @Test
    fun failedFurtherPage_keepsTheRows_andTheFooterRetries() {
        val second =
            ConversationListItemDto(
                conversation = ConversationDto(id = "conv-2", createdAt = "2026-06-01T08:00:00Z", lastMessageAt = null),
                partner = PartnerProfileDto(id = "ignored-2", username = "dewi", displayName = "Dewi", isPremium = false),
            )
        var answer: ConversationListOutcome = ConversationListOutcome.NetworkError
        installKoin(SendOutcome.NetworkError, nextCursor = "page-2", furtherPage = { answer })
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        ConversationPickerScreen(postId = POST_ID, onBack = {}, onSelectConversation = { _, _, _, _ -> })
                    }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(LOAD_MORE_RETRY_TAG).fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithTag(CONVERSATION_PICKER_ROW_TAG).assertCountEquals(1)
            answer = ConversationListOutcome.Loaded(listOf(second), null)
            onNodeWithTag(LOAD_MORE_RETRY_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_PICKER_ROW_TAG).fetchSemanticsNodes().size == 2 }
        }
    }

    // The picker's app bar is the shared overlay back ARROW (described "Kembali"), like the conversation list.
    @Test
    fun backArrow_invokesOnBack() {
        installKoin(SendOutcome.NetworkError)
        var backCount = 0
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        ConversationPickerScreen(postId = POST_ID, onBack = { backCount++ }, onSelectConversation = { _, _, _, _ -> })
                    }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_PICKER_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(CONVERSATION_PICKER_BACK_TAG).assertContentDescriptionEquals("Kembali")
            onNodeWithTag(CONVERSATION_PICKER_BACK_TAG).performClick()
            waitForIdle()
            assertEquals(1, backCount)
        }
    }

    // Under the REAL appEntryProvider a successful share swaps the picker for the thread, carrying the partner's
    // display identity and Premium flag (the thread header badge, #286).
    @Test
    fun successfulShare_underHost_opensTheThreadWithThePartnerPremiumFlag() {
        val sent = ChatMessageDto(id = "m1", conversationId = "conv-1", senderId = "viewer", createdAt = "2026-06-01T12:00:00Z")
        installKoin(SendOutcome.Sent(sent), partnerIsPremium = true)
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(ConversationPickerRoute(POST_ID), onBackStack = { backStack = it }) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_PICKER_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(CONVERSATION_PICKER_ROW_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.last() is ChatThreadRoute }
            assertEquals(ChatThreadRoute("conv-1", "raka", "Raka", partnerIsPremium = true), backStack.last())
        }
    }

    // chat-thread-header-menu § "Prompt shown on the thread a share opens": the thread opens holding the shared post
    // (the viewer's own stored message), which is the first stored message of a fresh install.
    @Test
    fun promptShownOnTheThreadAShareOpens() {
        val shared =
            ChatMessageDto(
                id = "m1",
                conversationId = "conv-1",
                senderId = "viewer",
                createdAt = "2026-06-01T12:00:00Z",
                embeddedPostId = POST_ID,
            )
        installKoin(
            SendOutcome.Sent(shared),
            threadHistory = listOf(shared),
            notificationStatus = NotificationPermissionStatus.NOT_DETERMINED,
            promptClaimed = false,
        )
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(ConversationPickerRoute(POST_ID), onBackStack = { backStack = it }) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_PICKER_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(CONVERSATION_PICKER_ROW_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.last() is ChatThreadRoute }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText("Aktifkan notifikasi agar kamu tahu saat ada pesan baru.").fetchSemanticsNodes().isNotEmpty()
            }
        }
    }

    // The host-push half under the REAL appEntryProvider: the picker's cap CTA pushes PaywallRoute(CHAT_CAP).
    @Test
    fun chatCapCta_underHost_pushesPaywallRouteChatCap() {
        installKoin(SendOutcome.RateLimited(retryAfterSeconds = 3_600))
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(ConversationPickerRoute(POST_ID), onBackStack = { backStack = it }) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(CONVERSATION_PICKER_ROW_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(CONVERSATION_PICKER_ROW_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(DAILY_CAP_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(DAILY_CAP_DIALOG_PREMIUM_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.last() is PaywallRoute }
            assertEquals(PaywallRoute(PaywallEntry.CHAT_CAP), backStack.last())
        }
    }
}
