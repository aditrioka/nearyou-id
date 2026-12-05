package id.nearyou.app.consent

import id.nearyou.app.data.consent.ConsentSnapshot
import id.nearyou.app.data.consent.ConsentSnapshotStore
import id.nearyou.app.data.consent.V2_DEFAULT_CONSENT

/**
 * Mirrors the account's server consent onto the device (`consent-read-reconcile`): reads
 * `GET /api/v1/user/consent`, writes the triple to the durable [ConsentSnapshotStore], and applies the
 * `crash` value at once ([onCrashConsentChanged] → `CrashReportingController.applyConsent`). Run at session start
 * (`AuthRepository` sign-in and the debug test-login activities) and on consent-Settings entry, so a returning
 * account on a new device honors its server-side choices instead of the V2 defaults.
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
    // Bumped when a session starts ([clear]) and when a save is mirrored ([mirrorSubmitted]), so a read or a
    // save that began under an older generation is stale: a read answered before another screen's save
    // committed, or a save from a signed-out account landing after the next account's sign-in.
    // ponytail: a plain Int — every caller is main-confined (ViewModel scopes, sign-in, test-login's runBlocking).
    private var generation = 0

    /** Taken by a saver before its PATCH and handed back to [mirrorSubmitted]. */
    fun generation(): Int = generation

    /**
     * Returns the server triple, or `null` when the read was unavailable, or [isStillWanted] turned false or
     * a session start / save happened while it was in flight. Both guards are re-checked AFTER the suspension
     * (nothing below it suspends) so a stale read never clobbers a newer local save.
     */
    suspend fun reconcile(isStillWanted: () -> Boolean = { true }): ConsentSnapshot? {
        val started = generation
        val server = flow.fetchConsent() ?: return null
        if (!isStillWanted() || generation != started) return null
        if (server != V2_DEFAULT_CONSENT || store.read() != null) store.write(server)
        onCrashConsentChanged(server.crash)
        return server
    }

    /**
     * Mirrors a `200`-acknowledged save to the snapshot and the crash gate — unless a new session started
     * since [since] (a [generation] taken before the PATCH): that mirror now belongs to another account.
     */
    fun mirrorSubmitted(
        submitted: ConsentSnapshot,
        since: Int,
    ) {
        if (generation != since) return
        generation++
        store.write(submitted)
        onCrashConsentChanged(submitted.crash)
    }

    /** A new session starts (sign-in / sign-up): consent is per account, so the previous mirror is dropped. */
    fun clear() {
        generation++
        store.clear()
    }
}
