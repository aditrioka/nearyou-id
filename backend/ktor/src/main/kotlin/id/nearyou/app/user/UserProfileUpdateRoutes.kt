package id.nearyou.app.user

import id.nearyou.app.auth.AUTH_PROVIDER_USER
import id.nearyou.app.auth.UserPrincipal
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.ContentTransformationException
import io.ktor.server.request.contentLength
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.patch
import io.ktor.server.routing.routing
import kotlinx.serialization.SerializationException
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("id.nearyou.app.user.UserProfileUpdateRoutes")

// Two fields of ≤ 50 + ≤ 160 code points fit well under 4 KiB even at 4 UTF-8 bytes each
// (docs/11 §3.3: a route that needs less than the 64 KiB default keeps a tighter guard).
private const val MAX_BODY_BYTES = 4096L

private val INVALID_REQUEST_BODY =
    mapOf("error" to mapOf("code" to "invalid_request", "message" to "Malformed profile payload."))

/**
 * `PATCH /api/v1/user/profile` — the caller edits their own display name + bio (`profile-edit`).
 *
 * Identity comes solely from the verified JWT principal; the route accepts no `user_id`
 * parameter (no IDOR surface). Validation / moderation failures surface as the shared
 * StatusPages envelopes (`content_empty`, `content_too_long`, `content_moderated_profanity`).
 *
 * PII discipline: logs only the content-free event name — never the token, `sub`, or body.
 */
fun Application.userProfileUpdateRoutes(service: UserProfileUpdateService) {
    routing {
        authenticate(AUTH_PROVIDER_USER) {
            patch("/api/v1/user/profile") {
                val principal =
                    call.principal<UserPrincipal>() ?: run {
                        call.respond(HttpStatusCode.Unauthorized)
                        return@patch
                    }

                call.request.contentLength()?.let { len ->
                    if (len > MAX_BODY_BYTES) {
                        call.respond(HttpStatusCode.PayloadTooLarge)
                        return@patch
                    }
                }

                val req =
                    try {
                        call.receive<UserProfileUpdateRequest>()
                    } catch (_: BadRequestException) {
                        return@patch call.respond(HttpStatusCode.BadRequest, INVALID_REQUEST_BODY)
                    } catch (_: ContentTransformationException) {
                        return@patch call.respond(HttpStatusCode.BadRequest, INVALID_REQUEST_BODY)
                    } catch (_: SerializationException) {
                        return@patch call.respond(HttpStatusCode.BadRequest, INVALID_REQUEST_BODY)
                    }

                val saved = service.update(principal.userId, req.displayName, req.bio)
                log.info("event=profile_text_updated")
                call.respond(HttpStatusCode.OK, UserProfileUpdateResponse(saved.displayName, saved.bio))
            }
        }
    }
}
