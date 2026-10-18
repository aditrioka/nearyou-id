package id.nearyou.app.consent

import id.nearyou.app.data.consent.ConsentSnapshot
import id.nearyou.app.data.consent.ConsentSnapshotStore
import id.nearyou.app.data.consent.V2_DEFAULT_CONSENT

/**
 * Mirrors the account's server consent onto the device (`consent-read-reconcile`): reads
 * `GET /api/v1/user/consent`, writes the triple to the durable [ConsentSnapshotStore], and applies the
 * `crash` value at once ([onCrashConsentChanged] → `CrashReportingController.applyConsent`). Run on sign-in
 * (by `AuthRepository`) and on consent-Settings entry, so a returning account on a new device honors its
 * server-side choices instead of the V2 defaults.
 *
 * The snapshot doubles as the RootRouter re-gate's "consent confirmed on this device" flag, and the server
 * cannot tell never-confirmed V2 defaults from confirmed ones. So a V2-default read is NOT written into an
 * empty mirror — the gating is identical to "no snapshot" (analytics/ads off, crash on) and the re-gate stays
 * pending for a never-confirmed account. Same reason the RootRouter itself never reconciles.
 */
class ConsentReconciler(
    private val flow: ConsentFlow,
    private val store: ConsentSnapshotStore,
    private val onCrashConsentChanged: (Boolean) -> Unit,
) {
    /**
     * Returns the server triple, or `null` when the read was unavailable or [isStillWanted] turned false
     * while it was in flight. The guard is re-checked AFTER the suspension (nothing below it suspends) so a
     * stale read never clobbers a newer local save.
     */
    suspend fun reconcile(isStillWanted: () -> Boolean = { true }): ConsentSnapshot? {
        val server = flow.fetchConsent() ?: return null
        if (!isStillWanted()) return null
        if (server != V2_DEFAULT_CONSENT || store.read() != null) store.write(server)
        onCrashConsentChanged(server.crash)
        return server
    }

    /** A new session starts (sign-in / sign-up): consent is per account, so the previous mirror is dropped. */
    fun clear() = store.clear()
}
