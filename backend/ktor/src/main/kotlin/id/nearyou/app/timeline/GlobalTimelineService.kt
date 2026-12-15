package id.nearyou.app.timeline

import id.nearyou.app.common.Cursor
import id.nearyou.app.infra.repo.PostsGlobalRepository
import id.nearyou.app.infra.repo.TimelineRow
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Global timeline orchestration: viewer → repo → page with `next_cursor`. Repository owns the
 * SQL; this service owns the page-size + 1 probe pattern for keyset pagination (identical
 * shape to [NearbyTimelineService] / [FollowingTimelineService]).
 *
 * No envelope / radius validation — the endpoint is chronological-over-every-visible-author
 * and accepts no geo params. Guests read their own feed, `id.nearyou.app.guest.GuestTimelineService`.
 */
class GlobalTimelineService(
    private val timeline: PostsGlobalRepository,
    // Pool-bounded JDBC dispatcher (docs/11 §3.2); production passes DbDispatchers.db.
    private val dbDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun global(
        viewerId: UUID,
        cursor: Cursor?,
    ): GlobalPage {
        val rows =
            withContext(dbDispatcher) {
                timeline.global(
                    viewerId = viewerId,
                    cursorCreatedAt = cursor?.createdAt,
                    cursorPostId = cursor?.id,
                    limit = PAGE_SIZE + 1,
                )
            }
        return if (rows.size > PAGE_SIZE) {
            val page = rows.take(PAGE_SIZE)
            val last = page.last()
            GlobalPage(rows = page, nextCursor = Cursor(createdAt = last.createdAt, id = last.id))
        } else {
            GlobalPage(rows = rows, nextCursor = null)
        }
    }

    companion object {
        const val PAGE_SIZE: Int = 30
    }
}

data class GlobalPage(
    val rows: List<TimelineRow>,
    val nextCursor: Cursor?,
)
