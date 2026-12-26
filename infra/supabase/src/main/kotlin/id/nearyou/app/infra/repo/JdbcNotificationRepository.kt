package id.nearyou.app.infra.repo

import id.nearyou.app.core.domain.lint.AllowMissingBlockJoin
import id.nearyou.data.repository.NotificationRepository
import id.nearyou.data.repository.NotificationRow
import id.nearyou.data.repository.NotificationType
import org.postgresql.util.PGobject
import org.slf4j.LoggerFactory
import java.sql.Connection
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

/**
 * JDBC implementation of [NotificationRepository]. SQL lives here so the
 * interface in `:core:data` stays DB-agnostic.
 *
 * Write-side methods accept a [Connection]; read-side methods open their own
 * connection from [dataSource]. The cross-table reads are [isBlockedBetween]'s
 * `user_blocks` existence check, [listByUser]'s actor identity LEFT JOIN over
 * `visible_users` (shadow-ban + soft-delete safe) with a bidirectional `user_blocks`
 * exclusion between the recipient and the actor, its [BODY_DATA_FOR_RECIPIENT] over
 * `chat_messages` and `post_replies`, and [VISIBLE_TO_RECIPIENT_PREDICATE], which every read and
 * mark-read statement for a recipient carries. [findById] does not:
 * it resolves the row for the push that follows its own insert.
 */
