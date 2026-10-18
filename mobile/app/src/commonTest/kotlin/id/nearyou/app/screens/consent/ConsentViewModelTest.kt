package id.nearyou.app.screens.consent

import id.nearyou.app.consent.ConsentOutcome
import id.nearyou.app.consent.FakeConsentFlow
import id.nearyou.app.data.consent.ConsentSnapshot
import id.nearyou.app.data.consent.InMemoryConsentSnapshotStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit coverage of [ConsentViewModel] (audit 05-#5 migration): the single-`stateIn` uiState delegates to
 * the pure [consentUiState] and surfaces the three toggles; the toggle selections survive a fresh `uiState`
 * read (the config-change proxy); a submit-`200` writes the durable snapshot once then raises the `done`
 * one-shot; the in-flight guard issues exactly one PATCH; and a retryable error writes no snapshot while
 * surfacing the non-trapping skip.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ConsentViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()

    @BeforeTest
    fun setMainDispatcher() {
        Dispatchers.setMain(dispatcher)
    }

    @AfterTest
    fun resetMainDispatcher() {
        Dispatchers.resetMain()
    }

    // Default seed: analytics OFF, crash ON, ads OFF (the V2 column default).
    private fun vm(
        consentFlow: FakeConsentFlow = FakeConsentFlow(),
        store: InMemoryConsentSnapshotStore = InMemoryConsentSnapshotStore(),
    ): ConsentViewModel = ConsentViewModel(consentFlow, store)

    @Test
    fun uiState_delegatesToConsentUiState_andSurfacesTheDefaultToggles() =
        runTest(dispatcher) {
            val viewModel = vm()
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            assertEquals(ConsentCtaLabel.CONTINUE, viewModel.uiState.value.ctaLabel)
            assertTrue(viewModel.uiState.value.ctaEnabled)
            assertFalse(viewModel.uiState.value.showSkip)
            assertFalse(viewModel.uiState.value.analytics)
            assertTrue(viewModel.uiState.value.crash)
            assertFalse(viewModel.uiState.value.ads)
        }

    @Test
    fun toggleSelections_surviveAFreshUiStateRead() =
        runTest(dispatcher) {
            // Config-change proxy: the entry-scoped VM retains the flipped toggles; a fresh collector
            // (modeling a recreated composition) still observes analytics ON / crash OFF, not the defaults.
            val viewModel = vm()
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            viewModel.onAnalyticsChange(true)
            viewModel.onCrashChange(false)
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.analytics)
            assertFalse(viewModel.uiState.value.crash)
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.analytics, "analytics ON survives a fresh read")
            assertFalse(viewModel.uiState.value.crash, "crash OFF survives a fresh read")
            assertFalse(viewModel.uiState.value.ads)
        }

    @Test
    fun success_writesSnapshotOnce_thenRaisesDone() =
        runTest(dispatcher) {
            val flow = FakeConsentFlow(outcome = ConsentOutcome.Success)
            val store = InMemoryConsentSnapshotStore()
            val viewModel = vm(consentFlow = flow, store = store)
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            viewModel.onAnalyticsChange(true) // submit the flipped triple
            viewModel.onContinueClick()
            advanceUntilIdle()
            assertEquals(1, flow.submitInvocationCount)
            assertEquals(
                ConsentSnapshot(analytics = true, crash = true, adsPersonalization = false),
                store.read(),
                "the submitted triple is persisted to the durable snapshot",
            )
            assertTrue(viewModel.uiState.value.done, "Success raises the done one-shot")
            viewModel.onDoneHandled()
            assertFalse(viewModel.uiState.value.done, "the one-shot clears")
        }

    // #492 — "On decline the app MUST stop reporting for the session": the onboarding (and RootRouter
    // re-gate) submit applies the crash consent, not only the Settings path.
    @Test
    fun success_appliesTheSubmittedCrashConsent() =
        runTest(dispatcher) {
            val applied = mutableListOf<Boolean>()
            val viewModel =
                ConsentViewModel(
                    FakeConsentFlow(outcome = ConsentOutcome.Success),
                    InMemoryConsentSnapshotStore(),
                    onCrashConsentChanged = { applied += it },
                )
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            viewModel.onCrashChange(false)
            viewModel.onContinueClick()
            advanceUntilIdle()
            assertEquals(listOf(false), applied, "a decline is applied (→ CrashReportingController.stop)")
        }

    @Test
    fun failedSubmit_appliesNoCrashConsent() =
        runTest(dispatcher) {
            // Mirrors the snapshot: nothing is recorded, so the current session keeps its startup gate.
            val applied = mutableListOf<Boolean>()
            val viewModel =
                ConsentViewModel(
                    FakeConsentFlow(outcome = ConsentOutcome.RetryableError),
                    InMemoryConsentSnapshotStore(),
                    onCrashConsentChanged = { applied += it },
                )
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            viewModel.onCrashChange(false)
            viewModel.onContinueClick()
            advanceUntilIdle()
            assertTrue(applied.isEmpty())
        }

    @Test
    fun doubleTap_issuesExactlyOnePatch() =
        runTest(dispatcher) {
            val gate = CompletableDeferred<Unit>()
            val flow = FakeConsentFlow(outcome = ConsentOutcome.Success, gate = gate)
            val viewModel = vm(consentFlow = flow)
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            viewModel.onContinueClick() // suspends at the gate — inFlight = true
            advanceUntilIdle()
            assertEquals(ConsentCtaLabel.LOADING, viewModel.uiState.value.ctaLabel)
            assertFalse(viewModel.uiState.value.ctaEnabled)
            viewModel.onContinueClick() // guarded — no second PATCH
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(1, flow.submitInvocationCount)
        }

    @Test
    fun retryableError_writesNoSnapshot_andSurfacesTheSkip() =
        runTest(dispatcher) {
            val flow = FakeConsentFlow(outcome = ConsentOutcome.RetryableError)
            val store = InMemoryConsentSnapshotStore()
            val viewModel = vm(consentFlow = flow, store = store)
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            viewModel.onContinueClick()
            advanceUntilIdle()
            assertNull(store.read(), "a retryable error writes no snapshot")
            assertFalse(viewModel.uiState.value.done, "a retryable error does not route Home")
            assertTrue(viewModel.uiState.value.showSkip, "the non-trapping skip appears after a failed submit")
            assertEquals(ConsentBanner.RETRYABLE, viewModel.uiState.value.banner)
        }

    // ---- consent-read-reconcile: the entry consent read (display only) ----

    @Test
    fun theServerRead_isShownBeforeTheUserActs_andIsNeverPersisted() =
        runTest(dispatcher) {
            val store = InMemoryConsentSnapshotStore()
            val viewModel =
                vm(FakeConsentFlow(fetched = ConsentSnapshot(analytics = true, crash = false, adsPersonalization = true)), store)
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.analytics)
            assertFalse(viewModel.uiState.value.crash)
            assertTrue(viewModel.uiState.value.ads)
            assertNull(store.read())
        }

    @Test
    fun aReadAfterAToggle_isDiscarded_andAppliesNoCrashDecline() =
        runTest(dispatcher) {
            val readGate = CompletableDeferred<Unit>()
            val applied = mutableListOf<Boolean>()
            val viewModel =
                ConsentViewModel(
                    FakeConsentFlow(fetched = ConsentSnapshot(false, false, false), fetchGate = readGate),
                    InMemoryConsentSnapshotStore(),
                    onCrashConsentChanged = { applied += it },
                )
            backgroundScope.launch { viewModel.uiState.collect {} }
            viewModel.onAnalyticsChange(true)
            readGate.complete(Unit)
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.analytics)
            assertTrue(viewModel.uiState.value.crash)
            assertFalse(viewModel.uiState.value.ads)
            assertEquals(emptyList(), applied)
        }

    @Test
    fun aReadAfterAFailedContinue_isDiscarded() =
        runTest(dispatcher) {
            val readGate = CompletableDeferred<Unit>()
            val viewModel =
                vm(
                    FakeConsentFlow(
                        outcome = ConsentOutcome.RetryableError,
                        fetched = ConsentSnapshot(true, false, true),
                        fetchGate = readGate,
                    ),
                )
            backgroundScope.launch { viewModel.uiState.collect {} }
            viewModel.onContinueClick()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.showSkip) // the submit failed and the in-flight flag cleared
            readGate.complete(Unit)
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.analytics)
            assertTrue(viewModel.uiState.value.crash)
            assertFalse(viewModel.uiState.value.ads)
        }

    @Test
    fun aServerCrashDecline_isAppliedAtOnce_withoutASnapshotWrite() =
        runTest(dispatcher) {
            val store = InMemoryConsentSnapshotStore()
            val applied = mutableListOf<Boolean>()
            ConsentViewModel(
                FakeConsentFlow(fetched = ConsentSnapshot(analytics = false, crash = false, adsPersonalization = false)),
                store,
                onCrashConsentChanged = { applied += it },
            )
            advanceUntilIdle()
            assertEquals(listOf(false), applied)
            assertNull(store.read())
        }

    @Test
    fun aServerCrashConsent_changesNoCrashState() =
        runTest(dispatcher) {
            val applied = mutableListOf<Boolean>()
            ConsentViewModel(
                FakeConsentFlow(fetched = ConsentSnapshot(analytics = true, crash = true, adsPersonalization = false)),
                InMemoryConsentSnapshotStore(),
                onCrashConsentChanged = { applied += it },
            )
            advanceUntilIdle()
            assertEquals(emptyList(), applied)
        }

    @Test
    fun anUnavailableRead_keepsTheDefaults() =
        runTest(dispatcher) {
            val flow = FakeConsentFlow(fetched = null)
            val viewModel = vm(flow)
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            assertEquals(1, flow.fetchInvocationCount)
            assertFalse(viewModel.uiState.value.analytics)
            assertTrue(viewModel.uiState.value.crash)
            assertFalse(viewModel.uiState.value.ads)
        }
}
