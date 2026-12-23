package id.nearyou.app.notifications

import id.nearyou.data.repository.NotificationRepository
import id.nearyou.data.repository.NotificationRow
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.UUID

/**
 * Read-path orchestration for `GET/PATCH /api/v1/notifications`. Pure thin
 * wrapper around [NotificationRepository] — services adds the probe-row
 * pagination trick (page_size + 1 fetch → truncate + next cursor) and the
 * idempotent already-read branch on `markRead`. All JDBC hops to the
 * pool-bounded [dbDispatcher] (docs/11 §3.2); the default keeps
 * direct-construction tests working — production passes `DbDispatchers.db`.
 */
class NotificationService(
    private val notifications: NotificationRepository,
    private val dbDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun list(
        userId: UUID,
        cursorCreatedAt: Instant?,
        cursorId: UUID?,
        unreadOnly: Boolean,
        limit: Int,
    ): NotificationPage {
        val rows =
            withContext(dbDispatcher) {
                notifications.listByUser(
                    userId = userId,
                    cursorCreatedAt = cursorCreatedAt,
                    cursorId = cursorId,
                    unreadOnly = unreadOnly,
                    limit = limit + 1,
                )
            }
        return if (rows.size > limit) {
            val page = rows.take(limit)
            val last = page.last()
            NotificationPage(
                rows = page,
                nextCursor = NotificationCursor(createdAt = last.createdAt, id = last.id),
            )
        } else {
            NotificationPage(rows = rows, nextCursor = null)
        }
    }

    suspend fun unreadCount(userId: UUID): Long = withContext(dbDispatcher) { notifications.countUnread(userId) }

    /**
     * Returns [MarkReadOutcome.Acknowledged] for both "now flipped unread → read"
     * and "already read"; callers return 204 in both cases (idempotent).
     * Returns [MarkReadOutcome.NotFound] when the id is not among the caller's
     * notifications: unknown, someone else's, or left out of their list.
     */
    suspend fun markRead(
        userId: UUID,
        notificationId: UUID,
    ): MarkReadOutcome =
        withContext(dbDispatcher) {
            val affected = notifications.markRead(userId, notificationId)
            if (affected > 0) return@withContext MarkReadOutcome.Acknowledged
            // 0 rows: either already-read (exists for user) or not found (does not exist / other user).
            if (notifications.existsForUser(userId, notificationId)) {
                MarkReadOutcome.Acknowledged
            } else {
                MarkReadOutcome.NotFound
            }
        }

    suspend fun markAllRead(userId: UUID): Int = withContext(dbDispatcher) { notifications.markAllRead(userId) }

    sealed interface MarkReadOutcome {
        data object Acknowledged : MarkReadOutcome

        data object NotFound : MarkReadOutcome
    }
}

data class NotificationPage(
    val rows: List<NotificationRow>,
    val nextCursor: NotificationCursor?,
)

data class NotificationCursor(
    val createdAt: Instant,
    val id: UUID,
)
