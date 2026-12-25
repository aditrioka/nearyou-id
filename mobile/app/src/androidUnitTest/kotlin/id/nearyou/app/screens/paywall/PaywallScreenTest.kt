package id.nearyou.app.screens.paywall

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import id.nearyou.app.billing.MutableSelfUserId
import id.nearyou.app.billing.PremiumEntitlementSession
import id.nearyou.app.infra.revenuecat.OfferingsResult
import id.nearyou.app.infra.revenuecat.PaywallPackage
import id.nearyou.app.infra.revenuecat.PaywallPeriod
import id.nearyou.app.infra.revenuecat.PurchaseController
import id.nearyou.app.infra.revenuecat.PurchaseResult
import id.nearyou.app.infra.revenuecat.RestoreResult
import id.nearyou.app.screens.routing.PaywallEntry
import id.nearyou.app.screens.routing.PaywallRoute
import id.nearyou.app.screens.routing.TestNavHost
import id.nearyou.app.theme.NearYouTheme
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
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Canonical Bahasa Indonesia copy (byte-identical to shared/resources strings.xml).
private const val TITLE = "NearYouID Premium"
private const val SUBHEAD_LIKE_CAP = "Like, balas & posting tanpa batas"
private const val SUBHEAD_SEARCH = "Cari postingan di seluruh Indonesia"
private const val SUBHEAD_DEFAULT = "Buka semua fitur Premium"
private const val BENEFIT_NO_ADS = "Tanpa iklan · badge Premium"

// cap-upsell-parity: every cap/gate entry's own hero subheadline (byte-identical to strings.xml).
private val SUBHEAD_BY_ENTRY =
    mapOf(
        // USERNAME reuses username_premium_gate_body (the docs/03 § Premium Username Customization copy).
        PaywallEntry.USERNAME to "Ganti username adalah fitur Premium.",
        PaywallEntry.CHAT_CAP to "Kirim pesan tanpa batas",
        PaywallEntry.REPLY_CAP to "Balas postingan tanpa batas",
        PaywallEntry.POST_CAP to "Posting tanpa batas setiap hari",
        PaywallEntry.EDIT_GATE to "Edit postingan hingga 30 menit",
        PaywallEntry.RADIUS_GATE to "Jelajahi radius hingga 100 km",
        PaywallEntry.TIMELINE_CAP to "Baca timeline tanpa batas",
    )
private const val BENEFIT_UNLIMITED = "Post, balasan & like tanpa batas"
private const val BENEFIT_RADIUS = "Radius Sekitar 10/20/50/100 km"
private const val CTA = "Aktifkan Premium"
private const val DISCLOSURE = "Fitur Premium dapat berubah atau ditambahkan seiring waktu."
private const val UNAVAILABLE_TITLE = "Premium belum tersedia"
private const val PRICE_WEEKLY = "Rp9.900"
private const val PRICE_MONTHLY = "Rp29.000"
private const val PRICE_YEARLY = "Rp249.000"
private const val PENDING = "Pembayaran sedang diproses. Premium aktif setelah pembayaran dikonfirmasi."
private const val CHECK_STATUS = "Cek status pembayaran"
private const val PURCHASE_ERROR = "Pembayaran gagal. Coba lagi."
private const val NETWORK_ERROR = "Tidak bisa terhubung. Periksa koneksi internet kamu."
private const val RETRY = "Coba lagi"
private const val RESTORE = "Pulihkan pembelian"
private const val TERMS = "Ketentuan Layanan"
private const val PRIVACY = "Kebijakan Privasi"
private const val RESTORED = "Premium aktif lagi. Langgananmu sudah dipulihkan ke akun ini."
private const val CONTINUE = "Lanjut"
private const val NOTHING = "Tidak ada langganan Premium aktif di akun Google Play kamu."
private const val OTHER_ACCOUNT = "Langganan ini milik akun NearYouID lain. Masuk dengan akun itu untuk memakainya."
private const val RESTORE_FAILED = "Pemulihan gagal. Periksa koneksi, lalu coba lagi."
private const val RENEWS = "diperpanjang otomatis sampai kamu batalkan di Google Play."

