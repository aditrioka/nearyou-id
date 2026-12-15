package id.nearyou.app.guest

import id.nearyou.app.core.domain.ratelimit.InMemoryRateLimiter
import id.nearyou.app.core.domain.ratelimit.RateLimiter
import id.nearyou.app.infra.repo.GuestPostRow
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

/** Records every acquired and released key in front of a real in-memory limiter. */
internal class RecordingRateLimiter(
    private val delegate: RateLimiter = InMemoryRateLimiter(),
) : RateLimiter by delegate {
    val acquired = ConcurrentLinkedQueue<String>()
    val released = ConcurrentLinkedQueue<String>()

    override fun tryAcquire(
        userId: UUID,
        key: String,
        capacity: Int,
        ttl: Duration,
    ): RateLimiter.Outcome = delegate.tryAcquire(userId, key, capacity, ttl).also { acquired += key }

    override fun tryAcquireByKey(
        key: String,
        capacity: Int,
        ttl: Duration,
    ): RateLimiter.Outcome = delegate.tryAcquireByKey(key, capacity, ttl).also { acquired += key }

    override fun releaseMostRecent(
        userId: UUID,
        key: String,
    ) {
        released += key
        delegate.releaseMostRecent(userId, key)
    }
}

internal fun guestRow(
    content: String = "halo",
    cityName: String? = "Bandung",
    imageId: String? = null,
    editedAt: Instant? = null,
) = GuestPostRow(
    id = UUID.randomUUID(),
    authorUsername = "warga",
    authorDisplayName = "Warga Bandung",
    content = content,
    cityName = cityName,
    imageId = imageId,
    createdAt = Instant.parse("2026-12-15T03:00:00Z"),
    replyCount = 2,
    editedAt = editedAt,
)
