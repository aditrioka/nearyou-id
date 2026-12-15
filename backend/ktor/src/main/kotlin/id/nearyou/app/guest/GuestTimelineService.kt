package id.nearyou.app.guest

import id.nearyou.app.infra.repo.GuestPostRow
import id.nearyou.app.infra.repo.PostsGuestRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * The one page every guest sees (`guest-global-feed`): the 10 newest eligible posts. It is kept in
 * memory for [MAX_AGE], so guest traffic costs one small query per 5 seconds per instance, with or
 * without Redis. The flip side: a post that gets hidden or deleted can stay up to 5 more seconds.
 */
class GuestTimelineService(
    private val posts: PostsGuestRepository,
    // Pool-bounded JDBC dispatcher (docs/11 §3.2); production passes DbDispatchers.db.
    private val dbDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private class Page(val rows: List<GuestPostRow>, val readAt: TimeMark)

    private val mutex = Mutex()
    private var page: Page? = null

    /** Readers queue on the lock, so one query runs at a time and a failed or cancelled one keeps nothing. */
    suspend fun page(): List<GuestPostRow> =
        mutex.withLock {
            page?.takeIf { it.readAt.elapsedNow() < MAX_AGE }?.let { return it.rows }
            val readAt = timeSource.markNow()
            withContext(dbDispatcher) { posts.newest(PAGE_SIZE) }.also { page = Page(it, readAt) }
        }

    companion object {
        const val PAGE_SIZE: Int = 10
        val MAX_AGE = 5.seconds
    }
}
