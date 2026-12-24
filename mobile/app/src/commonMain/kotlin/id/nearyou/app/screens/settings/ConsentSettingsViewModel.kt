package id.nearyou.app.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.nearyou.app.consent.ConsentFlow
import id.nearyou.app.consent.ConsentOutcome
import id.nearyou.app.consent.ConsentReconciler
import id.nearyou.app.data.consent.ConsentSnapshot
import id.nearyou.app.data.consent.ConsentSnapshotStore
import id.nearyou.app.data.consent.V2_DEFAULT_CONSENT
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/** The consent Settings screen state: the three toggles, the last submit outcome, the in-flight flag. */
data class ConsentSettingsUiState(
    val analytics: Boolean,
    val crash: Boolean,
    val ads: Boolean,
    val outcome: ConsentOutcome? = null,
    val inFlight: Boolean = false,
)

/**
 * `ConsentSettingsRoute`-scoped ViewModel for the Settings › "Privasi & data" sub-screen (docs/11 §2.2: ONE
 * [uiState] via `stateIn`). The first frame comes from the device-local [ConsentSnapshotStore] (the last
 * server-acknowledged triple) or — when no snapshot exists — the **V2 column defaults: analytics OFF, crash
 * ON, ads OFF**. It then reconciles from the server (`GET /api/v1/user/consent`, `consent-read-reconcile`):
 * while the user has not touched a toggle or saved, the read replaces the toggles, the snapshot and the crash
 * gate, so a change made on another device shows here; once the user acts, a late read is discarded.
 *
 * Submits via the REUSED [ConsentFlow] (`PATCH /api/v1/user/consent` — NO second consent path); on `200`
 * writes the submitted triple to the snapshot store so a later re-entry seeds from it. The double-submit
 * guard is twofold: the `inFlight` flag here AND the `ConsentRepository`'s `Mutex` (returns `Cancelled` on a
 * concurrent call) — so a rapid double-tap issues exactly one `PATCH`.
 */
class ConsentSettingsViewModel(
    private val flow: ConsentFlow,
    snapshotStore: ConsentSnapshotStore,
    // The app-wide reconciler (Koin single): it mirrors the read or the save to the snapshot AND applies the
    // `crash` value at once (mobile-crash-reporting, docs/06 § Enforcement "toggles apply immediately"), and its
    // generation lets a save outlive this screen without landing on another account's mirror.
    private val reconciler: ConsentReconciler,
) : ViewModel() {
    private data class VmState(
        val toggles: ConsentSnapshot,
        val outcome: ConsentOutcome? = null,
        val inFlight: Boolean = false,
        // Any toggle change or save — after that a server read must not move the switches or the snapshot.
        val touched: Boolean = false,
    )

    private val state =
        MutableStateFlow(
            VmState(
                toggles = snapshotStore.read() ?: V2_DEFAULT_CONSENT,
            ),
        )

    val uiState: StateFlow<ConsentSettingsUiState> =
        state
            .map { it.toUiState() }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), state.value.toUiState())

    private fun VmState.toUiState() =
        ConsentSettingsUiState(
            analytics = toggles.analytics,
            crash = toggles.crash,
            ads = toggles.adsPersonalization,
            outcome = outcome,
            inFlight = inFlight,
        )

    init {
        viewModelScope.launch {
            // The guard is evaluated after the read on the main-confined scope, so it and the toggle update
            // below see the same state — a save that started while the read was in flight wins.
            reconciler
                .reconcile { !state.value.touched }
                ?.let { server -> state.update { it.copy(toggles = server) } }
        }
    }

    fun setAnalytics(value: Boolean) = state.update { it.copy(toggles = it.toggles.copy(analytics = value), touched = true) }

    fun setCrash(value: Boolean) = state.update { it.copy(toggles = it.toggles.copy(crash = value), touched = true) }

    fun setAds(value: Boolean) = state.update { it.copy(toggles = it.toggles.copy(adsPersonalization = value), touched = true) }

    /** The screen took over the [ConsentOutcome.Success] message: cleared, so it shows once and the next save shows it again. */
    fun onSuccessShown() = state.update { if (it.outcome == ConsentOutcome.Success) it.copy(outcome = null) else it }

    fun save() {
        if (state.value.inFlight) return
        state.update { it.copy(inFlight = true, touched = true) }
        val submitted = state.value.toggles
        val generation = reconciler.generation()
        viewModelScope.launch {
            try {
                // docs/11 §2.2 must-complete write: leaving Settings mid-PATCH must not abort it, nor skip mirroring
                // the acknowledged triple to the snapshot + crash gate (non-suspending, so they share the block).
                val result =
                    withContext(NonCancellable) {
                        flow.submitConsent(submitted.analytics, submitted.crash, submitted.adsPersonalization).also { r ->
                            if (r == ConsentOutcome.Success) reconciler.mirrorSubmitted(submitted, since = generation)
                        }
                    }
                // Cancelled: an earlier visit's save still holds the repository's lock, so this one sent nothing. The user
                // must hear that it was not saved.
                state.update { it.copy(outcome = if (result == ConsentOutcome.Cancelled) ConsentOutcome.RetryableError else result) }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } finally {
                state.update { it.copy(inFlight = false) }
            }
        }
    }
}
