package id.nearyou.app.data.profile

import id.nearyou.app.timeline.GlobalPostDto
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.Serializable
import kotlin.coroutines.cancellation.CancellationException

/**
 * The profile list page (`profile-post-lists`): `posts` in the shipped Global post wire ([GlobalPostDto],
 * reused, NOT re-declared) + a bare camelCase `nextCursor` (absent on the last page). No `upsell`: the
 * profile lists are not rate-limited.
 */
@Serializable
data class ProfilePostsResponseDto(
    val posts: List<GlobalPostDto>,
    val nextCursor: String? = null,
)

/**
 * Low-level result of a profile list read. A non-2xx is a VALUE carrying the status + best-effort
 * `error.code` (read only to tell `403 profile_private` from the auth-boundary `403 account_*`).
 */
sealed interface ProfilePostsApiResult {
    data class Success(val body: ProfilePostsResponseDto) : ProfilePostsApiResult

    data class HttpError(val status: Int, val errorCode: String?) : ProfilePostsApiResult

    data class NetworkError(val cause: Throwable) : ProfilePostsApiResult
}

@Serializable
private data class ProfilePostsErrorBody(val error: ProfilePostsErrorDetail)

@Serializable
private data class ProfilePostsErrorDetail(val code: String? = null)

/**
 * Thin wrapper over the shared bearer-authed [HttpClient] for `GET /api/v1/users/{id}/posts` and
 * `GET /api/v1/user/liked-posts`. The `Auth` plugin attaches the token and owns 401 refresh; NO
 * `X-Session-Id` (not session-soft-capped). MUST NOT log bodies, user ids or coordinates.
 */
class ProfilePostsApiClient(
    private val client: HttpClient,
) {
    suspend fun fetchUserPosts(
        userId: String,
        cursor: String?,
    ): ProfilePostsApiResult = fetch("/api/v1/users/$userId/posts", cursor)

    suspend fun fetchLikedPosts(cursor: String?): ProfilePostsApiResult = fetch("/api/v1/user/liked-posts", cursor)

    private suspend fun fetch(
        path: String,
        cursor: String?,
    ): ProfilePostsApiResult {
        val response: HttpResponse =
            try {
                client.get(path) { cursor?.let { parameter("cursor", it) } }
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Throwable) {
                return ProfilePostsApiResult.NetworkError(cause)
            }
        if (response.status == HttpStatusCode.OK) {
            return try {
                ProfilePostsApiResult.Success(response.body<ProfilePostsResponseDto>())
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Throwable) {
                // A 200 whose body fails to parse is a contract failure, not a Loaded.
                ProfilePostsApiResult.NetworkError(cause)
            }
        }
        val errorCode =
            try {
                response.body<ProfilePostsErrorBody>().error.code
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Throwable) {
                null
            }
        return ProfilePostsApiResult.HttpError(status = response.status.value, errorCode = errorCode)
    }
}
