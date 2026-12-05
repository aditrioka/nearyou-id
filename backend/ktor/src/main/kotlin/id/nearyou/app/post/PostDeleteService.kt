package id.nearyou.app.post

import id.nearyou.app.auth.AUTH_PROVIDER_USER
import id.nearyou.app.auth.UserPrincipal
import id.nearyou.app.infra.repo.PostRepository
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.routing
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.sql.DataSource

/**
 * Author self-delete (`post-deletion`). Mirrors the reply DELETE: the author-scoped
 * soft-delete UPDATE is the whole authorization check, so not-yours / already-deleted /
 * non-existent are indistinguishable no-ops (anti-enumeration). Not rate-limited (an
 * idempotent removal of one's own content), no audit row (not an admin action).
 */
class PostDeleteService(
    private val dataSource: DataSource,
    private val posts: PostRepository,
    // Pool-bounded JDBC dispatcher (docs/11 §3.2); production passes DbDispatchers.db.
    private val dbDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun softDelete(
        postId: UUID,
        authorId: UUID,
    ): Boolean = withContext(dbDispatcher) { dataSource.connection.use { posts.softDeleteOwn(it, postId, authorId) } }
}

/**
 * `DELETE /api/v1/posts/{post_id}` — always `204` for an authenticated caller with a
 * UUID id; `400 invalid_request` (the code the single-post read + edit use on this
 * path) for a non-UUID; `401` unauthenticated.
 */
fun Application.postDeleteRoutes(service: PostDeleteService) {
    routing {
        authenticate(AUTH_PROVIDER_USER) {
            delete("/api/v1/posts/{post_id}") {
                val principal =
                    call.principal<UserPrincipal>() ?: run {
                        call.respond(HttpStatusCode.Unauthorized)
                        return@delete
                    }
                val postId =
                    call.parameters["post_id"]?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: run {
                        call.respondText(INVALID_POST_ID_BODY, ContentType.Application.Json, HttpStatusCode.BadRequest)
                        return@delete
                    }
                service.softDelete(postId = postId, authorId = principal.userId)
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }
}

private const val INVALID_POST_ID_BODY = """{"error":{"code":"invalid_request","message":"post_id must be a UUID."}}"""
