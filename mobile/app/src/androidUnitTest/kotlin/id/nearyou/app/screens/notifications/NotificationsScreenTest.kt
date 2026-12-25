package id.nearyou.app.screens.notifications

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertTouchWidthIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import id.nearyou.app.notifications.FakeNotificationsFlow
import id.nearyou.app.notifications.MarkReadResult
import id.nearyou.app.notifications.NotificationsFlow
import id.nearyou.app.notifications.NotificationsOutcome
import id.nearyou.app.notifications.fakeNotification
import id.nearyou.app.theme.NearYouTheme
import id.nearyou.app.ui.components.LOAD_MORE_FOOTER_TAG
import id.nearyou.app.ui.components.LOAD_MORE_RETRY_TAG
import id.nearyou.app.ui.components.voiceOverParts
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
import org.robolectric.annotation.GraphicsMode
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

// Canonical Bahasa Indonesia copy (byte-identical to shared/resources strings.xml).
private const val TITLE = "Notifikasi" // notifications_title
private const val LOADING = "Sedang memuat notifikasi…" // notifications_loading
private const val EMPTY = "Belum ada notifikasi" // notifications_empty
private const val MARK_ALL = "Tandai semua dibaca" // notifications_mark_all_read
private const val ERROR_NETWORK = "Tidak bisa terhubung. Periksa koneksi internet kamu." // signin_error_network
private const val RETRY = "Coba lagi" // cta_retry
private const val COPY_POST_LIKED = "Seseorang menyukai postingan kamu" // notif_post_liked
private const val COPY_GENERIC = "Notifikasi baru" // notif_generic
private const val COPY_POST_REPLIED = "Seseorang membalas postingan kamu" // notif_post_replied
private const val GROUP_NEW = "Baru" // notifications_group_new
private const val GROUP_EARLIER = "Sebelumnya" // notifications_group_earlier
private const val YESTERDAY = "Kemarin" // date_yesterday — the row's compact relative age for the previous day

// notification-actor-identity (#194): the *_actor strings with %1$s substituted; the name sits inside
// invisible Unicode isolates (FSI … PDI) so a right-to-left name cannot flip the line.
private const val COPY_POST_LIKED_BOB =
    "${FIRST_STRONG_ISOLATE}Bob Builder$POP_DIRECTIONAL_ISOLATE menyukai postingan kamu" // notif_post_liked_actor
private const val COPY_FOLLOWED_BOBX = "${FIRST_STRONG_ISOLATE}bob_x$POP_DIRECTIONAL_ISOLATE mulai mengikuti kamu" // notif_followed_actor
private const val COPY_CHAT_PESAN = "Pesan baru dari ${FIRST_STRONG_ISOLATE}Pesan$POP_DIRECTIONAL_ISOLATE" // name = "Pesan"
private const val COPY_AUTO_HIDDEN = "Postingan kamu disembunyikan otomatis" // notif_post_auto_hidden

// Follow-up #343: the now-emitted types' specific copy (byte-identical to strings.xml).
// COPY_PRIVACY_FLIP_DATED is notif_privacy_flip_warning with %1$s already substituted with the
// local date of the fake row's body_data.privacy_flip_scheduled_at.
private const val COPY_PRIVACY_FLIP_DATED =
    "Profilmu akan jadi publik pada 14 Jul 2026 — perpanjang Premium untuk tetap privat"
private const val COPY_PRIVACY_FLIP_SOON =
    "Profilmu akan segera jadi publik — perpanjang Premium untuk tetap privat" // notif_privacy_flip_warning_soon
private const val COPY_BILLING_ISSUE =
    "Ada masalah penagihan langganan Premium kamu — periksa metode pembayaranmu" // notif_subscription_billing_issue
private const val COPY_SUBSCRIPTION_EXPIRED = "Langganan Premium kamu telah berakhir" // notif_subscription_expired
private const val COPY_CHAT_REDACTED = "Sebuah pesan di percakapanmu dihapus oleh moderator" // notif_chat_message_redacted
private const val COPY_ACCOUNT_ACTION = "Ada tindakan moderasi pada akunmu" // notif_account_action_applied
private const val COPY_DATA_EXPORT = "Ekspor datamu siap diunduh" // notif_data_export_ready
private const val COPY_APPLE_RELAY = "Email bayangan Apple kamu sudah diperbarui." // notif_apple_relay_email_changed (#433)
private const val COPY_USERNAME_RELEASE = "Username lama kamu akan dilepas pada 23 Jan 2027." // notif_username_release_scheduled
private const val COPY_USERNAME_RELEASE_SOON = "Username lama kamu akan segera dilepas." // notif_username_release_scheduled_soon

// appeal-decision-notification (#390): `appeal_decided` copy keyed by body_data.decision.
private const val COPY_APPEAL_APPROVED = "Banding kamu diterima — akunmu aktif kembali" // notif_appeal_approved
private const val COPY_APPEAL_REJECTED = "Banding kamu ditolak" // notif_appeal_rejected
private const val COPY_APPEAL_DECIDED = "Ada keputusan atas banding kamu" // notif_appeal_decided
private const val APPEAL_UUID = "33333333-3333-3333-3333-333333333333"
private const val ACTOR_UUID = "11111111-1111-1111-1111-111111111111"
private const val TARGET_UUID = "22222222-2222-2222-2222-222222222222"

