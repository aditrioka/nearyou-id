package id.nearyou.app.admin.ratelimit

import id.nearyou.app.admin.auth.AdminAuditLogger
import java.sql.Connection
import java.util.UUID

/**
 * Per-admin cap for the moderation-queue flag action (`admin-flag-for-review`
 * design D6): [MODERATION_QUEUE_FLAG_CAP] flags per acting admin per trailing
 * hour.
 *
 * Another instantiation of the audit-log-COUNT soft-cap pattern of
 * [DestructiveActionRateLimiter] (siblings: [PrivacyFlipResolveRateLimiter],
 * [DeletionQueueExpediteRateLimiter], …): the immutable `admin_actions_log` IS
 * the ledger, counted on the write's [Connection]. A distinct counter — a flag
 * enforces nothing, so it neither consumes nor is blocked by the 20/hour
 * destructive budget. Same ±1 soft-cap tolerance (no `FOR UPDATE` on the ledger).
 */
class ModerationQueueFlagRateLimiter {
    /** True when the acting admin is at or over the cap on [conn]'s snapshot. */
    fun isAtOrOverCap(
        conn: Connection,
        adminId: UUID,
    ): Boolean =
        conn.prepareStatement(COUNT_SQL).use { ps ->
            ps.setObject(1, adminId)
            ps.setString(2, AdminAuditLogger.MODERATION_QUEUE_FLAGGED)
            ps.executeQuery().use { rs ->
                check(rs.next()) { "COUNT(*) yielded no row" }
                rs.getInt(1) >= MODERATION_QUEUE_FLAG_CAP
            }
        }

    companion object {
        /** Max flags per admin per trailing hour (design D6). */
        const val MODERATION_QUEUE_FLAG_CAP = 30

        private val COUNT_SQL =
            """
            SELECT COUNT(*)
              FROM admin_actions_log
             WHERE admin_id = ?
               AND created_at > NOW() - INTERVAL '1 hour'
               AND action_type = ?
            """.trimIndent()
    }
}
