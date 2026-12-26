package id.nearyou.app.screens.timeline

import android.os.Looper
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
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
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberNavBackStack
import id.nearyou.app.auth.InMemoryTokenStore
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.auth.SessionInvalidator
import id.nearyou.app.auth.TokenPair
import id.nearyou.app.auth.respondSessionRefused
import id.nearyou.app.billing.PremiumEntitlementSession
import id.nearyou.app.billing.confirmedPremiumSession
import id.nearyou.app.data.block.BlockSubmitter
import id.nearyou.app.data.block.FakeBlockSubmitter
import id.nearyou.app.data.like.FakeLikeFlow
import id.nearyou.app.data.like.LikeFlow
import id.nearyou.app.data.post.PostChanges
import id.nearyou.app.data.report.FakeReportSubmitter
import id.nearyou.app.data.report.ReportSubmitter
import id.nearyou.app.network.HttpClientFactory
import id.nearyou.app.post.LikeOutcome
import id.nearyou.app.screens.routing.HomeRoute
import id.nearyou.app.screens.routing.PaywallEntry
import id.nearyou.app.screens.routing.PendingReturnDestination
import id.nearyou.app.screens.routing.SessionExpiryEffect
import id.nearyou.app.screens.routing.SignInRoute
import id.nearyou.app.screens.routing.navSavedStateConfiguration
import id.nearyou.app.theme.NearYouTheme
import id.nearyou.app.timeline.FakeFollowingTimelineFlow
import id.nearyou.app.timeline.FollowingTimelineApiClient
import id.nearyou.app.timeline.FollowingTimelineFlow
import id.nearyou.app.timeline.FollowingTimelineOutcome
import id.nearyou.app.timeline.FollowingTimelineRepository
import id.nearyou.app.timeline.SessionIdProvider
import id.nearyou.app.timeline.UpsellDto
import id.nearyou.app.timeline.fakeFollowingPost
import id.nearyou.app.ui.components.DAILY_CAP_DIALOG_CLOSE_TAG
import id.nearyou.app.ui.components.DAILY_CAP_DIALOG_PREMIUM_TAG
import id.nearyou.app.ui.components.DAILY_CAP_DIALOG_TAG
import id.nearyou.app.ui.components.HARD_LIMIT_PREMIUM_TAG
import id.nearyou.app.ui.components.HARD_LIMIT_RETRY_TAG
import id.nearyou.app.ui.components.LOAD_MORE_FOOTER_TAG
import id.nearyou.app.ui.components.LOAD_MORE_RETRY_TAG
import id.nearyou.app.ui.components.POST_CARD_EDITED_LABEL_TAG
import id.nearyou.app.ui.components.POST_CARD_LIKE_ACTION_TAG
import id.nearyou.app.ui.components.POST_CARD_LIKE_FILLED_TAG
import id.nearyou.app.ui.components.POST_CARD_LIKE_OUTLINED_TAG
import id.nearyou.app.ui.components.POST_CARD_REPLY_ACTION_TAG
import id.nearyou.app.ui.components.SOFT_LIMIT_PREMIUM_TAG
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Canonical Bahasa Indonesia copy (byte-identical to shared/resources strings.xml).
private const val LOADING = "Sedang memuat postingan…" // timeline_loading (initial-load skeleton)
private const val FOLLOWING_PLACEHOLDER = "Kamu belum mengikuti siapa pun. Lihat Sekitar atau Global dulu."
private const val SEE_GLOBAL = "Lihat Global" // cta_see_global
private const val LIMIT_HARD = "Kamu sudah mencapai batas baca untuk jam ini. Coba lagi sebentar lagi ya."
private const val LIMIT_SOFT = "Kamu lagi aktif-aktifnya! Premium membuka akses baca tanpa batas."
private const val ACTIVATING = "Pembelianmu berhasil dan Premium sedang diaktifkan. Coba lagi sebentar lagi ya." // premium_activating_body
private const val ERROR_NETWORK = "Tidak bisa terhubung. Periksa koneksi internet kamu."
private const val SESSION_REDIRECT = "Mengalihkan ke halaman masuk…" // timeline_session_redirect (terminal 401)
private const val RETRY = "Coba lagi"

