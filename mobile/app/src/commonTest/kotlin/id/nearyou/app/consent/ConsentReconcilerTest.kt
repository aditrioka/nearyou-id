package id.nearyou.app.consent

import id.nearyou.app.data.consent.ConsentSnapshot
import id.nearyou.app.data.consent.InMemoryConsentSnapshotStore
import id.nearyou.app.data.consent.V2_DEFAULT_CONSENT
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * [ConsentReconciler] — the one place a server consent read becomes device state: write the snapshot, apply
 * the crash gate; nothing on an unavailable read or a withdrawn guard; never a V2-default read into an empty
 * mirror (the re-gate flag); `clear()` drops the mirror at session start.
 */
class ConsentReconcilerTest {
    private val server = ConsentSnapshot(analytics = true, crash = false, adsPersonalization = true)

    private class Harness(
        fetched: ConsentSnapshot?,
        fetchGate: CompletableDeferred<Unit>? = null,
    ) {
        val store = InMemoryConsentSnapshotStore()
        val applied = mutableListOf<Boolean>()
        val reconciler = ConsentReconciler(FakeConsentFlow(fetched = fetched, fetchGate = fetchGate), store) { applied += it }
    }

    @Test
    fun aSuccessfulRead_writesTheSnapshot_andAppliesTheCrashValue() =
        runTest {
            val h = Harness(server)
            assertEquals(server, h.reconciler.reconcile())
            assertEquals(server, h.store.read())
            assertEquals(listOf(false), h.applied)
        }

    @Test
    fun anUnavailableRead_changesNothing() =
        runTest {
            val h = Harness(null)
            h.store.write(V2_DEFAULT_CONSENT)
            assertNull(h.reconciler.reconcile())
            assertEquals(V2_DEFAULT_CONSENT, h.store.read())
            assertEquals(emptyList(), h.applied)
        }

    @Test
    fun aSessionStartDuringTheRead_discardsIt() =
        runTest {
            // The previous account's read (e.g. a Settings entry) is still in flight when the next sign-in clears.
            val readGate = CompletableDeferred<Unit>()
            val h = Harness(server, readGate)
            val result = async { h.reconciler.reconcile() }
            testScheduler.runCurrent()
            h.reconciler.clear()
            readGate.complete(Unit)
            assertNull(result.await())
            assertNull(h.store.read())
            assertEquals(emptyList(), h.applied)
        }

    @Test
    fun aMirroredSave_isWritten_unlessASessionStartedSince() {
        val h = Harness(null)
        h.reconciler.mirrorSubmitted(server, since = h.reconciler.generation())
        assertEquals(server, h.store.read())
        assertEquals(listOf(false), h.applied)

        val before = h.reconciler.generation()
        h.reconciler.clear()
        h.reconciler.mirrorSubmitted(V2_DEFAULT_CONSENT, since = before)
        assertNull(h.store.read())
        assertEquals(listOf(false), h.applied)
    }

    @Test
    fun aGuardWithdrawnDuringTheRead_changesNothing() =
        runTest {
            val readGate = CompletableDeferred<Unit>()
            val h = Harness(server, readGate)
            var wanted = true
            val result = async { h.reconciler.reconcile { wanted } }
            testScheduler.runCurrent() // the read is now suspended on the gate, with the guard still true
            wanted = false // e.g. the user saved while the read was in flight
            readGate.complete(Unit)
            assertNull(result.await())
            assertNull(h.store.read())
            assertEquals(emptyList(), h.applied)
        }

    @Test
    fun aV2DefaultRead_isNotWrittenIntoAnEmptyMirror_butIsApplied() =
        runTest {
            val h = Harness(V2_DEFAULT_CONSENT)
            assertEquals(V2_DEFAULT_CONSENT, h.reconciler.reconcile())
            assertNull(h.store.read())
            assertEquals(listOf(true), h.applied)
        }

    @Test
    fun aV2DefaultRead_overwritesANonEmptyMirror() =
        runTest {
            val h = Harness(V2_DEFAULT_CONSENT)
            h.store.write(server)
            h.reconciler.reconcile()
            assertEquals(V2_DEFAULT_CONSENT, h.store.read())
        }

    @Test
    fun clear_dropsTheMirror() {
        val h = Harness(null)
        h.store.write(server)
        h.reconciler.clear()
        assertNull(h.store.read())
    }
}
