package id.nearyou.app.data.post

import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred

/**
 * A REAL [PostDeleteRepository] whose only swapped part is the network leg (`send`), which runs on
 * the caller's (test) dispatcher — so the mark-before / unmark-on-failure logic every VM test relies
 * on is the production code. [gate] (when set) holds the DELETE in flight until completed;
 * [requests] records each requested post id; [offline] makes the leg throw (a transport failure).
 */
class FakePostDeleteBackend(
    var status: HttpStatusCode = HttpStatusCode.NoContent,
) {
    var gate: CompletableDeferred<Unit>? = null
    var offline: Boolean = false
    val requests = mutableListOf<String>()

    val repository =
        PostDeleteRepository(
            send = { postId ->
                requests += postId
                gate?.await()
                if (offline) error("offline")
                status
            },
        )
}
