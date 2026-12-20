package id.nearyou.app.user

import id.nearyou.app.auth.AUTH_PROVIDER_USER
import id.nearyou.app.auth.UserPrincipal
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.ContentTransformationException
import io.ktor.server.request.contentLength
import io.ktor.server.request.receive
import io.ktor.server.response.header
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

private val RATE_LIMITED_BODY =
    mapOf("error" to mapOf("code" to "rate_limited", "message" to "Too many failed profile saves. Try again later."))

// The app shows its own copy for this code; the list is not a secret, so the reason is stated.
private val NAME_RESERVED_BODY =
    mapOf(
        "error" to
            mapOf(
                "code" to "display_name_reserved",
                "message" to "Nama ini tidak bisa dipakai karena menyerupai tim NearYouID atau akun sistem. Coba nama lain.",
            ),
    )

// The auth boundary's own answer for a tombstoned account (AuthPlugin: soft-deleted → token_revoked).
private val TOKEN_REVOKED_BODY =
    mapOf("error" to mapOf("code" to "token_revoked", "message" to "Token is invalid or revoked."))

/**
 * `PATCH /api/v1/user/profile` — the caller edits their own display name + bio (`profile-edit`).
 *
 * Identity comes solely from the verified JWT principal; the route accepts no `user_id`
 * parameter (no IDOR surface). Validation / moderation failures surface as the shared
 * StatusPages envelopes (`content_empty`, `content_too_long`, `content_moderated_profanity`);
 * a reserved display name is answered here (`display_name_reserved`).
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

                when (val result = service.update(principal.userId, req.displayName, req.bio)) {
                    is UserProfileUpdateService.Result.Saved -> {
                        log.info("event=profile_text_updated")
                        call.respond(HttpStatusCode.OK, UserProfileUpdateResponse(result.displayName, result.bio))
                    }
                    is UserProfileUpdateService.Result.RateLimited -> {
                        log.info("event=profile_text_rate_limited")
                        call.response.header(HttpHeaders.RetryAfter, result.retryAfterSeconds.toString())
                        call.respond(HttpStatusCode.TooManyRequests, RATE_LIMITED_BODY)
                    }
                    UserProfileUpdateService.Result.NameReserved -> {
                        log.info("event=profile_text_name_reserved")
                        call.respond(HttpStatusCode.BadRequest, NAME_RESERVED_BODY)
                    }
                    UserProfileUpdateService.Result.AccountGone ->
                        call.respond(HttpStatusCode.Unauthorized, TOKEN_REVOKED_BODY)
                }
            }
        }
    }
}