/**
 * Render + behavior coverage of `PaywallScreen` (frame 17) via the Robolectric-backed CMP runner, driven
 * through a [FakePurchaseController] (the pure offerings→pricing projection is covered by
 * `PaywallPricingTest`; the VM transitions by `PaywallViewModelTest`). Covers the Content surface
 * (hero / benefits / 3 cards with SDK-localized prices / CTA / disclosure), the fail-soft Unconfigured
 * state, the close affordance, the entry-context hero tailoring, and the purchase-success → return.
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@OptIn(ExperimentalTestApi::class)
class PaywallScreenTest {
    private lateinit var fake: FakePurchaseController
    private lateinit var session: PremiumEntitlementSession

    private fun installKoin(
        offerings: OfferingsResult = loadedOfferings(),
        purchaseResult: PurchaseResult = PurchaseResult.Success(entitlementActive = true),
    ) {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        fake = FakePurchaseController(offerings = offerings, purchaseResult = purchaseResult)
        session = PremiumEntitlementSession(MutableSelfUserId("u-1"), fake)
        startKoin {
            modules(
                module {
                    single<PurchaseController> { fake }
                    single { session }
                },
            )
        }
    }

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    @Test
    fun content_rendersHeroBenefitsCardsCtaAndDisclosure() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PaywallScreen(entry = PaywallEntry.LIKE_CAP, onClose = {}) } } }
            onNodeWithTag(PAYWALL_SCREEN_TAG).assertExists()
            onNodeWithText(TITLE).assertExists()
            onNodeWithText(BENEFIT_UNLIMITED).assertExists()
            onNodeWithText(BENEFIT_RADIUS).assertExists()
            // The three cards render their SDK-localized prices (never hardcoded).
            onNodeWithText(PRICE_WEEKLY).assertExists()
            onNodeWithText(PRICE_MONTHLY).assertExists()
            onNodeWithText(PRICE_YEARLY).assertExists()
            onNodeWithTag(PAYWALL_CTA_TAG).assertExists()
            onNodeWithText(DISCLOSURE).assertExists()
            // docs/03 § Paywall disclosure: the Month-1 benefit set MUST NOT advertise image upload
            // (a Month-6 feature). No benefit node mentions image/photo/upload copy.
            for (term in listOf("gambar", "foto", "unggah", "upload")) {
                onAllNodesWithText(term, substring = true, ignoreCase = true).assertCountEquals(0)
            }
        }
    }

    @Test
    fun unavailableOfferings_renderTheUnconfiguredState() {
        installKoin(offerings = OfferingsResult.Unavailable)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PaywallScreen(entry = PaywallEntry.LIKE_CAP, onClose = {}) } } }
            onNodeWithTag(PAYWALL_UNCONFIGURED_TAG).assertExists()
            onNodeWithText(UNAVAILABLE_TITLE).assertExists()
            // No purchasable price card / CTA in the fail-soft state.
            for (gone in listOf(PRICE_MONTHLY, RESTORE, TERMS, PRIVACY)) onNodeWithText(gone).assertDoesNotExist()
        }
    }

    @Test
    fun closeAffordance_invokesOnClose() {
        installKoin()
        runComposeUiTest {
            var closed = 0
            setContent { KoinContext { NearYouTheme { PaywallScreen(entry = PaywallEntry.LIKE_CAP, onClose = { closed++ }) } } }
            onNodeWithTag(PAYWALL_CLOSE_TAG).performClick()
            waitForIdle()
            assertEquals(1, closed, "the close affordance invokes the hoisted onClose")
        }
    }

    @Test
    fun heroSubheadline_tailoredToLikeCapEntry() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PaywallScreen(entry = PaywallEntry.LIKE_CAP, onClose = {}) } } }
            onNodeWithText(SUBHEAD_LIKE_CAP).assertExists()
            onAllNodesWithText(SUBHEAD_SEARCH).assertCountEquals(0)
        }
    }

    @Test
    fun heroSubheadline_tailoredToSearchGateEntry() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PaywallScreen(entry = PaywallEntry.SEARCH_GATE, onClose = {}) } } }
            onNodeWithText(SUBHEAD_SEARCH).assertExists()
            onAllNodesWithText(SUBHEAD_LIKE_CAP).assertCountEquals(0)
        }
    }

    // cap-upsell-parity (mobile-paywall § PaywallScreen): each cap/gate entry leads with its own headline —
    // never the generic default — while the full offering still renders.
    @Test
    fun heroSubheadline_tailoredToEveryCapAndGateEntry() {
        for ((entry, subhead) in SUBHEAD_BY_ENTRY) {
            installKoin()
            runComposeUiTest {
                setContent { KoinContext { NearYouTheme { PaywallScreen(entry = entry, onClose = {}) } } }
                onNodeWithText(subhead).assertExists()
                onAllNodesWithText(SUBHEAD_DEFAULT).assertCountEquals(0)
                onNodeWithText(BENEFIT_UNLIMITED).assertExists() // the contextual hero does not narrow the offering
            }
        }
    }

    // The image-attach entry deliberately keeps the generic headline: image upload is a Month-6 launch
    // (docs/01 + docs/03 § Paywall & Premium Disclosure) — the paywall must not advertise it yet.
    @Test
    fun imageAttachEntry_keepsTheGenericHeadline_andAdvertisesNoImageUpload() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PaywallScreen(entry = PaywallEntry.IMAGE_ATTACH, onClose = {}) } } }
            onNodeWithText(SUBHEAD_DEFAULT).assertExists()
            for (term in listOf("gambar", "foto", "unggah", "upload")) {
                onAllNodesWithText(term, substring = true, ignoreCase = true).assertCountEquals(0)
            }
        }
    }

    // The tenure counter is not shipped, so the benefit list makes no tenure claim.
    @Test
    fun benefitList_makesNoTenureClaim() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PaywallScreen(entry = PaywallEntry.LIKE_CAP, onClose = {}) } } }
            onNodeWithText(BENEFIT_NO_ADS).assertExists()
            onAllNodesWithText("tenure", substring = true, ignoreCase = true).assertCountEquals(0)
        }
    }

    @Test
    fun subscribeCta_drivesThePurchaseOnTheController() {
        installKoin(purchaseResult = PurchaseResult.Success(entitlementActive = true))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PaywallScreen(entry = PaywallEntry.LIKE_CAP, onClose = {}) } } }
            // The CTA is below the scroll fold; scroll it into view before clicking. The purchase runs on
            // viewModelScope (Main); waitUntil pumps the looper until the controller records the call. (The
            // success → onPurchaseComplete return signal is covered by PaywallViewModelTest.)
            onNodeWithTag(PAYWALL_CTA_TAG).performScrollTo().performClick()
            waitUntil(timeoutMillis = 5_000) { fake.purchaseInvocations == 1 }
            assertEquals(1, fake.purchaseInvocations, "the subscribe CTA drives PurchaseController.purchase exactly once")
        }
    }

    // premium-entitlement-lifecycle: a payment-pending purchase renders the informational pending copy + the
    // check-status CTA label — never the error text, never a success return.
    @Test
    fun pendingPurchase_rendersPendingCopyAndCheckStatusCta() {
        installKoin(purchaseResult = PurchaseResult.Pending)
        runComposeUiTest {
            var completed = 0
            setContent {
                KoinContext {
                    NearYouTheme {
                        PaywallScreen(entry = PaywallEntry.LIKE_CAP, onClose = {}, onPurchaseComplete = { completed++ })
                    }
                }
            }
            onNodeWithTag(PAYWALL_CTA_TAG).performScrollTo().performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(PENDING).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PAYWALL_PENDING_TAG).assertExists()
            onNodeWithText(CHECK_STATUS).assertExists()
            onAllNodesWithText(PURCHASE_ERROR).assertCountEquals(0)
            onAllNodesWithText(CTA).assertCountEquals(0)
            onAllNodesWithText(RESTORE).assertCountEquals(0) // "Cek status" does that job while a payment is pending
            assertEquals(0, completed, "pending never signals the purchase-complete return")
        }
    }

    private fun ComposeUiTest.show(
        fontScale: Float = 1f,
        onOpenUri: (String) -> Unit = {},
        onPurchaseComplete: () -> Unit = {},
    ) {
        val uriHandler =
            object : UriHandler {
                override fun openUri(uri: String) = onOpenUri(uri)
            }
        setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
                LocalUriHandler provides uriHandler,
            ) {
                KoinContext {
                    NearYouTheme {
                        PaywallScreen(entry = PaywallEntry.LIKE_CAP, onClose = {}, onPurchaseComplete = onPurchaseComplete)
                    }
                }
            }
        }
    }

    private fun ComposeUiTest.awaitText(text: String) =
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    // mobile-paywall § "A restored subscription is confirmed on screen".
    @Test
    fun restored_replacesThePageAndReturnsOnContinue() {
        installKoin()
        fake.restoreResult = RestoreResult.RESTORED
        runComposeUiTest {
            var completed = 0
            show(onPurchaseComplete = { completed++ })
            onNodeWithText(RESTORE).performScrollTo().performClick()
            awaitText(RESTORED)
            onNodeWithTag(PAYWALL_CTA_TAG).assertDoesNotExist()
            for (gone in listOf(CTA, RESTORE, TERMS, PRIVACY, PRICE_MONTHLY, DISCLOSURE)) onNodeWithText(gone).assertDoesNotExist()
            onAllNodesWithText("diperpanjang", substring = true).assertCountEquals(0)
            assertAnnounced(RESTORED)
            assertTrue(session.purchaseConfirmed.value)
            assertEquals(0, completed, "the page waits for the user")

            onNodeWithText(CONTINUE).performClick()
            waitForIdle()
            assertEquals(1, completed)
        }
    }

    // mobile-paywall § "Nothing to restore", § "The subscription belongs to another account", § "A failed restore…".
    @Test
    fun aRestoreThatBringsNothingBack_saysWhyAndKeepsThePlans() {
        val messages =
            mapOf(
                RestoreResult.NOTHING_TO_RESTORE to NOTHING,
                RestoreResult.OTHER_ACCOUNT to OTHER_ACCOUNT,
                RestoreResult.FAILED to RESTORE_FAILED,
            )
        for ((result, message) in messages) {
            installKoin()
            fake.restoreResult = result
            runComposeUiTest {
                var completed = 0
                show(onPurchaseComplete = { completed++ })
                onNodeWithText(RESTORE).performScrollTo().performClick()
                awaitText(message)
                assertAnnounced(message)
                for (other in messages.values - message) onNodeWithText(other).assertDoesNotExist()
                onNodeWithText(CTA).assertExists()
                onNodeWithText(PRICE_MONTHLY).assertExists()
                onNodeWithText(RESTORE).assertExists()
                assertEquals(0, completed)
                assertEquals(false, session.purchaseConfirmed.value)
            }
        }
    }

    // mobile-paywall § "Only one message".
    @Test
    fun aRestoreMessageTakesThePlaceOfThePurchaseError() {
        installKoin(purchaseResult = PurchaseResult.Error("boom"))
        runComposeUiTest {
            show()
            onNodeWithTag(PAYWALL_CTA_TAG).performClick()
            awaitText(PURCHASE_ERROR)
            onNodeWithText(RESTORE).performScrollTo().performClick()
            awaitText(NOTHING)
            onNodeWithText(PURCHASE_ERROR).assertDoesNotExist()
        }
    }

    // mobile-paywall § "One thing at a time": the restore button shows the progress, the CTA waits.
    @Test
    fun whileRestoring_theButtonShowsProgressAndTheCtaWaits() {
        installKoin()
        val gate = CompletableDeferred<Unit>()
        fake.restoreGate = gate
        runComposeUiTest {
            show()
            onNodeWithText(RESTORE).performScrollTo().performClick()
            waitUntil(timeoutMillis = 5_000) { fake.restoreInvocations == 1 }
            onNodeWithTag(PAYWALL_RESTORE_TAG).assertIsNotEnabled()
            onNodeWithTag(PAYWALL_CTA_TAG).assertIsNotEnabled()
            onNodeWithText(CTA).assertExists() // one progress mark, on the button that was tapped
            onAllNodes(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertCountEquals(1)
            gate.complete(Unit)
            awaitText(NOTHING)
        }
    }

    // mobile-paywall § "Each link opens its own page".
    @Test
    @Config(qualifiers = "w411dp-h914dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun eachLegalLink_opensItsOwnPage() {
        installKoin()
        val opened = mutableListOf<String>()
        runComposeUiTest {
            show(onOpenUri = { opened += it })
            onNodeWithText(TERMS).performScrollTo().performClick()
            onNodeWithText(PRIVACY).performScrollTo().performClick()
            assertEquals(listOf("https://nearyou.id/ketentuan-layanan", "https://nearyou.id/kebijakan-privasi"), opened)
            onNodeWithText(PRICE_MONTHLY).assertExists()
        }
    }

    // mobile-paywall § "No app can open the address": Android's handler throws then.
    @Test
    @Config(qualifiers = "w411dp-h914dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun withoutAnAppForWebAddresses_aLegalLinkDoesNothing() {
        installKoin()
        runComposeUiTest {
            show(onOpenUri = { throw IllegalArgumentException("Can't open $it.") })
            onNodeWithText(TERMS).performScrollTo().performClick()
            onNodeWithText(PRIVACY).performScrollTo().performClick()
            onNodeWithText(PRICE_MONTHLY).assertExists()
        }
    }

    // mobile-paywall § "The links stay while a payment is pending".
    @Test
    @Config(qualifiers = "w411dp-h914dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun whileAPaymentIsPending_theLegalLinksStay() {
        installKoin(purchaseResult = PurchaseResult.Pending)
        runComposeUiTest {
            show()
            onNodeWithTag(PAYWALL_CTA_TAG).performClick()
            awaitText(PENDING)
            onNodeWithText(RESTORE).assertDoesNotExist()
            onNodeWithText(TERMS).performScrollTo().assertIsDisplayed()
            onNodeWithText(PRIVACY).performScrollTo().assertIsDisplayed()
        }
    }

    // mobile-paywall § "The button can be reached with large text" and "The links can be reached with large text".
    @Test
    @Config(qualifiers = "w360dp-h800dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun largeText_theRestoreButtonAndTheLegalLinksCanBeReached() {
        installKoin()
        runComposeUiTest {
            show(fontScale = 2f)
            for (text in listOf(RESTORE, TERMS, PRIVACY)) {
                onNodeWithText(text).performScrollTo()
                assertWhollyShown(text)
                val height = onNodeWithText(text).getUnclippedBoundsInRoot().let { it.bottom - it.top }
                assertTrue(height.value >= 48f, "touch target of $height for $text")
            }
        }
    }

    // A second tap on "Lanjut" before the page is gone must not close the page underneath as well.
    @Test
    fun continueUnderTheHost_popsOnlyThePaywall() {
        installKoin()
        fake.restoreResult = RestoreResult.RESTORED
        lateinit var backStack: NavBackStack<NavKey>
        val below = PaywallRoute(PaywallEntry.SEARCH_GATE)
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(below, PaywallRoute(PaywallEntry.LIKE_CAP), onBackStack = { backStack = it }) } }
            awaitText(RESTORE)
            onNodeWithText(RESTORE).performScrollTo().performClick()
            awaitText(CONTINUE)
            val tap = onNodeWithText(CONTINUE).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            runOnIdle {
                tap()
                tap()
            }
            waitForIdle()
            assertEquals(listOf<NavKey>(below), backStack.toList())
        }
    }

    /** A screen reader hears [text] when it appears: it stands in a live region. */
    private fun ComposeUiTest.assertAnnounced(text: String) {
        onNodeWithText(text).assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    // mobile-paywall § "The sentence follows the selected plan".
    @Test
    fun renewalSentence_followsTheSelectedPlan() {
        installKoin()
        runComposeUiTest {
            show()
            onNodeWithText("$PRICE_MONTHLY per bulan, $RENEWS").assertExists()
            onNodeWithTag("paywall_card_yearly").performScrollTo().performClick()
            onNodeWithText("$PRICE_YEARLY per tahun, $RENEWS").assertExists()
            onNodeWithTag("paywall_card_weekly").performScrollTo().performClick()
            onNodeWithText("$PRICE_WEEKLY per minggu, $RENEWS").assertExists()
            onAllNodesWithText(RENEWS, substring = true).assertCountEquals(1)
        }
    }

    // mobile-paywall § "No sentence without prices".
    @Test
    fun withoutPrices_thereIsNoRenewalSentence() {
        val gate = CompletableDeferred<Unit>()
        installKoin(offerings = OfferingsResult.Unavailable)
        fake.offeringsGate = gate
        runComposeUiTest {
            show()
            onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertExists()
            onAllNodesWithText("diperpanjang", substring = true).assertCountEquals(0)
            gate.complete(Unit)
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(UNAVAILABLE_TITLE).fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithText("diperpanjang", substring = true).assertCountEquals(0)
        }
    }

    // mobile-paywall § "A failed load is not "belum tersedia"" and § "Retry loads the prices".
    @Test
    fun failedLoad_offersARetryThatShowsThePlans() {
        installKoin(offerings = OfferingsResult.Failed)
        runComposeUiTest {
            show()
            onNodeWithText(NETWORK_ERROR).assertExists()
            onNodeWithTag(PAYWALL_CLOSE_TAG).assertExists()
            onNodeWithText(UNAVAILABLE_TITLE).assertDoesNotExist()
            onNodeWithTag(PAYWALL_CTA_TAG).assertDoesNotExist()
            onNodeWithTag("paywall_card_monthly").assertDoesNotExist()
            onNodeWithText(TERMS).assertDoesNotExist()
            onNodeWithText(PRIVACY).assertDoesNotExist()
            onAllNodesWithText("diperpanjang", substring = true).assertCountEquals(0)

            fake.setOfferings(loadedOfferings())
            onNodeWithText(RETRY).performClick()
            onNodeWithTag("paywall_card_monthly").assertIsSelected()
        }
    }

    // mobile-paywall § "The per-day price has no cents".
    @Test
    fun weeklyPlan_showsAWholePerDayPrice() {
        installKoin()
        runComposeUiTest {
            show()
            onNodeWithText("1,414/hari", substring = true).assertExists()
            onAllNodesWithText("1,414.", substring = true).assertCountEquals(0)
        }
    }

    // mobile-paywall § large text on a phone: no name breaks, and what the user agrees to stays in view.
    @Test
    @Config(qualifiers = "w411dp-h914dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun largeText_keepsNamesOnOneLineAndTheTermsInView() = assertPlansAtLargeText()

    @Test
    @Config(qualifiers = "w360dp-h800dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun largeTextOnANarrowPhone_keepsNamesOnOneLineAndTheTermsInView() = assertPlansAtLargeText()

    private fun assertPlansAtLargeText() {
        installKoin()
        runComposeUiTest {
            show(fontScale = 2f)
            for (tag in listOf("paywall_card_weekly", "paywall_card_yearly", "paywall_card_monthly")) {
                onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
                assertWhollyShown(CTA)
                assertWhollyShown("$PRICE_MONTHLY per bulan, $RENEWS")
            }
            for (name in listOf("Mingguan", "Bulanan", "Tahunan")) {
                val results = mutableListOf<TextLayoutResult>()
                onNodeWithText(name, useUnmergedTree = true)
                    .fetchSemanticsNode()
                    .config[SemanticsActions.GetTextLayoutResult]
                    .action!!(results)
                assertEquals(1, results.single().lineCount, "$name breaks")
            }
            val priceEnds =
                listOf(PRICE_WEEKLY, PRICE_MONTHLY, PRICE_YEARLY).map {
                    onNodeWithText(it, useUnmergedTree = true).getUnclippedBoundsInRoot().right.value
                }
            assertEquals(priceEnds.min(), priceEnds.max(), 1f, "the prices do not line up at the end: $priceEnds")
        }
    }

    // mobile-paywall § low window: the terms scroll along, and everything can be reached.
    @Test
    @Config(qualifiers = "w891dp-h411dp-land-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun inALowWindow_everythingCanBeScrolledTo() {
        installKoin(purchaseResult = PurchaseResult.Pending)
        runComposeUiTest {
            show(fontScale = 2f)
            onNodeWithTag(PAYWALL_CTA_TAG).performScrollTo().performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(PENDING).fetchSemanticsNodes().isNotEmpty() }
            for (text in listOf(PENDING, CHECK_STATUS, DISCLOSURE)) {
                onNodeWithText(text).performScrollTo()
                assertWhollyShown(text)
            }
            dragToTheTop()
            assertWhollyShown(TITLE)
        }
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun inALowWindow_theRestoreButtonAndItsAnswerCanBeReached() {
        installKoin()
        runComposeUiTest {
            show(fontScale = 2f)
            // Bring the button to the bottom edge, so that what appears below it is out of view.
            val window = onRoot().getUnclippedBoundsInRoot().bottom
            val button = onNodeWithTag(PAYWALL_RESTORE_TAG).getUnclippedBoundsInRoot().bottom
            onAllNodes(hasScrollAction()).onFirst().performSemanticsAction(SemanticsActions.ScrollBy) {
                it(0f, (button - window).value + 1f) // mdpi: 1 px is 1 dp
            }
            waitForIdle()
            assertWhollyShown(RESTORE)

            onNodeWithText(RESTORE).performClick()
            awaitText(NOTHING)
            waitForIdle()
            assertWhollyShown(NOTHING)
        }
    }

    // mobile-paywall § "The links can be reached with large text", landscape.
    @Test
    @Config(qualifiers = "w891dp-h411dp-land-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun inALowWindow_theLegalLinksCanBeReached() {
        installKoin()
        runComposeUiTest {
            show(fontScale = 2f)
            assertLegalLinksInAPageThatScrollsAsAWhole()
        }
    }

    // The same on a narrow phone, where a price moves below its plan and the second link below the first: the page must
    // count those rows, or the footer covers the end of the content.
    @Test
    @Config(qualifiers = "w360dp-h640dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun largeTextWhileAPaymentIsPending_theLegalLinksCanBeReached() {
        installKoin(purchaseResult = PurchaseResult.Pending)
        runComposeUiTest {
            show(fontScale = 2f)
            onNodeWithTag(PAYWALL_CTA_TAG).performClick()
            awaitText(PENDING)
            assertLegalLinksInAPageThatScrollsAsAWhole()
        }
    }

    /** Moves only the scroll of the whole page: `performScrollTo` would move the content's own and hide a cut-off link. */
    private fun ComposeUiTest.assertLegalLinksInAPageThatScrollsAsAWhole() {
        val window = onRoot().getUnclippedBoundsInRoot().bottom
        for (text in listOf(TERMS, PRIVACY)) {
            val link = onNodeWithText(text).getUnclippedBoundsInRoot()
            assertTrue((link.bottom - link.top).value >= 48f, "$text is too low to tap")
            onAllNodes(hasScrollAction()).onFirst().performSemanticsAction(SemanticsActions.ScrollBy) {
                it(0f, (link.bottom - window).value + 1f) // mdpi: 1 px is 1 dp
            }
            waitForIdle()
            assertWhollyShown(text)
        }
    }

    /** In a low window the page scrolls as a whole: `performScrollTo` only moves the content's own, idle scroll. */
    private fun ComposeUiTest.dragToTheTop() = repeat(4) { onRoot().performTouchInput { swipeDown(startY = centerY, endY = bottom - 1f) } }

    /** Displayed in full: `assertIsDisplayed` accepts a node of which one line is visible. */
    private fun ComposeUiTest.assertWhollyShown(text: String) {
        val node = onNodeWithText(text).assertIsDisplayed().fetchSemanticsNode()
        assertEquals(node.size.height.toFloat(), node.boundsInRoot.height, 1f, "$text is cut off")
    }

    private fun loadedOfferings(): OfferingsResult.Loaded =
        OfferingsResult.Loaded(
            listOf(
                pkg(PaywallPeriod.WEEKLY, PRICE_WEEKLY, 9_900_000_000L),
                pkg(PaywallPeriod.MONTHLY, PRICE_MONTHLY, 29_000_000_000L),
                pkg(PaywallPeriod.YEARLY, PRICE_YEARLY, 249_000_000_000L),
            ),
        )

    private fun pkg(
        period: PaywallPeriod,
        price: String,
        micros: Long,
    ): PaywallPackage =
        PaywallPackage(
            period = period,
            localizedPriceString = price,
            priceAmountMicros = micros,
            currencyCode = "IDR",
            productId = "p_${period.name}",
        )
}
