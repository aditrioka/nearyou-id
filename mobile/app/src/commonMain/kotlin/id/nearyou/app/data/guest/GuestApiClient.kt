package id.nearyou.app.data.guest

import id.nearyou.app.timeline.UpsellDto
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class GuestSessionDto(
    @SerialName("guest_token") val guestToken: String,
)

/** Mirrors the backend `GuestPostDto`: no author id, coordinates, like state or photo on the guest wire. */
@Serializable
data class GuestPostDto(
    val id: String,
    val authorUsername: String,
    val authorDisplayName: String,
    // content-author-premium: whether the author shows the Premium badge, BARE camelCase on the wire.
    val authorIsPremium: Boolean = false,
    val content: String,
    @SerialName("city_name") val cityName: String,
    val createdAt: String,
    @SerialName("reply_count") val replyCount: Int,
    // post-likes: the public like count. Null = the server did not send it (an older one), so "not known", never 0.
    @SerialName("like_count") val likeCount: Int? = null,
    val editedAt: String? = null,
)

@Serializable
data class GuestTimelineDto(
    val posts: List<GuestPostDto>,
    val upsell: UpsellDto? = null,
)

/** A non-2xx status and a transport failure are values, never thrown. */
sealed interface GuestApiResult<out T> {
    data class Success<T>(val body: T) : GuestApiResult<T>

    data class HttpError(val status: Int) : GuestApiResult<Nothing>

    data class NetworkError(val cause: Throwable) : GuestApiResult<Nothing>
}

/**
 * The two guest endpoints (`mobile-guest-browse`). [client] must come from
 * `HttpClientFactory.createUnauthenticated`: without the bearer plugin a guest call can neither carry an
 * account token nor end a session on a 401.
 */
class GuestApiClient(
    private val client: HttpClient,
) {
    suspend fun createSession(): GuestApiResult<GuestSessionDto> = call { client.post("/api/v1/guest/session") }

    suspend fun fetchGlobal(guestToken: String): GuestApiResult<GuestTimelineDto> =
        call {
            client.get("/api/v1/guest/timeline/global") { header(HttpHeaders.Authorization, "Guest $guestToken") }
        }

    private suspend inline fun <reified T> call(request: () -> HttpResponse): GuestApiResult<T> =
        try {
            val response = request()
            if (response.status == HttpStatusCode.OK) {
                GuestApiResult.Success(response.body<T>())
            } else {
                GuestApiResult.HttpError(response.status.value)
            }
        } catch (cause: CancellationException) {
            throw cause
        } catch (cause: Throwable) {
            GuestApiResult.NetworkError(cause)
        }
}
