package id.nearyou.app.screens.search

import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.billing.PremiumEntitlementSession
import id.nearyou.app.billing.confirmedPremiumSession
import id.nearyou.app.data.block.BlockSubmitter
import id.nearyou.app.data.block.FakeBlockSubmitter
import id.nearyou.app.data.like.FakeLikeFlow
import id.nearyou.app.data.like.LikeFlow
import id.nearyou.app.data.post.FakePostDeleteBackend
import id.nearyou.app.data.post.PostChanges
import id.nearyou.app.data.post.PostDeleteRepository
import id.nearyou.app.data.profile.FakeProfilePostsFlow
import id.nearyou.app.data.profile.ProfilePostsFlow
import id.nearyou.app.data.profile.SelfProfileCache
import id.nearyou.app.data.report.FakeReportSubmitter
import id.nearyou.app.data.report.ReportSubmitter
import id.nearyou.app.infra.revenuecat.OfferingsResult
import id.nearyou.app.infra.revenuecat.PurchaseController
import id.nearyou.app.post.FakePostDetailFlow
import id.nearyou.app.post.FakePostEditFlow
import id.nearyou.app.post.PostDetailFlow
import id.nearyou.app.post.PostEditFlow
import id.nearyou.app.post.PostTargetResolution
import id.nearyou.app.profile.FakeProfileFlow
import id.nearyou.app.profile.ProfileFlow
import id.nearyou.app.screens.home.PostDetailTarget
import id.nearyou.app.screens.home.toPostDetailTarget
import id.nearyou.app.screens.paywall.FakePurchaseController
import id.nearyou.app.screens.routing.HomeRoute
import id.nearyou.app.screens.routing.PaywallEntry
import id.nearyou.app.screens.routing.PaywallRoute
import id.nearyou.app.screens.routing.PostDetailRoute
import id.nearyou.app.screens.routing.ProfileRoute
import id.nearyou.app.screens.routing.TestNavHost
import id.nearyou.app.screens.shell.SHELL_NAV_SEARCH_TAG
import id.nearyou.app.screens.shell.ShellTestFakes
import id.nearyou.app.screens.username.FakeSelfUserIdProvider
import id.nearyou.app.screens.username.selfProfile
import id.nearyou.app.search.FakeSearchFlow
import id.nearyou.app.search.SearchFlow
import id.nearyou.app.search.SearchOutcome
import id.nearyou.app.search.UsernameSuggestOutcome
import id.nearyou.app.search.fakeSearchHit
import id.nearyou.app.search.fakeSuggestion
import id.nearyou.app.theme.NearYouTheme
import id.nearyou.app.ui.components.SEARCH_CLEAR_TAG
import id.nearyou.app.ui.components.SEARCH_FIELD_TAG
import id.nearyou.app.ui.components.voiceOverParts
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
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Canonical Bahasa Indonesia copy (byte-identical to shared/resources strings.xml).
private const val IDLE_PROMPT = "Cari postingan atau pengguna."
private const val LOADING = "Sedang memuat postingan…" // timeline_loading
private const val EMPTY_RESULTS = "Tidak ada postingan untuk 'jakarta'. Coba kata kunci lain."
private const val ERROR_NETWORK = "Tidak bisa terhubung. Periksa koneksi internet kamu."
private const val RETRY = "Coba lagi"
private const val GATE_BODY =
    "Pencarian hanya untuk pengguna Premium. Aktifkan Premium untuk mencari postingan dan pengguna di seluruh Indonesia."
private const val GATE_CTA = "Aktifkan Premium"
private const val ACTIVATING = "Pembelianmu berhasil dan Premium sedang diaktifkan. Coba lagi sebentar lagi ya." // premium_activating_body
private const val RATE_LIMITED_29 = "Kamu sudah mencapai batas pencarian. Reset dalam 29 menit."
private const val RATE_LIMITED_1 = "Kamu sudah mencapai batas pencarian. Reset dalam 1 menit."
private const val RATE_LIMIT_RESET = "Batas pencarian sudah direset. Coba cari lagi."
private const val DISABLED = "Pencarian sedang tidak tersedia. Coba lagi nanti."
private const val SESSION_REDIRECT = "Mengalihkan ke halaman masuk…"
private const val LOAD_MORE = "Lihat lebih banyak"
private const val SUGGESTIONS_HEADER = "Pengguna" // search_suggestions_header
private const val EMPTY_RESULTS_ADI = "Tidak ada postingan untuk 'adi'. Coba kata kunci lain."

