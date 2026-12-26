package id.nearyou.app.screens.paywall

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
import id.nearyou.app.billing.MutableSelfUserId
import id.nearyou.app.billing.PremiumEntitlementSession
import id.nearyou.app.infra.revenuecat.OfferingsResult
import id.nearyou.app.infra.revenuecat.PaywallPackage
import id.nearyou.app.infra.revenuecat.PaywallPeriod
import id.nearyou.app.infra.revenuecat.PurchaseController
import id.nearyou.app.infra.revenuecat.PurchaseResult
import id.nearyou.app.infra.revenuecat.RestoreResult
import id.nearyou.app.screens.routing.PaywallEntry
import id.nearyou.app.screens.startFlowTestKoin
import id.nearyou.app.screens.stopFlowTestKoin
import id.nearyou.app.theme.NearYouTheme
import org.koin.compose.KoinContext
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Canonical Bahasa Indonesia copy (byte-identical to shared/resources strings.xml).
private const val TITLE = "NearYouID Premium"
private const val UNAVAILABLE_TITLE = "Premium belum tersedia"
private const val SUBHEAD_CHAT_CAP = "Kirim pesan tanpa batas" // cap-upsell-parity: paywall_subhead_chat_cap
private const val SUBHEAD_TIMELINE_CAP = "Baca timeline tanpa batas" // #516: paywall_subhead_timeline_cap
private const val RESTORE = "Pulihkan pembelian"
private const val TERMS = "Ketentuan Layanan"
private const val PRIVACY = "Kebijakan Privasi"
private const val PENDING = "Pembayaran sedang diproses. Premium aktif setelah pembayaran dikonfirmasi."

/**
 * iOS counterpart to the Robolectric [PaywallScreenTest] — the paywall run natively on the iOS simulator
 * (`:mobile:app:iosSimulatorArm64Test`), proving the `PaywallRoute` + the `:infra:revenuecat`
 * `PurchaseController` data seam compile + run on Kotlin/Native (the universal per-screen `*FlowIosTest`
 * convention). Focused on the two surfaces this change adds: the Content render (offerings loaded) and the
 * fail-soft Unconfigured state. Reuses the commonTest [FakePurchaseController]; the VM init load completes
 * via the default auto-advancing clock.
 */
@Suppress("DEPRECATION")
@OptIn(ExperimentalTestApi::class)
class PaywallFlowIosTest {
    private fun installKoin(
        offerings: OfferingsResult,
        purchaseResult: PurchaseResult = PurchaseResult.Success(entitlementActive = true),
        premiumActive: Boolean = false,
        restoreResult: RestoreResult = RestoreResult.NOTHING_TO_RESTORE,
    ): PremiumEntitlementSession {
        val fake = FakePurchaseController(offerings = offerings, purchaseResult = purchaseResult, premiumActive = premiumActive)
        fake.restoreResult = restoreResult
        val session = PremiumEntitlementSession(MutableSelfUserId("u-1"), fake)
        startFlowTestKoin(
            module {
                single<PurchaseController> { fake }
                single { session }
            },
        )
        return session
    }

    // premium-entitlement-lifecycle: an inactive entitlement that confirms on the recheck returns + publishes
    // the confirmed signal, on Kotlin/Native.
    @Test
    fun inactiveEntitlementConfirmedOnRecheck_returnsAndPublishesTheSignal() {
        val session =
            installKoin(loadedOfferings(), purchaseResult = PurchaseResult.Success(entitlementActive = false), premiumActive = true)
        runComposeUiTest {
            var completed = 0
            setContent {
                KoinContext {
                    NearYouTheme {
                        PaywallScreen(entry = PaywallEntry.LIKE_CAP, onClose = {}, onPurchaseComplete = { completed++ })
                    }
                }
            }
            waitForIdle()
            onNodeWithTag(PAYWALL_CTA_TAG).performScrollTo().performClick()
            waitUntil(timeoutMillis = 5_000) { completed == 1 }
            assertTrue(session.purchaseConfirmed.value)
        }
    }