class JdbcNotificationRepository(
    private val dataSource: DataSource,
) : NotificationRepository {
    override fun insert(
        conn: Connection,
        recipientId: UUID,
        type: NotificationType,
        actorUserId: UUID?,
        targetType: String?,
        targetId: UUID?,
        bodyDataJson: String,
    ): UUID {
        val jsonb =
            PGobject().apply {
                this.type = "jsonb"
                this.value = bodyDataJson
            }
        conn.prepareStatement(
            """
            INSERT INTO notifications (user_id, type, actor_user_id, target_type, target_id, body_data)
            VALUES (?, ?, ?, ?, ?, ?)
            RETURNING id
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, recipientId)
            ps.setString(2, type.wire)
            if (actorUserId != null) ps.setObject(3, actorUserId) else ps.setNull(3, java.sql.Types.OTHER)
            if (targetType != null) ps.setString(4, targetType) else ps.setNull(4, java.sql.Types.VARCHAR)
            if (targetId != null) ps.setObject(5, targetId) else ps.setNull(5, java.sql.Types.OTHER)
            ps.setObject(6, jsonb)
            ps.executeQuery().use { rs ->
                check(rs.next()) { "INSERT ... RETURNING produced no row" }
                return rs.getObject("id", UUID::class.java)
            }
        }
    }

    override fun isBlockedBetween(
        conn: Connection,
        userA: UUID,
        userB: UUID,
    ): Boolean {
        conn.prepareStatement(
            """
            SELECT 1 FROM user_blocks
             WHERE (blocker_id = ? AND blocked_id = ?)
                OR (blocker_id = ? AND blocked_id = ?)
             LIMIT 1
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, userA)
            ps.setObject(2, userB)
            ps.setObject(3, userB)
            ps.setObject(4, userA)
            ps.executeQuery().use { rs ->
                return rs.next()
            }
        }
    }

    override fun listByUser(
        userId: UUID,
        cursorCreatedAt: Instant?,
        cursorId: UUID?,
        unreadOnly: Boolean,
        limit: Int,
    ): List<NotificationRow> {
        val sql =
            buildString {
                append(
                    """
                    SELECT n.id, n.user_id, n.type, n.actor_user_id, n.target_type, n.target_id,
                           $BODY_DATA_FOR_RECIPIENT::text AS body_data_json, n.created_at, n.read_at,
                           vu.username AS actor_username, vu.display_name AS actor_display_name
                      FROM notifications n
                    """.trimIndent(),
                )
                // Read-time actor identity (design D1/D2): visible_users masks a soft-deleted or
                // shadow-banned actor; the bidirectional user_blocks clause masks an actor blocked
                // in either direction since the emit. LEFT JOIN: the row itself is never dropped.
                append(ACTOR_IDENTITY_JOIN)
                append("\n WHERE n.user_id = ?")
                // Unknown types are filtered in SQL so LIMIT semantics stay exact —
                // the previous post-fetch skip (toRowOrNull → drop) made a page with
                // a version-skewed row look short, so the service emitted
                // nextCursor=null and silently truncated all older notifications
                // (2026-06-10 audit, finding 03-#8). toRowOrNull stays as defense.
                append("\n   AND n.type IN (${NotificationType.entries.joinToString(",") { "?" }})")
                append("\n   AND ").append(VISIBLE_TO_RECIPIENT_PREDICATE)
                if (unreadOnly) append("\n   AND ").append(UNREAD_ONLY_PREDICATE)
                if (cursorCreatedAt != null && cursorId != null) {
                    append("\n   AND (n.created_at, n.id) < (?, ?)")
                }
                append("\n ORDER BY n.created_at DESC, n.id DESC")
                append("\n LIMIT ?")
            }
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                var i = 1
                ps.setObject(i++, userId)
                NotificationType.entries.forEach { ps.setString(i++, it.wire) }
                if (cursorCreatedAt != null && cursorId != null) {
                    ps.setTimestamp(i++, Timestamp.from(cursorCreatedAt))
                    ps.setObject(i++, cursorId)
                }
                ps.setInt(i, limit)
                ps.executeQuery().use { rs ->
                    val out = mutableListOf<NotificationRow>()
                    while (rs.next()) {
                        val row =
                            rs.toRowOrNull()?.copy(
                                actorUsername = rs.getString("actor_username"),
                                actorDisplayName = rs.getString("actor_display_name"),
                            )
                        if (row != null) out += row
                    }
                    return out
                }
            }
        }
    }

    override fun countUnread(userId: UUID): Long {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                SELECT COUNT(*) FROM notifications n
                 WHERE n.user_id = ? AND $UNREAD_ONLY_PREDICATE
                   AND $VISIBLE_TO_RECIPIENT_PREDICATE
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, userId)
                ps.executeQuery().use { rs ->
                    rs.next()
                    return rs.getLong(1)
                }
            }
        }
    }

    override fun markRead(
        userId: UUID,
        notificationId: UUID,
    ): Int {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                UPDATE notifications n
                   SET read_at = NOW()
                 WHERE n.id = ? AND n.user_id = ? AND $UNREAD_ONLY_PREDICATE
                   AND $VISIBLE_TO_RECIPIENT_PREDICATE
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, notificationId)
                ps.setObject(2, userId)
                return ps.executeUpdate()
            }
        }
    }

    override fun markAllRead(userId: UUID): Int {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                UPDATE notifications n
                   SET read_at = NOW()
                 WHERE n.user_id = ? AND $UNREAD_ONLY_PREDICATE
                   AND $VISIBLE_TO_RECIPIENT_PREDICATE
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, userId)
                return ps.executeUpdate()
            }
        }
    }

    override fun existsForUser(
        userId: UUID,
        notificationId: UUID,
    ): Boolean {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                SELECT 1 FROM notifications n
                 WHERE n.id = ? AND n.user_id = ?
                   AND $VISIBLE_TO_RECIPIENT_PREDICATE
                 LIMIT 1
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, notificationId)
                ps.setObject(2, userId)
                ps.executeQuery().use { rs ->
                    return rs.next()
                }
            }
        }
    }

    override fun findById(notificationId: UUID): NotificationRow? {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                SELECT id, user_id, type, actor_user_id, target_type, target_id,
                       body_data::text AS body_data_json, created_at, read_at
                  FROM notifications
                 WHERE id = ?
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, notificationId)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) return null
                    return rs.toRowOrNull()
                }
            }
        }
    }

    private fun ResultSet.toRowOrNull(): NotificationRow? {
        val rawType = getString("type")
        val type = NotificationType.fromWireOrNull(rawType)
        if (type == null) {
            val id = getObject("id", UUID::class.java)
            log.warn(
                "event=notification_row_skipped reason=unknown_type id={} type={}",
                id,
                rawType,
            )
            return null
        }
        return NotificationRow(
            id = getObject("id", UUID::class.java),
            userId = getObject("user_id", UUID::class.java),
            type = type,
            actorUserId = getObject("actor_user_id", UUID::class.java),
            targetType = getString("target_type"),
            targetId = getObject("target_id", UUID::class.java),
            bodyDataJson = getString("body_data_json"),
            createdAt = getTimestamp("created_at").toInstant(),
            readAt = getTimestamp("read_at")?.toInstant(),
        )
    }

    companion object {
        private val log = LoggerFactory.getLogger(JdbcNotificationRepository::class.java)

        /** The list's unread filter, matching the `notifications_user_unread_idx` partial-index predicate.
         *  Public so `NotificationReadPathTest` EXPLAINs the exact text this repository emits. */
        const val UNREAD_ONLY_PREDICATE = "n.read_at IS NULL"

        /**
         * A chat notification and its message are visible together (in-app-notifications § "Chat
         * notifications follow the visibility of the chat message"): the sender rule of
         * `ChatRepository.listMessages`, on raw `users` like there. `chat_message` names the sender in
         * `actor_user_id`; `chat_message_redacted` has no actor, so its sender comes from the message
         * in `target_id`, and the sender's own notice stays. Any other type makes the CASE NULL and is
         * kept. For the alias `n`, in `WHERE`, so LIMIT and the cursor stay exact. Public because the
         * data export's notifications file applies the same rule.
         */
        @AllowMissingBlockJoin("tests the message sender's visibility for rows the recipient already owns; returns no user or message data")
        const val VISIBLE_TO_RECIPIENT_PREDICATE = """NOT EXISTS (
                     SELECT 1 FROM users su
                      WHERE su.is_shadow_banned = TRUE
                        AND su.id = CASE n.type
                                      WHEN 'chat_message' THEN n.actor_user_id
                                      WHEN 'chat_message_redacted' THEN (
                                        SELECT cm.sender_id FROM chat_messages cm
                                         WHERE cm.id = n.target_id AND cm.sender_id <> n.user_id
                                      )
                                    END
                   )"""

        /**
         * The list read's `body_data`, without text that was removed since the emit
         * (in-app-notifications § "body_data shape per emitted type"): `preview` is null once an admin has redacted
         * the message, and `reply_excerpt` is null once the reply is deleted, while moderation hides it, and while its
         * author's name is masked: `vu` is [ACTOR_IDENTITY_JOIN]'s alias. The stored row stays as emitted.
         */
        @AllowMissingBlockJoin("tests the state of the row's own message or reply; returns no data from either")
        private const val BODY_DATA_FOR_RECIPIENT = """(CASE
                             WHEN n.type = 'chat_message' AND EXISTS (
                               SELECT 1 FROM chat_messages cm
                                WHERE cm.id = n.target_id AND cm.redacted_at IS NOT NULL
                             ) THEN jsonb_set(n.body_data, '{preview}', 'null')
                             WHEN n.type = 'post_replied' AND (vu.id IS NULL OR NOT EXISTS (
                               SELECT 1 FROM post_replies pr
                                WHERE pr.id = (n.body_data->>'reply_id')::uuid AND pr.deleted_at IS NULL
                                  AND pr.is_auto_hidden = FALSE
                             )) THEN jsonb_set(n.body_data, '{reply_excerpt}', 'null', false)
                             ELSE n.body_data
                           END)"""

        /**
         * The list read's actor-identity join (in-app-notifications § "List items carry a block- and
         * shadow-ban-safe actor identity"). `visible_users` sits outside `BlockExclusionJoinRule`'s
         * protected-table pattern, so `NotificationReadPathTest` (not lint) guards this predicate. Same
         * directional-fragment form as the profile other-user read (`JdbcUserProfileReader`).
         */
        private const val ACTOR_IDENTITY_JOIN = """
  LEFT JOIN visible_users vu
         ON vu.id = n.actor_user_id
        AND NOT EXISTS (
              SELECT 1 FROM user_blocks
               WHERE (blocker_id = n.user_id AND blocked_id = vu.id)
                  OR (blocker_id = vu.id AND blocked_id = n.user_id)
            )"""
    }
}
