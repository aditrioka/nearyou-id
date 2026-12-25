package id.nearyou.app.screens.post

import androidx.activity.ComponentDialog
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import id.nearyou.app.auth.InMemoryTokenStore
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.auth.SessionInvalidator
import id.nearyou.app.data.block.BlockOutcome
import id.nearyou.app.data.block.BlockSubmitter
import id.nearyou.app.data.block.FakeBlockSubmitter
import id.nearyou.app.data.post.FakePostDeleteBackend
import id.nearyou.app.data.post.PostChanges
import id.nearyou.app.data.post.PostDeleteRepository
import id.nearyou.app.data.profile.SelfProfileCache
import id.nearyou.app.data.report.FakeReportSubmitter
import id.nearyou.app.data.report.ReportSubmitter
import id.nearyou.app.infra.revenuecat.OfferingsResult
import id.nearyou.app.infra.revenuecat.PurchaseController
import id.nearyou.app.network.HttpClientFactory
import id.nearyou.app.post.EditHistoryOutcome
import id.nearyou.app.post.EditVersionDto
import id.nearyou.app.post.FakePostDetailFlow
import id.nearyou.app.post.FakePostEditFlow
import id.nearyou.app.post.LikeApiClient
import id.nearyou.app.post.LikeCountOutcome
import id.nearyou.app.post.LikeOutcome
import id.nearyou.app.post.PostDetailFlow
import id.nearyou.app.post.PostDetailRepository
import id.nearyou.app.post.PostEditApiClient
import id.nearyou.app.post.PostEditFlow
import id.nearyou.app.post.PostEditRepository
import id.nearyou.app.post.PostRefreshOutcome
import id.nearyou.app.post.RepliesOutcome
import id.nearyou.app.post.ReplyApiClient
import id.nearyou.app.post.ReplyDeleteOutcome
import id.nearyou.app.post.ReplyPostOutcome
import id.nearyou.app.post.SinglePostApiClient
import id.nearyou.app.post.fakeReply
import id.nearyou.app.profile.FakeProfileFlow
import id.nearyou.app.profile.FollowToggleOutcome
import id.nearyou.app.profile.ProfileFlow
import id.nearyou.app.profile.ProfileOutcome
import id.nearyou.app.screens.paywall.FakePurchaseController
import id.nearyou.app.screens.routing.PaywallEntry
import id.nearyou.app.screens.routing.PaywallRoute
import id.nearyou.app.screens.routing.PostDetailRoute
import id.nearyou.app.screens.routing.TestNavHost
import id.nearyou.app.screens.username.FakeSelfUserIdProvider
import id.nearyou.app.theme.NearYouTheme
import id.nearyou.app.ui.components.DAILY_CAP_DIALOG_CLOSE_TAG
import id.nearyou.app.ui.components.DAILY_CAP_DIALOG_PREMIUM_TAG
import id.nearyou.app.ui.components.DAILY_CAP_DIALOG_TAG
import id.nearyou.app.ui.components.LOAD_MORE_FOOTER_TAG
import id.nearyou.app.ui.components.LOAD_MORE_RETRY_TAG
import id.nearyou.app.ui.components.POST_CARD_LIKE_ACTION_TAG
import id.nearyou.app.ui.components.POST_CARD_LIKE_FILLED_TAG
import id.nearyou.app.ui.components.POST_CARD_LIKE_OUTLINED_TAG
import id.nearyou.app.ui.components.POST_CARD_REPLY_ACTION_TAG
import id.nearyou.app.ui.components.POST_CARD_SEND_ACTION_TAG
import id.nearyou.app.ui.components.voiceOverParts
import id.nearyou.distance.DistanceRenderer
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import org.junit.runner.RunWith
import org.koin.compose.KoinContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.koin.mp.KoinPlatformTools
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

// Canonical Bahasa Indonesia copy (byte-identical to shared/resources strings.xml).
private const val CONTENT = "halo"
private const val FOLLOW = "Ikuti" // profile_follow
private const val FOLLOWING = "Mengikuti" // profile_unfollow
private const val FOLLOW_RATE_LIMITED = "Terlalu banyak aksi ikuti. Coba lagi nanti." // profile_follow_rate_limited
private const val CITY = "Jakarta Selatan"

/** The session user for the reply self-block gate — matches NO fixture reply author by default. */
private const val SELF_USER_ID = "99999999-9999-9999-9999-999999999999"

/** The route's post time: 2 h 30 s old, so outside the 30-min edit window and mid-minute ("2 jam lalu" all test). */
private val CREATED_AT: String get() = (Clock.System.now() - 2.hours - 30.seconds).toString()
private const val POSTED_FROM = "Diposting dari Jakarta Selatan, 2 jam lalu" // post_detail_posted_from + sentence age
private const val POSTED_FROM_NO_CITY = "Diposting 2 jam lalu" // post_detail_posted_from_no_city + sentence age
private const val REPLIES_EMPTY = "Belum ada balasan. Jadilah yang pertama."
private const val LOADING = "Sedang memuat…" // loading
private const val ERR_NETWORK = "Tidak bisa terhubung. Periksa koneksi internet kamu." // signin_error_network
private const val RETRY = "Coba lagi" // cta_retry
private const val PLACEHOLDER = "Tulis balasan…" // post_detail_reply_placeholder
private const val CTA_REPLY = "Balas" // cta_reply — the composer send action's contentDescription
private const val CTA_CLOSE = "Tutup" // cta_close — no longer the back affordance (frame-7 back arrow)
private const val CTA_BACK = "Kembali" // cta_back — the top app bar back arrow's contentDescription
private const val TITLE = "Postingan" // post_detail_title
private const val DELETE_FAILED = "Gagal menghapus balasan. Coba lagi." // post_detail_reply_delete_failed

// cap-upsell-parity: a 3600s Retry-After renders the cap dialog's frame-18 countdown "1 j 0 mnt" in the %1$s.
private const val LIKE_CAP_1H =
    "Kamu sudah menggunakan 10 like hari ini. Upgrade ke Premium untuk like tanpa batas, atau tunggu reset dalam 1 j 0 mnt."
private const val REPLY_CAP_1H =
    "Kamu sudah menggunakan 20 balasan hari ini. Upgrade ke Premium untuk balas tanpa batas, atau tunggu reset dalam 1 j 0 mnt."
private const val POST_GONE = "Postingan ini sudah tidak tersedia." // post_detail_post_gone

private const val AUTHOR_UUID = "11111111-1111-1111-1111-111111111111"
private const val POST_AUTHOR_UUID = "22222222-2222-2222-2222-222222222222"

/** The canonical block dialog body (profile_block_confirm_body — docs/03 §Block User UX, verbatim). */
private const val BLOCK_DIALOG_BODY = "Kalian berdua tidak akan saling melihat post, profil, atau bisa memulai percakapan baru."
private val JSON = headersOf("Content-Type", "application/json")

