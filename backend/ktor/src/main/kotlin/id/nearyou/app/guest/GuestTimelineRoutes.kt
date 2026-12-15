package id.nearyou.app.guest

import id.nearyou.app.auth.AUTH_PROVIDER_GUEST
import id.nearyou.app.auth.GuestPrincipal
import id.nearyou.app.image.ImageDeliveryUrls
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
 * reach guests. No author id, no coordinates, no like state. Shared keys keep that DTO's names.
 */
@Serializable
data class GuestPostDto(
    val id: String,
    val authorUsername: String,
    val authorDisplayName: String,
    val content: String,
    @SerialName("city_name") val cityName: String,
    val createdAt: String,
    @SerialName("reply_count") val replyCount: Int,
    val imageUrl: String? = null,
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
    imageUrls: ImageDeliveryUrls,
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
                call.respond(GuestTimelineResponse(posts = rows.map { it.toDto(imageUrls) }))
            }
        }
    }
}

private fun GuestPostRow.toDto(imageUrls: ImageDeliveryUrls) =
    GuestPostDto(
        id = id.toString(),
        authorUsername = authorUsername,
        authorDisplayName = authorDisplayName,
        content = content,
        cityName = cityName.orEmpty(),
        createdAt = createdAt.toString(),
        replyCount = replyCount,
        imageUrl = imageUrls.forImage(imageId),
        editedAt = editedAt?.toString(),
    )