/**
 * Render + behavior coverage of `SearchScreen` via the Robolectric-backed CMP UI runner. Drives each
 * visual state through a `FakeSearchFlow` (the outcome→state projection itself is covered purely by
 * `SearchUiStateTest`): the Idle prompt, Loading, Results + the result-tap `onOpenPost` payload, the
 * query-formatted EmptyResults, Error + retry, the PremiumGate panel (CTA performs no navigation), the
 * RateLimited countdown copy, Disabled (NOT the connectivity copy), the SessionRedirect (no retry/error),
 * the "Lihat lebih banyak" append, and clear → Idle.
 *
 * The fetch is driven by the keyboard **submit** action ([submitQuery]) rather than the 500 ms debounce:
 * the debounce's `delay` runs on `viewModelScope` (the Main dispatcher), which the compose `waitForIdle`
 * does not advance — submit fires `runSearch` with no delay, mirroring how the timeline VMs' init load
 * completes eagerly under `Dispatchers.Main.immediate`. The RateLimited test pins the compose clock so the
 * `RateLimitedState` per-minute tick loop never advances.
 *
 * `@Suppress("DEPRECATION")` + `KoinContext`: see `GlobalTimelineScreenTest` for the multi-test startKoin cycle.
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@OptIn(ExperimentalTestApi::class)
class SearchScreenTest {
    private lateinit var fake: FakeSearchFlow

    private fun installKoin(
        firstOutcome: SearchOutcome = SearchOutcome.Results(emptyList(), null),
        loadMoreOutcome: SearchOutcome? = null,
        suspendForever: Boolean = false,
        // #517: bind a session whose purchase is confirmed (the webhook-lag window).
        confirmedPurchase: Boolean = false,
        // #253: the on-entry self read — Premium by default (the pre-#253 behavior the state tests assume).
        selfPremium: Boolean = true,
    ) {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        fake = FakeSearchFlow(firstOutcome = firstOutcome, loadMoreOutcome = loadMoreOutcome, suspendForever = suspendForever)
        startKoin {
            modules(
                // The shell around the section, for the tests under the host.
                ShellTestFakes().module,
                module {
                    single<SearchFlow> { fake }
                    single<ProfileFlow> { FakeProfileFlow(selfProfile(isPremium = selfPremium)) }
                    single<SelfUserIdProvider> { FakeSelfUserIdProvider("self-id") }
                    // A result tap under the host pushes PostDetailRoute, whose screen injects these seams.
                    single<PostDetailFlow> { FakePostDetailFlow() }
                    single<PostEditFlow> { FakePostEditFlow() }
                    // post-detail-follow-and-self-avatar: PostDetailScreen reads the composer's self identity from this cache.
                    single { SelfProfileCache() }
                    single<ReportSubmitter> { FakeReportSubmitter() }
                    single<BlockSubmitter> { FakeBlockSubmitter() }
                    single<PostDeleteRepository> { FakePostDeleteBackend().repository }
                    single { PostChanges() }
                    // The host-push test navigates onward to PaywallRoute, whose screen injects a
                    // PurchaseController (Unavailable → the fail-soft Unconfigured state; the test asserts the
                    // route push, not paywall content). Unused by the screen-level tests, which never push it.
                    single<PurchaseController> { FakePurchaseController(OfferingsResult.Unavailable) }
                    // A suggestion tap under the host pushes ProfileRoute, whose loaded screen injects these list seams.
                    single<ProfilePostsFlow> { FakeProfilePostsFlow() }
                    single<LikeFlow> { FakeLikeFlow() }
                    if (confirmedPurchase) single<PremiumEntitlementSession> { confirmedPremiumSession() }
                },
            )
        }
    }

    /** Type a query then trigger the ime Search action (onSubmit → no-delay fetch), then settle. */
    private fun ComposeUiTest.submitQuery(query: String = "jakarta") {
        onNodeWithTag(SEARCH_FIELD_TAG).performTextInput(query)
        onNodeWithTag(SEARCH_FIELD_TAG).performImeAction()
        waitForIdle()
    }

    /** The Cari section of the real shell. */
    private fun ComposeUiTest.openCariUnderHost(onBackStack: (NavBackStack<NavKey>) -> Unit) {
        setContent { KoinContext { TestNavHost(HomeRoute, onBackStack = onBackStack) } }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(SHELL_NAV_SEARCH_TAG).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag(SHELL_NAV_SEARCH_TAG).performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(SEARCH_FIELD_TAG).fetchSemanticsNodes().isNotEmpty() }
    }

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    @Test
    fun idle_showsThePrompt_noFetch() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SearchScreen() } } }
            onNodeWithText(IDLE_PROMPT).assertExists()
            // #253: a Premium self read opens to the prompt, never the on-entry upsell.
            onNodeWithText(GATE_BODY).assertDoesNotExist()
            assertEquals(0, fake.invocationCount, "an empty query issues no fetch")
        }
    }

    // #253: a known-Free viewer sees the upsell the moment Cari opens — before typing, with no search issued.
    @Test
    fun onEntry_freeRead_showsTheUpsellBeforeTyping_noFetch() {
        installKoin(selfPremium = false)
        runComposeUiTest {
            var activated = 0
            setContent { KoinContext { NearYouTheme { SearchScreen(onActivatePremium = { activated++ }) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(GATE_BODY).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(GATE_CTA).assertExists()
            onNodeWithText(IDLE_PROMPT).assertDoesNotExist()
            assertEquals(0, fake.invocationCount, "the on-entry gate issues no search")
            onNodeWithTag(SEARCH_PREMIUM_CTA_TAG).performClick()
            waitForIdle()
            assertEquals(1, activated, "the on-entry CTA opens the paywall like the 403 gate")
        }
    }

    @Test
    fun loading_showsPostRows_withoutASpinner() {
        installKoin(suspendForever = true)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SearchScreen() } } }
            submitQuery()
            // One node says that posts load and carries the progress; a spinner would be a second node with it.
            onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).assertTextEquals(LOADING)
        }
    }

    @Test
    fun results_showHitsAndCard() {
        installKoin(SearchOutcome.Results(listOf(fakeSearchHit(content = "HALO_CARI")), null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SearchScreen() } } }
            submitQuery()
            onNodeWithText("HALO_CARI").assertExists()
            assertEquals(true, onAllNodesWithTag(SEARCH_RESULT_CARD_TAG).fetchSemanticsNodes().isNotEmpty())
        }
    }

    @Test
    fun emptyResults_showsTheQueryFormattedCopy() {
        installKoin(SearchOutcome.Results(emptyList(), null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SearchScreen() } } }
            submitQuery()
            onNodeWithText(EMPTY_RESULTS).assertExists()
        }
    }

    @Test
    fun emptyResults_keepAQueryWithAnAbbreviationInTheTitle() {
        installKoin(SearchOutcome.Results(emptyList(), null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SearchScreen() } } }
            submitQuery("Jl. Sudirman")
            onNodeWithText("Tidak ada postingan untuk 'Jl.\u00A0Sudirman'", useUnmergedTree = true).assertExists()
        }
    }

    @Test
    fun error_showsConnectivityCopyAndRetry() {
        installKoin(SearchOutcome.NetworkError)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SearchScreen() } } }
            submitQuery()
            onNodeWithText(ERROR_NETWORK).assertExists()
            onNodeWithText(RETRY).assertExists()
        }
    }

    @Test
    fun premiumGate_showsPanelAndCta_ctaInvokesOnActivatePremium() {
        installKoin(SearchOutcome.PremiumGate)
        runComposeUiTest {
            var activated = 0
            var opened = 0
            setContent {
                KoinContext {
                    NearYouTheme {
                        SearchScreen(onOpenPost = { opened++ }, onActivatePremium = { activated++ })
                    }
                }
            }
            submitQuery()
            onNodeWithText(GATE_BODY).assertExists()
            onNodeWithText(GATE_CTA).assertExists()
            onNodeWithTag(SEARCH_PREMIUM_CTA_TAG).performClick()
            waitForIdle()
            // mobile-paywall-screen (#254): the CTA invokes the hoisted onActivatePremium (the host pushes
            // PaywallRoute(SEARCH_GATE)); the screen itself stays navigation-free (no onOpenPost / route).
            assertEquals(1, activated, "the Premium-gate CTA invokes the hoisted onActivatePremium exactly once")
            assertEquals(0, opened, "the gate CTA is not a result tap")
            onNodeWithText(GATE_BODY).assertExists()
        }
    }

    // mobile-design-system § "List states share one centered look".
    @Test
    @Config(qualifiers = "w360dp-h800dp-mdpi")
    fun premiumGate_isCenteredBelowTheField_withItsIcon() {
        installKoin(SearchOutcome.PremiumGate)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SearchScreen() } } }
            submitQuery()
            val space = onNodeWithTag(SEARCH_STATE_TAG).getUnclippedBoundsInRoot()
            val iconAndGap = 88.dp // a circle of 68 dp and 20 dp below it
            val above = onNodeWithText(GATE_BODY).getUnclippedBoundsInRoot().top - iconAndGap - space.top
            val below = space.bottom - onNodeWithTag(SEARCH_PREMIUM_CTA_TAG).getUnclippedBoundsInRoot().bottom
            assertTrue(above > 40.dp, "there is room to center in: $above")
            assertTrue(abs((above - below).value) <= 1f, "above $above, below $below")
        }
    }

    // #517: after a confirmed purchase a 403 can only be the server tier lagging the webhook — the gate
    // panel reads the activating notice, and its button re-runs the same query instead of opening the paywall.
    @Test
    fun confirmedPurchase_premiumGate_showsActivatingNotice_andRetryReRunsTheQuery() {
        installKoin(SearchOutcome.PremiumGate, confirmedPurchase = true)
        var activated = 0
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SearchScreen(onActivatePremium = { activated++ }) } } }
            submitQuery()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(ACTIVATING).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(GATE_BODY).assertDoesNotExist()
            onNodeWithTag(SEARCH_PREMIUM_CTA_TAG).assertDoesNotExist()
            onNodeWithText(GATE_CTA).assertDoesNotExist()
            val before = fake.invocationCount
            onNodeWithTag(SEARCH_GATE_RETRY_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { fake.invocationCount == before + 1 }
            assertEquals("jakarta", fake.calls.last().query, "the retry re-runs the gated query")
            assertEquals(0, activated, "the activating notice never opens the paywall")
        }
    }

    // mobile-paywall-screen (#254) — the host-push half of the MODIFIED search-gate scenario: under the
    // REAL appEntryProvider the Premium-gate CTA pushes
    // PaywallRoute(entry = SEARCH_GATE) onto the root stack (NOT LIKE_CAP — the entry-context distinguishes
    // the two gated surfaces). The screen-level callback firing is covered by the test above.
    @Test
    fun premiumGateCta_underHost_pushesPaywallRouteSearchGateOntoRootStack() {
        installKoin(SearchOutcome.PremiumGate)
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            openCariUnderHost { backStack = it }
            submitQuery()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(SEARCH_PREMIUM_CTA_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SEARCH_PREMIUM_CTA_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.last() is PaywallRoute }
            val top = backStack.last()
            assertTrue(top is PaywallRoute, "the search Premium-gate CTA pushes PaywallRoute (was: ${backStack.toList()})")
            assertEquals(PaywallEntry.SEARCH_GATE, top.entry, "the search-gate entry-context is SEARCH_GATE")
        }
    }

    @Test
    fun rateLimited_showsTheCountdownCopy() {
        installKoin(SearchOutcome.RateLimited(retryAfterSeconds = 1740))
        runComposeUiTest {
            // Pin the clock so the RateLimitedState per-minute tick loop never advances (a retry would
            // re-trigger RateLimited indefinitely). The fetch itself runs on viewModelScope (Main), not
            // the compose clock, so submit still completes.
            mainClock.autoAdvance = false
            setContent { KoinContext { NearYouTheme { SearchScreen() } } }
            onNodeWithTag(SEARCH_FIELD_TAG).performTextInput("jakarta")
            onNodeWithTag(SEARCH_FIELD_TAG).performImeAction()
            // autoAdvance is off, so manually pump one frame to apply the RateLimited recomposition
            // (the per-minute tick's delay(60_000) stays pending — never advanced — so no retry loop).
            mainClock.advanceTimeByFrame()
            onNodeWithText(RATE_LIMITED_29).assertExists()
        }
    }

    @Test
    fun rateLimited_atZero_showsRetryControl_thatReIssuesTheQuery() {
        installKoin(SearchOutcome.RateLimited(retryAfterSeconds = 60)) // capCountdownMinutes(60) = 1 minute
        runComposeUiTest {
            mainClock.autoAdvance = false
            setContent { KoinContext { NearYouTheme { SearchScreen() } } }
            onNodeWithTag(SEARCH_FIELD_TAG).performTextInput("jakarta")
            onNodeWithTag(SEARCH_FIELD_TAG).performImeAction()
            mainClock.advanceTimeByFrame()
            onNodeWithText(RATE_LIMITED_1).assertExists()
            val before = fake.invocationCount
            // Advance the one floored minute → the countdown reaches zero → the retry control appears.
            mainClock.advanceTimeBy(60_000)
            mainClock.advanceTimeByFrame()
            onNodeWithText(RATE_LIMIT_RESET).assertExists()
            onNodeWithText(RETRY).assertExists()
            // Tapping it re-issues the query (a deliberate user action, not an auto-fetch).
            onNodeWithText(RETRY).performClick()
            mainClock.advanceTimeByFrame()
            assertEquals(before + 1, fake.invocationCount, "the retry control re-issues the query")
        }
    }

    @Test
    fun resultCard_rendersNoAuthorIdOrRank_andNoEngagementRow() {
        // fakeSearchHit seeds the PII fields (authorId UUID + rank) that must NOT reach the rendered tree.
        installKoin(SearchOutcome.Results(listOf(fakeSearchHit(content = "HALO_CARI")), null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SearchScreen() } } }
            submitQuery()
            onNodeWithText("HALO_CARI").assertExists()
            // Display identity IS rendered…
            onNodeWithText("Dewi Lestari", substring = true).assertExists()
            // …but the author UUID and the FTS rank score are NEVER rendered (PII / internal-ranking).
            onNodeWithText("11111111-1111-1111-1111-111111111111", substring = true).assertDoesNotExist()
            onNodeWithText("0.83", substring = true).assertDoesNotExist()
            // The search card carries no like/reply action row and no city/distance (the wire has none).
            onNodeWithTag("postCardLikeAction").assertDoesNotExist()
            onNodeWithTag("postCardReplyAction").assertDoesNotExist()
        }
    }

    @Test
    fun disabled_showsKillSwitchCopy_notConnectivity() {
        installKoin(SearchOutcome.Disabled)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SearchScreen() } } }
            submitQuery()
            onNodeWithText(DISABLED).assertExists()
            onNodeWithText(ERROR_NETWORK).assertDoesNotExist()
        }
    }

    @Test
    fun sessionExpired_showsRedirect_noRetry_notConnectivity() {
        installKoin(SearchOutcome.SessionExpired)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SearchScreen() } } }
            submitQuery()
            onNodeWithText(SESSION_REDIRECT).assertExists()
            onNodeWithText(ERROR_NETWORK).assertDoesNotExist()
            onNodeWithText(RETRY).assertDoesNotExist()
        }
    }

    @Test
    fun loadMore_appendsTheNextPage() {
        installKoin(
            firstOutcome = SearchOutcome.Results(listOf(fakeSearchHit(postId = "p1", content = "PAGE_ONE")), nextOffset = 20),
            loadMoreOutcome = SearchOutcome.Results(listOf(fakeSearchHit(postId = "p2", content = "PAGE_TWO")), nextOffset = null),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SearchScreen() } } }
            submitQuery()
            onNodeWithText("PAGE_ONE").assertExists()
            onNodeWithTag(SEARCH_LOAD_MORE_TAG).assertExists()
            onNodeWithTag(SEARCH_LOAD_MORE_TAG).performClick()
            waitForIdle()
            onNodeWithText("PAGE_TWO").assertExists()
            onNodeWithText("PAGE_ONE").assertExists() // appended, not replaced
            onNodeWithText(LOAD_MORE).assertDoesNotExist() // nextOffset = null → load-more hidden
        }
    }

    // content-author-premium-badge
    @Test
    fun resultCards_showTheBadge_onlyForThePremiumAuthor() {
        installKoin(
            SearchOutcome.Results(
                listOf(
                    fakeSearchHit(postId = "p1", content = "PREMIUM_HIT", authorIsPremium = true),
                    fakeSearchHit(postId = "p2", content = "FREE_HIT"),
                ),
                null,
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SearchScreen() } } }
            submitQuery()
            onAllNodesWithTag(SEARCH_RESULT_CARD_TAG).assertCountEquals(2)
            onAllNodesWithContentDescription("Akun Premium", useUnmergedTree = true).assertCountEquals(1)
            onNode(
                hasTestTag(SEARCH_RESULT_CARD_TAG) and hasAnyDescendant(hasText("PREMIUM_HIT")) and
                    hasAnyDescendant(hasContentDescription("Akun Premium")),
                useUnmergedTree = true,
            ).assertExists()
            // The whole card is one tappable element: VoiceOver reads the name, the badge, the handle, the age and the text.
            val spoken = voiceOverParts("PREMIUM_HIT")
            assertEquals(listOf("Dewi Lestari", "Akun Premium", "@dewi.kuliner"), spoken.take(3))
            assertEquals("PREMIUM_HIT", spoken.last())
        }
    }

    // #255: an unavailable by-id read (the fake's default) opens the detail from the hit + documented defaults.
    @Test
    fun resultTap_unavailableRead_opensWithTheHitAndDocumentedDefaults() {
        installKoin(
            SearchOutcome.Results(
                listOf(
                    fakeSearchHit(
                        postId = "p1",
                        authorUsername = "dewi.kuliner",
                        authorDisplayName = "Dewi Lestari",
                        content = "HALO_CARI",
                        createdAt = "2026-05-31T10:00:00Z",
                        authorIsPremium = true,
                    ),
                ),
                null,
            ),
        )
        runComposeUiTest {
            var tapped: PostDetailTarget? = null
            setContent { KoinContext { NearYouTheme { SearchScreen(onOpenPost = { tapped = it }) } } }
            submitQuery()
            onNodeWithTag(SEARCH_RESULT_CARD_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { tapped != null }
            assertEquals(
                PostDetailTarget(
                    postId = "p1",
                    content = "HALO_CARI",
                    cityName = "",
                    distanceM = null,
                    createdAtIso = "2026-05-31T10:00:00Z",
                    likedByViewer = false,
                    replyCount = 0,
                    likeCount = null,
                    authorUsername = "dewi.kuliner",
                    authorDisplayName = "Dewi Lestari",
                    imageUrl = null,
                    authorIsPremium = true,
                ),
                tapped,
            )
        }
    }

    // #255: a resolved by-id read hydrates the target — delivered exactly once, even across recomposition.
    @Test
    fun resultTap_resolvedRead_opensTheHydratedTarget_exactlyOnce() {
        installKoin(SearchOutcome.Results(listOf(fakeSearchHit(postId = "p1", content = "HALO_CARI")), null))
        fake.resolutions["p1"] = hydrated("p1")
        runComposeUiTest {
            val opened = mutableListOf<PostDetailTarget>()
            var tick by mutableStateOf(0)
            setContent {
                KoinContext {
                    NearYouTheme {
                        // Reading `tick` here lets the test force a recomposition of the screen's caller.
                        if (tick >= 0) SearchScreen(onOpenPost = { opened += it })
                    }
                }
            }
            submitQuery()
            onNodeWithTag(SEARCH_RESULT_CARD_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { opened.isNotEmpty() }
            tick++
            waitForIdle()
            assertEquals(listOf(hydrated("p1").toPostDetailTarget()), opened, "one hydrated delivery, no re-fire")
            // The delivery was consumed (onNavConsumed cleared the target): a second tap is NOT swallowed by the
            // pending-target guard — it reads and delivers again.
            onNodeWithTag(SEARCH_RESULT_CARD_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { opened.size == 2 }
            assertEquals(listOf("p1", "p1"), fake.resolvedIds)
        }
    }

    // #255: leaving composition (e.g. covered by the pushed detail) cancels a read still in flight, so a late
    // resolution never navigates when the screen comes back.
    @Test
    fun resultTap_readStillInFlight_whenTheScreenLeaves_neverNavigatesOnReturn() {
        installKoin(SearchOutcome.Results(listOf(fakeSearchHit(postId = "p1", content = "HALO_CARI")), null))
        val gate = CompletableDeferred<Unit>()
        fake.resolutions["p1"] = hydrated("p1")
        fake.resolveGates["p1"] = gate
        runComposeUiTest {
            val opened = mutableListOf<PostDetailTarget>()
            var show by mutableStateOf(true)
            setContent {
                KoinContext {
                    NearYouTheme {
                        // The VM is scoped to the activity's store here, so it outlives the screen's composition.
                        if (show) SearchScreen(onOpenPost = { opened += it })
                    }
                }
            }
            submitQuery()
            onNodeWithTag(SEARCH_RESULT_CARD_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(SEARCH_RESULT_RESOLVING_TAG).fetchSemanticsNodes().isNotEmpty() }
            show = false
            waitForIdle()
            gate.complete(Unit) // the read lands while the screen is gone
            waitForIdle()
            show = true
            waitForIdle()
            assertTrue(opened.isEmpty(), "a read cancelled on leaving composition never opens a detail: $opened")
        }
    }

    @Test
    fun resultTap_inFlightRead_showsTheCardSpinner() {
        installKoin(SearchOutcome.Results(listOf(fakeSearchHit(postId = "p1", content = "HALO_CARI")), null))
        fake.resolveGates["p1"] = CompletableDeferred()
        runComposeUiTest {
            var opened = 0
            setContent { KoinContext { NearYouTheme { SearchScreen(onOpenPost = { opened++ }) } } }
            submitQuery()
            onNodeWithTag(SEARCH_RESULT_RESOLVING_TAG).assertDoesNotExist()
            onNodeWithTag(SEARCH_RESULT_CARD_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(SEARCH_RESULT_RESOLVING_TAG).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(0, opened, "no navigation while the by-id read is in flight")
        }
    }

    // #255 host half: under the REAL appEntryProvider the hydrated target becomes the pushed PostDetailRoute.
    @Test
    fun resultTap_underHost_pushesTheHydratedPostDetailRoute() {
        installKoin(SearchOutcome.Results(listOf(fakeSearchHit(postId = "p1", content = "HALO_CARI")), null))
        fake.resolutions["p1"] = hydrated("p1")
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            openCariUnderHost { backStack = it }
            submitQuery()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(SEARCH_RESULT_CARD_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SEARCH_RESULT_CARD_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.last() is PostDetailRoute }
            assertEquals(
                PostDetailRoute(
                    postId = "p1",
                    content = "HALO_CARI",
                    cityName = "Jakarta Selatan",
                    distanceM = null,
                    createdAtIso = "2026-10-03T09:00:00Z",
                    likedByViewer = true,
                    replyCount = 4,
                    likeCount = 12,
                    authorUsername = "dewi.kuliner",
                    authorDisplayName = "Dewi Lestari",
                    imageUrl = "https://img.example/p1.jpg",
                    authorIsPremium = true,
                ),
                backStack.last(),
            )
            assertEquals(1, backStack.count { it is PostDetailRoute }, "exactly one detail pushed")
            // The pushed detail's header renders from the hydrated payload (mobile-post-detail search entry).
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText("Jakarta Selatan", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
        }
    }

    // #252: a username-shaped query with no matching users renders only the result cards — no empty block.
    @Test
    fun usernameQuery_withEmptySuggestions_rendersOnlyResultCards() {
        installKoin(SearchOutcome.Results(listOf(fakeSearchHit(postId = "p1"), fakeSearchHit(postId = "p2")), null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SearchScreen() } } }
            typeAndSettle("kopi")
            assertEquals(2, onAllNodesWithTag(SEARCH_RESULT_CARD_TAG).fetchSemanticsNodes().size, "only the hits render")
            assertEquals(listOf("kopi"), fake.suggestedPrefixes, "one suggestion request, answered empty")
            onAllNodesWithTag(SEARCH_SUGGESTIONS_TAG).assertCountEquals(0)
            assertTrue(fake.calls.all { it.query == "kopi" }, "every post fetch is the search itself: ${fake.calls}")
            assertTrue(fake.resolvedIds.isEmpty(), "no other read is issued while typing")
        }
    }

    @Test
    fun clear_emptiesTheField_andReturnsToIdle() {
        installKoin(SearchOutcome.Results(listOf(fakeSearchHit(content = "HALO_CARI")), null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SearchScreen() } } }
            submitQuery()
            onNodeWithText("HALO_CARI").assertExists()
            onNodeWithTag(SEARCH_CLEAR_TAG).performClick()
            waitForIdle()
            onNodeWithText(IDLE_PROMPT).assertExists()
            onNodeWithText("HALO_CARI").assertDoesNotExist()
        }
    }

    // ---- #252 username typeahead ----

    /** Type without submitting, then run the main looper past both debounces (300 ms suggestions, 500 ms posts):
     *  the `delay`s sit on Robolectric's paused main looper, which compose's own idling never advances. */
    private fun ComposeUiTest.typeAndSettle(query: String) {
        onNodeWithTag(SEARCH_FIELD_TAG).performTextInput(query)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        waitForIdle()
    }

    private fun twoSuggestions() =
        UsernameSuggestOutcome.Suggestions(
            listOf(
                fakeSuggestion(userId = "uid-adi", username = "adi_kopi", displayName = "Adi Saputra", isPremium = true),
                fakeSuggestion(userId = "uid-adinda", username = "adinda", displayName = "Adinda Putri"),
            ),
        )

    @Test
    fun suggestions_renderNameAndHandle_neverTheUserId() {
        installKoin()
        fake.suggestOutcome = twoSuggestions()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SearchScreen() } } }
            typeAndSettle("adi")

            assertEquals(listOf("adi"), fake.suggestedPrefixes, "one debounced request")
            onNodeWithText(SUGGESTIONS_HEADER).assertExists()
            onAllNodesWithTag(SEARCH_SUGGESTION_ROW_TAG).assertCountEquals(2)
            onNodeWithText("Adi Saputra").assertExists()
            onNodeWithText("@adi_kopi").assertExists()
            onNodeWithText("@adinda").assertExists()
            onAllNodesWithText("uid-", substring = true).assertCountEquals(0)
        }
    }

    @Test
    fun suggestionTap_opensTheProfileByUserId() {
        installKoin()
        fake.suggestOutcome = twoSuggestions()
        val opened = mutableListOf<String>()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SearchScreen(onOpenProfile = { opened += it }) } } }
            typeAndSettle("adi")
            onNodeWithText("Adinda Putri").performClick()
            waitForIdle()
        }
        assertEquals(listOf("uid-adinda"), opened)
    }

    @Test
    fun suggestions_hideBehindBlockingStates() {
        listOf(
            SearchOutcome.PremiumGate,
            SearchOutcome.RateLimited(retryAfterSeconds = 60),
            SearchOutcome.Disabled,
            SearchOutcome.SessionExpired,
        ).forEach { outcome ->
            installKoin(firstOutcome = outcome)
            fake.suggestOutcome = twoSuggestions()
            runComposeUiTest {
                setContent { KoinContext { NearYouTheme { SearchScreen() } } }
                typeAndSettle("adi")
                // The 300 ms fetch lands before the 500 ms post search answers: a non-empty list is hidden.
                assertEquals(listOf("adi"), fake.suggestedPrefixes, "$outcome")
                onAllNodesWithTag(SEARCH_SUGGESTIONS_TAG).assertCountEquals(0)
                onNodeWithText(SUGGESTIONS_HEADER).assertDoesNotExist()
            }
        }
    }

    @Test
    fun suggestionTap_underHost_pushesTheProfileRoute() {
        installKoin()
        fake.suggestOutcome = twoSuggestions()
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            openCariUnderHost { backStack = it }
            typeAndSettle("adi")
            onNodeWithText("Adinda Putri").performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.last() is ProfileRoute }
            assertEquals(ProfileRoute("uid-adinda"), backStack.last())
            assertEquals(1, backStack.count { it is ProfileRoute }, "exactly one profile pushed")
        }
    }

    @Test
    fun suggestions_renderBesideAnEmptyPostResult() {
        installKoin(firstOutcome = SearchOutcome.Results(emptyList(), null))
        fake.suggestOutcome = UsernameSuggestOutcome.Suggestions(listOf(fakeSuggestion(username = "adi_kopi")))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SearchScreen() } } }
            typeAndSettle("adi")
            onNodeWithText(EMPTY_RESULTS_ADI).assertExists()
            onAllNodesWithTag(SEARCH_SUGGESTION_ROW_TAG).assertCountEquals(1)
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h480dp")
    fun tallSuggestionBlock_isCappedAtHalfTheHeight_soTheRetryStaysReachable() {
        installKoin(firstOutcome = SearchOutcome.NetworkError)
        fake.suggestOutcome =
            UsernameSuggestOutcome.Suggestions((1..5).map { fakeSuggestion(userId = "id-$it", username = "adi_$it") })
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SearchScreen() } } }
            typeAndSettle("adi")
            val block = onNodeWithTag(SEARCH_SUGGESTIONS_TAG).fetchSemanticsNode().size.height
            val root = onRoot().fetchSemanticsNode().size.height
            val field = onNodeWithTag(SEARCH_FIELD_TAG).fetchSemanticsNode()
            // The content area starts at or below the field's bottom, so this bounds half of it from above.
            // Uncapped, five ≥ 64 dp rows (> 320 dp) exceed half of the ~416 dp below the bar.
            val contentAtMost = root - (field.positionInRoot.y + field.size.height)
            assertTrue(block <= contentAtMost / 2, "block $block px must not exceed half of $contentAtMost px")
            onAllNodesWithTag(SEARCH_SUGGESTION_ROW_TAG).assertCountEquals(5)
            onNodeWithText(RETRY).performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    fun unavailableSuggestions_renderNoBlockAndNoError_besideResults() {
        installKoin(firstOutcome = SearchOutcome.Results(listOf(fakeSearchHit(content = "HALO_SUGGEST")), null))
        fake.suggestOutcome = UsernameSuggestOutcome.Unavailable
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SearchScreen() } } }
            typeAndSettle("adi")
            onNodeWithText("HALO_SUGGEST").assertExists()
            onAllNodesWithTag(SEARCH_SUGGESTIONS_TAG).assertCountEquals(0)
            onNodeWithText(ERROR_NETWORK).assertDoesNotExist()
            assertEquals(listOf("adi"), fake.suggestedPrefixes)
        }
    }

    // mobile-search § "The search field is the top bar".
    @Test
    @Config(qualifiers = "w360dp-h640dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theField_isTheTopBar_andItsTextIsWholeAt200Percent() {
        for (fontScale in listOf(1f, 2f)) {
            installKoin()
            runComposeUiTest {
                setContent {
                    CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                        KoinContext { NearYouTheme { SearchScreen() } }
                    }
                }
                onNodeWithText("Cari").assertDoesNotExist() // no title: the bottom bar names the section
                val field = onNodeWithTag(SEARCH_FIELD_TAG)
                field.performTextInput("kopi")
                val bounds = field.getUnclippedBoundsInRoot()
                assertEquals(0.dp, bounds.top)
                if (fontScale == 1f) assertEquals(48.dp, bounds.bottom)
                val layouts = mutableListOf<TextLayoutResult>()
                field.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
                assertTrue(bounds.bottom.value >= layouts.single().size.height, "$bounds, text ${layouts.single().size}")
            }
        }
    }

    @Test
    fun resultRows_touchEachOther() {
        installKoin(SearchOutcome.Results(listOf(fakeSearchHit(postId = "p1"), fakeSearchHit(postId = "p2")), null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SearchScreen() } } }
            submitQuery()
            val rows = onAllNodesWithTag(SEARCH_RESULT_CARD_TAG)
            rows.assertCountEquals(2)
            assertEquals(rows[0].getUnclippedBoundsInRoot().bottom, rows[1].getUnclippedBoundsInRoot().top)
            assertEquals(onRoot().getUnclippedBoundsInRoot().width, rows[0].getUnclippedBoundsInRoot().width)
        }
    }

    private fun hydrated(postId: String) =
        PostTargetResolution.Resolved(
            postId = postId,
            authorUsername = "dewi.kuliner",
            authorDisplayName = "Dewi Lestari",
            content = "HALO_CARI",
            cityName = "Jakarta Selatan",
            createdAtIso = "2026-10-03T09:00:00Z",
            likedByViewer = true,
            replyCount = 4,
            likeCount = 12,
            imageUrl = "https://img.example/$postId.jpg",
            authorIsPremium = true,
        )
}
