package id.nearyou.app.data.profile

import kotlinx.coroutines.CompletableDeferred

/** commonTest [ProfileEditFlow] fake: answers [outcome], records calls, and can hold a save on [saveGate]. */
class FakeProfileEditFlow(
    var outcome: ProfileEditOutcome = ProfileEditOutcome.Saved("Raka P", "Penyuka kopi"),
) : ProfileEditFlow {
    var saveCalls = 0
    var lastDisplayName: String? = null
    var lastBio: String? = null

    /** When set, [save] suspends until it completes — keeps a save in flight for double-tap tests. */
    var saveGate: CompletableDeferred<Unit>? = null

    override suspend fun save(
        displayName: String,
        bio: String,
    ): ProfileEditOutcome {
        saveCalls++
        lastDisplayName = displayName
        lastBio = bio
        saveGate?.await()
        return outcome
    }
}
