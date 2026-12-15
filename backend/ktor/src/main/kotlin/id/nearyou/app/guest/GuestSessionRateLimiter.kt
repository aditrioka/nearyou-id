package id.nearyou.app.guest

import id.nearyou.app.core.domain.ratelimit.RateLimiter
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.time.Duration
import java.util.UUID

/**
 * Limits how many guest tokens one network, and the whole service, can obtain (`guest-global-feed`
 * § "Guest session issuance is rate limited"). The per-IP tiers run first, so a blocked network does
 * not use up the global budget.
 *
 * The caps are higher than the 10 per hour and 50 per 24 h of `docs/05` because whole neighbourhoods
 * share one carrier address and there is no verified device fingerprint yet to tell phones apart. #714
 * adds it and restores the documented numbers.
 *
 * The 24 h scope deliberately does not end in `_day`: it is a sliding abuse window, not a user quota
 * that resets at midnight.
 */
class GuestSessionRateLimiter(
    private val rateLimiter: RateLimiter,
    // Pool-bounded dispatcher for the blocking Redis calls (docs/11 §3.2).
    private val dbDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private enum class Tier { HOUR, DAY, GLOBAL }

    /** `null` when admitted, otherwise the rejection to answer with. */
    suspend fun tryIssue(hashedIp: String): RateLimiter.Outcome.RateLimited? =
        withContext(dbDispatcher) {
            val hour = hourKey(hashedIp)
            val day = dayKey(hashedIp)
            acquire(Tier.HOUR, hour, HOUR_CAP, Duration.ofHours(1))
                ?: acquire(Tier.DAY, day, DAY_CAP, Duration.ofHours(24))
                ?: acquire(Tier.GLOBAL, GLOBAL_KEY, GLOBAL_CAP, Duration.ofMinutes(1))
                    // Retries during a service-wide block must not eat a shared network's allowance.
                    ?.also { listOf(hour, day).forEach { key -> rateLimiter.releaseMostRecent(NO_USER, key) } }
        }

    private fun acquire(
        tier: Tier,
        key: String,
        cap: Int,
        window: Duration,
    ): RateLimiter.Outcome.RateLimited? =
        (rateLimiter.tryAcquireByKey(key, cap, window) as? RateLimiter.Outcome.RateLimited)
            ?.also { log.warn("event=guest_issue_throttled tier={}", tier.name.lowercase()) }

    companion object {
        const val HOUR_CAP: Int = 60
        const val DAY_CAP: Int = 300
        const val GLOBAL_CAP: Int = 10_000

        const val GLOBAL_KEY: String = "{scope:rate_guest_issue_global}:{global:1}"

        fun hourKey(hashedIp: String): String = "{scope:rate_guest_issue}:{ip:$hashedIp}"

        fun dayKey(hashedIp: String): String = "{scope:rate_guest_issue_sustained}:{ip:$hashedIp}"

        // `releaseMostRecent` pops by key; its user id is log context, and a guest has none.
        private val NO_USER = UUID(0, 0)

        private val log = LoggerFactory.getLogger(GuestSessionRateLimiter::class.java)
    }
}