    @Test
    fun paymentPendingPurchase_showsThePendingCopyWithoutReturning() {
        val session = installKoin(loadedOfferings(), purchaseResult = PurchaseResult.Pending)
        runComposeUiTest {
            var completed = 0
            setContent {
                KoinContext {
                    NearYouTheme {
                        PaywallScreen(entry = PaywallEntry.LIKE_CAP, onClose = {}, onPurchaseComplete = { completed++ })
                    }
                }
            }
            waitForIdle()
            onNodeWithTag(PAYWALL_CTA_TAG).performScrollTo().performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(PENDING).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PAYWALL_PENDING_TAG).assertExists()
            assertEquals(0, completed)
            assertFalse(session.purchaseConfirmed.value)
        }
    }

    // paywall-restore-purchases: a restored subscription confirms on screen, publishes the signal and returns.
    @Test
    fun restoredSubscription_showsItAndReturnsOnContinue() {
        val session = installKoin(loadedOfferings(), restoreResult = RestoreResult.RESTORED)
        runComposeUiTest {
            var completed = 0
            setContent {
                KoinContext {
                    NearYouTheme {
                        PaywallScreen(entry = PaywallEntry.LIKE_CAP, onClose = {}, onPurchaseComplete = { completed++ })
                    }
                }
            }
            waitForIdle()
            onNodeWithText(RESTORE).performScrollTo().performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Lanjut").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Premium aktif lagi. Langgananmu sudah dipulihkan ke akun ini.").assertExists()
            assertTrue(session.purchaseConfirmed.value)
            onNodeWithText("Lanjut").performClick()
            waitForIdle()
            assertEquals(1, completed)
        }
    }

    // mobile-paywall § "Nothing to restore": the text names the store of the device.
    @Test
    fun nothingToRestore_namesTheAppStore() {
        val session = installKoin(loadedOfferings())
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PaywallScreen(entry = PaywallEntry.LIKE_CAP, onClose = {}) } } }
            waitForIdle()
            onNodeWithText(RESTORE).performScrollTo().performClick()
            val message = "Tidak ada langganan Premium aktif di akun App Store kamu."
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty() }
            assertFalse(session.purchaseConfirmed.value)
        }
    }

    // mobile-paywall § "Each link opens its own page".
    @Test
    fun eachLegalLink_opensItsOwnPage() {
        installKoin(loadedOfferings())
        val opened = mutableListOf<String>()
        val recorder =
            object : UriHandler {
                override fun openUri(uri: String) {
                    opened += uri
                }
            }
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalUriHandler provides recorder) {
                    KoinContext { NearYouTheme { PaywallScreen(entry = PaywallEntry.LIKE_CAP, onClose = {}) } }
                }
            }
            waitForIdle()
            onNodeWithText(TERMS).performScrollTo().performClick()
            onNodeWithText(PRIVACY).performScrollTo().performClick()
        }
        assertEquals(listOf("https://nearyou.id/ketentuan-layanan", "https://nearyou.id/kebijakan-privasi"), opened)
    }

    private fun loadedOfferings(): OfferingsResult.Loaded =
        OfferingsResult.Loaded(
            listOf(
                pkg(PaywallPeriod.WEEKLY, "Rp9.900", 9_900_000_000L),
                pkg(PaywallPeriod.MONTHLY, "Rp29.000", 29_000_000_000L),
                pkg(PaywallPeriod.YEARLY, "Rp249.000", 249_000_000_000L),
            ),
        )

    @AfterTest
    fun tearDown() = stopFlowTestKoin()

    @Test
    fun content_showsHeroAndCta() {
        installKoin(
            OfferingsResult.Loaded(
                listOf(
                    pkg(PaywallPeriod.WEEKLY, "Rp9.900", 9_900_000_000L),
                    pkg(PaywallPeriod.MONTHLY, "Rp29.000", 29_000_000_000L),
                    pkg(PaywallPeriod.YEARLY, "Rp249.000", 249_000_000_000L),
                ),
            ),
        )
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PaywallScreen(entry = PaywallEntry.LIKE_CAP, onClose = {}) } } }
            waitForIdle()
            onNodeWithText(TITLE).assertExists()
            onNodeWithTag(PAYWALL_CTA_TAG).assertExists()
            // mobile-paywall § "The sentence names the store of the device".
            onNodeWithText("Rp29.000 per bulan, diperpanjang otomatis sampai kamu batalkan di App Store.").assertExists()
            assertTrue(onAllNodesWithText("Google Play", substring = true).fetchSemanticsNodes().isEmpty())
        }
    }

    @Test
    fun unavailableOfferings_showUnconfigured() {
        installKoin(OfferingsResult.Unavailable)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PaywallScreen(entry = PaywallEntry.SEARCH_GATE, onClose = {}) } } }
            waitForIdle()
            onNodeWithTag(PAYWALL_UNCONFIGURED_TAG).assertExists()
            onNodeWithText(UNAVAILABLE_TITLE).assertExists()
            // mobile-paywall § "An iOS build without a key offers no restore".
            onNodeWithText(RESTORE).assertDoesNotExist()
            // mobile-paywall § "Nothing to buy, no links".
            onNodeWithText(TERMS).assertDoesNotExist()
            onNodeWithText(PRIVACY).assertDoesNotExist()
        }
    }

    @Test
    fun failedOfferings_showTheConnectionErrorAndNotUnavailable() {
        installKoin(OfferingsResult.Failed)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PaywallScreen(entry = PaywallEntry.LIKE_CAP, onClose = {}) } } }
            waitForIdle()
            onNodeWithTag(PAYWALL_LOAD_FAILED_TAG).assertExists()
            onNodeWithText("Coba lagi").assertExists()
            onNodeWithText(UNAVAILABLE_TITLE).assertDoesNotExist()
        }
    }

    // cap-upsell-parity: a new cap entry renders its own hero headline on Kotlin/Native too.
    @Test
    fun chatCapEntry_showsItsOwnHeadline() {
        installKoin(OfferingsResult.Loaded(listOf(pkg(PaywallPeriod.MONTHLY, "Rp29.000", 29_000_000_000L))))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PaywallScreen(entry = PaywallEntry.CHAT_CAP, onClose = {}) } } }
            waitForIdle()
            onNodeWithText(SUBHEAD_CHAT_CAP).assertExists()
        }
    }

    // #516: the read-cap entry renders its own hero headline on Kotlin/Native.
    @Test
    fun timelineCapEntry_showsItsOwnHeadline() {
        installKoin(OfferingsResult.Loaded(listOf(pkg(PaywallPeriod.MONTHLY, "Rp29.000", 29_000_000_000L))))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PaywallScreen(entry = PaywallEntry.TIMELINE_CAP, onClose = {}) } } }
            waitForIdle()
            onNodeWithText(SUBHEAD_TIMELINE_CAP).assertExists()
        }
    }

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
