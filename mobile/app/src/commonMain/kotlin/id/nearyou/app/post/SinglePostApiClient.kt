package id.nearyou.app.post

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.coroutines.cancellation.CancellationException

/**
 * Minimal `single-post-read` projection the post-detail refresh consumes: the current [content] (so a
 * post edited in a prior session / on another device shows fresh text), [editedAt] (the only
 * edited-signal that drives the "Diedit" label), and the like state, counts and image of the post.
 * [content] and [editedAt] are **bare camelCase** on the wire (the
 * `SinglePostResponse` mixed-case convention — `editedAt` like `createdAt`); `editedAt` is omitted when
 * the post has never been edited (`explicitNulls = false` on the server), so it decodes to `null` here.
 * The remaining `SinglePostResponse` fields are tolerated via the shared `Json`'s `ignoreUnknownKeys`.
 * No coordinate is declared. [authorUserId] (mobile-block-from-content D1) is the post author's UUID —
 * nullable-with-default so an older-backend body still decodes; it MUST NEVER be rendered or logged and
 * exists solely as the post-context block target (`POST /api/v1/blocks/{authorUserId}`); the affordance
 * is absent when it is null (graceful degradation, the same dependence as the Edit affordance).
 */
@Serializable
data class SinglePostDto(
    val content: String,
    val editedAt: String? = null,
    val isAuthor: Boolean = false,
    val authorUserId: String? = null,
    // post-detail-follow-and-self-avatar: whether the viewer follows the author. The backend always emits it;
    // ABSENT (an older backend) decodes to null = unknown, and the header follow toggle stays hidden.
    val followedByViewer: Boolean? = null,
    // content-author-premium: ABSENT (an older backend) decodes to null, and the header keeps the badge it has.
    val authorIsPremium: Boolean? = null,
    // shared-post-detail-state: ABSENT decodes to null, and post-detail keeps what it shows. An absent image is also
    // how a text-only post looks, and an empty city how a post without one looks.
    @SerialName("liked_by_viewer") val likedByViewer: Boolean? = null,
    @SerialName("like_count") val likeCount: Int? = null,
    @SerialName("reply_count") val replyCount: Int? = null,
    val imageUrl: String? = null,
    @SerialName("city_name") val cityName: String? = null,
)

/**
 * Low-level result of `GET /api/v1/posts/{post_id}` (the post-detail freshness fetch). `200` → the parsed
 * projection; any non-200 (incl. `404 post_not_found`) or transport failure → the graceful
 * [Unavailable] — a freshness fetch failure MUST NOT error the post-detail surface (the header keeps the
 * nav-payload content; the "Diedit" label simply stays hidden). `401` is owned by the `Auth` plugin.
 */
sealed interface SinglePostApiResult {
    data class Success(val post: SinglePostDto) : SinglePostApiResult

    data object Unavailable : SinglePostApiResult
}

/**
 * FULL `single-post-read` projection — the pre-push by-id lookups (a notification deep-link into a post,
 * `mobile-notifications-deep-link-targets`; a search-result tap, `mobile-search`) read every display field
 * needed to build a post-detail nav payload, mapped through the shared `toPostTargetResolution()`.
 * Mirrors the SHIPPED `SinglePostResponse` wire's MIXED case EXACTLY (verified against
 * `backend/.../post/SinglePostRoutes.kt`): bare camelCase [id]/[authorUsername]/[authorDisplayName]/
 * [content]/[createdAt], but `@SerialName` snake_case for [cityName]/[likedByViewer]/[replyCount].
 * Decoding those three as bare camelCase would silently bind `cityName=""`/`likedByViewer=false`/
 * `replyCount=0` on the real wire (the timeline-DTO mixed-case footgun). No author UUID / coordinate
 * is declared (the by-id projection carries none — no-PII; `distanceM` is omitted server-side and the
 * caller maps it to `null`).
 */
