package id.nearyou.app.screens.notifications

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import id.nearyou.app.notifications.FakeNotificationsFlow
import id.nearyou.app.notifications.NotificationsFlow
import id.nearyou.app.notifications.NotificationsOutcome
import id.nearyou.app.notifications.PartnerResolution
import id.nearyou.app.notifications.fakeNotification
import id.nearyou.app.post.PostTargetResolution
import id.nearyou.app.screens.home.PostDetailTarget
import id.nearyou.app.theme.NearYouTheme
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Canonical Bahasa Indonesia row copy (byte-identical to shared/resources strings.xml).
private const val COPY_POST_LIKED = "Seseorang menyukai postingan kamu" // notif_post_liked
private const val COPY_FOLLOWED = "Seseorang mulai mengikuti kamu" // notif_followed
private const val COPY_CHAT = "Pesan baru" // notif_chat_message
private const val COPY_SUB_EXPIRED = "Langganan Premium kamu telah berakhir" // notif_subscription_expired (#343)
private const val POST_UNAVAILABLE = "Postingan tidak tersedia" // notifications_post_unavailable
private const val CONVERSATION_UNAVAILABLE = "Percakapan tidak tersedia" // notifications_conversation_unavailable

// UUID-shaped so the "never rendered" substring checks are meaningful.
private const val REPLY_UUID = "9e8d7c6b-5a49-4382-9172-6a5b4c3d2e1f"
private const val CONV_UUID = "0f3c1d2e-4a5b-4c6d-8e7f-901234567890"
private const val COPY_AUTO_HIDDEN = "Postingan kamu disembunyikan otomatis" // notif_post_auto_hidden
private const val COPY_CHAT_REDACTED = "Sebuah pesan di percakapanmu dihapus oleh moderator" // notif_chat_message_redacted
private const val COPY_APPEAL_APPROVED = "Banding kamu diterima — akunmu aktif kembali" // notif_appeal_approved (#390)

