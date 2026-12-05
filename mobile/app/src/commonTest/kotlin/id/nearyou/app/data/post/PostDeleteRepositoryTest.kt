package id.nearyou.app.data.post

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** `mobile-post-deletion` § "One shared post-deletion seam…": the real HTTP leg over a MockEngine. */
class PostDeleteRepositoryTest {
    private class Recorded(val method: HttpMethod, val path: String)

    private fun repository(
        recorded: MutableList<Recorded> = mutableListOf(),
        logged: MutableList<Int> = mutableListOf(),
        received: CompletableDeferred<Unit>? = null,
        gate: CompletableDeferred<Unit>? = null,
        respondWith: () -> HttpStatusCode = { HttpStatusCode.NoContent },
    ) = PostDeleteRepository(
        HttpClient(
            MockEngine { request ->
                recorded += Recorded(request.method, request.url.encodedPath)
                received?.complete(Unit)
                gate?.await()
                respond("", respondWith())
            },
        ),
        diagnosticLog = { logged += it },
    )

    @Test
    fun noContent_isDeleted_andKeepsTheIdMarked() =
        runTest {
            val recorded = mutableListOf<Recorded>()
            val repo = repository(recorded)
            assertEquals(PostDeleteOutcome.Deleted, repo.delete("p1"))
            assertEquals(HttpMethod.Delete, recorded.single().method)
            assertEquals("/api/v1/posts/p1", recorded.single().path)
            assertEquals(setOf("p1"), repo.deletedPostIds.value)
        }

    @Test
    fun aServerError_isNetworkError_unmarksTheId_andLogsOnlyTheStatus() =
        runTest {
            val logged = mutableListOf<Int>()
            val repo = repository(logged = logged, respondWith = { HttpStatusCode.InternalServerError })
            assertEquals(PostDeleteOutcome.NetworkError, repo.delete("p1"))
            assertTrue(repo.deletedPostIds.value.isEmpty(), "a failed delete un-marks the id")
            assertEquals(listOf(500), logged)
        }

    @Test
    fun aTransportFailure_isNetworkError_andUnmarksTheId() =
        runTest {
            val repo = repository(respondWith = { error("offline") })
            assertEquals(PostDeleteOutcome.NetworkError, repo.delete("p1"))
            assertTrue(repo.deletedPostIds.value.isEmpty())
        }

    @Test
    fun theIdIsMarkedWhileTheRequestIsInFlight() =
        runTest {
            val received = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val repo = repository(received = received, gate = gate)
            val pending = async { repo.delete("p1") }
            received.await()
            assertTrue("p1" in repo.deletedPostIds.value, "marked before the backend answers")
            gate.complete(Unit)
            assertEquals(PostDeleteOutcome.Deleted, pending.await())
            assertFalse(repo.deletedPostIds.value.isEmpty())
        }
}
