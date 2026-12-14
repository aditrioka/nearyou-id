package id.nearyou.app.admin.moderationqueue

import java.sql.Connection
import java.util.UUID

/**
 * The user a `moderation_queue` target belongs to: `post` / `reply` → its
 * author, `user` → itself, `chat_message` → its sender. Null when the target row
 * no longer exists (hard-deleted) or the type is unknown.
 *
 * Shared by the resolve endpoint (author enforcement, `ReportResolutionRepository`)
 * and the flag writer ([ModerationQueueFlagRepository]: target existence +
 * `after_state.user_id`) so the two cannot drift. Raw table reads are fine here:
 * the admin package is exempt from the `visible_*` / block-exclusion lint.
 */
internal fun resolveQueueTargetUser(
    conn: Connection,
    targetType: String,
    targetId: UUID,
): UUID? {
    val sql =
        when (targetType) {
            "post" -> "SELECT author_id AS uid FROM posts WHERE id = ?"
            "reply" -> "SELECT author_id AS uid FROM post_replies WHERE id = ?"
            "user" -> "SELECT id AS uid FROM users WHERE id = ?"
            "chat_message" -> "SELECT sender_id AS uid FROM chat_messages WHERE id = ?"
            else -> return null
        }
    return conn.prepareStatement(sql).use { ps ->
        ps.setObject(1, targetId)
        ps.executeQuery().use { rs -> if (rs.next()) rs.getObject("uid", UUID::class.java) else null }
    }
}
