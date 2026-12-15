package id.nearyou.app.guest

import id.nearyou.app.auth.jwt.GUEST_TOKEN_TTL_SECONDS
import id.nearyou.app.auth.jwt.JwtIssuer
import id.nearyou.app.auth.routes.ApiError
import id.nearyou.app.common.clientIp
import id.nearyou.app.common.rateLimitIpHash
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class GuestSessionResponse(
    @SerialName("guest_token") val guestToken: String,
    @SerialName("expires_in") val expiresIn: Long,
)

/**
 * `POST /api/v1/guest/session` (`guest-global-feed`). Unauthenticated, reads no body and no database:
 * a device fingerprint or attestation payload is ignored until #714 can verify it.
 */
fun Application.guestSessionRoutes(
    jwtIssuer: JwtIssuer,
    rateLimiter: GuestSessionRateLimiter,
) {
    routing {
        post("/api/v1/guest/session") {
            rateLimiter.tryIssue(rateLimitIpHash(call.clientIp))?.let { rejection ->
                call.response.header(HttpHeaders.RetryAfter, rejection.retryAfterSeconds.toString())
                call.respond(
                    HttpStatusCode.TooManyRequests,
                    ApiError(ApiError.Envelope("rate_limited", "Too many requests. Please try again later.")),
                )
                return@post
            }
            call.respond(GuestSessionResponse(jwtIssuer.issueGuestToken(), GUEST_TOKEN_TTL_SECONDS))
        }
    }
}
