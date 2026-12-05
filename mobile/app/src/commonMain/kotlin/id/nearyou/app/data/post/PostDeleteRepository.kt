package id.nearyou.app.data.post

import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.coroutines.cancellation.CancellationException

/** The outcome of an own-post delete — exactly one member per response (no generic "failed" wildcard). */
sealed interface PostDeleteOutcome {
    data object Deleted : PostDeleteOutcome

    data object NetworkError : PostDeleteOutcome
}

/**
 * The single own-post delete seam (`mobile-post-deletion`): wraps `DELETE /api/v1/posts/{postId}` on
 * the shared bearer-authed [HttpClient] (`204` → [PostDeleteOutcome.Deleted]; any other status or a
 * transport failure → [PostDeleteOutcome.NetworkError]) and owns [deletedPostIds], the app-wide
 * "deleted in this process" fact every post-listing surface observes (docs/11 §2.3). A Koin `single`.
 *
 * The id is marked BEFORE the request (optimistic) and unmarked iff the outcome is `NetworkError`.
 * Callers run [delete] under `NonCancellable` (must-complete write), so a cancelled request is not a
 * path this seam handles. The `Auth` plugin owns the Bearer header + 401 refresh.
 *
 * PII discipline: [diagnosticLog] carries only the HTTP status — never the post id, content or author.
 */
class PostDeleteRepository internal constructor(
    // The one network leg — swapped only by tests, so the mark/unmark logic below is never faked.
    private val send: suspend (postId: String) -> HttpStatusCode,
    private val diagnosticLog: (status: Int) -> Unit = {},
) {
    constructor(
        client: HttpClient,
        diagnosticLog: (status: Int) -> Unit = {},
    ) : this({ postId -> client.delete("/api/v1/posts/$postId").status }, diagnosticLog)

    private val deleted = MutableStateFlow<Set<String>>(emptySet())

    /** Post ids deleted (or being deleted) in this app process; cleared on process death. */
    val deletedPostIds: StateFlow<Set<String>> = deleted.asStateFlow()

    suspend fun delete(postId: String): PostDeleteOutcome {
        deleted.update { it + postId }
        val outcome =
            try {
                val status = send(postId)
                if (status == HttpStatusCode.NoContent) {
                    PostDeleteOutcome.Deleted
                } else {
                    diagnosticLog(status.value)
                    PostDeleteOutcome.NetworkError
                }
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Throwable) {
                PostDeleteOutcome.NetworkError
            }
        if (outcome == PostDeleteOutcome.NetworkError) deleted.update { it - postId }
        return outcome
    }
}
