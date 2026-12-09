package id.nearyou.app.user

import id.nearyou.app.auth.AUTH_PROVIDER_USER
import id.nearyou.app.auth.UserPrincipal
import id.nearyou.app.common.Cursor
import id.nearyou.app.common.InvalidCursorException
import id.nearyou.app.common.decodeCursor
import id.nearyou.app.common.encodeCursor
import id.nearyou.app.image.ImageDeliveryUrls
import id.nearyou.app.timeline.GlobalPostDto
import id.nearyou.app.timeline.toGlobalPostDto
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.serialization.Serializable
import java.util.UUID

/** `{ "posts": [GlobalPostDto…], "nextCursor" }`: the Global element shape without coordinates, no `upsell`. */
@Serializable
data class ProfilePostsResponse(
    val posts: List<GlobalPostDto>,
    val nextCursor: String? = null,
)

private const val PROFILE_PRIVATE_BODY = """{"error":{"code":"profile_private"}}"""

/**
 * The profile post lists (`profile-post-lists`), Bearer JWT via [AUTH_PROVIDER_USER]:
 *  - `GET /api/v1/users/{user_id}/posts`: one author's posts, newest first. Non-UUID id → 400
 *    `invalid_request`; malformed cursor → 400 `invalid_cursor`; unresolvable or blocked target → the constant
 *    [USER_NOT_FOUND_BODY] 404 shared with the profile read; effectively private and not followed → 403
 *    `profile_private`.
 *  - `GET /api/v1/user/liked-posts`: the caller's liked posts (self-only by construction: no user id).
 *
 * Neither read is charged to the timeline read limiter (operator decision 2026-12-06), so neither carries an
 * `upsell`. Posts omit `latitude` / `longitude` (design D8).
 */
fun Application.profilePostsRoutes(
    service: ProfilePostsService,
    imageUrls: ImageDeliveryUrls,
) {
    routing {
        authenticate(AUTH_PROVIDER_USER) {
            get("/api/v1/users/{user_id}/posts") {
                val principal =
                    call.principal<UserPrincipal>() ?: run {
                        call.respond(HttpStatusCode.Unauthorized)
                        return@get
                    }
                val target =
                    call.parameters["user_id"]?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: run {
                        call.respondError(HttpStatusCode.BadRequest, "invalid_request", "user_id must be a UUID.")
                        return@get
                    }
                val cursor = call.cursorOrRespond() ?: return@get
                when (val outcome = service.authorPosts(principal.userId, target, cursor.value)) {
                    AuthorPostsOutcome.NotFound ->
                        call.respondText(USER_NOT_FOUND_BODY, ContentType.Application.Json, HttpStatusCode.NotFound)
                    AuthorPostsOutcome.Private ->
                        call.respondText(PROFILE_PRIVATE_BODY, ContentType.Application.Json, HttpStatusCode.Forbidden)
                    is AuthorPostsOutcome.Page -> call.respond(outcome.page.toResponse(imageUrls))
                }
            }
            get("/api/v1/user/liked-posts") {
                val principal =
                    call.principal<UserPrincipal>() ?: run {
                        call.respond(HttpStatusCode.Unauthorized)
                        return@get
                    }
                val cursor = call.cursorOrRespond() ?: return@get
                call.respond(service.likedPosts(principal.userId, cursor.value).toResponse(imageUrls))
            }
        }
    }
}

private fun ProfilePostsPage.toResponse(imageUrls: ImageDeliveryUrls) =
    ProfilePostsResponse(
        posts = rows.map { it.toGlobalPostDto(imageUrls, withCoordinates = false) },
        nextCursor = nextCursor?.let(::encodeCursor),
    )

/** A decoded optional cursor; null after answering 400 `invalid_cursor`. */
private class OptionalCursor(val value: Cursor?)

private suspend fun ApplicationCall.cursorOrRespond(): OptionalCursor? =
    try {
        OptionalCursor(parameters["cursor"]?.let { decodeCursor(it) })
    } catch (_: InvalidCursorException) {
        respondError(HttpStatusCode.BadRequest, "invalid_cursor", "Cursor is malformed.")
        null
    }

private suspend fun ApplicationCall.respondError(
    status: HttpStatusCode,
    code: String,
    message: String,
) {
    respond(status, mapOf("error" to mapOf("code" to code, "message" to message)))
}
