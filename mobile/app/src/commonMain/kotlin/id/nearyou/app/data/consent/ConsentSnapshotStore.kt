package id.nearyou.app.data.consent

/**
 * The account's last server-acknowledged analytics-consent triple, mirrored on the device for the
 * synchronous consumers (crash startup gate, analytics/ads gates, RootRouter re-gate, Settings first frame).
 * Written with the submitted triple once its `PATCH` returns `200` (the server stores exactly that full object),
 * or from the `GET /api/v1/user/consent` read (`ConsentReconciler`).
 */
data class ConsentSnapshot(
    val analytics: Boolean,
    val crash: Boolean,
    val adsPersonalization: Boolean,
)

/** The `users.analytics_consent` V2 column default (docs/06): analytics OFF, crash ON, ads OFF. */
val V2_DEFAULT_CONSENT = ConsentSnapshot(analytics = false, crash = true, adsPersonalization = false)

/**
 * Read/write contract for the consent snapshot (`mobile-settings` § "Consent settings initialize from
 * the last-submitted snapshot"). [read] returns `null` when no server-acknowledged triple is mirrored —
 * a fresh install, a new session, or a never-confirmed account — and the caller falls back to the V2
 * column defaults (analytics OFF, crash ON, ads OFF).
 */
interface ConsentSnapshotStore {
    fun read(): ConsentSnapshot?

    fun write(snapshot: ConsentSnapshot)

    /** Forget the snapshot when a new session starts — consent is per account, so it must not carry over. */
    fun clear()
}

/**
 * The durable production binding (`mobile-amplitude-analytics`, resolving issue
 * [#198](https://github.com/aditrioka/nearyou-id/issues/198)): the snapshot persists across process
 * death so a consumer reading it (the analytics tracker, the crash gate) honors the user's last
 * server-acknowledged choice on every cold start. Platform actuals (consent flags are non-secret, so
 * plain key-value storage — no encryption — synchronous to match this interface):
 *  - androidMain: `SharedPreferences` (a `Context`-scoped private prefs file).
 *  - iosMain: `NSUserDefaults` (standard defaults).
 *
 * No constructor is declared here — construction happens only in the per-platform Koin `platformModule`
 * (android passes `androidContext()`; iOS is no-arg), so commonMain never instantiates it (the
 * `SecureTokenStore` expect/actual precedent, design D2). `InMemoryConsentSnapshotStore` remains the
 * test double.
 */
expect class DurableConsentSnapshotStore : ConsentSnapshotStore {
    override fun read(): ConsentSnapshot?

    override fun write(snapshot: ConsentSnapshot)

    override fun clear()
}

/**
 * Process-lifetime in-memory binding — the **test double** (commonTest substitutes it for the platform
 * [DurableConsentSnapshotStore] so consent/settings projections can be exercised without a platform
 * store). It survives ViewModel reconstruction within a process but NOT process death; production uses
 * the durable expect/actual binding above.
 */
class InMemoryConsentSnapshotStore : ConsentSnapshotStore {
    private var snapshot: ConsentSnapshot? = null

    override fun read(): ConsentSnapshot? = snapshot

    override fun write(snapshot: ConsentSnapshot) {
        this.snapshot = snapshot
    }

    override fun clear() {
        snapshot = null
    }
}
