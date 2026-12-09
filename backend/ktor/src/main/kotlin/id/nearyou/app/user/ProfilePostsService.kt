package id.nearyou.app.user

import id.nearyou.app.common.Cursor
import id.nearyou.app.infra.repo.AuthorAccess
import id.nearyou.app.infra.repo.ProfilePostsRepository
import id.nearyou.app.infra.repo.TimelineRow
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/** One page of a profile post list; [nextCursor] is null on the last page. */
data class ProfilePostsPage(
    val rows: List<TimelineRow>,
    val nextCursor: Cursor?,
)

/** The author list's outcome: a page, the constant 404, or the private gate's 403. */
sealed interface AuthorPostsOutcome {
    data class Page(val page: ProfilePostsPage) : AuthorPostsOutcome

    data object NotFound : AuthorPostsOutcome

    data object Private : AuthorPostsOutcome
}

/**
 * The profile post lists (`profile-post-lists`): page size 30 + a one-row probe (the Global shape). A self
 * read takes the own-content path with no access check; another user's read decides access first (a block
 * beats the private gate, so a blocked pair always gets the constant 404, never a 403 that would confirm the
 * account exists). The liked list's cursor is the LIKE time, so paging never skips an old post liked recently.
 */
class ProfilePostsService(
    private val repository: ProfilePostsRepository,
    // Pool-bounded JDBC dispatcher (docs/11 §3.2); production passes DbDispatchers.db.
    private val dbDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun authorPosts(
        viewerId: UUID,
        targetId: UUID,
        cursor: Cursor?,
    ): AuthorPostsOutcome =
        withContext(dbDispatcher) {
            if (targetId == viewerId) {
                AuthorPostsOutcome.Page(page(repository.ownPosts(viewerId, cursor?.createdAt, cursor?.id, PAGE_SIZE + 1)))
            } else {
                when (repository.authorAccess(viewerId, targetId)) {
                    AuthorAccess.NOT_FOUND -> AuthorPostsOutcome.NotFound
                    AuthorAccess.PRIVATE -> AuthorPostsOutcome.Private
                    AuthorAccess.ALLOWED ->
                        AuthorPostsOutcome.Page(
                            page(repository.authorPosts(viewerId, targetId, cursor?.createdAt, cursor?.id, PAGE_SIZE + 1)),
                        )
                }
            }
        }

    suspend fun likedPosts(
        viewerId: UUID,
        cursor: Cursor?,
    ): ProfilePostsPage {
        val liked = withContext(dbDispatcher) { repository.likedPosts(viewerId, cursor?.createdAt, cursor?.id, PAGE_SIZE + 1) }
        return if (liked.size > PAGE_SIZE) {
            val kept = liked.take(PAGE_SIZE)
            ProfilePostsPage(kept.map { it.row }, Cursor(createdAt = kept.last().likedAt, id = kept.last().row.id))
        } else {
            ProfilePostsPage(liked.map { it.row }, null)
        }
    }

    private fun page(rows: List<TimelineRow>): ProfilePostsPage =
        if (rows.size > PAGE_SIZE) {
            val kept = rows.take(PAGE_SIZE)
            ProfilePostsPage(kept, Cursor(createdAt = kept.last().createdAt, id = kept.last().id))
        } else {
            ProfilePostsPage(rows, null)
        }

    companion object {
        const val PAGE_SIZE: Int = 30
    }
}
