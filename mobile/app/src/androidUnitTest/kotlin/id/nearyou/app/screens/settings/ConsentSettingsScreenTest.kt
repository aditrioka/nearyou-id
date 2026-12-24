package id.nearyou.app.screens.settings

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import id.nearyou.app.consent.ConsentFlow
import id.nearyou.app.consent.ConsentOutcome
import id.nearyou.app.consent.ConsentReconciler
import id.nearyou.app.consent.FakeConsentFlow
import id.nearyou.app.data.consent.ConsentSnapshot
import id.nearyou.app.data.consent.ConsentSnapshotStore
import id.nearyou.app.data.consent.InMemoryConsentSnapshotStore
import id.nearyou.app.diagnostics.CrashReportingController
import id.nearyou.app.diagnostics.FakeCrashReporter
import id.nearyou.app.infra.sentry.CrashReporterConfig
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

private const val SAVE = "Simpan"
private const val RETRYABLE = "Gagal menyimpan preferensi. Coba lagi."

/**
 * Render coverage of `ConsentSettingsScreen`. The submit/snapshot logic is covered by
 * `ConsentSettingsViewModelTest`; this suite verifies the toggles render seeded from the store, save
 * forwards the triple, a retryable error shows the banner, and a 401 routes to sign-in.
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@OptIn(ExperimentalTestApi::class)
class ConsentSettingsScreenTest {
    private lateinit var fake: FakeConsentFlow

    private fun installKoin(
        outcome: ConsentOutcome = ConsentOutcome.Success,
        store: ConsentSnapshotStore = InMemoryConsentSnapshotStore(),
        fetched: ConsentSnapshot? = null,
        gate: CompletableDeferred<Unit>? = null,
    ) {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        fake = FakeConsentFlow(outcome = outcome, gate = gate, fetched = fetched)
        startKoin {
            modules(
                module {
                    single<ConsentFlow> { fake }
                    single { store }
                    single {
                        CrashReportingController(
                            FakeCrashReporter(),
                            CrashReporterConfig(dsn = "", environment = "test", release = "test"),
                        )
                    }
                    single { ConsentReconciler(get(), get(), get<CrashReportingController>()::applyConsent) }
                },
            )
        }
    }

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    @Test
    fun togglesSeedFromSnapshot() {
        val store = InMemoryConsentSnapshotStore()
        store.write(ConsentSnapshot(analytics = true, crash = true, adsPersonalization = false))
        installKoin(store = store)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConsentSettingsScreen(onBack = {}, onTokenInvalid = {}) } } }
            val switches = onAllNodes(isToggleable())
            switches[0].assertIsOn() // analytics (from snapshot)
            switches[1].assertIsOn() // crash
            switches[2].assertIsOff() // ads
        }
    }

    @Test
    fun togglesReflectTheServerRead_overTheSnapshotSeed() {
        // consent-read-reconcile: a value changed on another device replaces the device-local seed.
        val store = InMemoryConsentSnapshotStore()
        store.write(ConsentSnapshot(analytics = false, crash = true, adsPersonalization = false))
        installKoin(store = store, fetched = ConsentSnapshot(analytics = true, crash = false, adsPersonalization = true))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConsentSettingsScreen(onBack = {}, onTokenInvalid = {}) } } }
            waitUntil { onAllNodes(isToggleable()).fetchSemanticsNodes().size == 3 }
            val switches = onAllNodes(isToggleable())
            switches[0].assertIsOn() // analytics (server)
            switches[1].assertIsOff() // crash (server decline)
            switches[2].assertIsOn() // ads (server)
        }
    }

    @Test
    fun save_forwardsTheToggleTriple() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConsentSettingsScreen(onBack = {}, onTokenInvalid = {}) } } }
            onNodeWithText(SAVE).performClick()
            waitForIdle()
            assertEquals(1, fake.submitInvocationCount)
        }
    }

    @Test
    fun whileSaving_theButtonAndTheRowsAreDisabled_andTheButtonKeepsItsText() {
        val gate = CompletableDeferred<Unit>()
        installKoin(gate = gate)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConsentSettingsScreen(onBack = {}, onTokenInvalid = {}) } } }
            onNodeWithText(SAVE).performClick()
            waitForIdle()
            onNodeWithText(SAVE).assertIsNotEnabled()
            onAllNodes(isToggleable() and isNotEnabled()).assertCountEquals(3)
            gate.complete(Unit)
            waitUntil { onAllNodes(hasText(SAVE) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, fake.submitInvocationCount)
        }
    }

    @Test
    fun retryableError_showsTheBanner() {
        installKoin(outcome = ConsentOutcome.RetryableError)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConsentSettingsScreen(onBack = {}, onTokenInvalid = {}) } } }
            onNodeWithText(SAVE).performClick()
            waitUntil { onAllNodesWithText(RETRYABLE).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(RETRYABLE).assertExists()
        }
    }

    // Taken away while saving, so that a screen reader announces a second failure too.
    @Test
    fun theErrorGoesAwayDuringTheNextSave() {
        installKoin(outcome = ConsentOutcome.RetryableError)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConsentSettingsScreen(onBack = {}, onTokenInvalid = {}) } } }
            onNodeWithText(SAVE).performClick()
            waitUntil { onAllNodesWithText(RETRYABLE).fetchSemanticsNodes().isNotEmpty() }
            val gate = CompletableDeferred<Unit>()
            fake.gate = gate
            onNodeWithText(SAVE).performClick()
            waitForIdle()
            onNodeWithText(RETRYABLE).assertDoesNotExist()
            gate.complete(Unit)
            waitUntil { onAllNodesWithText(RETRYABLE).fetchSemanticsNodes().isNotEmpty() }
        }
    }

    @Test
    fun terminal401_routesToSignIn() {
        installKoin(outcome = ConsentOutcome.TokenInvalid)
        var redirected = 0
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConsentSettingsScreen(onBack = {}, onTokenInvalid = { redirected++ }) } } }
            onNodeWithText(SAVE).performClick()
            waitUntil { redirected == 1 }
            assertEquals(1, redirected)
        }
    }

    @Test
    fun tappingALabel_togglesItsRowOnly_andARowIsOneSwitch() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ConsentSettingsScreen(onBack = {}, onTokenInvalid = {}) } } }
            onNodeWithText("Analitik penggunaan").performClick()
            val switches = onAllNodes(isToggleable()).assertCountEquals(3)
            switches[0].assertIsOn().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            switches[1].assertIsOn()
            switches[2].assertIsOff()
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun saveAndItsError_stayVisibleOnAScrolledPageWithLargeText() {
        installKoin(outcome = ConsentOutcome.RetryableError)
        runComposeUiTest {
            setContent {
                KoinContext {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                        NearYouTheme { ConsentSettingsScreen(onBack = {}, onTokenInvalid = {}) }
                    }
                }
            }
            val page = onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            val overflow = page.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].maxValue()
            assertTrue(overflow > 0f, "the page must be taller than the screen, or this test proves nothing")
            onNodeWithText("Personalisasi iklan").performScrollTo()
            onNodeWithText(SAVE).assertIsDisplayed().performClick()
            waitUntil { onAllNodesWithText(RETRYABLE).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(RETRYABLE).assertIsDisplayed().assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
            onNodeWithText(SAVE).assertIsDisplayed().assertIsEnabled()
            val error = onNodeWithText(RETRYABLE).getUnclippedBoundsInRoot()
            assertTrue(error.bottom <= page.getUnclippedBoundsInRoot().top, "the error stands above the scrolling part")
        }
    }
}