/**
 * Render + interaction coverage of `NotificationsScreen` (`mobile-notifications-list` § "Test coverage").
 * Drives the screen via a `FakeNotificationsFlow` through Koin: the four states, the type-keyed
 * generic-actor copy + excerpt, the no-UUID PII guard, the unknown-`type` + missing-`body_data` tolerance,
 * the read/unread visual distinction, mark-read on tap (204 keep / 404 no-op / transport revert), and
 * mark-all-read. In the Release-variant `*ScreenTest` exclude (the `ui-test-manifest` host activity is
 * debug-only).
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h891dp")
@OptIn(ExperimentalTestApi::class)
class NotificationsScreenTest {
    private lateinit var fake: FakeNotificationsFlow

    private fun installKoin(
        outcome: NotificationsOutcome = NotificationsOutcome.Loaded(emptyList(), null),
        suspendForever: Boolean = false,
        markReadResult: MarkReadResult = MarkReadResult.Acknowledged,
        markReadThrows: Throwable? = null,
        loadMorePages: List<NotificationsOutcome> = emptyList(),
        suspendResolveOnCall: Int? = null,
    ) {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        fake =
            FakeNotificationsFlow(
                outcome = outcome,
                suspendForever = suspendForever,
                markReadResult = markReadResult,
                markReadThrows = markReadThrows,
                loadMorePages = loadMorePages,
                suspendResolveOnCall = suspendResolveOnCall,
            )
        startKoin { modules(module { single<NotificationsFlow> { fake } }) }
    }

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    @Test
    fun initialRender_showsTitle() {
        installKoin(NotificationsOutcome.Loaded(listOf(fakeNotification()), null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitForIdle()
            onNodeWithText(TITLE).assertExists()
        }
    }

    @Test
    fun loading_showsLoadingCopy() {
        installKoin(suspendForever = true)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            onNodeWithText(LOADING).assertExists()
        }
    }

    @Test
    fun empty_showsEmptyCopy() {
        installKoin(NotificationsOutcome.Loaded(emptyList(), null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(EMPTY).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(EMPTY).assertExists()
        }
    }

    @Test
    fun error_showsNetworkCopyAndRetry_andRetryReInvokes() {
        installKoin(NotificationsOutcome.NetworkError)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(ERROR_NETWORK).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(ERROR_NETWORK).assertExists()
            onNodeWithText(RETRY).assertExists()
            assertEquals(1, fake.loadInvocationCount)
            onNodeWithText(RETRY).performClick()
            waitForIdle()
            assertEquals(2, fake.loadInvocationCount, "retry re-invokes the fetch")
        }
    }

    @Test
    fun content_rendersTypeCopyAndExcerpt() {
        installKoin(
            NotificationsOutcome.Loaded(
                listOf(fakeNotification(type = "post_liked", bodyData = buildJsonObject { put("post_excerpt", "halo dunia") })),
                null,
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(COPY_POST_LIKED, substring = true).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(COPY_POST_LIKED, substring = true).assertExists()
            onNodeWithText("halo dunia", substring = true).assertExists()
        }
    }

    @Test
    fun row_neverRendersActorOrTargetUuid() {
        installKoin(
            NotificationsOutcome.Loaded(
                listOf(
                    fakeNotification(
                        type = "post_liked",
                        actorUserId = ACTOR_UUID,
                        targetId = TARGET_UUID,
                        bodyData = buildJsonObject { put("post_excerpt", "halo dunia") },
                    ),
                ),
                null,
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(COPY_POST_LIKED, substring = true).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(0, onAllNodesWithText(ACTOR_UUID, substring = true).fetchSemanticsNodes().size, "no actor UUID in the tree")
            assertEquals(0, onAllNodesWithText(TARGET_UUID, substring = true).fetchSemanticsNodes().size, "no target UUID in the tree")
            onNodeWithText("halo dunia", substring = true).assertExists()
        }
    }

    @Test
    fun actorIdentity_rendersTheActorNameBold_displayNameFirst() {
        installKoin(
            NotificationsOutcome.Loaded(
                listOf(
                    fakeNotification(id = "l", type = "post_liked", actorUsername = "bob_x", actorDisplayName = "Bob Builder"),
                    fakeNotification(
                        id = "f",
                        type = "followed",
                        targetType = null,
                        targetId = null,
                        actorUsername = "bob_x",
                        actorDisplayName = "",
                    ),
                    // A name that also occurs in the copy: the bold span must sit on the %1$s slot, not "Pesan" at 0.
                    fakeNotification(
                        id = "c",
                        type = "chat_message",
                        targetType = "message",
                        actorDisplayName = "Pesan",
                        bodyData = buildJsonObject {},
                    ),
                    // A non-actor type keeps its type copy even when an identity is present.
                    fakeNotification(id = "h", type = "post_auto_hidden", actorDisplayName = "Zed", bodyData = buildJsonObject {}),
                ),
                null,
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(COPY_POST_LIKED_BOB).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(COPY_FOLLOWED_BOBX).assertExists()
            onNodeWithText(COPY_CHAT_PESAN).assertExists()
            onNodeWithText(COPY_AUTO_HIDDEN).assertExists()
            assertEquals(0, onAllNodesWithText("Zed", substring = true).fetchSemanticsNodes().size, "non-actor type stays unnamed")
            val generic = onAllNodesWithText("Seseorang", substring = true).fetchSemanticsNodes()
            assertEquals(0, generic.size, "named rows drop the generic actor")
            assertEquals(0, onAllNodesWithText(ACTOR_UUID, substring = true).fetchSemanticsNodes().size, "no actor UUID in the tree")

            fun boldRange(text: String): IntRange {
                val node = onNodeWithText(text).fetchSemanticsNode()
                // The clickable row merges its texts (copy + excerpt) — pick the copy.
                val annotated = node.config.getOrNull(SemanticsProperties.Text)!!.single { it.text == text }
                val span = annotated.spanStyles.single { it.item.fontWeight == FontWeight.Bold }
                return span.start until span.end
            }
            val bob = COPY_POST_LIKED_BOB.indexOf("Bob Builder")
            assertEquals(bob until bob + "Bob Builder".length, boldRange(COPY_POST_LIKED_BOB))
            val slot = COPY_CHAT_PESAN.lastIndexOf("Pesan")
            assertEquals(slot until slot + "Pesan".length, boldRange(COPY_CHAT_PESAN), "bold sits on the name slot")
        }
    }

    @Test
    fun actorIdentity_absent_fallsBackToGenericCopyWithNoUuid() {
        installKoin(
            NotificationsOutcome.Loaded(
                listOf(fakeNotification(type = "post_replied", actorUserId = ACTOR_UUID, bodyData = buildJsonObject {})),
                null,
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(COPY_POST_REPLIED).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(0, onAllNodesWithText(ACTOR_UUID, substring = true).fetchSemanticsNodes().size, "no actor UUID in the tree")
        }
    }

    @Test
    fun unknownType_rendersGenericFallback() {
        installKoin(
            NotificationsOutcome.Loaded(listOf(fakeNotification(type = "some_future_type", bodyData = buildJsonObject {})), null),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(COPY_GENERIC, substring = true).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(COPY_GENERIC, substring = true).assertExists()
        }
    }

    @Test
    fun privacyFlipWarning_rendersDeadlineDateCopy() {
        installKoin(
            NotificationsOutcome.Loaded(
                listOf(
                    fakeNotification(
                        type = "privacy_flip_warning",
                        bodyData = buildJsonObject { put("privacy_flip_scheduled_at", "2026-07-14T10:31:00Z") },
                    ),
                ),
                null,
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText(COPY_PRIVACY_FLIP_DATED, substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText(COPY_PRIVACY_FLIP_DATED, substring = true).assertExists()
        }
    }

    @Test
    fun privacyFlipWarning_missingDeadline_rendersDatelessFallback() {
        installKoin(
            NotificationsOutcome.Loaded(
                listOf(fakeNotification(type = "privacy_flip_warning", bodyData = buildJsonObject {})),
                null,
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText(COPY_PRIVACY_FLIP_SOON, substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText(COPY_PRIVACY_FLIP_SOON, substring = true).assertExists()
        }
    }

    @Test
    fun usernameReleaseScheduled_rendersDateCopy_andDatelessFallback() {
        installKoin(
            NotificationsOutcome.Loaded(
                listOf(
                    fakeNotification(
                        id = "n1",
                        type = "username_release_scheduled",
                        bodyData =
                            buildJsonObject {
                                put("old_username", "nama_lama")
                                put("released_at", "2027-01-23T10:44:33.171095Z")
                            },
                    ),
                    fakeNotification(id = "n2", type = "username_release_scheduled", bodyData = buildJsonObject {}),
                ),
                null,
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText(COPY_USERNAME_RELEASE, substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText(COPY_USERNAME_RELEASE, substring = true).assertExists()
            onNodeWithText(COPY_USERNAME_RELEASE_SOON, substring = true).assertExists()
            assertEquals(0, onAllNodesWithText(COPY_GENERIC, substring = true).fetchSemanticsNodes().size)
        }
    }

    @Test
    fun siblingEmittedTypes_renderSpecificCopy() {
        installKoin(
            NotificationsOutcome.Loaded(
                listOf(
                    fakeNotification(id = "n1", type = "subscription_billing_issue", bodyData = buildJsonObject {}),
                    fakeNotification(id = "n2", type = "subscription_expired", bodyData = buildJsonObject {}),
                    fakeNotification(id = "n3", type = "chat_message_redacted", bodyData = buildJsonObject {}),
                    fakeNotification(id = "n4", type = "account_action_applied", bodyData = buildJsonObject {}),
                    fakeNotification(id = "n5", type = "data_export_ready", bodyData = buildJsonObject {}),
                    fakeNotification(id = "n6", type = "apple_relay_email_changed", bodyData = buildJsonObject {}),
                ),
                null,
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText(COPY_BILLING_ISSUE, substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText(COPY_BILLING_ISSUE, substring = true).assertExists()
            onNodeWithText(COPY_SUBSCRIPTION_EXPIRED, substring = true).assertExists()
            onNodeWithText(COPY_CHAT_REDACTED, substring = true).assertExists()
            onNodeWithText(COPY_ACCOUNT_ACTION, substring = true).assertExists()
            onNodeWithText(COPY_DATA_EXPORT, substring = true).assertExists()
            onNodeWithText(COPY_APPLE_RELAY, substring = true).assertExists()
            // None of the six fell through to the generic fallback.
            assertEquals(0, onAllNodesWithText(COPY_GENERIC, substring = true).fetchSemanticsNodes().size)
        }
    }

    @Test
    fun appealDecided_rendersDecisionKeyedCopy_withNoUuid() {
        installKoin(
            NotificationsOutcome.Loaded(
                listOf(
                    fakeNotification(
                        id = "n1",
                        type = "appeal_decided",
                        actorUserId = null,
                        targetType = "appeal",
                        targetId = APPEAL_UUID,
                        bodyData = buildJsonObject { put("decision", "approved") },
                    ),
                    fakeNotification(
                        id = "n2",
                        type = "appeal_decided",
                        actorUserId = null,
                        targetType = "appeal",
                        targetId = APPEAL_UUID,
                        bodyData = buildJsonObject { put("decision", "rejected") },
                    ),
                    fakeNotification(
                        id = "n3",
                        type = "appeal_decided",
                        actorUserId = null,
                        targetType = "appeal",
                        targetId = APPEAL_UUID,
                        bodyData = buildJsonObject {},
                    ),
                    fakeNotification(
                        id = "n4",
                        type = "appeal_decided",
                        actorUserId = null,
                        targetType = "appeal",
                        targetId = APPEAL_UUID,
                        bodyData = buildJsonObject { put("decision", "foo") },
                    ),
                ),
                null,
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText(COPY_APPEAL_APPROVED, substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText(COPY_APPEAL_APPROVED, substring = true).assertExists()
            // `substring = false`: "Banding kamu ditolak" must match the rejected row exactly, not a prefix.
            onNodeWithText(COPY_APPEAL_REJECTED).assertExists()
            // Absent AND unknown ("foo") decisions both render the neutral appeal copy.
            assertEquals(2, onAllNodesWithText(COPY_APPEAL_DECIDED, substring = true).fetchSemanticsNodes().size)
            assertEquals(0, onAllNodesWithText(COPY_GENERIC, substring = true).fetchSemanticsNodes().size)
            assertEquals(0, onAllNodesWithText(APPEAL_UUID, substring = true).fetchSemanticsNodes().size)
        }
    }

    @Test
    fun missingBodyData_rendersBaseCopyWithoutCrash() {
        installKoin(
            NotificationsOutcome.Loaded(listOf(fakeNotification(type = "post_liked", bodyData = buildJsonObject {})), null),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(COPY_POST_LIKED, substring = true).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(COPY_POST_LIKED, substring = true).assertExists()
        }
    }

    @Test
    fun readVsUnread_areVisuallyDistinct() {
        installKoin(
            NotificationsOutcome.Loaded(
                listOf(
                    fakeNotification(id = "unread", readAt = null),
                    fakeNotification(id = "read", readAt = "2026-05-31T11:00:00Z"),
                ),
                null,
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(COPY_POST_LIKED, substring = true).fetchSemanticsNodes().size == 2 }
            // Exactly one tinted background (the unread row); the read row has none.
            assertEquals(
                1,
                onAllNodesWithTag(NOTIFICATION_UNREAD_TAG, useUnmergedTree = true).fetchSemanticsNodes().size,
                "exactly one tinted row for the single unread row",
            )
        }
    }

    @Test
    fun tappingUnreadRow_marksItRead_on204() {
        installKoin(
            outcome = NotificationsOutcome.Loaded(listOf(fakeNotification(id = "n1", readAt = null)), null),
            markReadResult = MarkReadResult.Acknowledged,
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(
                timeoutMillis = 5_000,
            ) { onAllNodesWithTag(NOTIFICATION_UNREAD_TAG, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
            onNodeWithText(COPY_POST_LIKED, substring = true).performClick()
            waitUntil(
                timeoutMillis = 5_000,
            ) { onAllNodesWithTag(NOTIFICATION_UNREAD_TAG, useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
            assertEquals(listOf("n1"), fake.markReadIds, "a mark-read PATCH is issued for the tapped row")
        }
    }

    @Test
    fun tappingRow_404IsSilentNoOp_rowStaysRead() {
        installKoin(
            outcome = NotificationsOutcome.Loaded(listOf(fakeNotification(id = "n1", readAt = null)), null),
            markReadResult = MarkReadResult.NotFound,
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(
                timeoutMillis = 5_000,
            ) { onAllNodesWithTag(NOTIFICATION_UNREAD_TAG, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
            onNodeWithText(COPY_POST_LIKED, substring = true).performClick()
            // 404 keeps the optimistic flip (idempotent-looking) — the tint stays gone, no error surfaced.
            waitUntil(
                timeoutMillis = 5_000,
            ) { onAllNodesWithTag(NOTIFICATION_UNREAD_TAG, useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
            onNodeWithText(ERROR_NETWORK).assertDoesNotExist()
        }
    }

    @Test
    fun tappingRow_transportFailure_revertsToUnread() {
        installKoin(
            outcome = NotificationsOutcome.Loaded(listOf(fakeNotification(id = "n1", readAt = null)), null),
            markReadThrows = IllegalStateException("io"),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(
                timeoutMillis = 5_000,
            ) { onAllNodesWithTag(NOTIFICATION_UNREAD_TAG, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
            onNodeWithText(COPY_POST_LIKED, substring = true).performClick()
            // Optimistically flips to read, then the transport failure reverts it → the tint returns.
            waitUntil(
                timeoutMillis = 5_000,
            ) { onAllNodesWithTag(NOTIFICATION_UNREAD_TAG, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
            onNodeWithText(ERROR_NETWORK).assertDoesNotExist()
        }
    }

    @Test
    fun markAllRead_flipsEveryRowToRead() {
        installKoin(
            NotificationsOutcome.Loaded(
                listOf(fakeNotification(id = "n1", readAt = null), fakeNotification(id = "n2", readAt = null)),
                null,
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(
                timeoutMillis = 5_000,
            ) { onAllNodesWithTag(NOTIFICATION_UNREAD_TAG, useUnmergedTree = true).fetchSemanticsNodes().size == 2 }
            onNodeWithContentDescription(MARK_ALL).performClick()
            waitUntil(
                timeoutMillis = 5_000,
            ) { onAllNodesWithTag(NOTIFICATION_UNREAD_TAG, useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
            assertEquals(1, fake.markAllReadInvocationCount, "mark-all-read issued the read-all request")
        }
    }

    // Spec § "Pull-to-refresh re-invokes the fetch" — a pull-down on the list re-fires the first-page load
    // (mirroring the timeline screen tests' swipe via the list test tag).
    @Test
    fun pullToRefresh_reInvokesFetch() {
        installKoin(NotificationsOutcome.Loaded(listOf(fakeNotification(type = "post_liked")), null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText(COPY_POST_LIKED, substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(1, fake.loadInvocationCount)
            onNodeWithTag(NOTIFICATIONS_LIST_TAG).performTouchInput { swipeDown() }
            waitForIdle()
            assertEquals(2, fake.loadInvocationCount, "pull-to-refresh re-invokes the fetch")
        }
    }

    // ---- mobile-notifications-list infinite-scroll: cursor load-more (screen integration) ----

    // A short page-1 list keeps the footer within the load-more threshold, so the scroll-end detector fires
    // load-more without an explicit gesture; the appended page-2 row appears AND the follow-up reused the
    // page-1 cursor. Distinguishable row text is the `post_excerpt` body_data (rows have no free content
    // field — the type-keyed copy is identical across rows, so the excerpt is what differs per page).
    @Test
    fun loadMore_appendsTheNextPage_reusingTheCursor() {
        installKoin(
            outcome =
                NotificationsOutcome.Loaded(
                    listOf(fakeNotification(id = "n1", bodyData = buildJsonObject { put("post_excerpt", "PAGE1_EXCERPT") })),
                    "c1",
                ),
            loadMorePages =
                listOf(
                    NotificationsOutcome.Loaded(
                        listOf(fakeNotification(id = "n2", bodyData = buildJsonObject { put("post_excerpt", "PAGE2_EXCERPT") })),
                        null,
                    ),
                ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("PAGE2_EXCERPT", substring = true).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("PAGE1_EXCERPT", substring = true).assertExists()
            onNodeWithText("PAGE2_EXCERPT", substring = true).assertExists()
            assertEquals(listOf("c1"), fake.loadMoreCalls, "load-more fetched the retained cursor c1")
        }
    }

    // A failed load-more shows the non-destructive retry footer (page-1 retained); tapping retry recovers.
    @Test
    fun loadMoreError_showsRetryFooter_andRetryRecovers() {
        installKoin(
            outcome =
                NotificationsOutcome.Loaded(
                    listOf(fakeNotification(id = "n1", bodyData = buildJsonObject { put("post_excerpt", "PAGE1_EXCERPT") })),
                    "c1",
                ),
            loadMorePages =
                listOf(
                    NotificationsOutcome.NetworkError,
                    NotificationsOutcome.Loaded(
                        listOf(fakeNotification(id = "n2", bodyData = buildJsonObject { put("post_excerpt", "PAGE2_EXCERPT") })),
                        null,
                    ),
                ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(LOAD_MORE_RETRY_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("PAGE1_EXCERPT", substring = true).assertExists() // the loaded list is retained on load-more failure
            onNodeWithTag(LOAD_MORE_RETRY_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("PAGE2_EXCERPT", substring = true).fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithTag(LOAD_MORE_RETRY_TAG).assertCountEquals(0) // footer clears on success
        }
    }

    // ---- STG-4: mockup frame 4 groups + per-type icons ----

    @Test
    fun groups_renderBaruOverTheUnreadRows_thenSebelumnyaOverTheReadRows() {
        installKoin(
            NotificationsOutcome.Loaded(
                listOf(
                    // Server order is newest-first: the read row is newer than the old unread one, yet Baru leads.
                    fakeNotification(
                        id = "r1",
                        createdAt = "2026-05-31T11:00:00Z",
                        readAt = "2026-05-31T11:05:00Z",
                        bodyData = buildJsonObject { put("post_excerpt", "ROW_READ") },
                    ),
                    fakeNotification(
                        id = "u1",
                        createdAt = "2026-05-25T08:00:00Z",
                        bodyData = buildJsonObject { put("post_excerpt", "ROW_UNREAD") },
                    ),
                ),
                null,
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(GROUP_EARLIER).fetchSemanticsNodes().isNotEmpty() }
            val y = { text: String -> onNodeWithText(text, substring = true).fetchSemanticsNode().positionInRoot.y }
            assertTrue(y(GROUP_NEW) < y("ROW_UNREAD"), "Baru heads the unread row")
            assertTrue(y("ROW_UNREAD") < y(GROUP_EARLIER), "the unread group comes first, though the read row is newer")
            assertTrue(y(GROUP_EARLIER) < y("ROW_READ"), "Sebelumnya heads the read row")
        }
    }

    // Frame-4 side effect (deliberate): marking rows read moves them into Sebelumnya, emptying Baru.
    @Test
    fun markAllRead_movesEveryRowUnderSebelumnya_andDropsTheBaruHeader() {
        installKoin(
            NotificationsOutcome.Loaded(
                listOf(fakeNotification(id = "n1", readAt = null), fakeNotification(id = "n2", readAt = null)),
                null,
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(GROUP_NEW).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(GROUP_EARLIER).assertDoesNotExist()

            onNodeWithContentDescription(MARK_ALL).performClick()

            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(GROUP_EARLIER).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(GROUP_NEW).assertDoesNotExist()
            val earlierTop = onNodeWithText(GROUP_EARLIER).fetchSemanticsNode().positionInRoot.y
            onAllNodesWithText(COPY_POST_LIKED, substring = true).fetchSemanticsNodes().forEach {
                assertTrue(it.positionInRoot.y > earlierTop, "every read row sits under Sebelumnya")
            }
        }
    }

    @Test
    fun anAllReadInbox_showsOnlyTheSebelumnyaHeader() {
        installKoin(NotificationsOutcome.Loaded(listOf(fakeNotification(readAt = "2026-05-31T11:00:00Z")), null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(GROUP_EARLIER).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(GROUP_NEW).assertDoesNotExist()
        }
    }

    @Test
    fun eachRow_rendersItsTypeIcon() {
        installKoin(
            NotificationsOutcome.Loaded(
                listOf(
                    fakeNotification(id = "a", type = "post_liked"),
                    fakeNotification(id = "b", type = "post_replied"),
                    fakeNotification(id = "c", type = "followed"),
                    fakeNotification(id = "d", type = "chat_message"),
                    fakeNotification(id = "e", type = "post_auto_hidden"),
                    fakeNotification(id = "f", type = "some_future_type"),
                ),
                null,
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(GROUP_NEW).fetchSemanticsNodes().isNotEmpty() }
            for (kind in listOf("LIKE", "REPLY", "FOLLOW", "CHAT", "HIDDEN", "GENERIC")) {
                assertEquals(
                    1,
                    onAllNodesWithTag("$NOTIFICATION_TYPE_ICON_TAG:$kind", useUnmergedTree = true).fetchSemanticsNodes().size,
                    "one $kind icon",
                )
            }
        }
    }

    @Test
    fun aRowFromThePreviousCalendarDay_showsKemarin() {
        // A fixed clock (the screen's injectable one), so the day bucket never depends on the host's date: 24 h
        // before 12.00 UTC is the previous calendar day in every zone within ±11 h.
        val now = Instant.parse("2026-06-10T12:00:00Z")
        val fixedClock =
            object : Clock {
                override fun now(): Instant = now
            }
        installKoin(NotificationsOutcome.Loaded(listOf(fakeNotification(createdAt = (now - 1.days).toString())), null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen(clock = fixedClock) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(YESTERDAY, substring = true).fetchSemanticsNodes().isNotEmpty() }
        }
    }

    // mobile-notifications-list § "A recent row shows its age in minutes" (frame 4's "5 mnt"), not a clock time.
    @Test
    fun aRecentRow_showsItsAgeInMinutes() {
        val now = Instant.parse("2026-06-10T12:00:00Z")
        val fixedClock =
            object : Clock {
                override fun now(): Instant = now
            }
        installKoin(NotificationsOutcome.Loaded(listOf(fakeNotification(createdAt = (now - 5.minutes).toString())), null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen(clock = fixedClock) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("5 mnt").fetchSemanticsNodes().isNotEmpty() }
            // No "HH.mm" clock time (the old conversation-row idiom) anywhere in the row.
            val clockTime = Regex("""\d{2}\.\d{2}""")
            val isClockTime =
                SemanticsMatcher("an HH.mm clock-time text") { node ->
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { clockTime.matches(it.text) }
                }
            onAllNodes(isClockTime, useUnmergedTree = true).assertCountEquals(0)
        }
    }

    // ---- STG-45 (found in the STG-7 staging smoke, 2026-12-11) ----

    // (a) mobile-design-system § "A list stays pinned to the top when items are prepended": a viewer at the top
    // pulls to refresh and the reload brings a newer notification. LazyColumn keeps the old first item's key
    // ("group:EARLIER") in view, so without the pin the new row and its "Baru" header land just above the
    // viewport. The inbox must overflow the viewport: on a short list the measure pass scrolls back to fill
    // the space and hides the bug (a one-row version of this test passed with the pin removed). Asserted on
    // UNCLIPPED positions (boundsInRoot clamps an off-screen node to the root edge).
    @Test
    fun pullToRefresh_aPrependedRow_landsInTheViewportForAViewerAtTheTop() {
        val now = Clock.System.now()
        val older =
            (1..20).map { i ->
                fakeNotification(
                    id = "old$i",
                    readAt = (now - 1.days).toString(),
                    createdAt = (now - 1.days - i.minutes).toString(),
                    bodyData = buildJsonObject { put("post_excerpt", "OLD_EXCERPT_$i") },
                )
            }
        installKoin(NotificationsOutcome.Loaded(older, null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("OLD_EXCERPT_1").fetchSemanticsNodes().isNotEmpty() }
            assertTrue(
                onAllNodesWithText("OLD_EXCERPT_20").fetchSemanticsNodes().isEmpty(),
                "precondition: the inbox overflows the viewport",
            )
            val listTop = onNodeWithTag(NOTIFICATIONS_LIST_TAG).fetchSemanticsNode().positionInRoot.y
            val oldYBefore = onNodeWithText("OLD_EXCERPT_1").fetchSemanticsNode().positionInRoot.y

            val fresh =
                fakeNotification(
                    id = "fresh",
                    createdAt = now.toString(),
                    bodyData = buildJsonObject { put("post_excerpt", "FRESH_EXCERPT") },
                )
            fake.outcome = NotificationsOutcome.Loaded(listOf(fresh) + older, null)
            onNodeWithTag(NOTIFICATIONS_LIST_TAG).performTouchInput { swipeDown() }
            waitUntil(timeoutMillis = 5_000) { fake.loadInvocationCount == 2 }
            waitForIdle()

            val freshNodes = onAllNodesWithText("FRESH_EXCERPT").fetchSemanticsNodes()
            assertTrue(freshNodes.isNotEmpty(), "the prepended row is composed (not scrolled off above the viewport)")
            assertTrue(
                freshNodes.single().positionInRoot.y >= listTop,
                "the prepended row sits inside the list viewport, not above it",
            )
            assertTrue(
                onNodeWithText("OLD_EXCERPT_1").fetchSemanticsNode().positionInRoot.y > oldYBefore,
                "the older row moved down to make room (the list did not re-anchor on it)",
            )
        }
    }

    // (b) the badge was lit but the entry-scoped list still showed the stale "Belum ada notifikasi" until a manual
    // pull-to-refresh: a rising unread count (forwarded by the shell) reloads the list.
    @Test
    fun aRisingUnreadCount_reloadsAStaleEmptyList() {
        installKoin(NotificationsOutcome.Loaded(emptyList(), null))
        runComposeUiTest {
            var unread by mutableStateOf(0L)
            setContent { KoinContext { NearYouTheme { NotificationsScreen(unreadCount = unread) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(EMPTY).fetchSemanticsNodes().isNotEmpty() }

            fake.outcome = NotificationsOutcome.Loaded(listOf(fakeNotification(id = "pushed")), null)
            runOnIdle { unread = 1L }
            waitForIdle()

            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(COPY_POST_LIKED).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(EMPTY).assertDoesNotExist()
            assertEquals(2, fake.loadInvocationCount, "the rise re-fetched page 1 once, with no pull-to-refresh")
        }
    }

    @Test
    fun anUnchangedUnreadCount_onReEntry_doesNotRefetch() {
        installKoin(NotificationsOutcome.Loaded(listOf(fakeNotification(id = "n1")), null))
        runComposeUiTest {
            var shown by mutableStateOf(true)
            // 3 unread on the server over 1 loaded: only the "changed" gate keeps an unchanged count from re-fetching.
            setContent { KoinContext { NearYouTheme { if (shown) NotificationsScreen(unreadCount = 3L) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(COPY_POST_LIKED).fetchSemanticsNodes().isNotEmpty() }
            runOnIdle { shown = false }
            waitForIdle()
            runOnIdle { shown = true }
            waitForIdle()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(COPY_POST_LIKED).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, fake.loadInvocationCount, "the same badge count on re-entry keeps the loaded list")
        }
    }

    // The load-more footer never co-occurs with the initial-load skeleton (it lives inside the Content
    // list, which the Loading state does not render) — mobile-design-system load-more pattern.
    @Test
    fun loadMoreFooter_absentDuringInitialLoadSkeleton() {
        installKoin(suspendForever = true)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(LOADING).fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithTag(LOAD_MORE_FOOTER_TAG).assertCountEquals(0)
            onAllNodesWithTag(LOAD_MORE_RETRY_TAG).assertCountEquals(0)
        }
    }

    // § "The Notifikasi header stays readable at large text sizes": the title broke into three lines once.
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun header_keepsTheTitleAndTheActionOnOneLine_atEveryTextSize() =
        listOf(1f, 2f).forEach { scale ->
            installKoin(NotificationsOutcome.Loaded(listOf(fakeNotification(type = "post_liked")), null))
            runComposeUiTest {
                setContent {
                    DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(scale)) {
                        KoinContext { NearYouTheme { NotificationsScreen() } }
                    }
                }
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithContentDescription(MARK_ALL).fetchSemanticsNodes().isNotEmpty() }
                val layouts = mutableListOf<TextLayoutResult>()
                onNodeWithText(TITLE).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
                assertEquals(1, layouts.single().lineCount, "the title is one line")
                assertFalse(layouts.single().isLineEllipsized(0), "the title is whole")
                val title = onNodeWithText(TITLE).getUnclippedBoundsInRoot()
                val action = onNodeWithContentDescription(MARK_ALL).assertHasClickAction().getUnclippedBoundsInRoot()
                assertEquals(((title.top + title.bottom) / 2).value, ((action.top + action.bottom) / 2).value, 1f, "one line at $scale")
                assertTrue(action.left > title.right && action.right > 350.dp, "the action is at the end: $action")
                onNodeWithContentDescription(MARK_ALL).assertTouchWidthIsEqualTo(48.dp).assertTouchHeightIsEqualTo(48.dp)
            }
        }

    // § "Mark-all-read": the action is there only while rows are.
    @Test
    fun markAllRead_isAbsentWithoutRows() {
        for (outcome in listOf(null, NotificationsOutcome.Loaded(emptyList(), null), NotificationsOutcome.NetworkError)) {
            installKoin(outcome ?: NotificationsOutcome.NetworkError, suspendForever = outcome == null)
            val shown =
                when (outcome) {
                    null -> LOADING
                    NotificationsOutcome.NetworkError -> ERROR_NETWORK
                    else -> EMPTY
                }
            runComposeUiTest {
                setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(shown).fetchSemanticsNodes().isNotEmpty() }
                onAllNodesWithContentDescription(MARK_ALL).assertCountEquals(0)
            }
        }
    }

    // ---- flat-chat-and-notifications: the flat row ----

    @Test
    fun theAvatar_isShownOnlyWhenTheCopyNamesTheActor_andIsNotSpoken() {
        installKoin(
            NotificationsOutcome.Loaded(
                listOf(
                    fakeNotification(id = "l", type = "post_liked", actorUsername = "bob_x", actorDisplayName = "Bob Builder"),
                    fakeNotification(id = "r", type = "post_replied"),
                    fakeNotification(id = "h", type = "post_auto_hidden", actorUsername = "zed", actorDisplayName = "Zed"),
                ),
                null,
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(COPY_POST_LIKED_BOB).fetchSemanticsNodes().isNotEmpty() }
            val avatar = onAllNodesWithTag(NOTIFICATION_AVATAR_TAG, useUnmergedTree = true).assertCountEquals(1)[0]
            val icon = onNodeWithTag("$NOTIFICATION_TYPE_ICON_TAG:LIKE", useUnmergedTree = true).getUnclippedBoundsInRoot()
            val copy = onNodeWithText(COPY_POST_LIKED_BOB, useUnmergedTree = true).getUnclippedBoundsInRoot()
            val bounds = avatar.getUnclippedBoundsInRoot()
            assertTrue(icon.right < bounds.left && bounds.bottom <= copy.top, "$icon, $bounds, $copy")
            val spoken = voiceOverParts(COPY_POST_LIKED_BOB)
            assertTrue(COPY_POST_LIKED_BOB in spoken && "halo dunia" in spoken, "$spoken")
            onNodeWithText("BB", useUnmergedTree = true).assertExists()
            assertFalse("BB" in spoken, "the initials are decorative: $spoken")
        }
    }

    // A row whose by-id read is in flight: the circle takes the icon's place, so nothing moves.
    @Test
    fun resolving_replacesTheIcon_andMovesNothing() {
        installKoin(
            NotificationsOutcome.Loaded(listOf(fakeNotification(actorUsername = "bob_x", actorDisplayName = "Bob Builder")), null),
            suspendResolveOnCall = 1,
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { NotificationsScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(COPY_POST_LIKED_BOB).fetchSemanticsNodes().isNotEmpty() }
            val icon = "$NOTIFICATION_TYPE_ICON_TAG:LIKE"

            // The tap also moves the row from "Baru" to "Sebelumnya", whose header is as high.
            fun rowBounds() =
                listOf(
                    onNodeWithText(COPY_POST_LIKED_BOB, useUnmergedTree = true),
                    onNodeWithTag(NOTIFICATION_AVATAR_TAG, useUnmergedTree = true),
                ).map { it.getUnclippedBoundsInRoot() }

            val iconBefore = onNodeWithTag(icon, useUnmergedTree = true).getUnclippedBoundsInRoot()
            val rowBefore = rowBounds()
            onNodeWithText(COPY_POST_LIKED_BOB).performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(NOTIFICATION_RESOLVING_TAG, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag(icon, useUnmergedTree = true).assertDoesNotExist()
            val circle = onNodeWithTag(NOTIFICATION_RESOLVING_TAG, useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertTrue(circle.left >= iconBefore.left && circle.right <= iconBefore.right, "$circle in $iconBefore")
            assertTrue(circle.top >= iconBefore.top && circle.bottom <= iconBefore.bottom, "$circle in $iconBefore")
            assertEquals(rowBefore, rowBounds())
        }
    }
}
