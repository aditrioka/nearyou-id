package id.nearyou.app.admin.ratelimit

import id.nearyou.app.admin.auth.AdminAuditLogger.AdminAccountAction
import java.sql.Connection
import java.util.UUID
import javax.sql.DataSource

/**
 * Per-owner rate limiter for the admin-account writes (`admin-account-management`
 * design D9): at most [ADMIN_ACCOUNT_ACTION_CAP] create / re-issue / deactivate /
 * reactivate / role-change / sign-in-reset / sign-out-everywhere actions per acting
 * owner per trailing hour.
 *
 * Another instantiation of the audit-log-COUNT soft-cap pattern from
 * [DestructiveActionRateLimiter] (same shape as [ReservedUsernameActionRateLimiter]):
 * `admin_actions_log` is the ledger and the count runs on the mutation's connection.
 * The cap is exact: every caller counts after locking the acting owner's row
 * (`AdminAccountRepository`), so one owner's concurrent actions count in turn.
 * Independent of the 20/h destructive budget. `admin_account_enrolled` (written by
 * the NEW admin when they complete enrollment) is not counted.
 */
class AdminAccountActionRateLimiter(
    private val dataSource: DataSource,
) {
    fun countInTrailingHour(
        conn: Connection,
        adminId: UUID,
    ): Int =
        conn.prepareStatement(COUNT_SQL).use { ps ->
            ps.setObject(1, adminId)
            ps.executeQuery().use { rs ->
                check(rs.next()) { "COUNT(*) yielded no row" }
                rs.getInt(1)
            }
        }

    /** Own-connection count, for the read-only quota chip (writes nothing). */
    fun countInTrailingHour(adminId: UUID): Int = dataSource.connection.use { conn -> countInTrailingHour(conn, adminId) }

    fun isAtOrOverCap(
        conn: Connection,
        adminId: UUID,
    ): Boolean = countInTrailingHour(conn, adminId) >= ADMIN_ACCOUNT_ACTION_CAP

    companion object {
        const val ADMIN_ACCOUNT_ACTION_CAP = 10

        /** The counted action types — every [AdminAccountAction] the owner takes. */
        val COUNTED_ACTIONS: List<AdminAccountAction> =
            AdminAccountAction.entries.filter { it != AdminAccountAction.ENROLLED }

        private val COUNT_SQL =
            """
            SELECT COUNT(*)
              FROM admin_actions_log
             WHERE admin_id = ?
               AND created_at > NOW() - INTERVAL '1 hour'
               AND action_type IN (${COUNTED_ACTIONS.joinToString(", ") { "'${it.code}'" }})
            """.trimIndent()
    }
}
