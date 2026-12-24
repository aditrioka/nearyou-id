package id.nearyou.app.guest

import id.nearyou.app.auth.AUTH_PROVIDER_GUEST
import id.nearyou.app.auth.GuestPrincipal
import id.nearyou.app.infra.repo.GuestPostRow
import id.nearyou.app.timeline.TimelineReadRateLimiter
import id.nearyou.app.timeline.Upsell
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * A post as guests see it. Separate from `GlobalPostDto` on purpose: a field added there must not
 * reach guests. No author id, no coordinates, nobody's like state, no photo. Shared keys keep that DTO's names.
 */
@Serializable
data class GuestPostDto(
    val id: String,
    val authorUsername: String,
    val authorDisplayName: String,
    // content-author-premium: whether the author shows the Premium badge. No default, so `false` is sent too.
    val authorIsPremium: Boolean,
    val content: String,
    @SerialName("city_name") val cityName: String,
    val createdAt: String,
    @SerialName("reply_count") val replyCount: Int,
    // feed-like-count: the public like count, the number GET /likes/count returns. No default, so `0` is sent too.
    @SerialName("like_count") val likeCount: Long,
    val editedAt: String? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class GuestTimelineResponse(
    val posts: List<GuestPostDto>,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val upsell: Upsell? = null,
)

/** `GET /api/v1/guest/timeline/global` (`guest-global-feed`): one page, no cursor, no parameters. */
fun Application.guestTimelineRoutes(
    service: GuestTimelineService,
    rateLimiter: TimelineReadRateLimiter,
) {
    routing {
        authenticate(AUTH_PROVIDER_GUEST) {
            get("/api/v1/guest/timeline/global") {
                val jti =
                    call.principal<GuestPrincipal>()?.jti ?: run {
                        call.respond(HttpStatusCode.Unauthorized)
                        return@get
                    }
                if (!rateLimiter.guestPreCheck(jti)) {
                    call.respond(GuestTimelineResponse(posts = emptyList(), upsell = Upsell(hard = true)))
                    return@get
                }
                val rows = service.page()
                rateLimiter.guestPostIncrement(jti, rows.size)
                call.respond(GuestTimelineResponse(posts = rows.map { it.toDto() }))
            }
        }
    }
}

private fun GuestPostRow.toDto() =
    GuestPostDto(
        id = id.toString(),
        authorUsername = authorUsername,
        authorDisplayName = authorDisplayName,
        authorIsPremium = authorIsPremium,
        content = content,
        cityName = cityName.orEmpty(),
        createdAt = createdAt.toString(),
        replyCount = replyCount,
        likeCount = likeCount,
        editedAt = editedAt?.toString(),
    )
