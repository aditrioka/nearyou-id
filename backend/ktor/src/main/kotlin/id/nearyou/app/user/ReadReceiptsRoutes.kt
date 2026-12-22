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
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.routing
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("id.nearyou.app.user.ReadReceiptsRoutes")

private const val MAX_BODY_BYTES = 4096L

/** Body of `PATCH` and both responses: `{"readReceipts": <bool>}`. Non-nullable, so a missing key or non-boolean is `400`. */
@Serializable
data class ReadReceiptsBody(
    val readReceipts: Boolean,
)

/**
 * `GET` / `PATCH /api/v1/user/read-receipts` — the caller's read-receipts switch (`chat-read-receipts`).
 *
 * A copy of [hideDistanceRoutes] without the Premium field: the switch is for every tier. The user id comes only from
 * the verified principal (no `user_id` parameter, no IDOR surface); the body is capped at 4096 bytes (`413`); a bad
 * body is `400`; neither route is rate-limited (an own-row flag write, no fan-out). Logs carry only the event name
 * and, on failure, the exception class.
 */
fun Application.readReceiptsRoutes(repository: ReadReceiptsRepository) {
    routing {
        authenticate(AUTH_PROVIDER_USER) {
            patch("/api/v1/user/read-receipts") {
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
                        call.receive<ReadReceiptsBody>()
                    } catch (_: BadRequestException) {
                        return@patch call.respond(HttpStatusCode.BadRequest)
                    } catch (_: ContentTransformationException) {
                        return@patch call.respond(HttpStatusCode.BadRequest)
                    } catch (_: SerializationException) {
                        return@patch call.respond(HttpStatusCode.BadRequest)
                    }
                try {
                    repository.update(userId = principal.userId, enabled = req.readReceipts)
                    log.info("event=read_receipts_updated")
                    call.respond(HttpStatusCode.OK, ReadReceiptsBody(readReceipts = req.readReceipts))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.warn("event=read_receipts_update_failed error_class={}", e::class.simpleName, e)
                    call.respond(HttpStatusCode.InternalServerError)
                }
            }

            get("/api/v1/user/read-receipts") {
                val principal =
                    call.principal<UserPrincipal>() ?: run {
                        call.respond(HttpStatusCode.Unauthorized)
                        return@get
                    }
                try {
                    call.respond(HttpStatusCode.OK, ReadReceiptsBody(readReceipts = repository.get(principal.userId)))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.warn("event=read_receipts_read_failed error_class={}", e::class.simpleName, e)
                    call.respond(HttpStatusCode.InternalServerError)
                }
            }
        }
    }
}