/**
 * Render coverage of `FollowingTimelineScreen` via the Robolectric-backed CMP UI runner. The screen is
 * inset-free (no `Scaffold`/`TopAppBar`): "which feed is on screen" is asserted via the feed list test
 * tag ([FOLLOWING_TIMELINE_LIST_TAG]). The outcome→state projection is covered purely by
 * `FollowingTimelineUiStateTest`; this suite verifies the six states (Following has NO location gate),
 * the **directive empty** divergence from Global (placeholder copy + a "Lihat Global" CTA that fires
 * `onSeeGlobal` — NOT the loading skeleton), the initial-load-skeleton vs refresh-keeps-content split,
 * pull-to-refresh from content AND the empty state, renders no distance, tolerates an empty `city_name`,
 * and leaks no author id / distance. The `FakeFollowingTimelineFlow` is synchronous.
 * Mirrors `GlobalTimelineScreenTest`.
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h891dp")
@OptIn(ExperimentalTestApi::class)
class FollowingTimelineScreenTest {
    private lateinit var fake: FakeFollowingTimelineFlow
    private lateinit var likeFake: FakeLikeFlow

    private fun installKoin(
        outcome: FollowingTimelineOutcome = FollowingTimelineOutcome.Loaded(emptyList(), null, null),
        suspendForever: Boolean = false,
        suspendFromCall: Int = Int.MAX_VALUE,
        likeOutcome: LikeOutcome = LikeOutcome.Liked,
        loadMorePages: List<FollowingTimelineOutcome> = emptyList(),
        // #517: bind a session whose purchase is confirmed (the webhook-lag window).
        confirmedPurchase: Boolean = false,
    ) {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        fake =
            FakeFollowingTimelineFlow(
                outcome = outcome,
                suspendForever = suspendForever,
                suspendFromCall = suspendFromCall,
                loadMorePages = loadMorePages,
            )
        likeFake = FakeLikeFlow(likeOutcome)
        startKoin {
            modules(
                module {
                    single<FollowingTimelineFlow> { fake }
                    single<LikeFlow> { likeFake }
                    single { PostChanges() }
                    // timeline-card-report-kebab: the report seam + the self id for the kebab gate.
                    single<ReportSubmitter> { FakeReportSubmitter() }
                    single<BlockSubmitter> { FakeBlockSubmitter() }
                    single<SelfUserIdProvider> { FakeSelfUserId("self") }
                    if (confirmedPurchase) single<PremiumEntitlementSession> { confirmedPremiumSession() }
                },
            )
        }
    }

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    @Test
    fun initialRender_showsPostContent() {
        installKoin(FollowingTimelineOutcome.Loaded(listOf(fakeFollowingPost(content = "HALO_FOLLOWING")), null, null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { FollowingTimelineScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(FOLLOWING_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("HALO_FOLLOWING").assertExists()
            assertEquals(1, fake.loadInvocationCount, "load fires exactly once on entry")
        }
    }

    @Test
    fun initialLoadState_showsSkeletonCopy_noContent() {
        installKoin(suspendForever = true)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { FollowingTimelineScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(LOADING).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(LOADING).assertExists()
            onAllNodesWithTag(FOLLOWING_POST_CARD_TAG).fetchSemanticsNodes().let {
                assertEquals(0, it.size, "no post card during the initial-load skeleton")
            }
        }
    }

    // The DIVERGENCE from Global: Empty (Loaded, empty, no upsell) is a DIRECTIVE state — the placeholder
    // copy + a "Lihat Global" CTA — NOT the loading skeleton. It renders zero post cards and does NOT show
    // the loading copy.
    @Test
    fun emptyState_showsDirectiveCopyAndSeeGlobalCta_noCards_notLoadingCopy() {
        installKoin(FollowingTimelineOutcome.Loaded(emptyList(), null, null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { FollowingTimelineScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(FOLLOWING_PLACEHOLDER).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(FOLLOWING_PLACEHOLDER).assertExists()
            onNodeWithText(SEE_GLOBAL).assertExists()
            onNodeWithText(LOADING).assertDoesNotExist()
            onAllNodesWithTag(FOLLOWING_POST_CARD_TAG).fetchSemanticsNodes().let {
                assertEquals(0, it.size, "the directive Empty state renders no post card")
            }
        }
    }

    // mobile-following-timeline § "The empty-state CTA switches the Home pager to the Global tab" — the
    // "Lihat Global" control invokes the hoisted onSeeGlobal callback.
    @Test
    fun emptyState_seeGlobalCta_invokesOnSeeGlobal() {
        installKoin(FollowingTimelineOutcome.Loaded(emptyList(), null, null))
        var seeGlobalCount = 0
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { FollowingTimelineScreen(onSeeGlobal = { seeGlobalCount++ }) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(SEE_GLOBAL).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(SEE_GLOBAL).performClick()
            waitForIdle()
            assertEquals(1, seeGlobalCount, "the Lihat Global CTA fires the hoisted onSeeGlobal exactly once")
        }
    }

    @Test
    fun refreshOfLoadedContent_keepsTheListMounted_notTheSkeleton() {
        installKoin(
            FollowingTimelineOutcome.Loaded(listOf(fakeFollowingPost(content = "STAYS_FOLLOWING")), null, null),
            suspendFromCall = 2,
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { FollowingTimelineScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("STAYS_FOLLOWING").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(FOLLOWING_TIMELINE_LIST_TAG).performTouchInput { swipeDown() }
            waitUntil(timeoutMillis = 5_000) { fake.loadInvocationCount == 2 }
            onNodeWithText("STAYS_FOLLOWING").assertExists()
        }
    }

    // mobile-design-system § "Pull-to-refresh is available from a non-Content state" — Following's directive
    // Empty is rendered inside a scrollable, so a pull-down re-invokes the fetch.
    @Test
    fun pullToRefresh_worksFromTheEmptyState() {
        installKoin(FollowingTimelineOutcome.Loaded(emptyList(), null, null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { FollowingTimelineScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(FOLLOWING_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, fake.loadInvocationCount)
            onNodeWithTag(FOLLOWING_TIMELINE_LIST_TAG).performTouchInput { swipeDown() }
            waitUntil(timeoutMillis = 5_000) { fake.loadInvocationCount == 2 }
            assertEquals(2, fake.loadInvocationCount, "pull-to-refresh from the directive empty re-invokes the fetch")
        }
    }

    @Test
    fun hardLimit_showsLimitCopy() {
        installKoin(FollowingTimelineOutcome.Loaded(emptyList(), null, UpsellDto(hard = true)))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { FollowingTimelineScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(LIMIT_HARD).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(LIMIT_HARD).assertExists()
            // The hard cap is distinct from the directive empty — the placeholder copy must NOT show.
            onNodeWithText(FOLLOWING_PLACEHOLDER).assertDoesNotExist()
        }
    }

    @Test
    fun softLimit_showsPostsAndBanner() {
        installKoin(FollowingTimelineOutcome.Loaded(listOf(fakeFollowingPost(content = "SOFT_FOLLOWING")), null, UpsellDto(soft = true)))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { FollowingTimelineScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("SOFT_FOLLOWING").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("SOFT_FOLLOWING").assertExists()
            onNodeWithText(LIMIT_SOFT).assertExists()
        }
    }

    // #516: the hard read cap offers the Premium path, naming TIMELINE_CAP (the host pushes the paywall).
    @Test
    fun hardLimit_premiumCta_invokesOnActivatePremiumWithTimelineCap() {
        installKoin(FollowingTimelineOutcome.Loaded(emptyList(), null, UpsellDto(hard = true)))
        val activated = mutableListOf<PaywallEntry>()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { FollowingTimelineScreen(onActivatePremium = { activated += it }) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(HARD_LIMIT_PREMIUM_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(LIMIT_HARD).assertExists()
            onNodeWithTag(HARD_LIMIT_PREMIUM_TAG).performClick()
            waitForIdle()
            assertEquals(listOf(PaywallEntry.TIMELINE_CAP), activated)
        }
    }

    // #516: the soft banner offers the same Premium path above the still-rendered posts.
    @Test
    fun softLimit_bannerCta_invokesOnActivatePremiumWithTimelineCap() {
        installKoin(FollowingTimelineOutcome.Loaded(listOf(fakeFollowingPost(content = "SOFT_CTA")), null, UpsellDto(soft = true)))
        val activated = mutableListOf<PaywallEntry>()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { FollowingTimelineScreen(onActivatePremium = { activated += it }) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(SOFT_LIMIT_PREMIUM_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("SOFT_CTA").assertExists()
            onNodeWithText(LIMIT_SOFT).assertExists()
            onNodeWithTag(SOFT_LIMIT_PREMIUM_TAG).performClick()
            waitForIdle()
            assertEquals(listOf(PaywallEntry.TIMELINE_CAP), activated)
        }
    }

    // #517: after a confirmed purchase the hard state reads the activating notice; its button re-fetches
    // page 1 ("Coba lagi") instead of opening the paywall.
    @Test
    fun confirmedPurchase_hardLimit_showsActivatingNotice_andRetryReloads() {
        installKoin(FollowingTimelineOutcome.Loaded(emptyList(), null, UpsellDto(hard = true)), confirmedPurchase = true)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { FollowingTimelineScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(ACTIVATING).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(LIMIT_HARD).assertDoesNotExist()
            onNodeWithTag(HARD_LIMIT_PREMIUM_TAG).assertDoesNotExist()
            onNodeWithTag(HARD_LIMIT_RETRY_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { fake.loadInvocationCount == 2 }
            assertEquals(2, fake.loadInvocationCount, "the activating retry re-fetches page 1")
        }
    }

    // #517: the soft cap blocks no reading, so after a confirmed purchase the banner simply goes — no pitch,
    // no notice — and the posts stay.
    @Test
    fun confirmedPurchase_softLimit_rendersNoBanner() {
        installKoin(
            FollowingTimelineOutcome.Loaded(listOf(fakeFollowingPost(content = "SOFT_ACTIVATING")), null, UpsellDto(soft = true)),
            confirmedPurchase = true,
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { FollowingTimelineScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("SOFT_ACTIVATING").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(LIMIT_SOFT).assertDoesNotExist()
            onNodeWithText(ACTIVATING).assertDoesNotExist()
            onNodeWithTag(SOFT_LIMIT_PREMIUM_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun errorState_showsNetworkCopyAndRetry_andRetryReInvokes() {
        installKoin(FollowingTimelineOutcome.NetworkError)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { FollowingTimelineScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(ERROR_NETWORK).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(ERROR_NETWORK).assertExists()
            onNodeWithText(RETRY).assertExists()
            assertEquals(1, fake.loadInvocationCount)
            onNodeWithText(RETRY).performClick()
            waitUntil(timeoutMillis = 5_000) { fake.loadInvocationCount == 2 }
            assertEquals(2, fake.loadInvocationCount, "retry re-invokes the fetch")
        }
    }

    @Test
    fun sessionExpired_rendersRedirectNotice_noRetry_notNetworkCopy() {
        installKoin(FollowingTimelineOutcome.SessionExpired)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { FollowingTimelineScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(SESSION_REDIRECT).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(SESSION_REDIRECT).assertExists()
            onNodeWithText(ERROR_NETWORK).assertDoesNotExist()
            onNodeWithText(RETRY).assertDoesNotExist()
        }
    }

    @Test
    fun emptyCityName_rendersNoCityLabelNorLiteralQuotes() {
        installKoin(FollowingTimelineOutcome.Loaded(listOf(fakeFollowingPost(content = "EMPTY_CITY_FOLLOWING", cityName = "")), null, null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { FollowingTimelineScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("EMPTY_CITY_FOLLOWING").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("EMPTY_CITY_FOLLOWING").assertExists()
            onNodeWithText("\"\"").assertDoesNotExist()
        }
    }

    // author_user_id (a UUID) AND any distance string are NEVER rendered — while the
    // author DISPLAY identity IS rendered by the shared card.
    @Test
    fun noAuthorIdNorDistance_inRenderedTree_whileDisplayIdentityIs() {
        installKoin(
            FollowingTimelineOutcome.Loaded(
                listOf(
                    fakeFollowingPost(
                        content = "PII_FOLLOWING",
                        authorUserId = "11111111-1111-1111-1111-111111111111",
                        authorUsername = "fajar.r",
                        authorDisplayName = "Fajar Ramadhan",
                    ),
                ),
                null,
                null,
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { FollowingTimelineScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("PII_FOLLOWING").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("PII_FOLLOWING").assertExists()
            onNodeWithText("Fajar Ramadhan").assertExists()
            onNodeWithText("@fajar.r").assertExists()
            onNodeWithText("11111111-1111-1111-1111-111111111111", substring = true).assertDoesNotExist()
            // No distance is rendered (no "km" suffix); Following has no DistanceRenderer call.
            onNodeWithText("km", substring = true).assertDoesNotExist()
        }
    }

    @Test
    fun pullToRefresh_reInvokesFetch() {
        installKoin(FollowingTimelineOutcome.Loaded(listOf(fakeFollowingPost(content = "REFRESH_FOLLOWING")), null, null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { FollowingTimelineScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("REFRESH_FOLLOWING").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, fake.loadInvocationCount)
            onNodeWithTag(FOLLOWING_TIMELINE_LIST_TAG).performTouchInput { swipeDown() }
            waitUntil(timeoutMillis = 5_000) { fake.loadInvocationCount == 2 }
            assertEquals(2, fake.loadInvocationCount, "pull-to-refresh re-invokes the fetch")
        }
    }

    // mobile-following-timeline § "Following post card opens post detail via a hoisted onOpenPost lambda" —
    // tapping a card invokes the hoisted onOpenPost with the card's PII-free fields (no distance).
    @Test
    fun postCard_tap_invokesOnOpenPostWithDisplayFields() {
        installKoin(
            FollowingTimelineOutcome.Loaded(
                listOf(fakeFollowingPost(id = "f9", content = "TAP_FOLLOWING", cityName = "Medan")),
                null,
                null,
            ),
        )
        var tapped: FollowingTimelinePost? = null
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { FollowingTimelineScreen(onOpenPost = { tapped = it }) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(FOLLOWING_POST_CARD_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(FOLLOWING_POST_CARD_TAG).performClick()
            waitForIdle()
            assertEquals("f9", tapped?.id)
            assertEquals("TAP_FOLLOWING", tapped?.content)
            assertEquals("Medan", tapped?.cityName)
            assertEquals("fajar.r", tapped?.authorUsername)
            assertEquals("Fajar Ramadhan", tapped?.authorDisplayName)
            // No author UUID in the payload.
            assertEquals(false, tapped.toString().contains("11111111-1111"), "no author UUID in the onOpenPost payload")
        }
    }

    // ---- mobile-inline-post-actions: the Following surface shares the SAME inline-like lifecycle ----

    @Test
    fun likeTap_flipsTheCardTreatment_throughTheSharedSeam() {
        installKoin(FollowingTimelineOutcome.Loaded(listOf(fakeFollowingPost(likedByViewer = false)), null, null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { FollowingTimelineScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_CARD_LIKE_ACTION_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_CARD_LIKE_OUTLINED_TAG, useUnmergedTree = true).assertExists()
            onNodeWithContentDescription("Suka, 12 suka").assertExists()
            onNodeWithTag(POST_CARD_LIKE_ACTION_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(POST_CARD_LIKE_FILLED_TAG, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithContentDescription("Suka, 13 suka").assertExists()
            assertEquals(listOf("p1" to false), likeFake.invocations, "the like direction is the card's current state")
        }
    }

    @Test
    fun rateLimitedLike_showsTheCapDialog_onTheFollowingSurface_tutupClears() {
        installKoin(
            FollowingTimelineOutcome.Loaded(listOf(fakeFollowingPost(likedByViewer = false)), null, null),
            likeOutcome = LikeOutcome.RateLimited(retryAfterSeconds = 1_140),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { FollowingTimelineScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_CARD_LIKE_ACTION_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_CARD_LIKE_ACTION_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(DAILY_CAP_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(
                "Kamu sudah menggunakan 10 like hari ini. " +
                    "Upgrade ke Premium untuk like tanpa batas, atau tunggu reset dalam 19 mnt.",
            ).assertExists()
            onNodeWithTag(POST_CARD_LIKE_OUTLINED_TAG, useUnmergedTree = true).assertExists()
            onNodeWithContentDescription("Suka, 12 suka").assertExists()
            onNodeWithTag(DAILY_CAP_DIALOG_CLOSE_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(DAILY_CAP_DIALOG_TAG).fetchSemanticsNodes().isEmpty() }
        }
    }

    // cap-upsell-parity: the Following like-cap CTA names LIKE_CAP (the host pushes PaywallRoute(entry)).
    @Test
    fun capDialogPremiumCta_invokesOnActivatePremiumWithLikeCap() {
        installKoin(
            FollowingTimelineOutcome.Loaded(listOf(fakeFollowingPost(likedByViewer = false)), null, null),
            likeOutcome = LikeOutcome.RateLimited(retryAfterSeconds = 1_140),
        )
        val activated = mutableListOf<PaywallEntry>()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { FollowingTimelineScreen(onActivatePremium = { activated += it }) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_CARD_LIKE_ACTION_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_CARD_LIKE_ACTION_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(DAILY_CAP_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(DAILY_CAP_DIALOG_PREMIUM_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(DAILY_CAP_DIALOG_TAG).fetchSemanticsNodes().isEmpty() }
            assertEquals(listOf(PaywallEntry.LIKE_CAP), activated)
        }
    }

    @Test
    fun replyAffordance_invokesOnOpenPostReply_notOnOpenPost() {
        installKoin(FollowingTimelineOutcome.Loaded(listOf(fakeFollowingPost(id = "f7")), null, null))
        var opened = 0
        var replied: FollowingTimelinePost? = null
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        FollowingTimelineScreen(
                            onOpenPost = { opened++ },
                            onOpenPostReply = { replied = it },
                        )
                    }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_CARD_REPLY_ACTION_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_CARD_REPLY_ACTION_TAG).performClick()
            waitForIdle()
            assertEquals("f7", replied?.id, "the reply shortcut carries the tapped post")
            assertEquals(0, opened, "the reply shortcut does NOT fire the whole-card onOpenPost")
        }
    }

    // ---- mobile-following-timeline-infinite-scroll: cursor load-more (screen integration) ----

    // A short page-1 list keeps the footer within the load-more threshold, so the scroll-end detector
    // fires load-more without an explicit gesture; the appended page-2 content appears AND the follow-up
    // reused the page-1 cursor (Following is cursor-only — no anchor).
    @Test
    fun loadMore_appendsTheNextPage_reusingTheCursor() {
        installKoin(
            outcome = FollowingTimelineOutcome.Loaded(listOf(fakeFollowingPost(id = "f1", content = "PAGE1_POST")), "c1", null),
            loadMorePages =
                listOf(FollowingTimelineOutcome.Loaded(listOf(fakeFollowingPost(id = "f2", content = "PAGE2_POST")), null, null)),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { FollowingTimelineScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("PAGE2_POST").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("PAGE1_POST").assertExists()
            onNodeWithText("PAGE2_POST").assertExists()
            assertEquals(listOf("c1"), fake.loadMoreCalls, "load-more fetched the retained cursor c1")
        }
    }

    // A failed load-more shows the non-destructive retry footer (page-1 retained); tapping retry recovers.
    @Test
    fun loadMoreError_showsRetryFooter_andRetryRecovers() {
        installKoin(
            outcome = FollowingTimelineOutcome.Loaded(listOf(fakeFollowingPost(id = "f1", content = "PAGE1_POST")), "c1", null),
            loadMorePages =
                listOf(
                    FollowingTimelineOutcome.NetworkError,
                    FollowingTimelineOutcome.Loaded(listOf(fakeFollowingPost(id = "f2", content = "PAGE2_POST")), null, null),
                ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { FollowingTimelineScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(LOAD_MORE_RETRY_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("PAGE1_POST").assertExists() // the loaded list is retained on load-more failure
            onNodeWithTag(LOAD_MORE_RETRY_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("PAGE2_POST").fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithTag(LOAD_MORE_RETRY_TAG).assertCountEquals(0) // footer clears on success
        }
    }

    // The load-more footer never co-occurs with the initial-load skeleton (it lives inside the Content
    // post list, which the skeleton state does not render) — mobile-design-system load-more pattern.
    @Test
    fun loadMoreFooter_absentDuringInitialLoadSkeleton() {
        installKoin(suspendForever = true)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { FollowingTimelineScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(LOADING).fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithTag(LOAD_MORE_FOOTER_TAG).assertCountEquals(0)
            onAllNodesWithTag(LOAD_MORE_RETRY_TAG).assertCountEquals(0)
        }
    }

    @Test
    fun feedRejectedAfterASuccessfulRefresh_reRoutesToSignIn_notStrandedOnTheRedirectPlaceholder() {
        // #595 screen-level regression: the REAL repository on the production-configured shared client. The feed
        // 401s, the refresh succeeds, the retry with the fresh token 401s again. Before the fix the client handed
        // that terminal 401 back without invalidating, so the screen sat on its passive redirect placeholder
        // forever. Now the shared guard invalidates and the app-root SessionExpiryEffect re-routes.
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        val store = InMemoryTokenStore(TokenPair("at-stale", "rt-1", Long.MAX_VALUE))
        val invalidator = SessionInvalidator(store)
        val returnDestination = PendingReturnDestination()
        val sharedClient =
            HttpClientFactory.create(
                installTimeouts = false,
                apiBaseUrl = "http://test.local",
                tokenStore = store,
                sessionInvalidator = invalidator,
                engine =
                    MockEngine { request ->
                        if (request.url.encodedPath == "/api/v1/auth/refresh") {
                            respond(
                                """{"access_token":"at-new","refresh_token":"rt-new","expires_in":900}""",
                                HttpStatusCode.OK,
                                headersOf("Content-Type", "application/json"),
                            )
                        } else {
                            respondSessionRefused()
                        }
                    },
                installLogging = false,
                nowMillis = { 0L },
            )
        val repository = FollowingTimelineRepository(FollowingTimelineApiClient(sharedClient), SessionIdProvider())
        startKoin {
            modules(
                module {
                    single<FollowingTimelineFlow> { repository }
                    single<LikeFlow> { FakeLikeFlow(LikeOutcome.Liked) }
                    single { PostChanges() }
                    single<ReportSubmitter> { FakeReportSubmitter() }
                    single<BlockSubmitter> { FakeBlockSubmitter() }
                    single<SelfUserIdProvider> { FakeSelfUserId("self") }
                    single { invalidator }
                    single { returnDestination }
                },
            )
        }
        runComposeUiTest {
            lateinit var backStack: NavBackStack<NavKey>
            setContent {
                KoinContext {
                    backStack = rememberNavBackStack(navSavedStateConfiguration, HomeRoute)
                    SessionExpiryEffect(backStack)
                    NearYouTheme { FollowingTimelineScreen() }
                }
            }
            // Real coroutines + MockEngine resume on viewModelScope (Robolectric's paused main looper), which
            // waitUntil never runs on its own: idle the looper on every poll (#607). 30 s is a ceiling only.
            waitUntil(timeoutMillis = 30_000) {
                shadowOf(Looper.getMainLooper()).idle()
                backStack.lastOrNull() == SignInRoute
            }
            assertEquals(listOf<NavKey>(SignInRoute), backStack.toList())
            assertNull(store.read(), "the fresh-but-rejected session is cleared")
            assertEquals(HomeRoute, returnDestination.peek(), "re-auth returns to the feed")
            assertTrue(returnDestination.wasInvoluntary(), "the sign-in shows the session-expired notice")
        }
    }

    // timeline-card-edited-badge: the edited post's card shows the "Diedit" label; the unedited post's card does not.
    @Test
    fun editedPost_showsTheDieditLabel_uneditedPostDoesNot() {
        installKoin(
            FollowingTimelineOutcome.Loaded(
                listOf(
                    fakeFollowingPost(id = "edited", content = "EDITED_FOLLOWING", editedAt = "2026-05-31T11:00:00Z"),
                    fakeFollowingPost(id = "plain", content = "PLAIN_FOLLOWING"),
                ),
                null,
                null,
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { FollowingTimelineScreen() } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("PLAIN_FOLLOWING").fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithTag(POST_CARD_EDITED_LABEL_TAG, useUnmergedTree = true).assertCountEquals(1)

            fun cardWithLabel(content: String) =
                onNode(
                    hasTestTag(FOLLOWING_POST_CARD_TAG) and hasAnyDescendant(hasText(content)) and
                        hasAnyDescendant(hasTestTag(POST_CARD_EDITED_LABEL_TAG)),
                    useUnmergedTree = true,
                )
            cardWithLabel("EDITED_FOLLOWING").assertExists()
            cardWithLabel("PLAIN_FOLLOWING").assertDoesNotExist()
        }
    }

    // content-author-premium-badge: only the Premium author's card has the badge, and its tap carries the flag on.
    @Test
    fun premiumAuthorsCard_hasTheBadge_andTheTapCarriesTheFlag() {
        installKoin(
            FollowingTimelineOutcome.Loaded(
                listOf(
                    fakeFollowingPost(id = "premium", content = "PREMIUM_FOLLOWING", authorIsPremium = true),
                    fakeFollowingPost(id = "free", content = "FREE_FOLLOWING"),
                ),
                null,
                null,
            ),
        )
        val tapped = mutableListOf<FollowingTimelinePost>()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { FollowingTimelineScreen(onOpenPost = { tapped += it }) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("FREE_FOLLOWING").fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithContentDescription("Akun Premium", useUnmergedTree = true).assertCountEquals(1)
            onNode(
                hasTestTag(FOLLOWING_POST_CARD_TAG) and hasAnyDescendant(hasText("PREMIUM_FOLLOWING")) and
                    hasAnyDescendant(hasContentDescription("Akun Premium")),
                useUnmergedTree = true,
            ).assertExists()
            onNodeWithText("PREMIUM_FOLLOWING").performClick()
            onNodeWithText("FREE_FOLLOWING").performClick()
            waitForIdle()
            assertEquals(listOf(true, false), tapped.map { it.authorIsPremium })
        }
    }
}