/**
 * Deep-link tap-through coverage of `NotificationsScreen` (`mobile-notifications-deep-link-targets` task
 * 6.3): tapping a row invokes the correct hoisted nav callback — `post` → `onOpenPost` (with `distanceM`
 * null), `followed` → `onOpenProfile(actor)`, `chat_message` → `onOpenChatThread(conversation, partner)` —
 * an unavailable post-target shows the non-blocking affordance and invokes NO callback, and a no-target
 * informational row invokes no callback. `notification-reply-and-redaction-deep-link` task 7.5 adds the
 * reply-target (→ `onOpenPost` focused on the reply) and actor-less redacted-chat (→ `onOpenChatThread` with
 * the conversation read's partner; unavailable → "Percakapan tidak tersedia", no callback) taps. In the Release-variant `*ScreenTest` exclude (the
 * `ui-test-manifest` host activity is debug-only).
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h891dp")
@OptIn(ExperimentalTestApi::class)
class NotificationsScreenNavTest {
    private lateinit var fake: FakeNotificationsFlow

    private fun installKoin(
        outcome: NotificationsOutcome,
        postTargetResolution: PostTargetResolution =
            PostTargetResolution.Resolved(
                postId = "p-resolved",
                authorUsername = "budi",
                authorDisplayName = "Budi",
                content = "halo dunia",
                cityName = "Jakarta",
                createdAtIso = "2026-05-31T10:00:00Z",
                likedByViewer = true,
                replyCount = 5,
                likeCount = 12,
                imageUrl = null,
                authorIsPremium = false,
            ),
        partnerResolution: PartnerResolution = PartnerResolution.Resolved("budi", "Budi"),
        conversationPartnerResolution: PartnerResolution = PartnerResolution.Resolved("sari", "Sari", isPremium = true),
    ) {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        fake =
            FakeNotificationsFlow(
                outcome = outcome,
                postTargetResolution = postTargetResolution,
                partnerResolution = partnerResolution,
                conversationPartnerResolution = conversationPartnerResolution,
            )
        startKoin { modules(module { single<NotificationsFlow> { fake } }) }
    }

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    @Test
    fun postTargetTap_invokesOnOpenPost_withNullDistance() {
        installKoin(
            NotificationsOutcome.Loaded(
                listOf(fakeNotification(id = "n1", type = "post_liked", targetType = "post", targetId = "p1")),
                null,
            ),
        )
        runComposeUiTest {
            var capturedPost: PostDetailTarget? = null
            var profileCalls = 0
            setContent {
                KoinContext {
                    NearYouTheme {
                        NotificationsScreen(
                            onOpenPost = { capturedPost = it },
                            onOpenProfile = { profileCalls++ },
                        )
                    }
                }
            }
            waitForIdle()
            onNodeWithText(COPY_POST_LIKED).performClick()
            waitForIdle()

            val post = requireNotNull(capturedPost) { "onOpenPost should be invoked for a post-target row" }
            assertNull(post.distanceM, "the by-id projection omits coordinates → distanceM is null")
            assertEquals("Jakarta", post.cityName)
            assertEquals(0, profileCalls, "no other nav callback fires")
        }
    }

    @Test
    fun followedTap_invokesOnOpenProfile_withActorId() {
        installKoin(
            NotificationsOutcome.Loaded(
                listOf(fakeNotification(id = "n1", type = "followed", targetType = null, actorUserId = "actor-1")),
                null,
            ),
        )
        runComposeUiTest {
            var capturedUserId: String? = null
            var postCalls = 0
            setContent {
                KoinContext {
                    NearYouTheme {
                        NotificationsScreen(
                            onOpenPost = { postCalls++ },
                            onOpenProfile = { capturedUserId = it },
                        )
                    }
                }
            }
            waitForIdle()
            onNodeWithText(COPY_FOLLOWED).performClick()
            waitForIdle()

            assertEquals("actor-1", capturedUserId, "onOpenProfile should be invoked with the follower's id")
            assertEquals(0, postCalls)
        }
    }

    @Test
    fun appealDecidedTap_invokesOnOpenAppealOnce_andMarksRead() {
        installKoin(
            NotificationsOutcome.Loaded(
                listOf(
                    fakeNotification(
                        id = "n1",
                        type = "appeal_decided",
                        actorUserId = null,
                        targetType = "appeal",
                        targetId = "appeal-1",
                        bodyData = buildJsonObject { put("decision", "approved") },
                    ),
                ),
                null,
            ),
        )
        runComposeUiTest {
            var appealCalls = 0
            var otherCalls = 0
            setContent {
                KoinContext {
                    NearYouTheme {
                        NotificationsScreen(
                            onOpenPost = { otherCalls++ },
                            onOpenProfile = { otherCalls++ },
                            onOpenChatThread = { _, _, _, _ -> otherCalls++ },
                            onOpenAppeal = { appealCalls++ },
                        )
                    }
                }
            }
            waitForIdle()
            onNodeWithText(COPY_APPEAL_APPROVED).performClick()
            waitForIdle()

            assertEquals(1, appealCalls, "onOpenAppeal is invoked exactly once (consumed-once nav signal)")
            assertEquals(0, otherCalls)
            assertEquals(listOf("n1"), fake.markReadIds, "the tap marks the row read")
            assertTrue(fake.resolvePostTargetIds.isEmpty() && fake.resolvePartnerIds.isEmpty(), "no by-id fetch")
        }
    }

    @Test
    fun chatMessageTap_invokesOnOpenChatThread_withResolvedPartner() {
        installKoin(
            NotificationsOutcome.Loaded(
                listOf(
                    fakeNotification(
                        id = "n1",
                        type = "chat_message",
                        targetType = "message",
                        actorUserId = "actor-1",
                        bodyData = buildJsonObject { put("conversation_id", "conv-1") },
                    ),
                ),
                null,
            ),
            // A Premium partner: the resolved flag reaches the thread header's badge (#286).
            partnerResolution = PartnerResolution.Resolved("budi", "Budi", isPremium = true),
        )
        runComposeUiTest {
            var captured: List<Any>? = null
            setContent {
                KoinContext {
                    NearYouTheme {
                        NotificationsScreen(
                            onOpenChatThread = { c, u, d, premium -> captured = listOf(c, u, d, premium) },
                        )
                    }
                }
            }
            waitForIdle()
            onNodeWithText(COPY_CHAT).performClick()
            waitForIdle()

            assertEquals(
                listOf<Any>("conv-1", "budi", "Budi", true),
                captured,
                "onOpenChatThread should carry the conversation + resolved partner",
            )
        }
    }

    @Test
    fun unavailablePostTap_showsAffordance_andInvokesNoCallback() {
        installKoin(
            NotificationsOutcome.Loaded(
                listOf(fakeNotification(id = "n1", type = "post_liked", targetType = "post", targetId = "p1")),
                null,
            ),
            postTargetResolution = PostTargetResolution.Unavailable,
        )
        runComposeUiTest {
            var postCalls = 0
            // Freeze the clock so the auto-dismissing affordance stays asserted (the LaunchedEffect delay
            // would otherwise advance under autoAdvance and clear it).
            mainClock.autoAdvance = false
            setContent {
                KoinContext {
                    NearYouTheme {
                        NotificationsScreen(onOpenPost = { postCalls++ })
                    }
                }
            }
            mainClock.advanceTimeByFrame()
            onNodeWithText(COPY_POST_LIKED).performClick()
            mainClock.advanceTimeByFrame()

            onNodeWithTag(NOTIFICATION_TARGET_UNAVAILABLE_TAG).assertExists()
            onNodeWithText(POST_UNAVAILABLE).assertExists()
            assertEquals(0, postCalls, "an unavailable post-target invokes no navigation")
        }
    }

    private fun redactedRow() =
        fakeNotification(
            id = "n1",
            type = "chat_message_redacted",
            targetType = "message",
            actorUserId = null,
            bodyData = buildJsonObject { put("conversation_id", CONV_UUID) },
        )

    @Test
    fun replyTargetTap_invokesOnOpenPost_forTheParent_focusedOnTheReply() {
        installKoin(
            NotificationsOutcome.Loaded(
                listOf(fakeNotification(id = "n1", type = "post_auto_hidden", targetType = "reply", targetId = REPLY_UUID)),
                null,
            ),
        )
        runComposeUiTest {
            val openedPosts = mutableListOf<PostDetailTarget>()
            setContent {
                KoinContext {
                    NearYouTheme {
                        NotificationsScreen(onOpenPost = { openedPosts += it })
                    }
                }
            }
            waitForIdle()
            onNodeWithText(COPY_AUTO_HIDDEN).performClick()
            waitForIdle()

            val post = openedPosts.single() // exactly once: the consumed signal does not re-fire
            assertEquals("p-resolved", post.postId)
            assertEquals(REPLY_UUID, post.focusReplyId)
            assertEquals(listOf(REPLY_UUID), fake.resolveReplyParentIds)
            assertEquals(listOf("n1"), fake.markReadIds)
            onNodeWithText(REPLY_UUID, substring = true).assertDoesNotExist()
        }
    }

    @Test
    fun redactedChatTap_invokesOnOpenChatThread_withTheConversationReadPartner() {
        installKoin(NotificationsOutcome.Loaded(listOf(redactedRow()), null))
        runComposeUiTest {
            val opened = mutableListOf<List<Any>>()
            setContent {
                KoinContext {
                    NearYouTheme {
                        NotificationsScreen(
                            onOpenChatThread = { c, u, d, premium -> opened += listOf(c, u, d, premium) },
                        )
                    }
                }
            }
            waitForIdle()
            onNodeWithText(COPY_CHAT_REDACTED).performClick()
            waitForIdle()

            assertEquals(listOf(listOf<Any>(CONV_UUID, "sari", "Sari", true)), opened, "opened exactly once")
            assertTrue(fake.resolvePartnerIds.isEmpty(), "no actor → no user-profile partner read")
            assertEquals(listOf(CONV_UUID), fake.resolveConversationPartnerIds)
            assertEquals(listOf("n1"), fake.markReadIds)
            onNodeWithText(CONV_UUID, substring = true).assertDoesNotExist()
        }
    }

    @Test
    fun unavailableRedactedChatTap_showsConversationAffordance_andInvokesNoCallback() {
        installKoin(
            NotificationsOutcome.Loaded(listOf(redactedRow()), null),
            conversationPartnerResolution = PartnerResolution.Unavailable,
        )
        runComposeUiTest {
            var chatCalls = 0
            mainClock.autoAdvance = false
            setContent {
                KoinContext {
                    NearYouTheme {
                        NotificationsScreen(onOpenChatThread = { _, _, _, _ -> chatCalls++ })
                    }
                }
            }
            mainClock.advanceTimeByFrame()
            onNodeWithText(COPY_CHAT_REDACTED).performClick()
            mainClock.advanceTimeByFrame()

            onNodeWithTag(NOTIFICATION_TARGET_UNAVAILABLE_TAG).assertExists()
            onNodeWithText(CONVERSATION_UNAVAILABLE).assertExists()
            onNodeWithText(POST_UNAVAILABLE).assertDoesNotExist()
            assertEquals(0, chatCalls, "a failed conversation read opens no blank-partner thread")

            // Transient: the affordance auto-dismisses (and the VM signal clears) after its display window.
            mainClock.advanceTimeBy(3_500)
            onNodeWithTag(NOTIFICATION_TARGET_UNAVAILABLE_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun informationalTap_invokesNoNavCallback() {
        installKoin(
            NotificationsOutcome.Loaded(
                listOf(fakeNotification(id = "n1", type = "subscription_expired", targetType = null, actorUserId = null)),
                null,
            ),
        )
        runComposeUiTest {
            var anyNav = false
            setContent {
                KoinContext {
                    NearYouTheme {
                        NotificationsScreen(
                            onOpenPost = { anyNav = true },
                            onOpenProfile = { anyNav = true },
                            onOpenChatThread = { _, _, _, _ -> anyNav = true },
                        )
                    }
                }
            }
            waitForIdle()
            onNodeWithText(COPY_SUB_EXPIRED).performClick()
            waitForIdle()

            assertTrue(!anyNav, "an informational no-target row navigates nowhere")
        }
    }
}