@Serializable
data class SinglePostFullDto(
    val id: String,
    val authorUsername: String,
    val authorDisplayName: String,
    // content-author-premium: whether the author shows the Premium badge, BARE camelCase on the wire.
    val authorIsPremium: Boolean = false,
    val content: String,
    val createdAt: String,
    @SerialName("city_name") val cityName: String,
    @SerialName("liked_by_viewer") val likedByViewer: Boolean,
    @SerialName("reply_count") val replyCount: Int,
    // post-likes: the public like count. Null = the server did not send it (an older one), so "not known", never 0.
    @SerialName("like_count") val likeCount: Int? = null,
    // image-attached-posts: bare camelCase on the wire like `createdAt`; omitted for a text-only post
    // (`explicitNulls = false` server-side) → decodes to null here. Opaque public delivery URL, no PII.
    val imageUrl: String? = null,
)

/**
 * Low-level result of the FULL-projection `GET /api/v1/posts/{post_id}` read. `200` → the parsed
 * [SinglePostFullDto]; any non-200 (incl. the endpoint's single direction-less `404 post_not_found`)
 * or transport failure → the graceful [Unavailable]. What happens next is the consumer's rule (a
 * notification shows a non-blocking "tidak tersedia" and does not navigate; a search hit opens from its own
 * payload). `401` is owned by the `Auth` plugin.
 */
sealed interface SinglePostFullResult {
    data class Success(val post: SinglePostFullDto) : SinglePostFullResult

    data object Unavailable : SinglePostFullResult
}

/**
 * Thin wrapper over the shared [HttpClient] for `GET /api/v1/posts/{post_id}` (the `single-post-read`
 * capability): post-detail's own freshness read, and the full read before a push. The Bearer header + 401 are
 * owned by the shipped `Auth` plugin. This client never `println`s/logs (the projection is no-PII anyway).
 */
class SinglePostApiClient(
    private val client: HttpClient,
) {
    suspend fun fetchPost(postId: String): SinglePostApiResult {
        val response: HttpResponse =
            try {
                client.get("/api/v1/posts/$postId")
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Throwable) {
                return SinglePostApiResult.Unavailable
            }
        if (response.status != HttpStatusCode.OK) return SinglePostApiResult.Unavailable
        return try {
            SinglePostApiResult.Success(response.body<SinglePostDto>())
        } catch (cause: CancellationException) {
            throw cause
        } catch (_: Throwable) {
            SinglePostApiResult.Unavailable
        }
    }

    /**
     * FULL-projection read for a pre-push by-id lookup (notification deep-link, search-result tap).
     * `200` → the parsed [SinglePostFullDto]; any non-200 / transport failure → [SinglePostFullResult.Unavailable].
     * `CancellationException` is rethrown (a superseded in-flight resolution must cancel cleanly, never map
     * to a failure). Never `println`s/logs (the projection is no-PII anyway).
     */
    suspend fun fetchFullPost(postId: String): SinglePostFullResult = fetchFull("/api/v1/posts/$postId")

    /**
     * The parent post of a reply, in the SAME full projection (`GET /api/v1/replies/{reply_id}/post` — the
     * reply-target notification deep-link). The route answers the single-post-read constant 404 for every
     * miss (reply or parent hidden), so the result discipline is identical to [fetchFullPost].
     */
    suspend fun fetchReplyParentPost(replyId: String): SinglePostFullResult = fetchFull("/api/v1/replies/$replyId/post")

    private suspend fun fetchFull(path: String): SinglePostFullResult {
        val response: HttpResponse =
            try {
                client.get(path)
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Throwable) {
                return SinglePostFullResult.Unavailable
            }
        if (response.status != HttpStatusCode.OK) return SinglePostFullResult.Unavailable
        return try {
            SinglePostFullResult.Success(response.body<SinglePostFullDto>())
        } catch (cause: CancellationException) {
            throw cause
        } catch (_: Throwable) {
            SinglePostFullResult.Unavailable
        }
    }
}
