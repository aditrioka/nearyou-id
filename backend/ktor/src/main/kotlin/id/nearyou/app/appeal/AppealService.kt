package id.nearyou.app.appeal

import id.nearyou.app.core.domain.ratelimit.computeTTLToNextReset
import id.nearyou.app.infra.repo.UserRepository
import id.nearyou.app.infra.repo.UserRow
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.UUID

/**
 * Appeal submission + own-status orchestration (`content-moderation-appeal`).
 *
 * Eligibility is purely `is_banned`, loaded from the `users` row — the appeal-realm
 * principal deliberately omits ban state (the ban-exempt realm authenticates without
 * the ban gate). A non-banned caller — a normal user OR a shadow-banned-only user —
 * gets the SAME [SubmitOutcome.NoActionableModeration]; the branch never observes
 * `is_shadow_banned`, so the shadow-ban state cannot leak (spec § "Appeal eligibility
 * is is_banned and never reveals shadow-ban").
 *
 * `action_type` is server-derived from the row (`suspended_until IS NULL →
 * 'permanent_ban'`, else `'suspension'`); any client-supplied value is ignored.
 */
class AppealService(
    private val users: UserRepository,
    private val appeals: JdbcAppealRepository,
    private val rateLimiter: AppealRateLimiter,
    private val nowProvider: () -> Instant = Instant::now,
    private val dbDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    sealed interface SubmitOutcome {
        data class Created(val appealId: UUID) : SubmitOutcome

        /** Caller is not `is_banned` — identical for normal + shadow-banned-only (no state leak). */
        data object NoActionableModeration : SubmitOutcome

        data object AlreadyPending : SubmitOutcome

        data class RateLimited(val retryAfterSeconds: Long) : SubmitOutcome
    }

    /**
     * Submits an appeal for [userId]. [appealText] is already length-validated +
     * normalized by the route's ContentLengthGuard (≤1000 cp, non-blank).
     */
    suspend fun submit(
        userId: UUID,
        appealText: String,
    ): SubmitOutcome {
        val user =
            withContext(dbDispatcher) { users.findById(userId) }
                ?: return SubmitOutcome.NoActionableModeration
        // Eligibility: only an actioned (banned/suspended) user may appeal. The SAME
        // outcome for a shadow-banned-only user and a normal user — no is_shadow_banned
        // branch, so the shadow-ban state never leaks.
        if (!user.isBanned) return SubmitOutcome.NoActionableModeration

        // App-level one-pending pre-check (fast path; consumes no rate-limit slot).
        val latest = appeals.findLatest(userId)
        if (latest?.status == STATUS_PENDING) return SubmitOutcome.AlreadyPending

        // Per-user daily submission cap — only eligible callers reach the limiter.
        val rl =
            withContext(dbDispatcher) {
                rateLimiter.tryAcquire(userId, computeTTLToNextReset(userId, nowProvider()))
            }
        if (rl is AppealRateLimiter.Outcome.RateLimited) {
            return SubmitOutcome.RateLimited(rl.retryAfterSeconds)
        }

        // Server-derived action_type: timed suspension vs permanent ban.
        // ponytail: the insert is not serialized against a concurrent ban (no users-row lock here), so an
        // appeal committing just after a ban's supersede ran stays pending for the earlier action. Approve
        // catches the escalation case by action_type; a same-type re-suspension race can let it lift the new
        // suspension. The window runs from the users read above through the rate-limit call to this insert.
        // Upgrade: INSERT … SELECT FROM users WHERE id = ? AND banned_at IS NOT DISTINCT FROM <the value read>
        // FOR KEY SHARE, so a newer action makes the insert write nothing (and re-derive on retry).
        // The same window exists when a CSAM takedown re-stamps an admin-origin permanent ban: an appeal
        // committing after that supersede stays pending; the owner-only gate still guards its approval.
        return when (val result = appeals.insertPending(userId, actionTypeOf(user), appealText)) {
            is JdbcAppealRepository.InsertResult.Inserted -> SubmitOutcome.Created(result.id)
            // A concurrent submission won the partial-unique race backstop.
            JdbcAppealRepository.InsertResult.PendingConflict -> SubmitOutcome.AlreadyPending
        }
    }

    /**
     * The caller's appeal for their CURRENT moderation action (the pull-only decision-outcome surface), or
     * null. A `superseded` appeal (closed because a newer action started, #632) is never returned — it was
     * never decided, and the user may appeal the live action. While the caller is banned, a decided appeal
     * that belongs to an EARLIER action is skipped too, so a re-banned user gets the form instead of a stale
     * read-only decision (#503, #632): an `approved` one (an approval lifts the ban, so a live ban is a newer
     * action), a `rejected` one whose `action_type` differs from the live one (an escalation), or one filed
     * before the live action started (`banned_at` after `created_at` — a same-type re-ban). A NULL
     * `banned_at` (banned before V42) only drops that last rule. A non-banned caller still reads its
     * decision (the post-unban `appeal_decided` notification path).
     */
    suspend fun latestStatus(userId: UUID): AppealRow? {
        val latest = appeals.findLatest(userId) ?: return null
        if (latest.status == STATUS_SUPERSEDED) return null
        if (latest.status == STATUS_PENDING) return latest
        val user = withContext(dbDispatcher) { users.findById(userId) } ?: return latest
        if (!user.isBanned) return latest
        val filedBeforeLiveAction = user.bannedAt?.isAfter(latest.createdAt) == true
        val stale = latest.status == STATUS_APPROVED || latest.actionType != actionTypeOf(user) || filedBeforeLiveAction
        return if (stale) null else latest
    }

    private fun actionTypeOf(user: UserRow): String = if (user.suspendedUntil == null) ACTION_PERMANENT_BAN else ACTION_SUSPENSION

    private companion object {
        const val STATUS_PENDING = "pending"
        const val STATUS_APPROVED = "approved"
        const val STATUS_SUPERSEDED = "superseded"
        const val ACTION_SUSPENSION = "suspension"
        const val ACTION_PERMANENT_BAN = "permanent_ban"
    }
}
