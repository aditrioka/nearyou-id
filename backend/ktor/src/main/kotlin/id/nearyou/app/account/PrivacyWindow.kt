package id.nearyou.app.account

import id.nearyou.app.core.domain.lint.AllowMissingBlockJoin
import id.nearyou.app.notifications.NotificationEmitter
import id.nearyou.data.repository.NotificationType
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.sql.Connection
import java.time.Instant
import java.util.UUID

/*
 * The 72-hour privacy window of an account with a pending deletion (`account-deletion` § "A pending deletion
 * keeps a private profile private", #718): it must not end before the deletion does, or the posts would be
 * public, and stay public after the deletion.
 *
 * Both functions lock the `users` row first and test the window in a later statement. Under READ COMMITTED an
 * UPDATE that tests the window itself matches no row while an overlapping EXPIRATION is uncommitted, so it would
 * neither wait nor see it. Callers that write `deletion_requests` do so first, the order the hard-delete worker uses.
 * `dev/backup/reconcile.sql` repeats the 30-day margin for a restored database: change both together.
 */

/**
 * Moves a window that is still running to 30 days after the planned deletion; the margin covers hard-delete runs
 * that fail. Returns whether a deletion is pending. It never makes a public account private.
 */
internal fun holdPrivacyWindow(
    conn: Connection,
    userId: UUID,
): Boolean {
    lockUser(conn, userId)
    return conn.prepareStatement(SQL_HOLD).use { ps ->
        (1..2).forEach { ps.setObject(it, userId) }
        ps.executeQuery().use { rs ->
            rs.next()
            rs.getBoolean(1)
        }
    }
}

/**
 * Ends the hold after a restore: 72 hours from now, unless another deletion is pending. Returns the new end, or
 * `null` when nothing changed. The caller owes the person a [emitPrivacyFlipWarning] in the same transaction.
 */
internal fun releasePrivacyWindow(
    conn: Connection,
    userId: UUID,
): Instant? {
    lockUser(conn, userId)
    return conn.prepareStatement(SQL_RELEASE).use { ps ->
        ps.setObject(1, userId)
        ps.setObject(2, userId)
        ps.executeQuery().use { rs -> if (rs.next()) rs.getTimestamp(1).toInstant() else null }
    }
}

/** Tells the person when their profile becomes public. Dispatch the returned id after the commit. */
internal fun NotificationEmitter.emitPrivacyFlipWarning(
    conn: Connection,
    userId: UUID,
    windowEnds: Instant,
): UUID? =
    emit(
        conn = conn,
        recipientId = userId,
        actorUserId = null,
        type = NotificationType.PRIVACY_FLIP_WARNING,
        targetType = null,
        targetId = null,
        bodyData = buildJsonObject { put("privacy_flip_scheduled_at", JsonPrimitive(windowEnds.toString())) },
    )

private fun lockUser(
    conn: Connection,
    userId: UUID,
) = conn.prepareStatement(SQL_LOCK).use { ps ->
    ps.setObject(1, userId)
    ps.executeQuery().close()
}

@AllowMissingBlockJoin("row lock on the account's own row, no viewer")
private const val SQL_LOCK = "SELECT 1 FROM users WHERE id = ? FOR NO KEY UPDATE"

private const val SQL_HOLD =
    """
    WITH pending AS (
        SELECT MAX(scheduled_hard_delete_at) AS latest
          FROM deletion_requests
         WHERE user_id = ? AND cancelled_at IS NULL AND executed_at IS NULL
    ),
    held AS (
        UPDATE users
           SET privacy_flip_scheduled_at =
               GREATEST(privacy_flip_scheduled_at, (SELECT latest FROM pending) + INTERVAL '30 days')
         WHERE id = ? AND deleted_at IS NULL AND privacy_flip_scheduled_at > NOW()
    )
    SELECT latest IS NOT NULL FROM pending
    """

private const val SQL_RELEASE =
    """
    UPDATE users
       SET privacy_flip_scheduled_at = NOW() + INTERVAL '72 hours'
     WHERE id = ? AND deleted_at IS NULL AND privacy_flip_scheduled_at > NOW() + INTERVAL '72 hours'
       AND NOT EXISTS (
           SELECT 1 FROM deletion_requests
            WHERE user_id = ? AND cancelled_at IS NULL AND executed_at IS NULL
       )
    RETURNING privacy_flip_scheduled_at
    """