/**
 * Render + interaction coverage of `PostDetailScreen` via the Robolectric-backed CMP UI runner (task 9.3),
 * driven by `FakePostDetailFlow` (plus one real-repository-over-MockEngine test for the mobile-post-editing
 * single-post-read refresh on resume). The outcome→state projection is covered purely by `PostDetailUiStateTest`; this suite
 * verifies the composable renders the header (empty-city tolerated, no `author_id`/coordinate), the
 * replies states (incl. a viewer's-own auto-hidden reply rendering normally), the like toggle (optimistic
 * + revert + 429 upsell + count + graceful degradation), the reply composer (counter, 280-disable,
 * 201 local-append-without-refetch, 429 upsell, error banner), the mobile-content-report affordances (post
 * report shown for a non-authored post / hidden on own post, per-reply report ungated by authorship,
 * dialog submit → success message, reply target_id = reply id with no author UUID), and the
 * mobile-block-from-content affordances (post/reply block gates, the canonical dialog, pop-back +
 * row-removal outcomes). In the Release-variant `*ScreenTest` exclude (the ui-test-manifest host is
 * debug-only).
 *
 * `@Suppress("DEPRECATION")` + `KoinContext`: see `SignInScreenTest` for the multi-test startKoin cycle.
 *
 * The display is pinned to a realistic phone viewport (`w360dp-h800dp`): Robolectric's legacy default
 * (320x470) leaves only ~180dp of scrollable height between the back bar and the reply composer, so the
 * detail `LazyColumn` composes ONLY the header item once the header carries the identity row
 * (mobile-timeline-card-redesign) — every below-the-header assertion (like row, replies) would fail not
 * on behavior but on the tiny legacy window. Real device classes are ~780-900dp tall.
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h800dp")
@OptIn(ExperimentalTestApi::class)
class PostDetailScreenTest {
    private fun installKoin(
        flow: PostDetailFlow,
        editFlow: PostEditFlow = FakePostEditFlow(),
        reportSubmitter: ReportSubmitter = FakeReportSubmitter(),
        blockSubmitter: BlockSubmitter = FakeBlockSubmitter(),
        // The session user for the reply self-block gate; SELF_USER_ID owns none of the fixture replies,
        // so the block item defaults to visible on another user's reply.
        selfUserIdProvider: SelfUserIdProvider = FakeSelfUserIdProvider(SELF_USER_ID),
        deleteBackend: FakePostDeleteBackend = FakePostDeleteBackend(),
        // post-detail-follow-and-self-avatar: the follow seam + the self-identity cache. The default fake's
        // loadProfile returns a NON-self profile, so no composer avatar unless a test seeds one.
        profileFlow: ProfileFlow = FakeProfileFlow(),
        selfProfileCache: SelfProfileCache = SelfProfileCache(),
    ) {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        startKoin {
            modules(
                module {
                    single { flow }
                    single { editFlow }
                    single { reportSubmitter }
                    single { blockSubmitter }
                    single { selfUserIdProvider }
                    single { deleteBackend.repository }
                    single { PostChanges() }
                    single { profileFlow }
                    single { selfProfileCache }
                    // The host-push tests navigate onward to PaywallRoute, whose screen injects a
                    // PurchaseController (Unavailable → the fail-soft Unconfigured state; the tests assert the
                    // route push, not paywall content).
                    single<PurchaseController> { FakePurchaseController(OfferingsResult.Unavailable) }
                },
            )
        }
    }

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    private fun route(
        cityName: String = CITY,
        likedByViewer: Boolean = false,
        replyCount: Int = 2,
        authorUsername: String = "raka.jkt",
        authorDisplayName: String = "Raka Pratama",
        focusReplyComposer: Boolean = false,
        createdAtIso: String = CREATED_AT,
        imageUrl: String? = null,
        focusReplyId: String? = null,
        authorIsPremium: Boolean = false,
        likeCount: Int? = null,
    ): PostDetailRoute =
        PostDetailRoute(
            postId = "p1",
            content = CONTENT,
            cityName = cityName,
            distanceM = 1234.5,
            createdAtIso = createdAtIso,
            likedByViewer = likedByViewer,
            replyCount = replyCount,
            authorUsername = authorUsername,
            authorDisplayName = authorDisplayName,
            focusReplyComposer = focusReplyComposer,
            imageUrl = imageUrl,
            focusReplyId = focusReplyId,
            authorIsPremium = authorIsPremium,
            likeCount = likeCount,
        )

    // ---- mobile-post-editing integration (the refresh-on-resume → affordance / Diedit label / history) ----

    @Test
    fun editAffordance_shown_forOwnPostWithinWindow() {
        val fresh = Clock.System.now().toString()
        installKoin(
            FakePostDetailFlow(),
            FakePostEditFlow(refreshOutcome = PostRefreshOutcome.Loaded(content = CONTENT, editedAt = null, isAuthor = true)),
        )
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        PostDetailScreen(route = route(createdAtIso = fresh), onBack = {}, onEditPost = {
                                _,
                                _,
                            ->
                        })
                    }
                }
            }
            // The affordance appears only AFTER the resume refresh reports isAuthor = true (within the window).
            waitUntil(timeoutMillis = 2_000) { onAllNodesWithTag(POST_DETAIL_EDIT_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_DETAIL_EDIT_TAG).assertExists()
        }
    }

    @Test
    fun editAffordance_hidden_forAnotherUsersPost() {
        val fresh = Clock.System.now().toString()
        installKoin(
            FakePostDetailFlow(),
            // editedAt non-null is the refresh-completed SIGNAL (the Diedit label appears); isAuthor = false.
            FakePostEditFlow(
                refreshOutcome = PostRefreshOutcome.Loaded(content = CONTENT, editedAt = "2026-06-07T09:00:00Z", isAuthor = false),
            ),
        )
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        PostDetailScreen(route = route(createdAtIso = fresh), onBack = {}, onEditPost = {
                                _,
                                _,
                            ->
                        })
                    }
                }
            }
            waitUntil(timeoutMillis = 2_000) { onAllNodesWithTag(POST_DETAIL_EDITED_LABEL_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_DETAIL_EDIT_TAG).assertDoesNotExist() // not the author → no affordance
        }
    }

    @Test
    fun editAffordance_hidden_forOwnButStalePost() {
        installKoin(
            FakePostDetailFlow(),
            // own post (isAuthor = true) but the route's createdAt is the 2-hour-old CREATED_AT (outside 30 min).
            FakePostEditFlow(
                refreshOutcome = PostRefreshOutcome.Loaded(content = CONTENT, editedAt = "2026-06-07T09:00:00Z", isAuthor = true),
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}, onEditPost = { _, _ -> }) } } }
            waitUntil(timeoutMillis = 2_000) { onAllNodesWithTag(POST_DETAIL_EDITED_LABEL_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_DETAIL_EDIT_TAG).assertDoesNotExist() // own but stale → no affordance
        }
    }

    @Test
    fun dieditLabel_shown_whenEdited_andOpensTheHistory_whichBackCloses() {
        installKoin(
            FakePostDetailFlow(),
            FakePostEditFlow(
                refreshOutcome = PostRefreshOutcome.Loaded(content = CONTENT, editedAt = "2026-06-07T09:00:00Z", isAuthor = false),
                historyOutcome =
                    EditHistoryOutcome.Loaded(
                        listOf(
                            EditVersionDto("Versi ke-1", "isi lama", "2026-06-07T09:00:00Z"),
                            EditVersionDto("Versi ke-2", "isi tengah", "2026-06-07T09:05:00Z"),
                        ),
                    ),
            ),
        )
        runComposeUiTest {
            var backs = 0
            setContent {
                KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = { backs++ }, onEditPost = { _, _ -> }) } }
            }
            waitUntil(timeoutMillis = 2_000) { onAllNodesWithTag(POST_DETAIL_EDITED_LABEL_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_DETAIL_EDITED_LABEL_TAG).performClick()
            // The "Riwayat edit" sheet opens and lists the versions in order (label + content; no location field).
            onNodeWithTag(EDIT_HISTORY_SHEET_TAG).assertExists()
            waitUntil(timeoutMillis = 2_000) { onAllNodesWithText("Versi ke-2").fetchSemanticsNodes().isNotEmpty() }
            val (first, second) = listOf("Versi ke-1", "Versi ke-2").map { onNodeWithText(it).getUnclippedBoundsInRoot() }
            assertTrue(first.bottom < second.top, "Versi ke-1 stands above Versi ke-2")
            onNodeWithText("isi lama").assertExists()
            onAllNodesWithText("7 Jun 2026").assertCountEquals(2)
            // Spatial-fuzzing privacy invariant (spec § "History modal renders no location"): the version
            // surface renders content + version + time ONLY — never a coordinate/location field.
            onNodeWithText("106.8", substring = true).assertDoesNotExist()
            onNodeWithText("-6.2", substring = true).assertDoesNotExist()
            // System back closes the sheet only.
            runOnUiThread { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_HISTORY_SHEET_TAG).fetchSemanticsNodes().isEmpty() }
            onNodeWithText(CONTENT).assertExists()
            assertEquals(0, backs, "the post detail stays open")
        }
    }

    @Test
    fun historyModal_emptyHistory_showsEmptyState() {
        installKoin(
            FakePostDetailFlow(),
            FakePostEditFlow(
                refreshOutcome = PostRefreshOutcome.Loaded(content = CONTENT, editedAt = "2026-06-07T09:00:00Z", isAuthor = false),
                historyOutcome = EditHistoryOutcome.Loaded(emptyList()),
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}, onEditPost = { _, _ -> }) } } }
            waitUntil(timeoutMillis = 2_000) { onAllNodesWithTag(POST_DETAIL_EDITED_LABEL_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_DETAIL_EDITED_LABEL_TAG).performClick()
            onNodeWithTag(EDIT_HISTORY_SHEET_TAG).assertExists()
            // post_edit_history_empty
            waitUntil(timeoutMillis = 2_000) { onAllNodesWithText("Belum ada riwayat edit.").fetchSemanticsNodes().isNotEmpty() }
        }
    }

    @Test
    fun historyModal_networkError_showsRetry() {
        installKoin(
            FakePostDetailFlow(),
            FakePostEditFlow(
                refreshOutcome = PostRefreshOutcome.Loaded(content = CONTENT, editedAt = "2026-06-07T09:00:00Z", isAuthor = false),
                historyOutcome = EditHistoryOutcome.Network,
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}, onEditPost = { _, _ -> }) } } }
            waitUntil(timeoutMillis = 2_000) { onAllNodesWithTag(POST_DETAIL_EDITED_LABEL_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_DETAIL_EDITED_LABEL_TAG).performClick()
            onNodeWithTag(EDIT_HISTORY_SHEET_TAG).assertExists()
            // The history load fails → the modal shows the error state + a retry affordance (not blank/crash).
            waitUntil(timeoutMillis = 2_000) { onAllNodesWithText(RETRY).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(ERR_NETWORK).assertExists()
        }
    }

    @Test
    fun dieditLabel_absent_whenNotEdited() {
        val fresh = Clock.System.now().toString()
        installKoin(
            FakePostDetailFlow(),
            // editedAt = null (never edited); isAuthor = true is the refresh-completed signal (affordance appears).
            FakePostEditFlow(refreshOutcome = PostRefreshOutcome.Loaded(content = CONTENT, editedAt = null, isAuthor = true)),
        )
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        PostDetailScreen(route = route(createdAtIso = fresh), onBack = {}, onEditPost = {
                                _,
                                _,
                            ->
                        })
                    }
                }
            }
            waitUntil(timeoutMillis = 2_000) { onAllNodesWithTag(POST_DETAIL_EDIT_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_DETAIL_EDITED_LABEL_TAG).assertDoesNotExist() // never edited → no Diedit label
        }
    }

    // ---- header ----

    // mobile-post-editing § "Diedit [relative time]": the sentence-form age (mobile-design-system relative ages).
    @Test
    fun editedLabel_rendersTheSentenceFormAge() {
        val editedAt = (Clock.System.now() - 5.minutes - 30.seconds).toString()
        installKoin(
            FakePostDetailFlow(),
            FakePostEditFlow(refreshOutcome = PostRefreshOutcome.Loaded(content = CONTENT, editedAt = editedAt, isAuthor = false)),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            waitUntil(timeoutMillis = 2_000) { onAllNodesWithText("Diedit 5 menit lalu").fetchSemanticsNodes().isNotEmpty() }
        }
    }

    // Frame 7's reply rows ("Sinta Maharani · 25 mnt"): the compact relative age.
    @Test
    fun replyRow_rendersTheCompactAge() {
        val createdAt = (Clock.System.now() - 25.minutes - 30.seconds).toString()
        installKoin(
            FakePostDetailFlow(
                repliesOutcome = RepliesOutcome.Loaded(listOf(fakeReply(content = "AGED_REPLY", createdAt = createdAt)), nextCursor = null),
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            waitUntil(timeoutMillis = 2_000) { onAllNodesWithText("AGED_REPLY").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("25 mnt").assertExists()
        }
    }

    @Test
    fun header_showsContentAndPostedFrom_andNoBlockAffordance() {
        installKoin(FakePostDetailFlow())
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            onNodeWithText(CONTENT).assertExists()
            onNodeWithText(POSTED_FROM).assertExists()
            // mobile-block-from-content: with the default Unavailable refresh (no authorUserId) and all
            // kebabs closed, no "Blokir" text renders anywhere — the affordance-present cases are the
            // dedicated block tests below.
            onNodeWithText("Blokir", substring = true).assertDoesNotExist()
        }
    }

    // mobile-post-detail § "Header renders the author display identity from the payload" — the identity
    // row comes SOLELY from the route (no per-identity network call; the outbound-surface test below
    // keeps pinning the allowed request set — now incl. the mobile-post-editing refresh GET).
    @Test
    fun header_rendersAuthorDisplayIdentity_fromTheRoutePayload() {
        installKoin(FakePostDetailFlow())
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            onNodeWithText("Raka Pratama").assertExists()
            onNodeWithText("@raka.jkt").assertExists()
            // The shared LetterAvatar renders the derived initials ("Raka Pratama" → "RP").
            onNodeWithText("RP").assertExists()
        }
    }

    // mobile-post-detail § "Empty identity payload renders without an identity row" — a back stack
    // serialized before the fields existed decodes to "" defaults; no "@" orphan, no empty avatar.
    @Test
    fun emptyIdentityPayload_rendersNoIdentityRow_noOrphanHandle() {
        installKoin(FakePostDetailFlow())
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        PostDetailScreen(route = route(authorUsername = "", authorDisplayName = ""), onBack = {})
                    }
                }
            }
            onNodeWithText(CONTENT).assertExists()
            onNodeWithText("@", substring = true).assertDoesNotExist()
            onNodeWithText("Raka Pratama").assertDoesNotExist()
            // No avatar either — empty identity yields no initials node ("RP" absent).
            onNodeWithText("RP").assertDoesNotExist()
        }
    }

    @Test
    fun emptyCityName_rendersNoCityFragment_noLiteralQuotes() {
        installKoin(FakePostDetailFlow())
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(cityName = ""), onBack = {}) } } }
            onNodeWithText(CONTENT).assertExists()
            onNodeWithText(POSTED_FROM_NO_CITY).assertExists() // age only, no dangling "dari ,"
            onNodeWithText("\"\"").assertDoesNotExist() // no literal empty-quotes leaked
        }
    }

    // image-attached-posts § "Attached image renders when imageUrl is present, and nothing when absent" —
    // the detail image rides the route payload (no by-id re-fetch). The bytes never decode in Robolectric;
    // this asserts the AsyncImage NODE is composed/omitted by the imageUrl guard (the behavioral contract).
    @Test
    fun attachedImageRendersWhenRouteImageUrlPresent() {
        installKoin(FakePostDetailFlow())
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        PostDetailScreen(route = route(imageUrl = "https://img.example/acct/p1/public"), onBack = {})
                    }
                }
            }
            onNodeWithTag(POST_DETAIL_IMAGE_TAG, useUnmergedTree = true).assertExists()
        }
    }

    // mobile-post-detail § "The freshness read brings the like state, the counts and the image": the defaults a
    // shared-post card in a chat opens with, then the server's values.
    @Test
    fun aPostOpenedFromAChatCard_showsItsRealStateAfterTheRead() {
        val answer = CompletableDeferred<Unit>()
        installKoin(
            FakePostDetailFlow(),
            FakePostEditFlow(
                refreshOutcome =
                    PostRefreshOutcome.Loaded(
                        content = CONTENT,
                        editedAt = null,
                        isAuthor = false,
                        likedByViewer = true,
                        likeCount = 13,
                        replyCount = 3,
                        imageUrl = "https://img.example/acct/p1/public",
                    ),
                refreshGate = answer,
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(replyCount = 0), onBack = {}) } } }
            onNodeWithText("0 balasan").assertExists()
            onNodeWithTag(POST_DETAIL_IMAGE_TAG, useUnmergedTree = true).assertDoesNotExist()

            answer.complete(Unit)
            waitForIdle()
            onNodeWithTag(POST_CARD_LIKE_ACTION_TAG)
                .assertContentDescriptionEquals("Suka, 13 suka")
                .assert(hasStateDescription("Disukai")) // post_card_like_state_liked
            onNodeWithText("3 balasan").assertExists()
            onNodeWithTag(POST_DETAIL_IMAGE_TAG, useUnmergedTree = true).assertExists()
        }
    }

    @Test
    fun noImageElementWhenRouteImageUrlNull() {
        installKoin(FakePostDetailFlow())
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(imageUrl = null), onBack = {}) } } }
            onNodeWithText(CONTENT).assertExists() // header still renders
            onNodeWithTag(POST_DETAIL_IMAGE_TAG, useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test
    fun noAuthorIdNorCoordinate_inRenderedTree() {
        installKoin(
            FakePostDetailFlow(
                repliesOutcome = RepliesOutcome.Loaded(listOf(fakeReply(authorId = AUTHOR_UUID, content = "PII_REPLY")), nextCursor = null),
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            onNodeWithText("PII_REPLY").assertExists()
            onNodeWithText(AUTHOR_UUID, substring = true).assertDoesNotExist()
            // …nor in any accessibility label (the restyle moved labels into contentDescriptions).
            onNode(hasContentDescription(AUTHOR_UUID, substring = true), useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText("1234.5", substring = true).assertDoesNotExist() // no raw distance/coordinate
        }
    }

    // ---- post-detail-tap-to-profile: header + reply identity taps ----

    // § "Identity tap opens the author profile once the freshness read resolves": the tap target appears
    // AFTER the resume refresh resolves authorUserId, and tapping fires onOpenProfile with that UUID.
    @Test
    fun headerIdentityTap_opensAuthorProfile_withFreshnessAuthorUserId() {
        installKoin(
            FakePostDetailFlow(),
            FakePostEditFlow(
                refreshOutcome =
                    PostRefreshOutcome.Loaded(content = CONTENT, editedAt = null, isAuthor = false, authorUserId = AUTHOR_UUID),
            ),
        )
        runComposeUiTest {
            var openedProfile: String? = null
            setContent {
                KoinContext {
                    NearYouTheme {
                        PostDetailScreen(route = route(), onBack = {}, onOpenProfile = { openedProfile = it })
                    }
                }
            }
            // The tap target depends on the resume-refresh authorUserId (async) — poll for it.
            waitUntil(timeoutMillis = 2_000) {
                onAllNodesWithTag(POST_DETAIL_HEADER_PROFILE_TAG).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag(POST_DETAIL_HEADER_PROFILE_TAG).performClick()
            assertEquals(AUTHOR_UUID, openedProfile)
            // § "No author UUID appears in the rendered tree": the resolved UUID stays a nav argument.
            onNodeWithText(AUTHOR_UUID, substring = true).assertDoesNotExist()
        }
    }

    // § "Identity row is not tappable when the freshness read degraded": default refresh = Unavailable →
    // no authorUserId → the identity renders display-only (no tap target, no fire).
    @Test
    fun headerIdentity_notTappable_whenFreshnessReadDegraded() {
        installKoin(FakePostDetailFlow())
        runComposeUiTest {
            var openedProfile: String? = null
            setContent {
                KoinContext {
                    NearYouTheme {
                        PostDetailScreen(route = route(), onBack = {}, onOpenProfile = { openedProfile = it })
                    }
                }
            }
            onNodeWithText("Raka Pratama").assertExists() // the identity still renders, display-only
            onNodeWithTag(POST_DETAIL_HEADER_PROFILE_TAG).assertDoesNotExist()
            assertEquals(null, openedProfile)
        }
    }

    // § "Reply identity tap opens the reply author's profile" + § "No tap target without a wire identity"
    // + the PII guard: the tap fires with the reply wire's author_id, an identity-less reply exposes no
    // tap target, and no UUID enters the rendered tree with the affordances present.
    @Test
    fun replyIdentityTap_opensReplyAuthorProfile_andNoTargetWithoutIdentity() {
        installKoin(
            FakePostDetailFlow(
                repliesOutcome =
                    RepliesOutcome.Loaded(
                        listOf(
                            fakeReply(id = "rId", authorId = AUTHOR_UUID, content = "WITH_IDENTITY"),
                            fakeReply(
                                id = "rNoId",
                                authorId = AUTHOR_UUID,
                                content = "NO_IDENTITY",
                                authorUsername = null,
                                authorDisplayName = null,
                            ),
                        ),
                        nextCursor = null,
                    ),
            ),
        )
        runComposeUiTest {
            var openedProfile: String? = null
            setContent {
                KoinContext {
                    NearYouTheme {
                        PostDetailScreen(route = route(), onBack = {}, onOpenProfile = { openedProfile = it })
                    }
                }
            }
            onNodeWithText("WITH_IDENTITY").assertExists()
            onNodeWithText("NO_IDENTITY").assertExists()
            // Exactly ONE reply tap target — the identity-less reply renders no identity row, so no target.
            onAllNodesWithTag(POST_DETAIL_REPLY_PROFILE_TAG).assertCountEquals(1)
            onNodeWithText(AUTHOR_UUID, substring = true).assertDoesNotExist() // UUID never rendered
            onNodeWithTag(POST_DETAIL_REPLY_PROFILE_TAG).performClick()
            assertEquals(AUTHOR_UUID, openedProfile)
        }
    }

    // section-back-to-home: the avatar opens the profile on touch; a screen reader has only the name line.
    @Test
    fun replyAvatar_isTouchOnly() {
        val replies = RepliesOutcome.Loaded(listOf(fakeReply(authorId = AUTHOR_UUID)), nextCursor = null)
        installKoin(FakePostDetailFlow(repliesOutcome = replies))
        runComposeUiTest {
            var openedProfile: String? = null
            setContent {
                KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}, onOpenProfile = { openedProfile = it }) } }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_REPLY_PROFILE_TAG).fetchSemanticsNodes().isNotEmpty() }
            val name = onNodeWithTag(POST_DETAIL_REPLY_PROFILE_TAG).fetchSemanticsNode().boundsInRoot
            val beside =
                onAllNodes(hasClickAction()).fetchSemanticsNodes().map { it.boundsInRoot }
                    .filter { it.right <= name.left && it.top < name.bottom && it.bottom > name.top }
            assertEquals(emptyList(), beside, "no click action left of the name line")

            // The avatar ends one 10dp gap before the name line.
            onRoot().performTouchInput { click(Offset(name.left - 30.dp.toPx(), name.center.y)) }
            assertEquals(AUTHOR_UUID, openedProfile)
        }
    }

    // ---- mobile-content-report: report affordances + entry points ----
    //
    // NOTE on dialog-internals coverage: the shared report dialog hosts an OutlinedTextField inside an
    // AlertDialog. Over PostDetailScreen's LazyColumn Scaffold content, that specific combination triggers a
    // Robolectric-only NEVER-SETTLING measure pass ("Compose did not get idle after N attempts") — a known
    // Compose-test layout quirk; it renders + idles fine on a real device, and the SAME dialog opens cleanly
    // in ProfileScreenTest (whose host is a verticalScroll Column, not a LazyColumn). So these screen tests
    // assert everything observable WITHOUT opening the dialog body (affordance presence/absence, the
    // "Laporkan" menu entry point, and the PII negative-guard that no author UUID renders). The dialog's
    // SUBMIT behavior — Submitted/Duplicate→the same success message, RateLimited/NetworkError mapping, and
    // the reply submission carrying target_id = the reply id ONLY with no author_id — is covered precisely
    // (and more strongly, via a capturing FakeReportSubmitter) in PostDetailViewModelTest.

    // The post-header report affordance shows for a NON-authored post (default refresh = Unavailable, so
    // isAuthor stays false → !isAuthor); tapping the kebab surfaces the "Laporkan" entry point.
    @Test
    fun postReportAffordance_present_whenNotAuthor() {
        installKoin(FakePostDetailFlow())
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            onNodeWithTag(POST_DETAIL_REPORT_POST_TAG).assertExists()
            onNodeWithTag(POST_DETAIL_REPORT_POST_TAG).performClick() // open the overflow
            onNodeWithText("Laporkan").assertExists() // the report entry point
            onNodeWithText("Bagikan ke chat").assertExists() // + the share entry (chat-embedded-posts)
        }
    }

    // The "Laporkan" report entry is ABSENT for the viewer's OWN post (isAuthor = true) — the Edit
    // affordance shows alongside the overflow kebab, but the kebab offers only "Bagikan ke chat" (the
    // share entry is available for own posts too — chat-embedded-posts), not "Laporkan". Locks design D4's
    // post gate. (The kebab itself is now ALWAYS present for the share action; only the Laporkan item is gated.)
    @Test
    fun postReportAffordance_absent_whenAuthor() {
        val fresh = Clock.System.now().toString()
        installKoin(
            FakePostDetailFlow(),
            FakePostEditFlow(refreshOutcome = PostRefreshOutcome.Loaded(content = CONTENT, editedAt = null, isAuthor = true)),
        )
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        PostDetailScreen(route = route(createdAtIso = fresh), onBack = {}, onEditPost = {
                                _,
                                _,
                            ->
                        })
                    }
                }
            }
            // The Edit affordance appears only after the resume refresh reports isAuthor = true.
            waitUntil(timeoutMillis = 2_000) { onAllNodesWithTag(POST_DETAIL_EDIT_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_DETAIL_EDIT_TAG).assertExists()
            // The overflow kebab is present (for share); opening it offers "Bagikan ke chat" but NOT "Laporkan".
            onNodeWithTag(POST_DETAIL_REPORT_POST_TAG).assertExists()
            onNodeWithTag(POST_DETAIL_REPORT_POST_TAG).performClick()
            onNodeWithText("Bagikan ke chat").assertExists()
            onNodeWithText("Laporkan").assertDoesNotExist() // own post → no report entry
            // mobile-block-from-content: no block item on your own post either (spec § hidden on the
            // viewer's own post) — the !isAuthor gate holds even with a resolved refresh.
            onNodeWithTag(POST_DETAIL_BLOCK_POST_TAG).assertDoesNotExist()
        }
    }

    // Each reply row exposes a report affordance, regardless of authorship (author_id is dropped, so the
    // client cannot gate by it — design D4). Two replies → two report kebabs; tapping one surfaces the
    // "Laporkan" entry point. The PII negative-guard (no author UUID renders) is also asserted here.
    @Test
    fun replyReportAffordance_presentOnEveryReply_noAuthorUuid() {
        installKoin(
            FakePostDetailFlow(
                repliesOutcome =
                    RepliesOutcome.Loaded(
                        listOf(
                            // A viewer-authored reply (modelled here as auto-hidden — the viewer's own) and a
                            // non-authored reply both expose the affordance; both carry the PII author UUID on
                            // the wire, which must never render.
                            fakeReply(id = "rOwn", authorId = AUTHOR_UUID, content = "OWN_REPLY", isAutoHidden = true),
                            fakeReply(id = "rOther", authorId = AUTHOR_UUID, content = "OTHER_REPLY"),
                        ),
                        nextCursor = null,
                    ),
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("OWN_REPLY").fetchSemanticsNodes().isNotEmpty() }
            // Both reply rows carry the report affordance (ungated by authorship).
            onAllNodesWithTag(POST_DETAIL_REPORT_REPLY_TAG).assertCountEquals(2)
            // PII negative-guard: no author UUID renders anywhere in the reply tree (the report sends only
            // the reply id — that wire assertion is in PostDetailViewModelTest's capturing-submitter test).
            onNodeWithText(AUTHOR_UUID, substring = true).assertDoesNotExist()
            // The reply report entry point surfaces "Laporkan" (the dialog body itself can't be opened under
            // Robolectric here — see the NOTE above; the submit path is covered at the VM level).
            onAllNodesWithTag(POST_DETAIL_REPORT_REPLY_TAG)[0].performScrollTo().performClick()
            onNodeWithText("Laporkan").assertExists()
        }
    }

    // ---- mobile-block-from-content: block affordances + the shared dialog + outcomes ----
    //
    // The BlockConfirmDialog is a plain-text AlertDialog (no OutlinedTextField), so it opens cleanly
    // under Robolectric even over the LazyColumn host — unlike the report dialog (see the NOTE above).
    // The outcome→message/pop/removal mapping is additionally covered (via a capturing
    // FakeBlockSubmitter) in PostDetailViewModelTest.

    // 5.1: non-authored post + a resolved freshness authorUserId → the kebab hosts "Blokir @{username}";
    // confirming the canonical dialog submits the author UUID and pops the screen; the UUID never renders.
    @Test
    fun postBlock_item_dialog_confirm_popsBack_neverRenderingTheUuid() {
        val submitter = FakeBlockSubmitter(BlockOutcome.Blocked)
        var backCalls = 0
        installKoin(
            FakePostDetailFlow(),
            FakePostEditFlow(
                refreshOutcome =
                    PostRefreshOutcome.Loaded(content = CONTENT, editedAt = null, isAuthor = false, authorUserId = AUTHOR_UUID),
            ),
            blockSubmitter = submitter,
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = { backCalls++ }) } } }
            // The block item depends on the resume-refresh authorUserId (async) — poll the kebab open.
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_REPORT_POST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_DETAIL_REPORT_POST_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_BLOCK_POST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Blokir @raka.jkt").assertExists() // the canonical menu label
            onNodeWithTag(POST_DETAIL_BLOCK_POST_TAG).performClick()
            // The shared dialog renders the canonical docs/03 copy for @raka.jkt.
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_BLOCK_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Blokir @raka.jkt?").assertExists()
            onNodeWithText(BLOCK_DIALOG_BODY).assertExists()
            onNodeWithText("Blokir").performClick() // the destructive confirm (exact match ≠ the title)
            // The pop rides the VM uiState → composition → effect chain; a predicate that touches no semantics
            // never idles the Robolectric main looper, so idle once before polling the hoisted callback.
            waitForIdle()
            waitUntil(timeoutMillis = 5_000) { backCalls == 1 }
            assertEquals(AUTHOR_UUID, submitter.lastUserId, "the post block targets the freshness-read author UUID")
            // PII negative-guard: the author UUID never appears in the rendered tree.
            onNodeWithText(AUTHOR_UUID, substring = true).assertDoesNotExist()
        }
    }

    // ---- mobile-post-deletion: the own-post "Hapus postingan" item → the shared dialog → pop-back ----

    @Test
    fun ownPostDelete_item_dialog_confirm_deletesOnce_andPopsBack() {
        val backend = FakePostDeleteBackend()
        var backCalls = 0
        installKoin(
            FakePostDetailFlow(),
            FakePostEditFlow(
                refreshOutcome =
                    PostRefreshOutcome.Loaded(
                        content = CONTENT,
                        editedAt = null,
                        isAuthor = true,
                        authorUserId = SELF_USER_ID,
                    ),
            ),
            deleteBackend = backend,
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = { backCalls++ }) } } }
            // The delete item depends on the resume-refresh isAuthor (async) — poll the kebab open.
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_REPORT_POST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_DETAIL_REPORT_POST_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_DELETE_POST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Hapus postingan").assertExists()
            onNodeWithTag(POST_DETAIL_BLOCK_POST_TAG).assertDoesNotExist() // own post: no Blokir
            onNodeWithTag(POST_DETAIL_DELETE_POST_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_DELETE_POST_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Hapus postingan ini?").assertExists()
            onNodeWithText(
                "Postingan akan dihapus dan tidak bisa dikembalikan. " +
                    "Salinannya disimpan sementara untuk keperluan moderasi sesuai Kebijakan Privasi.",
            ).assertExists()
            onNodeWithText("Hapus").performClick() // the destructive confirm (exact match ≠ the title)
            waitForIdle()
            waitUntil(timeoutMillis = 5_000) { backCalls == 1 }
            // The Deleted result and the session-deleted set both lead to the pop-back — it must fire once.
            waitForIdle()
            assertEquals(1, backCalls, "pops back exactly once")
            assertEquals(listOf("p1"), backend.requests, "exactly one DELETE")
        }
    }

    // Spec § "A failed delete stays on post-detail with a message": the snackbar actually renders.
    @Test
    fun ownPostDeleteFailure_staysOnDetail_andShowsTheFailureSnackbar() {
        val backend = FakePostDeleteBackend(status = HttpStatusCode.InternalServerError)
        var backCalls = 0
        installKoin(
            FakePostDetailFlow(),
            FakePostEditFlow(
                refreshOutcome =
                    PostRefreshOutcome.Loaded(content = CONTENT, editedAt = null, isAuthor = true, authorUserId = SELF_USER_ID),
            ),
            deleteBackend = backend,
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = { backCalls++ }) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_REPORT_POST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_DETAIL_REPORT_POST_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_DELETE_POST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_DETAIL_DELETE_POST_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_DELETE_POST_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Hapus").performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText("Gagal menghapus postingan. Coba lagi.").fetchSemanticsNodes().isNotEmpty()
            }
            waitForIdle()
            assertEquals(0, backCalls, "a failed delete never pops the screen")
            assertEquals(listOf("p1"), backend.requests, "one DELETE was attempted")
            assertTrue(onAllNodesWithText(CONTENT).fetchSemanticsNodes().isNotEmpty(), "the post stays on screen")
        }
    }

    // Spec § post-detail kebab: "Hapus postingan" leads the own post's menu (ahead of "Bagikan ke chat").
    @Test
    fun ownPostKebab_listsHapusFirst() {
        installKoin(
            FakePostDetailFlow(),
            FakePostEditFlow(
                refreshOutcome =
                    PostRefreshOutcome.Loaded(content = CONTENT, editedAt = null, isAuthor = true, authorUserId = SELF_USER_ID),
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_REPORT_POST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_DETAIL_REPORT_POST_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_DELETE_POST_TAG).fetchSemanticsNodes().isNotEmpty() }
            // positionInRoot (not boundsInRoot): both items share the menu popup's root.
            val deleteY = onNodeWithTag(POST_DETAIL_DELETE_POST_TAG).fetchSemanticsNode().positionInRoot.y
            val shareY = onNodeWithTag(POST_DETAIL_SHARE_TO_CHAT_TAG).fetchSemanticsNode().positionInRoot.y
            assertTrue(deleteY < shareY, "Hapus postingan ($deleteY) is above Bagikan ke chat ($shareY)")
        }
    }

    @Test
    fun nonAuthoredPost_offersNoDeleteItem() {
        installKoin(
            FakePostDetailFlow(),
            FakePostEditFlow(
                refreshOutcome =
                    PostRefreshOutcome.Loaded(content = CONTENT, editedAt = null, isAuthor = false, authorUserId = AUTHOR_UUID),
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_REPORT_POST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_DETAIL_REPORT_POST_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_BLOCK_POST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_DETAIL_DELETE_POST_TAG).assertDoesNotExist()
        }
    }

    // 5.1: the freshness read degraded (Unavailable → no authorUserId) → the kebab still offers report,
    // but NO block item (graceful degradation, the same dependence as the Edit affordance).
    @Test
    fun postBlockItem_absent_whenNoAuthorUserIdResolved() {
        installKoin(FakePostDetailFlow()) // default FakePostEditFlow refresh = Unavailable
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            onNodeWithTag(POST_DETAIL_REPORT_POST_TAG).performClick()
            onNodeWithText("Laporkan").assertExists()
            onNodeWithTag(POST_DETAIL_BLOCK_POST_TAG).assertDoesNotExist()
        }
    }

    // 5.3: "Batal" dismisses the dialog with ZERO block submissions and an unchanged surface.
    @Test
    fun blockDialog_batal_issuesZeroSubmissions() {
        val submitter = FakeBlockSubmitter(BlockOutcome.Blocked)
        installKoin(
            FakePostDetailFlow(),
            FakePostEditFlow(
                refreshOutcome =
                    PostRefreshOutcome.Loaded(content = CONTENT, editedAt = null, isAuthor = false, authorUserId = AUTHOR_UUID),
            ),
            blockSubmitter = submitter,
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_REPORT_POST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_DETAIL_REPORT_POST_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_BLOCK_POST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_DETAIL_BLOCK_POST_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_BLOCK_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Batal").performClick()
            onNodeWithTag(POST_DETAIL_BLOCK_DIALOG_TAG).assertDoesNotExist()
            assertEquals(0, submitter.submitCount, "Batal issues no POST /api/v1/blocks/{userId}")
            onNodeWithText(CONTENT).assertExists() // the surface is unchanged
        }
    }

    // 5.2 + 5.6: another user's reply renders the identity row (display name — mockup frame 7) and its
    // kebab hosts "Blokir @{username}"; confirming removes the row locally (no pop) targeting the reply
    // author_id; the reply author UUID never renders.
    @Test
    fun replyBlock_identityRow_dialog_confirm_removesTheRow() {
        val submitter = FakeBlockSubmitter(BlockOutcome.Blocked)
        var backCalls = 0
        installKoin(
            FakePostDetailFlow(
                repliesOutcome =
                    RepliesOutcome.Loaded(
                        listOf(
                            fakeReply(
                                id = "rOther",
                                authorId = AUTHOR_UUID,
                                authorUsername = "sinta.mhr",
                                authorDisplayName = "Sinta Maharani",
                                content = "OTHER_REPLY",
                            ),
                        ),
                        nextCursor = null,
                    ),
            ),
            blockSubmitter = submitter,
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = { backCalls++ }) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("OTHER_REPLY").fetchSemanticsNodes().isNotEmpty() }
            // 5.6: the identity row renders the display name; the author UUID never renders.
            onNodeWithText("Sinta Maharani").assertExists()
            onNodeWithText(AUTHOR_UUID, substring = true).assertDoesNotExist()
            onNodeWithTag(POST_DETAIL_REPORT_REPLY_TAG).performScrollTo().performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_BLOCK_REPLY_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Blokir @sinta.mhr").assertExists()
            onNodeWithTag(POST_DETAIL_BLOCK_REPLY_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_BLOCK_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Blokir @sinta.mhr?").assertExists()
            onNodeWithText("Blokir").performClick()
            // The confirmed reply block removes the row locally — and never pops the screen.
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("OTHER_REPLY").fetchSemanticsNodes().isEmpty() }
            assertEquals(AUTHOR_UUID, submitter.lastUserId, "the reply block targets the reply author_id")
            assertEquals(0, backCalls, "a reply block never pops the screen")
        }
    }

    // 5.2: the viewer's OWN reply (author_id == SelfUserIdProvider id) exposes report but NO block item.
    @Test
    fun replyBlockItem_absentOnTheViewersOwnReply() {
        installKoin(
            FakePostDetailFlow(
                repliesOutcome =
                    RepliesOutcome.Loaded(
                        listOf(
                            fakeReply(
                                id = "rOwn",
                                authorId = SELF_USER_ID,
                                authorUsername = "self.user",
                                authorDisplayName = "Self User",
                                content = "OWN_REPLY",
                            ),
                        ),
                        nextCursor = null,
                    ),
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("OWN_REPLY").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_DETAIL_REPORT_REPLY_TAG).performScrollTo().performClick()
            onNodeWithText("Laporkan").assertExists()
            onNodeWithTag(POST_DETAIL_BLOCK_REPLY_TAG).assertDoesNotExist()
        }
    }

    // 5.2 (fail-closed gate): while SelfUserIdProvider resolves to null (malformed token / still
    // resolving), authorship is unknowable — the block item must be ABSENT, never shown-on-own-reply
    // (review finding; the spec's "shown ONLY when the reply is NOT authored by the viewer" MUST).
    @Test
    fun replyBlockItem_absentWhileSelfUserIdIsUnresolved() {
        installKoin(
            FakePostDetailFlow(
                repliesOutcome =
                    RepliesOutcome.Loaded(
                        listOf(
                            fakeReply(
                                id = "rOther",
                                authorId = AUTHOR_UUID,
                                authorUsername = "sinta.mhr",
                                authorDisplayName = "Sinta Maharani",
                                content = "OTHER_REPLY",
                            ),
                        ),
                        nextCursor = null,
                    ),
            ),
            selfUserIdProvider = FakeSelfUserIdProvider(null),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("OTHER_REPLY").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_DETAIL_REPORT_REPLY_TAG).performScrollTo().performClick()
            onNodeWithText("Laporkan").assertExists()
            onNodeWithTag(POST_DETAIL_BLOCK_REPLY_TAG).assertDoesNotExist()
        }
    }

    // 5.2 + 5.6 (older-backend guard): an identity-less reply renders content + timestamp with NO
    // identity row AND no block item (the canonical copy is unrenderable without a username).
    @Test
    fun identityLessReply_rendersWithoutIdentityRow_andWithoutBlockItem() {
        installKoin(
            FakePostDetailFlow(
                repliesOutcome =
                    RepliesOutcome.Loaded(
                        listOf(
                            fakeReply(
                                id = "rLegacy",
                                authorId = AUTHOR_UUID,
                                authorUsername = null,
                                authorDisplayName = null,
                                content = "LEGACY_REPLY",
                            ),
                        ),
                        nextCursor = null,
                    ),
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("LEGACY_REPLY").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("LEGACY_REPLY").assertExists() // no crash, content renders
            onNodeWithTag(POST_DETAIL_REPORT_REPLY_TAG).performScrollTo().performClick()
            onNodeWithText("Laporkan").assertExists()
            onNodeWithTag(POST_DETAIL_BLOCK_REPLY_TAG).assertDoesNotExist()
        }
    }

    // ---- replies states ----

    @Test
    fun repliesLoading_showsLoadingCopy() {
        installKoin(FakePostDetailFlow(suspendRepliesForever = true))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            onNodeWithText(LOADING).assertExists()
        }
    }

    // mobile-post-detail § "Replies are flat rows without gaps".
    @Test
    @Config(qualifiers = "w411dp-h914dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun replies_areFlatRowsWithoutGaps() {
        val replies = listOf(fakeReply(id = "r1", content = "satu"), fakeReply(id = "r2", content = "dua"))
        installKoin(FakePostDetailFlow(repliesOutcome = RepliesOutcome.Loaded(replies, nextCursor = null)))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("dua").fetchSemanticsNodes().isNotEmpty() }
            val (first, second) = (0..1).map { onAllNodesWithTag(POST_DETAIL_REPLY_PROFILE_TAG)[it].getUnclippedBoundsInRoot() }
            val text = onNodeWithText("satu").getUnclippedBoundsInRoot()
            // The name line starts at the row's top. Below the text come 12 dp and the 1 dp line, then the next row.
            assertEquals(13f, (second.top - text.bottom).value, 1f)
            assertTrue(second.top - first.top <= 72.dp, "a one-line row is ${second.top - first.top} high")
            // 12 dp, the 40 dp avatar and 10 dp before the text; the kebab in the row's top right corner.
            assertEquals(listOf(62f, 62f), listOf(first.left.value, text.left.value))
            val kebab = onAllNodesWithTag(POST_DETAIL_REPORT_REPLY_TAG)[0].getUnclippedBoundsInRoot()
            assertEquals(411f, kebab.right.value, 5f)
            assertTrue(kebab.top <= first.top + 5.dp, "kebab $kebab is level with the name $first")
        }
    }

    @Test
    fun repliesEmpty_showsEmptyCopy() {
        installKoin(FakePostDetailFlow(repliesOutcome = RepliesOutcome.Loaded(emptyList(), nextCursor = null)))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            onNodeWithText(REPLIES_EMPTY).assertExists()
        }
    }

    @Test
    fun autoHiddenReply_rendersIdenticallyToALiveReply() {
        // The viewer's own auto-hidden reply (is_auto_hidden = true) renders normally — no badge, no dimming.
        installKoin(
            FakePostDetailFlow(
                repliesOutcome =
                    RepliesOutcome.Loaded(listOf(fakeReply(content = "MY_HIDDEN_REPLY", isAutoHidden = true)), nextCursor = null),
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            onNodeWithText("MY_HIDDEN_REPLY").assertExists()
        }
    }

    @Test
    fun repliesError_showsNetworkCopyAndRetry_reInvokesLoad() {
        // First load errors; the retry re-load succeeds with a reply → the screen recovers to Content.
        val fake =
            FakePostDetailFlow(
                repliesOutcome = RepliesOutcome.NetworkError,
                secondRepliesOutcome = RepliesOutcome.Loaded(listOf(fakeReply(content = "RETRIED_REPLY")), nextCursor = null),
            )
        installKoin(fake)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            onNodeWithText(ERR_NETWORK).assertExists()
            assertEquals(1, fake.loadRepliesCount)
            // The retry control is a scrollable LazyColumn item below the fold on the small test surface
            // — scroll it into view before clicking.
            onNodeWithText(RETRY).performScrollTo().performClick()
            // Wait on the recovered Content (a Compose-tree condition) — the retry re-ran the load.
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("RETRIED_REPLY").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("RETRIED_REPLY").assertExists() // recovered to Content
            assertEquals(2, fake.loadRepliesCount, "retry re-invokes the replies load")
        }
    }

    // ---- replies cursor load-more (screen integration) ----

    // A short page-1 replies list keeps the load-more footer within the scroll-end threshold, so the
    // eager detector fires load-more without an explicit gesture; the appended page-2 reply appears AND
    // the follow-up reused the page-1 anchor's cursor c1.
    @Test
    fun repliesLoadMore_appendsTheNextPage_reusingTheCursor() {
        val fake =
            FakePostDetailFlow(
                repliesOutcome = RepliesOutcome.Loaded(listOf(fakeReply(id = "r1", content = "REPLY_PAGE1")), nextCursor = "c1"),
                loadMoreRepliesPages =
                    listOf(RepliesOutcome.Loaded(listOf(fakeReply(id = "r2", content = "REPLY_PAGE2")), nextCursor = null)),
            )
        installKoin(fake)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("REPLY_PAGE2").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("REPLY_PAGE1").assertExists()
            assertEquals(listOf("c1"), fake.loadMoreRepliesCalls, "load-more fetched the retained cursor c1")
        }
    }

    // A failed replies load-more shows the non-destructive retry footer (page-1 retained); tapping retry
    // recovers and the footer clears.
    @Test
    fun repliesLoadMoreError_showsRetryFooter_andRetryRecovers() {
        val fake =
            FakePostDetailFlow(
                repliesOutcome = RepliesOutcome.Loaded(listOf(fakeReply(id = "r1", content = "REPLY_PAGE1")), nextCursor = "c1"),
                loadMoreRepliesPages =
                    listOf(
                        RepliesOutcome.NetworkError,
                        RepliesOutcome.Loaded(listOf(fakeReply(id = "r2", content = "REPLY_PAGE2")), nextCursor = null),
                    ),
            )
        installKoin(fake)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(LOAD_MORE_RETRY_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("REPLY_PAGE1").assertExists() // the loaded list is retained on load-more failure
            onNodeWithTag(LOAD_MORE_RETRY_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("REPLY_PAGE2").fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithTag(LOAD_MORE_RETRY_TAG).assertCountEquals(0) // footer clears on success
        }
    }

    // The load-more footer never co-occurs with the replies initial-load skeleton (it lives inside the
    // replies Content list, which the loading state does not render) — mobile-design-system load-more pattern.
    @Test
    fun repliesLoadMoreFooter_absentDuringInitialLoad() {
        installKoin(FakePostDetailFlow(suspendRepliesForever = true))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(LOADING).fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithTag(LOAD_MORE_FOOTER_TAG).assertCountEquals(0)
            onAllNodesWithTag(LOAD_MORE_RETRY_TAG).assertCountEquals(0)
        }
    }

    // ---- like control ----

    @Test
    fun likeCountAvailable_showsCount() {
        installKoin(FakePostDetailFlow(likeCountOutcome = LikeCountOutcome.Available(42)))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            onNodeWithTag(POST_CARD_LIKE_ACTION_TAG).assertContentDescriptionEquals("Suka, 42 suka")
        }
    }

    // mobile-post-detail § "The card's like count is there on the first paint" + "A late count does not undo the tap".
    @Test
    fun likeCountFromTheCard_showsBeforeTheRead_andALateReadDoesNotUndoTheTap() {
        val gate = CompletableDeferred<Unit>()
        installKoin(FakePostDetailFlow(likeCountOutcome = LikeCountOutcome.Available(12)).apply { likeCountGate = gate })
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(likeCount = 12), onBack = {}) } } }
            onNodeWithTag(POST_CARD_LIKE_ACTION_TAG).assertContentDescriptionEquals("Suka, 12 suka").performClick()
            waitForIdle()
            onNodeWithTag(POST_CARD_LIKE_ACTION_TAG).assertContentDescriptionEquals("Suka, 13 suka")
            gate.complete(Unit)
            waitForIdle()
            onNodeWithTag(POST_CARD_LIKE_ACTION_TAG).assertContentDescriptionEquals("Suka, 13 suka")
        }
    }

    @Test
    fun likeCountUnavailable_keepsWhatIsKnown_andToggleStillWorks() {
        for ((known, said) in listOf(12 to "Suka, 12 suka", null to "Suka")) {
            val fake = FakePostDetailFlow(likeCountOutcome = LikeCountOutcome.Unavailable, toggleOutcome = LikeOutcome.Liked)
            installKoin(fake)
            runComposeUiTest {
                setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(likeCount = known), onBack = {}) } } }
                onNodeWithTag(POST_CARD_LIKE_ACTION_TAG).assertContentDescriptionEquals(said).performClick()
                waitForIdle()
                assertEquals(1, fake.toggleLikeCount, "the toggle stays functional when the count is unavailable")
            }
        }
    }

    // mobile-post-detail § "The actions stand in the card's order". The reply part only shows its number.
    @Test
    @Config(qualifiers = "w411dp-h914dp")
    fun actionRow_hasTheCardsOrderAndEqualDistances() {
        installKoin(FakePostDetailFlow())
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(likeCount = 12), onBack = {}) } } }
            val reply = onNodeWithTag(POST_CARD_REPLY_ACTION_TAG).assert(hasClickAction().not()).getUnclippedBoundsInRoot().left
            val like = onNodeWithTag(POST_CARD_LIKE_ACTION_TAG).getUnclippedBoundsInRoot().left
            val share = onNodeWithTag(POST_CARD_SEND_ACTION_TAG).getUnclippedBoundsInRoot().left
            assertTrue(reply < like && like < share, "reply, like, share: $reply $like $share")
            assertEquals((like - reply).value, (share - like).value, 1f, "equal distances")
            assertEquals(12f, (reply + 14.dp).value, 0.6f, "the reply icon starts at the text's edge")
            for (tag in listOf(POST_CARD_LIKE_ACTION_TAG, POST_CARD_SEND_ACTION_TAG)) {
                onNodeWithTag(tag).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            }
        }
    }

    @Test
    fun optimisticLike_reflectsLikedState_andInvokesToggle() {
        val fake = FakePostDetailFlow(toggleOutcome = LikeOutcome.Liked)
        installKoin(fake)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(likedByViewer = false), onBack = {}) } } }
            // The like-state dot is nested inside the clickable (merged) toggle → assert via the unmerged tree.
            onNodeWithTag(POST_CARD_LIKE_OUTLINED_TAG, useUnmergedTree = true).assertExists()
            onNodeWithTag(POST_CARD_LIKE_ACTION_TAG).performClick()
            waitForIdle()
            onNodeWithTag(POST_CARD_LIKE_FILLED_TAG, useUnmergedTree = true).assertExists() // reflects the liked state
            assertEquals(1, fake.toggleLikeCount)
            assertEquals(false, fake.lastToggleCurrentlyLiked, "toggled from the not-liked nav-arg state")
        }
    }

    // cap-upsell-parity (mobile-post-detail § Like toggle): the 429 reverts the flip and raises the shared
    // frame-18 cap dialog (live countdown) — the body renders ONCE, i.e. there is no parallel inline banner.
    @Test
    fun like429_revertsOptimisticFlip_andShowsCapDialog() {
        installKoin(FakePostDetailFlow(toggleOutcome = LikeOutcome.RateLimited(retryAfterSeconds = 3600)))
        var activated: PaywallEntry? = null
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        PostDetailScreen(route = route(likedByViewer = false), onBack = {}, onActivatePremium = { activated = it })
                    }
                }
            }
            onNodeWithTag(POST_CARD_LIKE_ACTION_TAG).performClick()
            waitForIdle()
            onNodeWithTag(POST_CARD_LIKE_OUTLINED_TAG, useUnmergedTree = true).assertExists() // reverted
            onNodeWithTag(DAILY_CAP_DIALOG_TAG).assertExists()
            onAllNodesWithText(LIKE_CAP_1H).assertCountEquals(1)
            onNodeWithTag(DAILY_CAP_DIALOG_PREMIUM_TAG).performClick()
            waitForIdle()
            assertEquals(PaywallEntry.LIKE_CAP, activated, "the like cap names LIKE_CAP")
            onNodeWithTag(DAILY_CAP_DIALOG_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun likeCapDialog_tutupDismissesWithoutOpeningThePaywall() {
        installKoin(FakePostDetailFlow(toggleOutcome = LikeOutcome.RateLimited(retryAfterSeconds = 3600)))
        var activated = 0
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        PostDetailScreen(
                            route = route(likedByViewer = false),
                            onBack = {},
                            onActivatePremium = { activated++ },
                        )
                    }
                }
            }
            onNodeWithTag(POST_CARD_LIKE_ACTION_TAG).performClick()
            waitForIdle()
            onNodeWithTag(DAILY_CAP_DIALOG_CLOSE_TAG).performClick()
            waitForIdle()
            onNodeWithTag(DAILY_CAP_DIALOG_TAG).assertDoesNotExist()
            assertEquals(0, activated, "Tutup only dismisses")
        }
    }

    // cap-upsell-parity — the host-push half under the REAL appEntryProvider: the like cap CTA pushes
    // PaywallRoute(LIKE_CAP) onto the root stack.
    @Test
    fun likeCapCta_underHost_pushesPaywallRouteLikeCap() {
        installKoin(FakePostDetailFlow(toggleOutcome = LikeOutcome.RateLimited(retryAfterSeconds = 3600)))
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(route(likedByViewer = false), onBackStack = { backStack = it }) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_CARD_LIKE_ACTION_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_CARD_LIKE_ACTION_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(DAILY_CAP_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(DAILY_CAP_DIALOG_PREMIUM_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.last() is PaywallRoute }
            assertEquals(PaywallRoute(PaywallEntry.LIKE_CAP), backStack.last())
        }
    }

    @Test
    fun likeFailure_restoresTheExactPriorCount() {
        // Invariant guard: a known count (42 suka), the optimistic flip bumps to 43, then a failure must
        // fully undo it back to 42 (never left stuck at 43). A count that arrives between the flip and the
        // failure is covered in PostDetailViewModelTest.
        installKoin(FakePostDetailFlow(likeCountOutcome = LikeCountOutcome.Available(42), toggleOutcome = LikeOutcome.NetworkError))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(likedByViewer = false), onBack = {}) } } }
            onNodeWithTag(POST_CARD_LIKE_ACTION_TAG).assertContentDescriptionEquals("Suka, 42 suka")
            onNodeWithTag(POST_CARD_LIKE_ACTION_TAG).performClick()
            waitForIdle()
            // Restored exactly — not 41, not 43.
            onNodeWithTag(POST_CARD_LIKE_ACTION_TAG).assertContentDescriptionEquals("Suka, 42 suka")
        }
    }

    @Test
    fun like404_showsTerminalPostGoneBanner() {
        installKoin(FakePostDetailFlow(toggleOutcome = LikeOutcome.PostGone))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(likedByViewer = false), onBack = {}) } } }
            onNodeWithTag(POST_CARD_LIKE_ACTION_TAG).performClick()
            waitForIdle()
            onNodeWithTag(POST_CARD_LIKE_OUTLINED_TAG, useUnmergedTree = true).assertExists() // reverted
            onNodeWithText(POST_GONE).assertExists() // terminal copy, distinct from the network-retry banner
            onNodeWithText(ERR_NETWORK).assertDoesNotExist()
        }
    }

    // ---- reply composer ----

    @Test
    fun replyComposer_counterUpdates_and281Disables() {
        installKoin(FakePostDetailFlow())
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            onNodeWithText(PLACEHOLDER).assertExists()
            onNodeWithContentDescription(CTA_REPLY).assertIsNotEnabled() // empty → disabled
            onNodeWithText("0/280").assertDoesNotExist() // frame 7: no counter while the draft is empty
            onNodeWithTag(POST_DETAIL_REPLY_FIELD_TAG).performTextInput("a".repeat(281))
            onNodeWithText("281/280").assertExists()
            onNodeWithContentDescription(CTA_REPLY).assertIsNotEnabled() // over-limit → disabled
        }
    }

    // mobile-post-detail § "The send icon stands inside the pill".
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun replyComposer_onePillHoldsTheTextAndTheSendIcon_andGrowsWithTheText() {
        installKoin(FakePostDetailFlow())
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            val heights =
                listOf("", "a\nb\nc\nd\ne").map { text ->
                    if (text.isNotEmpty()) onNodeWithTag(POST_DETAIL_REPLY_FIELD_TAG).performTextInput(text)
                    waitForIdle()
                    val pill = onNodeWithTag(POST_DETAIL_REPLY_FIELD_TAG).getUnclippedBoundsInRoot()
                    val send = onNodeWithTag(POST_DETAIL_REPLY_SEND_TAG).getUnclippedBoundsInRoot()
                    assertTrue(send.left >= pill.left && send.right <= pill.right, "$send lies within $pill")
                    assertTrue(send.top >= pill.top && send.bottom <= pill.bottom, "$send lies within $pill")
                    (pill.bottom - pill.top).value
                }
            assertEquals(48f, heights[0], 0.5f)
            assertTrue(heights[1] > 100f, "five lines: $heights")
        }
    }

    // mobile-post-detail § "Nothing can be typed while a reply is being sent".
    @Test
    fun replyInFlight_theFieldCannotBeFocused_andWorksAgainAfterwards() {
        val gate = CompletableDeferred<Unit>()
        installKoin(FakePostDetailFlow(replyOutcome = ReplyPostOutcome.Success(fakeReply(content = "NEW_REPLY")), replyGate = gate))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            val field = onNodeWithTag(POST_DETAIL_REPLY_FIELD_TAG)
            field.performTextInput("halo")
            field.assertIsFocused()
            onNodeWithContentDescription(CTA_REPLY).performClick()
            waitForIdle()
            field.assertIsNotFocused()
            field.performClick()
            waitForIdle()
            field.assertIsNotFocused()
            gate.complete(Unit)
            waitForIdle()
            onNodeWithText("NEW_REPLY").assertExists()
            field.performClick()
            waitForIdle()
            field.assertIsFocused()
        }
    }

    @Test
    fun reply201_appendsLocally_bumpsCount_withoutRefetch() {
        val fake =
            FakePostDetailFlow(
                repliesOutcome = RepliesOutcome.Loaded(emptyList(), nextCursor = null),
                replyOutcome = ReplyPostOutcome.Success(fakeReply(content = "NEW_REPLY", authorIsPremium = true)),
            )
        installKoin(fake)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(replyCount = 2), onBack = {}) } } }
            onNodeWithText(REPLIES_EMPTY).assertExists()
            onNodeWithTag(POST_CARD_REPLY_ACTION_TAG).assertContentDescriptionEquals("2 balasan")
            onNodeWithTag(POST_DETAIL_REPLY_FIELD_TAG).performTextInput("halo")
            onNodeWithContentDescription(CTA_REPLY).performClick()
            waitForIdle()
            onNodeWithText("NEW_REPLY").assertExists() // appended locally
            onAllNodesWithContentDescription("Akun Premium", useUnmergedTree = true).assertCountEquals(1) // its badge too
            onNodeWithTag(POST_CARD_REPLY_ACTION_TAG).assertContentDescriptionEquals("3 balasan") // count bumped
            // The draft is cleared (the VM's replyPosted one-shot).
            onNodeWithTag(
                POST_DETAIL_REPLY_FIELD_TAG,
            ).assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
            assertEquals(1, fake.postReplyCount)
            assertEquals(1, fake.loadRepliesCount, "the 201 append must NOT trigger a replies re-fetch")
        }
    }

    // cap-upsell-parity (mobile-post-detail § Reply composer): the reply 429 raises the shared cap dialog
    // (no inline banner), the draft survives, and the CTA names REPLY_CAP.
    @Test
    fun reply429_showsReplyCapDialog_andKeepsTheDraft() {
        installKoin(FakePostDetailFlow(replyOutcome = ReplyPostOutcome.RateLimited(retryAfterSeconds = 3600)))
        var activated: PaywallEntry? = null
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}, onActivatePremium = { activated = it }) } }
            }
            onNodeWithTag(POST_DETAIL_REPLY_FIELD_TAG).performTextInput("halo")
            onNodeWithContentDescription(CTA_REPLY).performClick()
            waitForIdle()
            onNodeWithTag(DAILY_CAP_DIALOG_TAG).assertExists()
            onAllNodesWithText(REPLY_CAP_1H).assertCountEquals(1)
            onNodeWithTag(POST_DETAIL_REPLY_FIELD_TAG).assertTextEquals("halo", includeEditableText = true)
            onNodeWithTag(DAILY_CAP_DIALOG_PREMIUM_TAG).performClick()
            waitForIdle()
            assertEquals(PaywallEntry.REPLY_CAP, activated, "the reply cap names REPLY_CAP")
            onNodeWithTag(DAILY_CAP_DIALOG_TAG).assertDoesNotExist()
        }
    }

    // cap-upsell-parity — the host-push half: the reply cap CTA pushes PaywallRoute(REPLY_CAP).
    @Test
    fun replyCapCta_underHost_pushesPaywallRouteReplyCap() {
        installKoin(FakePostDetailFlow(replyOutcome = ReplyPostOutcome.RateLimited(retryAfterSeconds = 3600)))
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(route(), onBackStack = { backStack = it }) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_REPLY_FIELD_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_DETAIL_REPLY_FIELD_TAG).performTextInput("halo")
            onNodeWithContentDescription(CTA_REPLY).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(DAILY_CAP_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(DAILY_CAP_DIALOG_PREMIUM_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.last() is PaywallRoute }
            assertEquals(PaywallRoute(PaywallEntry.REPLY_CAP), backStack.last())
            assertEquals(1, backStack.count { it is PaywallRoute }, "exactly one paywall is pushed")
            // Back from the paywall: the reply draft survives the round-trip, ready to resend after upgrading.
            runOnIdle { backStack.removeLastOrNull() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_REPLY_FIELD_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_DETAIL_REPLY_FIELD_TAG).assertTextEquals("halo", includeEditableText = true)
        }
    }

    @Test
    fun replyInvalidContent_showsRetryableNetworkBanner() {
        installKoin(FakePostDetailFlow(replyOutcome = ReplyPostOutcome.InvalidContent))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            onNodeWithTag(POST_DETAIL_REPLY_FIELD_TAG).performTextInput("halo")
            onNodeWithContentDescription(CTA_REPLY).performClick()
            waitForIdle()
            // The defensive InvalidContent maps to the generic retryable banner (no dedicated copy in v1).
            onNodeWithText(ERR_NETWORK).assertExists()
        }
    }

    // ---- back affordance ----

    @Test
    fun backAffordance_invokesOnBack() {
        installKoin(FakePostDetailFlow())
        var backCount = 0
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = { backCount++ }) } } }
            // Frame 7: a back ARROW (described "Kembali") under the "Postingan" title — no "Tutup" text button.
            onNodeWithText(TITLE).assertExists()
            onNodeWithTag(POST_DETAIL_BACK_TAG).assertContentDescriptionEquals(CTA_BACK)
            onNodeWithText(CTA_CLOSE).assertDoesNotExist()
            onNodeWithTag(POST_DETAIL_BACK_TAG).performClick()
            waitForIdle()
            assertEquals(1, backCount, "the back affordance invokes the hoisted onBack")
        }
    }

    // ---- mobile-post-editing: the single-post-read refresh on resume (real repos over a capturing MockEngine) ----

    @Test
    fun postDetail_issuesSinglePostRefresh_plusSubResourceRequests() {
        // Three entry loads run concurrently, so three MockEngine handlers write this from IO threads: a plain
        // ArrayList can lose an add (the wait below then times out) or throw ConcurrentModificationException
        // while the asserts iterate it.
        val captured = CopyOnWriteArrayList<String>()
        val mockClient =
            HttpClientFactory.create(
                installTimeouts = false,
                apiBaseUrl = "http://test.local",
                tokenStore = InMemoryTokenStore(),
                sessionInvalidator = SessionInvalidator(InMemoryTokenStore()),
                engine =
                    MockEngine { request ->
                        captured += request.url.encodedPath
                        when {
                            request.url.encodedPath.endsWith("/likes/count") ->
                                respond("""{"count":0}""", HttpStatusCode.OK, JSON)
                            request.url.encodedPath.endsWith("/replies") ->
                                respond("""{"replies":[],"next_cursor":null}""", HttpStatusCode.OK, JSON)
                            // mobile-post-editing: the single-post-read refresh (GET /posts/{id}).
                            else ->
                                respond(
                                    """{"id":"p1","authorUsername":"u","authorDisplayName":"D","content":"halo",""" +
                                        """"city_name":"","createdAt":"t","liked_by_viewer":false,""" +
                                        """"reply_count":0,"isAuthor":false}""",
                                    HttpStatusCode.OK,
                                    JSON,
                                )
                        }
                    },
                installLogging = false,
                nowMillis = { 0L },
            )
        val detailRepo = PostDetailRepository(LikeApiClient(mockClient), ReplyApiClient(mockClient), PostChanges())
        val editRepo = PostEditRepository(PostEditApiClient(mockClient), SinglePostApiClient(mockClient), PostChanges())
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        startKoin {
            modules(
                module {
                    single<PostDetailFlow> { detailRepo }
                    single<PostEditFlow> { editRepo }
                    single<ReportSubmitter> { FakeReportSubmitter() }
                    single<BlockSubmitter> { FakeBlockSubmitter() }
                    single<PostDeleteRepository> { FakePostDeleteBackend().repository }
                    single { PostChanges() }
                    single<SelfUserIdProvider> { FakeSelfUserIdProvider(SELF_USER_ID) }
                    single<ProfileFlow> { FakeProfileFlow() }
                    single { SelfProfileCache() }
                },
            )
        }
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            // Entry loads fire from real coroutines + MockEngine (async w.r.t. compose idle), so poll the
            // captured list directly. The "fetch on open" change adds the single-post refresh GET alongside
            // the like + reply sub-resource loads. Generous ceiling for batch Robolectric CPU contention (#228).
            waitUntil(timeoutMillis = 30_000) { captured.contains("/api/v1/posts/p1") }
            // mobile-post-editing reverses the prior no-single-post-GET guarantee: the refresh IS now issued.
            assertTrue(captured.contains("/api/v1/posts/p1"), "the single-post-read refresh is issued; captured=$captured")
            assertTrue(
                captured.all {
                    it == "/api/v1/posts/p1" ||
                        it == "/api/v1/posts/p1/replies" ||
                        it == "/api/v1/posts/p1/likes/count"
                },
                "only the post + its sub-resources; captured=$captured",
            )
        }
    }

    // ---- mobile-inline-post-actions: the reply-shortcut composer autofocus ----

    // mobile-post-detail § "Reply composer autofocuses on reply-shortcut entry": a route carrying
    // focusReplyComposer = true focuses the composer (IME up) once on first composition.
    @Test
    fun replyShortcutEntry_focusesTheComposer() {
        installKoin(FakePostDetailFlow())
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme { PostDetailScreen(route = route(focusReplyComposer = true), onBack = {}) }
                }
            }
            waitForIdle()
            onNodeWithTag(POST_DETAIL_REPLY_FIELD_TAG).assertIsFocused()
        }
    }

    // The whole-card open (focusReplyComposer = false, the default) keeps today's behavior: no autofocus.
    @Test
    fun wholeCardEntry_doesNotFocusTheComposer() {
        installKoin(FakePostDetailFlow())
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } }
            }
            waitForIdle()
            onNodeWithTag(POST_DETAIL_REPLY_FIELD_TAG).assertIsNotFocused()
        }
    }

    // mobile-post-detail § autofocus scenario "A restored entry does not re-fire a consumed autofocus":
    // the consume-once marker is SAVEABLE, so a config-change/process-death restore must not re-focus.
    // The restore is simulated the way StateRestorationTester does internally (that junit4 harness is
    // not on this project's classpath): generation 0 composes with a fresh SaveableStateRegistry and
    // autofocuses; its state is performSave()d and generation 1 recomposes from the captured values —
    // the restored consumed=true marker suppresses the re-fire, so the field comes up NOT focused.
    @Test
    fun restoredEntry_doesNotReFireAConsumedAutofocus() {
        installKoin(FakePostDetailFlow())
        runComposeUiTest {
            var savedState: Map<String, List<Any?>>? = null
            var registry: SaveableStateRegistry? = null
            var generation by mutableStateOf(0)
            // A 1dp focus "parking" node OUTSIDE the key(generation) scope: focus is moved here before
            // the recreate so the restored generation starts from an unfocused field — the assertion
            // then discriminates exactly "did the autofocus re-fire?" (in-window recreation otherwise
            // lets the old generation's focus bleed into the new field).
            val parkRequester = FocusRequester()
            setContent {
                Column {
                    Box(Modifier.size(1.dp).focusRequester(parkRequester).focusable())
                    // The screen is recreated by leaving and re-entering the SAME if-branch slot (NOT
                    // key(generation): a changed key() value alters the composite key hash, so the
                    // rememberSaveable auto-keys would differ between generations and the restore map
                    // would never match — the exact false-negative this harness must avoid).
                    if (generation != -1) {
                        val current =
                            remember(generation) {
                                SaveableStateRegistry(restoredValues = savedState, canBeSaved = { true })
                            }
                        registry = current
                        CompositionLocalProvider(LocalSaveableStateRegistry provides current) {
                            KoinContext {
                                NearYouTheme {
                                    PostDetailScreen(route = route(focusReplyComposer = true), onBack = {})
                                }
                            }
                        }
                    }
                }
            }
            waitForIdle()
            // Generation 0: the reply-shortcut entry consumed its autofocus.
            onNodeWithTag(POST_DETAIL_REPLY_FIELD_TAG).assertIsFocused()
            // Park focus away from the field, then save + dispose + restore (the config-change/
            // process-death path): save while alive, drop the branch, re-enter it with the captured map.
            runOnIdle { parkRequester.requestFocus() }
            waitForIdle()
            onNodeWithTag(POST_DETAIL_REPLY_FIELD_TAG).assertIsNotFocused()
            runOnIdle { savedState = registry!!.performSave() }
            runOnIdle { generation = -1 }
            waitForIdle()
            runOnIdle { generation = 1 }
            waitForIdle()
            // The restored entry decodes consumed=true → the autofocus does NOT re-fire. (If the
            // consume-once marker were NOT saveable, generation 1 would re-run the autofocus and
            // steal focus back from the park node — failing this assertion.)
            onNodeWithTag(POST_DETAIL_REPLY_FIELD_TAG).assertIsNotFocused()
        }
    }

    // ---- post-detail-vm-reply-delete-restyle: the frame-7 chrome (#242) ----

    @Test
    fun frame7Chrome_titleSubheadInlineShare_andNoDistance() {
        installKoin(FakePostDetailFlow(likeCountOutcome = LikeCountOutcome.Available(13)))
        val shared = mutableListOf<String>()
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        PostDetailScreen(
                            route = route(replyCount = 4),
                            onBack = {},
                            onShareToChat = { shared += it },
                        )
                    }
                }
            }
            onNodeWithText(TITLE).assertExists()
            onNodeWithText("4 balasan").assertExists() // post_detail_replies_header
            onNodeWithTag(POST_CARD_LIKE_ACTION_TAG).assertContentDescriptionEquals("Suka, 13 suka")
            // hide-distance: post-detail stays distance-free even with a Nearby-origin payload (distanceM = 1234.5).
            onNodeWithText(DistanceRenderer.render(1234.5)).assertDoesNotExist()
            // The action row's share icon is the kebab's "Bagikan ke chat" action.
            onNodeWithTag(POST_CARD_SEND_ACTION_TAG).performClick()
            waitForIdle()
            assertEquals(listOf("p1"), shared)
        }
    }

    // ---- the frame-7 deferral still standing (#570): negative guard ----

    @Test
    fun frame7Deferral_noReplyLikeControl() {
        installKoin(
            FakePostDetailFlow(repliesOutcome = RepliesOutcome.Loaded(listOf(fakeReply(content = "A_REPLY")), nextCursor = null)),
            FakePostEditFlow(
                refreshOutcome =
                    PostRefreshOutcome.Loaded(
                        content = CONTENT,
                        editedAt = null,
                        isAuthor = false,
                        authorUserId = AUTHOR_UUID,
                    ),
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("A_REPLY").fetchSemanticsNodes().isNotEmpty() }
            // The spec's GIVEN: the freshness read resolved the post author (the header identity is tappable).
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_HEADER_PROFILE_TAG).fetchSemanticsNodes().isNotEmpty() }
            // #570: the post's like control is the only one — reply rows carry no heart.
            onAllNodesWithContentDescription("Suka", substring = true).assertCountEquals(1)
            onAllNodesWithTag(POST_CARD_LIKE_ACTION_TAG).assertCountEquals(1)
            onAllNodesWithTag(POST_CARD_LIKE_FILLED_TAG, useUnmergedTree = true).assertCountEquals(0)
            onAllNodesWithTag(POST_CARD_LIKE_OUTLINED_TAG, useUnmergedTree = true).assertCountEquals(1)
        }
    }

    // ---- the author's Premium badge (content-author-premium-badge, #575) ----

    @Test
    fun premiumBadge_showsInTheHeaderFromTheRoute_andOnlyOnPremiumReplies() {
        val replies =
            listOf(
                fakeReply(id = "r1", authorDisplayName = "Premium Penjawab", content = "PREMIUM_REPLY", authorIsPremium = true),
                fakeReply(id = "r2", authorDisplayName = "Penjawab Biasa", content = "FREE_REPLY"),
            )
        for (headerPremium in listOf(true, false)) {
            installKoin(FakePostDetailFlow(repliesOutcome = RepliesOutcome.Loaded(replies, nextCursor = null)))
            runComposeUiTest {
                setContent {
                    KoinContext { NearYouTheme { PostDetailScreen(route = route(authorIsPremium = headerPremium), onBack = {}) } }
                }
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("FREE_REPLY").fetchSemanticsNodes().isNotEmpty() }
                val badges = onAllNodesWithContentDescription("Akun Premium", useUnmergedTree = true)
                badges.assertCountEquals(if (headerPremium) 2 else 1)
                // Tree order: the header comes before the replies.
                val replyBadge = badges.fetchSemanticsNodes().last().boundsInRoot
                val replyName = onNodeWithText("Premium Penjawab", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
                assertTrue(replyBadge.center.y in replyName.top..replyName.bottom, "badge $replyBadge is on the name line $replyName")
                assertTrue(replyBadge.left >= replyName.right, "badge $replyBadge comes after the name $replyName")
                // VoiceOver still reaches the last text of the name line, the time.
                val replyTime = voiceOverParts("Penjawab Biasa").last()
                assertEquals(listOf("Premium Penjawab", "Akun Premium", replyTime), voiceOverParts("Premium Penjawab"))
            }
        }
    }

    @Test
    fun premiumBadge_inTheHeaderFollowsTheFreshnessRead() {
        for (premiumNow in listOf(true, false)) {
            installKoin(FakePostDetailFlow(), resolvedRefresh(authorIsPremium = premiumNow))
            runComposeUiTest {
                setContent {
                    KoinContext { NearYouTheme { PostDetailScreen(route = route(authorIsPremium = !premiumNow), onBack = {}) } }
                }
                awaitFollowToggle() // the read has landed
                onAllNodesWithContentDescription("Akun Premium", useUnmergedTree = true).assertCountEquals(if (premiumNow) 1 else 0)
                // The header is one tappable element now, and VoiceOver still reaches its last text, the handle.
                val header = listOfNotNull("RP", "Raka Pratama", "Akun Premium".takeIf { premiumNow }, "@raka.jkt")
                assertEquals(header, voiceOverParts("Raka Pratama"))
            }
        }
    }

    /** How the text node was laid out. */
    private fun SemanticsNode.textLayout(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.single()
    }

    // NATIVE graphics: real text widths, so the name does overflow and must give way.
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun premiumBadge_staysBesideALongName_withTheFollowToggleAndTheReplyTime() {
        val longName = "N".repeat(50)
        installKoin(
            FakePostDetailFlow(
                repliesOutcome =
                    RepliesOutcome.Loaded(listOf(fakeReply(authorDisplayName = longName, authorIsPremium = true)), nextCursor = null),
            ),
            FakePostEditFlow(
                refreshOutcome =
                    PostRefreshOutcome.Loaded(
                        content = CONTENT,
                        editedAt = null,
                        isAuthor = false,
                        authorUserId = AUTHOR_UUID,
                        followedByViewer = false,
                    ),
            ),
        )
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                            Box(Modifier.width(320.dp)) {
                                PostDetailScreen(route = route(authorDisplayName = longName, authorIsPremium = true), onBack = {})
                            }
                        }
                    }
                }
            }
            awaitFollowToggle()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_REPLY_PROFILE_TAG).fetchSemanticsNodes().isNotEmpty() }
            val (header, reply) =
                onAllNodesWithContentDescription("Akun Premium", useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .map { it.boundsInRoot }
            val toggle = onNodeWithTag(POST_DETAIL_FOLLOW_TOGGLE_TAG).fetchSemanticsNode().boundsInRoot
            val replyRow = onNodeWithTag(POST_DETAIL_REPLY_PROFILE_TAG).fetchSemanticsNode().boundsInRoot
            assertEquals(16f, header.width / density.density, absoluteTolerance = 0.5f)
            assertTrue(header.right <= toggle.left, "header badge $header ends before the toggle $toggle")
            assertEquals(16f, reply.width / density.density, absoluteTolerance = 0.5f)
            onAllNodesWithText(longName, useUnmergedTree = true).fetchSemanticsNodes().let { names ->
                assertEquals(listOf(1, 1), names.map { it.textLayout().lineCount }, "both names stay on one line")
            }
            // The row's last text is the time: as wide as it needs to be, and inside the row.
            val time = onNodeWithTag(POST_DETAIL_REPLY_PROFILE_TAG, useUnmergedTree = true).fetchSemanticsNode().children.last()
            val wanted = time.textLayout().multiParagraph.maxIntrinsicWidth
            assertTrue(time.size.width >= wanted, "the time is ${time.size.width} px wide and needs $wanted")
            assertTrue(time.positionInRoot.x >= reply.right, "the time follows the badge")
            assertTrue(time.positionInRoot.x + time.size.width <= replyRow.right, "the time ends inside $replyRow")
        }
    }

    // ---- header follow toggle + composer self-avatar (post-detail-follow-and-self-avatar, #569) ----

    private fun resolvedRefresh(
        isAuthor: Boolean = false,
        followedByViewer: Boolean? = false,
        authorIsPremium: Boolean? = null,
    ) = FakePostEditFlow(
        refreshOutcome =
            PostRefreshOutcome.Loaded(
                content = CONTENT,
                editedAt = null,
                isAuthor = isAuthor,
                authorUserId = AUTHOR_UUID,
                followedByViewer = followedByViewer,
                authorIsPremium = authorIsPremium,
            ),
    )

    private fun ComposeUiTest.awaitFollowToggle() =
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_FOLLOW_TOGGLE_TAG).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun followToggle_showsIkutiOnAnotherAuthorsPost_andMengikutiWhenFollowed() {
        installKoin(FakePostDetailFlow(), resolvedRefresh(followedByViewer = false))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            awaitFollowToggle()
            onNodeWithTag(POST_DETAIL_FOLLOW_TOGGLE_TAG).assertTextEquals(FOLLOW)
        }
        installKoin(FakePostDetailFlow(), resolvedRefresh(followedByViewer = true))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            awaitFollowToggle()
            onNodeWithTag(POST_DETAIL_FOLLOW_TOGGLE_TAG).assertTextEquals(FOLLOWING)
        }
    }

    @Test
    fun followToggle_absentOnOwnPost_andWithoutAResolvedFollowState() {
        val profileFlow = FakeProfileFlow()
        installKoin(FakePostDetailFlow(), resolvedRefresh(isAuthor = true), profileFlow = profileFlow)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            // The own-post read resolved (the Delete item appears in the kebab only then): no toggle.
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_HEADER_PROFILE_TAG).fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithTag(POST_DETAIL_FOLLOW_TOGGLE_TAG).assertCountEquals(0)
            onAllNodesWithText(FOLLOW).assertCountEquals(0)
        }
        assertEquals(0, profileFlow.followCalls + profileFlow.unfollowCalls, "no follow request on an own post")
        // An older backend (no followedByViewer) and a degraded read both leave the toggle absent.
        for (edit in listOf(resolvedRefresh(followedByViewer = null), FakePostEditFlow(refreshOutcome = PostRefreshOutcome.Unavailable))) {
            installKoin(FakePostDetailFlow(), edit)
            runComposeUiTest {
                setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
                waitForIdle()
                onAllNodesWithTag(POST_DETAIL_FOLLOW_TOGGLE_TAG).assertCountEquals(0)
            }
        }
    }

    @Test
    fun followToggle_tapFollowsOptimistically_andSettles() {
        val profileFlow = FakeProfileFlow(followOutcome = FollowToggleOutcome.Followed)
        installKoin(FakePostDetailFlow(), resolvedRefresh(followedByViewer = false), profileFlow = profileFlow)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            awaitFollowToggle()
            onNodeWithTag(POST_DETAIL_FOLLOW_TOGGLE_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(FOLLOWING).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_DETAIL_FOLLOW_TOGGLE_TAG).assertTextEquals(FOLLOWING)
        }
        assertEquals(1, profileFlow.followCalls)
        assertEquals(AUTHOR_UUID, profileFlow.followedUserId)
    }

    @Test
    fun followToggle_failedFollowRevertsToIkuti() {
        val profileFlow = FakeProfileFlow(followOutcome = FollowToggleOutcome.NetworkError)
        installKoin(FakePostDetailFlow(), resolvedRefresh(followedByViewer = false), profileFlow = profileFlow)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            awaitFollowToggle()
            onNodeWithTag(POST_DETAIL_FOLLOW_TOGGLE_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { profileFlow.followsCompleted == 1 }
            waitForIdle()
            onNodeWithTag(POST_DETAIL_FOLLOW_TOGGLE_TAG).assertTextEquals(FOLLOW)
        }
    }

    @Test
    fun followToggle_rateLimitedFollowRevertsWithTheRateLimitSnackbar() {
        val profileFlow = FakeProfileFlow(followOutcome = FollowToggleOutcome.RateLimited(60))
        installKoin(FakePostDetailFlow(), resolvedRefresh(followedByViewer = false), profileFlow = profileFlow)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            awaitFollowToggle()
            onNodeWithTag(POST_DETAIL_FOLLOW_TOGGLE_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(FOLLOW_RATE_LIMITED).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_DETAIL_FOLLOW_TOGGLE_TAG).assertTextEquals(FOLLOW)
        }
    }

    @Test
    fun composerAvatar_showsTheCachedSelfIdentity_withoutAProfileRead() {
        val profileFlow = FakeProfileFlow()
        val cache = SelfProfileCache()
        cache.remember(FakeProfileFlow.sampleProfile(userId = SELF_USER_ID, isSelf = true).copy(displayName = "Arya Nugraha"))
        installKoin(FakePostDetailFlow(), profileFlow = profileFlow, selfProfileCache = cache)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(POST_DETAIL_COMPOSER_AVATAR_TAG, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            // Decorative: the initials are cleared from semantics, so TalkBack never reads "AN".
            onAllNodesWithText("AN").assertCountEquals(0)
        }
        assertEquals(0, profileFlow.loadCalls, "a cached identity costs no profile read")
    }

    @Test
    fun composerAvatar_loadsOnACacheMiss_andIsAbsentWhenTheReadFails() {
        val selfProfile = FakeProfileFlow.sampleProfile(userId = SELF_USER_ID, isSelf = true)
        val loading = FakeProfileFlow(profileOutcome = ProfileOutcome.Loaded(selfProfile))
        installKoin(FakePostDetailFlow(), profileFlow = loading)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(POST_DETAIL_COMPOSER_AVATAR_TAG, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
        }
        assertEquals(1, loading.loadCalls)
        assertEquals(SELF_USER_ID, loading.loadedUserId)
        val failing = FakeProfileFlow(profileOutcome = ProfileOutcome.NetworkError)
        installKoin(FakePostDetailFlow(), profileFlow = failing)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            waitUntil(timeoutMillis = 5_000) { failing.loadCalls == 1 }
            waitForIdle()
            onAllNodesWithTag(POST_DETAIL_COMPOSER_AVATAR_TAG, useUnmergedTree = true).assertCountEquals(0)
            // The composer itself is unchanged: the field and the send action still render.
            onNodeWithTag(POST_DETAIL_REPLY_FIELD_TAG).assertExists()
            onNodeWithTag(POST_DETAIL_REPLY_SEND_TAG).assertExists()
        }
    }

    // ---- own-reply delete (#497) ----

    private fun ownAndOtherReplies() =
        RepliesOutcome.Loaded(
            listOf(
                fakeReply(id = "rOther", authorId = AUTHOR_UUID, content = "OTHER_REPLY"),
                fakeReply(
                    id = "rOwn",
                    authorId = SELF_USER_ID,
                    authorUsername = "self.user",
                    authorDisplayName = "Self User",
                    content = "OWN_REPLY",
                ),
            ),
            nextCursor = null,
        )

    @Test
    fun deleteItem_presentOnTheViewersOwnReply_firstAndWithoutBlock() {
        installKoin(FakePostDetailFlow(repliesOutcome = ownAndOtherReplies()))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("OWN_REPLY").fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithTag(POST_DETAIL_REPORT_REPLY_TAG)[1].performScrollTo().performClick()
            onNodeWithText("Hapus balasan").assertExists()
            onNodeWithText("Laporkan").assertExists() // report stays on every reply
            val deleteTop = onNodeWithTag(POST_DETAIL_DELETE_REPLY_TAG).fetchSemanticsNode().positionInRoot.y
            val reportTop = onNodeWithText("Laporkan").fetchSemanticsNode().positionInRoot.y
            assertTrue(deleteTop < reportTop, "Hapus balasan is the first menu item")
            onNodeWithTag(POST_DETAIL_BLOCK_REPLY_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun deleteItem_absentOnAnotherUsersReply() {
        installKoin(FakePostDetailFlow(repliesOutcome = ownAndOtherReplies()))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("OTHER_REPLY").fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithTag(POST_DETAIL_REPORT_REPLY_TAG)[0].performScrollTo().performClick()
            onNodeWithText("Laporkan").assertExists()
            onNodeWithTag(POST_DETAIL_DELETE_REPLY_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun deleteItem_absentWhileTheSessionIdIsUnresolved() {
        installKoin(FakePostDetailFlow(repliesOutcome = ownAndOtherReplies()), selfUserIdProvider = FakeSelfUserIdProvider(null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("OWN_REPLY").fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithTag(POST_DETAIL_REPORT_REPLY_TAG)[1].performScrollTo().performClick()
            onNodeWithText("Laporkan").assertExists()
            onNodeWithTag(POST_DETAIL_DELETE_REPLY_TAG).assertDoesNotExist()
            onNodeWithTag(POST_DETAIL_BLOCK_REPLY_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun deleteConfirmed_removesTheReply_andDecrementsTheCount() {
        val fake = FakePostDetailFlow(repliesOutcome = ownAndOtherReplies(), deleteOutcome = ReplyDeleteOutcome.Deleted)
        installKoin(fake)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(replyCount = 2), onBack = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("OWN_REPLY").fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithTag(POST_DETAIL_REPORT_REPLY_TAG)[1].performScrollTo().performClick()
            onNodeWithTag(POST_DETAIL_DELETE_REPLY_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_DELETE_REPLY_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Hapus balasan ini?").assertExists()
            onNodeWithText("Balasan akan dihapus dan tidak bisa dikembalikan.").assertExists()
            onNodeWithText("Hapus").performClick() // the destructive confirm (exact match)
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("OWN_REPLY").fetchSemanticsNodes().isEmpty() }
            onNodeWithText("OTHER_REPLY").assertExists()
            onNodeWithTag(POST_CARD_REPLY_ACTION_TAG).assertContentDescriptionEquals("1 balasan")
            assertEquals(listOf("p1" to "rOwn"), fake.deleteReplyCalls)
        }
    }

    @Test
    fun deleteDialogCancelled_issuesNoRequest() {
        val fake = FakePostDetailFlow(repliesOutcome = ownAndOtherReplies())
        installKoin(fake)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("OWN_REPLY").fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithTag(POST_DETAIL_REPORT_REPLY_TAG)[1].performScrollTo().performClick()
            onNodeWithTag(POST_DETAIL_DELETE_REPLY_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_DELETE_REPLY_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Batal").performClick()
            waitForIdle()
            onNodeWithTag(POST_DETAIL_DELETE_REPLY_DIALOG_TAG).assertDoesNotExist()
            onNodeWithText("OWN_REPLY").assertExists()
            assertTrue(fake.deleteReplyCalls.isEmpty(), "Batal issues ZERO deletes")
        }
    }

    @Test
    fun deleteFailed_restoresTheReply_andShowsTheFailureSnackbar() {
        val fake = FakePostDetailFlow(repliesOutcome = ownAndOtherReplies(), deleteOutcome = ReplyDeleteOutcome.NetworkError)
        installKoin(fake)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(replyCount = 2), onBack = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("OWN_REPLY").fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithTag(POST_DETAIL_REPORT_REPLY_TAG)[1].performScrollTo().performClick()
            onNodeWithTag(POST_DETAIL_DELETE_REPLY_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_DELETE_REPLY_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Hapus").performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(DELETE_FAILED).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("OWN_REPLY").assertExists() // restored
            onNodeWithTag(POST_CARD_REPLY_ACTION_TAG).assertContentDescriptionEquals("2 balasan") // count restored
            assertEquals(1, fake.deleteReplyCalls.size)
        }
    }

    // The VM now holds the freshness-read post author UUID (block target / profile arg) — it must never reach a
    // rendered node, as text OR as an accessibility label; nor may the session id.
    @Test
    fun postAuthorUuidAndSelfId_neverInTextOrContentDescriptions() {
        installKoin(
            FakePostDetailFlow(
                repliesOutcome = RepliesOutcome.Loaded(listOf(fakeReply(authorId = SELF_USER_ID, content = "MINE")), nextCursor = null),
            ),
            FakePostEditFlow(
                refreshOutcome =
                    PostRefreshOutcome.Loaded(
                        content = CONTENT,
                        editedAt = null,
                        isAuthor = false,
                        authorUserId = POST_AUTHOR_UUID,
                    ),
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostDetailScreen(route = route(), onBack = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_DETAIL_HEADER_PROFILE_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("MINE").assertExists()
            for (uuid in listOf(POST_AUTHOR_UUID, SELF_USER_ID)) {
                onNodeWithText(uuid, substring = true, useUnmergedTree = true).assertDoesNotExist()
                onNode(hasContentDescription(uuid, substring = true), useUnmergedTree = true).assertDoesNotExist()
            }
        }
    }

    // ---- notification-reply-and-redaction-deep-link: the focused-reply scroll-once (task 7.6) ----

    /** 25 replies so `REPLY_20` starts well below the w360dp-h800dp viewport. */
    private fun manyRepliesFlow(nextCursor: String? = null): FakePostDetailFlow =
        FakePostDetailFlow(
            repliesOutcome =
                RepliesOutcome.Loaded(
                    (0 until 25).map { i ->
                        fakeReply(id = "r$i", content = "REPLY_" + i.toString().padStart(2, '0'))
                    },
                    nextCursor = nextCursor,
                ),
        )

    // § "A focused reply on the first page is scrolled into view".
    @Test
    fun focusedReply_belowTheFold_isScrolledIntoView() {
        installKoin(manyRepliesFlow())
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme { PostDetailScreen(route = route(replyCount = 25, focusReplyId = "r20"), onBack = {}) }
                }
            }
            waitForIdle()
            onNodeWithText("REPLY_20").assertIsDisplayed()
        }
    }

    // § "No focus id keeps the default entry behavior" (+ the contrast that makes the scroll test meaningful:
    // without a focus id the same reply is not even composed).
    @Test
    fun noFocusId_keepsTheListAtTheTop() {
        installKoin(manyRepliesFlow())
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { PostDetailScreen(route = route(replyCount = 25), onBack = {}) } }
            }
            waitForIdle()
            onNodeWithText(CONTENT).assertIsDisplayed()
            onNodeWithText("REPLY_20").assertDoesNotExist()
        }
    }

    // § "A missing focused reply leaves the list at the top": no error, no auto-paging.
    @Test
    fun missingFocusId_leavesTheHeaderDisplayed() {
        // A next page EXISTS, so "no auto-paging" is a real check (a search for the id would have to page).
        val flow = manyRepliesFlow(nextCursor = "c2")
        installKoin(flow)
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme { PostDetailScreen(route = route(replyCount = 25, focusReplyId = "gone"), onBack = {}) }
                }
            }
            waitForIdle()
            onNodeWithText(CONTENT).assertIsDisplayed()
            assertEquals(emptyList(), flow.loadMoreRepliesCalls, "a missing focus id does not auto-page")
        }
    }

    // § "The focus scroll happens once" — the load-more arm: a page that lands AFTER the user returned to the
    // top (Content → Content) does not re-run the scroll.
    @Test
    fun focusScroll_isNotRepeated_whenALoadMorePageLandsLater() {
        val gate = CompletableDeferred<Unit>()
        val flow =
            FakePostDetailFlow(
                repliesOutcome =
                    RepliesOutcome.Loaded(
                        (0 until 25).map { i -> fakeReply(id = "r$i", content = "REPLY_" + i.toString().padStart(2, '0')) },
                        nextCursor = "c2",
                    ),
                loadMoreRepliesPages =
                    listOf(RepliesOutcome.Loaded(listOf(fakeReply(id = "r90", content = "REPLY_90")), nextCursor = null)),
                loadMoreGate = gate,
            )
        installKoin(flow)
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme { PostDetailScreen(route = route(replyCount = 26, focusReplyId = "r20"), onBack = {}) }
                }
            }
            waitForIdle()
            onNodeWithText("REPLY_20").assertIsDisplayed()
            // The focus scroll reached the list tail, so the next page is now in flight (held by the gate).
            assertEquals(listOf("c2"), flow.loadMoreRepliesCalls)

            onNode(hasScrollAction()).performScrollToIndex(0)
            waitForIdle()
            runOnIdle { gate.complete(Unit) }
            waitForIdle()

            onNodeWithText(CONTENT).assertIsDisplayed()
            onNodeWithText("REPLY_20").assertDoesNotExist()
            // The gated page really landed (so the no-re-scroll check above was not vacuous).
            onNode(hasScrollAction()).performScrollToNode(hasText("REPLY_90"))
            onNodeWithText("REPLY_90").assertIsDisplayed()
        }
    }

    // § "The focus scroll happens once": after the scroll the user returns to the top; a recomposition does not
    // re-scroll, and neither does a config-change / process-death restore (the consumed marker is saveable —
    // the same restore simulation as restoredEntry_doesNotReFireAConsumedAutofocus).
    @Test
    fun focusScroll_happensOnce_evenAcrossARestore() {
        installKoin(manyRepliesFlow())
        runComposeUiTest {
            var savedState: Map<String, List<Any?>>? = null
            var registry: SaveableStateRegistry? = null
            var generation by mutableStateOf(0)
            setContent {
                if (generation != -1) {
                    val current =
                        remember(generation) { SaveableStateRegistry(restoredValues = savedState, canBeSaved = { true }) }
                    registry = current
                    CompositionLocalProvider(LocalSaveableStateRegistry provides current) {
                        KoinContext {
                            NearYouTheme {
                                PostDetailScreen(route = route(replyCount = 25, focusReplyId = "r20"), onBack = {})
                            }
                        }
                    }
                }
            }
            waitForIdle()
            onNodeWithText("REPLY_20").assertIsDisplayed()

            onNode(hasScrollAction()).performScrollToIndex(0)
            waitForIdle()
            onNodeWithText(CONTENT).assertIsDisplayed()
            onNodeWithText("REPLY_20").assertDoesNotExist()

            runOnIdle { savedState = registry!!.performSave() }
            runOnIdle { generation = -1 }
            waitForIdle()
            runOnIdle { generation = 1 }
            waitForIdle()
            // A non-saveable marker would re-run the scroll here and push the header off-screen.
            onNodeWithText(CONTENT).assertIsDisplayed()
            onNodeWithText("REPLY_20").assertDoesNotExist()
        }
    }
}
