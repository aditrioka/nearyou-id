package id.nearyou.app.screens.settings

import androidx.lifecycle.ViewModelStore
import id.nearyou.app.consent.ConsentOutcome
import id.nearyou.app.consent.ConsentReconciler
import id.nearyou.app.consent.FakeConsentFlow
import id.nearyou.app.data.consent.ConsentSnapshot
import id.nearyou.app.data.consent.InMemoryConsentSnapshotStore
import id.nearyou.app.data.consent.V2_DEFAULT_CONSENT
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Unit coverage of [ConsentSettingsViewModel] — snapshot seeding, the server reconcile, and submit. Pins:
 * no-snapshot seeds the V2 defaults (analytics OFF, crash ON, ads OFF); a present snapshot seeds the toggles;
 * a server read replaces the seed (toggles + snapshot + crash gate) only while the user has not acted, and a
 * V2-default read never fills an empty snapshot (the re-gate flag); a successful submit updates the snapshot
 * AND a freshly-reconstructed VM from the SAME store seeds from it; a `401` surfaces TokenInvalid.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ConsentSettingsViewModelTest {
    @BeforeTest
    fun setMainDispatcher() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    // uiState is stateIn(WhileSubscribed): keep a subscriber so `.value` tracks the VM state.
    private val collectors = CoroutineScope(UnconfinedTestDispatcher())

    @AfterTest
    fun resetMainDispatcher() {
        collectors.cancel()
        Dispatchers.resetMain()
    }

    // Production shares ONE reconciler (Koin single) across screens and sign-in; a test passes one to share it.
    private fun newVm(
        flow: FakeConsentFlow,
        store: InMemoryConsentSnapshotStore,
        reconciler: ConsentReconciler? = null,
        onCrashConsentChanged: (Boolean) -> Unit = {},
    ) = ConsentSettingsViewModel(flow, store, reconciler ?: ConsentReconciler(flow, store, onCrashConsentChanged))
        .also { v -> collectors.launch { v.uiState.collect {} } }

    private fun ConsentSettingsViewModel.toggles() =
        uiState.value.let { ConsentSnapshot(analytics = it.analytics, crash = it.crash, adsPersonalization = it.ads) }

    @Test
    fun `no snapshot and an unavailable read seed the V2 defaults and write nothing`() {
        val store = InMemoryConsentSnapshotStore()
        val vm = newVm(FakeConsentFlow(), store)
        assertEquals(V2_DEFAULT_CONSENT, vm.toggles())
        assertNull(store.read())
    }

    @Test
    fun `a present snapshot seeds the toggles`() {
        val store = InMemoryConsentSnapshotStore()
        store.write(ConsentSnapshot(analytics = true, crash = true, adsPersonalization = false))
        val vm = newVm(FakeConsentFlow(), store)
        assertEquals(ConsentSnapshot(analytics = true, crash = true, adsPersonalization = false), vm.toggles())
    }

    @Test
    fun `the server read replaces the seed and the snapshot and the crash gate when the user has not acted`() {
        val server = ConsentSnapshot(analytics = true, crash = false, adsPersonalization = true)
        val store = InMemoryConsentSnapshotStore().apply { write(V2_DEFAULT_CONSENT) }
        val applied = mutableListOf<Boolean>()
        val vm = newVm(FakeConsentFlow(fetched = server), store, onCrashConsentChanged = { applied += it })
        assertEquals(server, vm.toggles())
        assertEquals(server, store.read())
        assertEquals(listOf(false), applied)
    }

    @Test
    fun `a V2-default read shows the defaults but does not fill an empty snapshot`() {
        val store = InMemoryConsentSnapshotStore()
        val vm = newVm(FakeConsentFlow(fetched = V2_DEFAULT_CONSENT), store)
        assertEquals(V2_DEFAULT_CONSENT, vm.toggles())
        assertNull(store.read())
    }

    @Test
    fun `a read that resolves after a toggle change is discarded`() {
        val seed = V2_DEFAULT_CONSENT
        val store = InMemoryConsentSnapshotStore().apply { write(seed) }
        val readGate = CompletableDeferred<Unit>()
        val applied = mutableListOf<Boolean>()
        val vm =
            newVm(
                FakeConsentFlow(fetched = ConsentSnapshot(false, false, true), fetchGate = readGate),
                store,
                onCrashConsentChanged = { applied += it },
            )
        vm.setAnalytics(true)
        readGate.complete(Unit)
        assertEquals(ConsentSnapshot(analytics = true, crash = true, adsPersonalization = false), vm.toggles())
        assertEquals(seed, store.read())
        assertEquals(emptyList(), applied)
    }

    @Test
    fun `a read that resolves after a failed save is discarded`() {
        val store = InMemoryConsentSnapshotStore().apply { write(V2_DEFAULT_CONSENT) }
        val readGate = CompletableDeferred<Unit>()
        val applied = mutableListOf<Boolean>()
        val vm =
            newVm(
                FakeConsentFlow(
                    outcome = ConsentOutcome.RetryableError,
                    fetched = ConsentSnapshot(true, false, true),
                    fetchGate = readGate,
                ),
                store,
                onCrashConsentChanged = { applied += it },
            )
        vm.save()
        assertEquals(false, vm.uiState.value.inFlight) // the in-flight flag cleared; the guard must stay sticky
        readGate.complete(Unit)
        assertEquals(V2_DEFAULT_CONSENT, vm.toggles())
        assertEquals(V2_DEFAULT_CONSENT, store.read())
        assertEquals(emptyList(), applied) // neither the failed save nor the late read touched the crash gate
    }

    @Test
    fun `a read that resolves after a successful save does not clobber it`() {
        val store = InMemoryConsentSnapshotStore().apply { write(V2_DEFAULT_CONSENT) }
        val readGate = CompletableDeferred<Unit>()
        val applied = mutableListOf<Boolean>()
        val vm =
            newVm(
                FakeConsentFlow(outcome = ConsentOutcome.Success, fetched = ConsentSnapshot(false, false, false), fetchGate = readGate),
                store,
                onCrashConsentChanged = { applied += it },
            )
        vm.setAnalytics(true)
        vm.save()
        readGate.complete(Unit)
        val saved = ConsentSnapshot(analytics = true, crash = true, adsPersonalization = false)
        assertEquals(saved, vm.toggles())
        assertEquals(saved, store.read())
        assertEquals(listOf(true), applied, "only the save applied the crash gate; the late read did not")
    }

    @Test
    fun `a successful submit updates the snapshot and a reconstructed VM seeds from it`() {
        val store = InMemoryConsentSnapshotStore()
        val first = newVm(FakeConsentFlow(outcome = ConsentOutcome.Success), store)
        first.setAnalytics(true)
        first.setCrash(true)
        first.setAds(false)
        first.save()
        assertEquals(ConsentSnapshot(analytics = true, crash = true, adsPersonalization = false), store.read())

        // A SECOND VM constructed from the SAME store (simulating a later Settings re-entry / restart).
        val second = newVm(FakeConsentFlow(), store)
        assertEquals(ConsentSnapshot(analytics = true, crash = true, adsPersonalization = false), second.toggles())
    }

    @Test
    fun `submit forwards the current toggle triple to the flow`() {
        val flow = FakeConsentFlow(outcome = ConsentOutcome.Success)
        val vm = newVm(flow, InMemoryConsentSnapshotStore())
        vm.setAnalytics(true)
        vm.setCrash(false)
        vm.setAds(true)
        vm.save()
        assertEquals(Triple(true, false, true), flow.lastSubmitted)
    }

    @Test
    fun `a double save while one is in flight issues exactly one PATCH`() {
        val gate = CompletableDeferred<Unit>()
        val flow = FakeConsentFlow(outcome = ConsentOutcome.Success, gate = gate)
        val vm = newVm(flow, InMemoryConsentSnapshotStore())
        vm.save()
        vm.save()
        gate.complete(Unit)
        assertEquals(1, flow.submitInvocationCount)
    }

    @Test
    fun `a 401 submit surfaces TokenInvalid and does not write the snapshot`() {
        val store = InMemoryConsentSnapshotStore()
        val vm = newVm(FakeConsentFlow(outcome = ConsentOutcome.TokenInvalid), store)
        vm.save()
        assertEquals(ConsentOutcome.TokenInvalid, vm.uiState.value.outcome)
        assertNull(store.read())
    }

    @Test
    fun aShownSuccessIsCleared_andTheNextSaveReportsItAgain() {
        val vm = newVm(FakeConsentFlow(outcome = ConsentOutcome.Success), InMemoryConsentSnapshotStore())
        repeat(2) {
            vm.save()
            assertEquals(ConsentOutcome.Success, vm.uiState.value.outcome)
            vm.onSuccessShown()
            assertNull(vm.uiState.value.outcome)
        }
    }

    // Left and re-entered while the first save hangs: the repository refuses the second one, and nothing was sent.
    @Test
    fun aSaveRefusedBecauseAnotherOneIsRunning_isReportedAsAnError() {
        val store = InMemoryConsentSnapshotStore()
        val vm = newVm(FakeConsentFlow(outcome = ConsentOutcome.Cancelled), store)
        vm.save()
        assertEquals(ConsentOutcome.RetryableError, vm.uiState.value.outcome)
        assertNull(store.read())
    }

    @Test
    fun onSuccessShown_keepsAnError() {
        val vm = newVm(FakeConsentFlow(outcome = ConsentOutcome.RetryableError), InMemoryConsentSnapshotStore())
        vm.save()
        vm.onSuccessShown()
        assertEquals(ConsentOutcome.RetryableError, vm.uiState.value.outcome)
    }

    @Test
    fun `a failed submit does not update the snapshot`() {
        val store = InMemoryConsentSnapshotStore()
        val vm = newVm(FakeConsentFlow(outcome = ConsentOutcome.RetryableError), store)
        vm.setAnalytics(true)
        vm.save()
        assertNull(store.read())
    }

    @Test
    fun `a successful submit applies the new crash consent immediately`() {
        // mobile-crash-reporting — declining crash on a successful save must apply at once (the screen
        // wires onCrashConsentChanged to CrashReportingController::applyConsent → close).
        val applied = mutableListOf<Boolean>()
        val vm =
            newVm(
                FakeConsentFlow(outcome = ConsentOutcome.Success),
                InMemoryConsentSnapshotStore(),
                onCrashConsentChanged = { applied += it },
            )
        vm.setCrash(false)
        vm.save()
        assertEquals(listOf(false), applied)
    }

    @Test
    fun `a failed submit does not apply the crash consent`() {
        val applied = mutableListOf<Boolean>()
        val vm =
            newVm(
                FakeConsentFlow(outcome = ConsentOutcome.RetryableError),
                InMemoryConsentSnapshotStore(),
                onCrashConsentChanged = { applied += it },
            )
        vm.setCrash(false)
        vm.save()
        assertEquals(emptyList(), applied)
    }

    @Test
    fun aSaveInFlightWhenSettingsIsLeft_stillCompletes_andMirrorsTheTriple() {
        val gate = CompletableDeferred<Unit>()
        val flow = FakeConsentFlow(outcome = ConsentOutcome.Success, gate = gate)
        val store = InMemoryConsentSnapshotStore()
        val applied = mutableListOf<Boolean>()
        val vm = newVm(flow, store) { applied += it }
        vm.setCrash(false)
        vm.save()
        // The Nav3 pop: clearing the store the VM lives in runs onCleared → cancels viewModelScope mid-PATCH.
        ViewModelStore().apply {
            put("consentSettings", vm)
            clear()
        }
        gate.complete(Unit)
        assertEquals(ConsentSnapshot(analytics = false, crash = false, adsPersonalization = false), store.read())
        assertEquals(listOf(false), applied)
    }

    @Test
    fun aSaveThatLandsAfterANewSessionStarted_doesNotMirrorOntoTheNewAccount() {
        val gate = CompletableDeferred<Unit>()
        val flow = FakeConsentFlow(outcome = ConsentOutcome.Success, gate = gate)
        val store = InMemoryConsentSnapshotStore()
        val applied = mutableListOf<Boolean>()
        val reconciler = ConsentReconciler(flow, store) { applied += it }
        val vm = newVm(flow, store, reconciler)
        vm.setCrash(false)
        vm.save()
        // Logout + sign-in as account B while A's PATCH hangs: the session start clears the mirror, B's read fills it.
        reconciler.clear()
        val accountB = ConsentSnapshot(analytics = true, crash = true, adsPersonalization = true)
        store.write(accountB)
        gate.complete(Unit)
        assertEquals(accountB, store.read())
        assertEquals(emptyList(), applied)
    }

    @Test
    fun aReadAnsweredBeforeAnotherScreensSaveLanded_isDiscarded() {
        val fetchGate = CompletableDeferred<Unit>()
        val store = InMemoryConsentSnapshotStore()
        val stale = ConsentSnapshot(analytics = true, crash = true, adsPersonalization = true)
        val reconciler = ConsentReconciler(FakeConsentFlow(fetched = stale, fetchGate = fetchGate), store) {}
        // A re-entered Settings instance whose read is in flight while the earlier instance's save lands.
        newVm(FakeConsentFlow(), store, reconciler)
        val saver = newVm(FakeConsentFlow(outcome = ConsentOutcome.Success), store, reconciler)
        saver.setCrash(false)
        saver.save()
        fetchGate.complete(Unit)
        assertEquals(ConsentSnapshot(analytics = false, crash = false, adsPersonalization = false), store.read())
    }
}
