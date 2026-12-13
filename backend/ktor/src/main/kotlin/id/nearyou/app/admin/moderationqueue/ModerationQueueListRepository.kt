package id.nearyou.app.admin.moderationqueue

import id.nearyou.app.admin.actionslog.ActionLogCursor
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

/**
 * Read-only repository for the admin Moderation Queue viewer (`admin-moderation-
 * queue` capability). Backs `GET /admin/moderation-queue`; the dashboard's
 * queue-depth card reuses [EXCLUDED_TRIGGERS_SQL].
 *
 * Unlike the report queue (`FROM reports`, one representative queue row per
 * target), this lists `moderation_queue` rows themselves, so the rows system
 * writers produce with no user report (Layer-3 AutoHide/FlagOnly, `uu_ite`,
 * `area_spam`, login anomaly) are reachable (design D1/D2).
 *
 *  - Every filter value is bound positionally; the only SQL literals are the
 *    fixed [EXCLUDED_TRIGGERS_SQL] scope (design D3) and the target joins.
 *  - Raw reads of `moderation_queue` / `reports` / `users` / the content base
 *    tables are permitted here: admin module, exempt from the `RawFromPostsRule`
 *    / `BlockExclusionJoinRule` Detekt rules by package (`openspec/project.md`
 *    § Coding Conventions). Admins moderate everything.
 *  - No write path: resolution goes through `ReportResolutionRepository`.
 */
class ModerationQueueListRepository(
    private val dataSource: DataSource,
) {
    /** One page newest-first plus the cursor for the next-older page (null = last). */
    fun query(q: ModerationQueueQuery): ModerationQueuePage {
        val conditions = mutableListOf("mq.trigger NOT IN $EXCLUDED_TRIGGERS_SQL")
        val params = mutableListOf<Any>()
        q.status?.let {
            conditions += "mq.status = ?"
            params += it
        }
        q.trigger?.let {
            conditions += "mq.trigger = ?"
            params += it
        }
        q.targetType?.let {
            conditions += "mq.target_type = ?"
            params += it
        }
        q.cursor?.let {
            conditions += "(mq.created_at, mq.id) < (?, ?)"
            params += Timestamp.from(it.createdAt)
            params += it.id
        }

        val sql =
            """
            SELECT mq.id, mq.created_at, mq.target_type, mq.target_id, mq.trigger,
                   mq.priority, mq.status, mq.resolution, mq.notes,
                   (SELECT COUNT(*) FROM reports r
                     WHERE r.target_type = mq.target_type AND r.target_id = mq.target_id) AS report_count,
                   CASE mq.target_type
                       WHEN 'user' THEN tu.id
                       WHEN 'post' THEN p.author_id
                       WHEN 'reply' THEN pr.author_id
                       WHEN 'chat_message' THEN cm.sender_id
                   END AS action_user_id,
                   CASE mq.target_type
                       WHEN 'user' THEN tu.id IS NOT NULL
                       WHEN 'post' THEN p.id IS NOT NULL
                       WHEN 'reply' THEN pr.id IS NOT NULL
                       WHEN 'chat_message' THEN cm.id IS NOT NULL
                   END AS target_exists,
                   COALESCE(tu.deleted_at, p.deleted_at, pr.deleted_at) IS NOT NULL AS target_deleted,
                   cm.redacted_at IS NOT NULL AS target_redacted,
                   COALESCE(p.is_auto_hidden, pr.is_auto_hidden, FALSE) AS target_auto_hidden
              FROM moderation_queue mq
              LEFT JOIN users tu         ON mq.target_type = 'user'         AND tu.id = mq.target_id
              LEFT JOIN posts p          ON mq.target_type = 'post'         AND p.id = mq.target_id
              LEFT JOIN post_replies pr  ON mq.target_type = 'reply'        AND pr.id = mq.target_id
              LEFT JOIN chat_messages cm ON mq.target_type = 'chat_message' AND cm.id = mq.target_id
             WHERE ${conditions.joinToString(" AND ")}
             ORDER BY mq.created_at DESC, mq.id DESC
             LIMIT ?
            """.trimIndent()

        val fetched = mutableListOf<ModerationQueueRow>()
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                var i = 1
                params.forEach { ps.setObject(i++, it) }
                ps.setInt(i, q.pageSize + 1)
                ps.executeQuery().use { rs -> while (rs.next()) fetched += rs.toRow() }
            }
        }
        val hasOlder = fetched.size > q.pageSize
        val display = if (hasOlder) fetched.take(q.pageSize) else fetched
        val nextCursor = if (hasOlder) display.last().let { ActionLogCursor(it.createdAt, it.id) } else null
        return ModerationQueuePage(display, nextCursor)
    }

    private fun ResultSet.toRow(): ModerationQueueRow =
        ModerationQueueRow(
            id = getObject("id", UUID::class.java),
            createdAt = getTimestamp("created_at").toInstant(),
            targetType = getString("target_type"),
            targetId = getObject("target_id", UUID::class.java),
            trigger = getString("trigger"),
            priority = getInt("priority"),
            status = getString("status"),
            resolution = getString("resolution"),
            notes = getString("notes"),
            reportCount = getLong("report_count"),
            actionUserId = getObject("action_user_id", UUID::class.java),
            targetState =
                when {
                    !getBoolean("target_exists") -> TargetState.GONE
                    getBoolean("target_deleted") -> TargetState.DELETED
                    getBoolean("target_redacted") -> TargetState.REDACTED
                    getBoolean("target_auto_hidden") -> TargetState.AUTO_HIDDEN
                    else -> TargetState.VISIBLE
                },
        )

    companion object {
        /** Same page size as the report queue / audit-log viewer. */
        const val PAGE_SIZE: Int = 50

        /**
         * Triggers owned by a dedicated surface (design D3): `username_flagged`
         * resolves only in Username oversight; `csam_detected` records an
         * already-enforced fixed-policy takedown. The listing and the dashboard
         * count exclude them, and the shared resolve endpoint rejects them, all
         * from this one set.
         */
        val OWNED_ELSEWHERE_TRIGGERS: Set<String> = setOf("username_flagged", "csam_detected")

        /** [OWNED_ELSEWHERE_TRIGGERS] as a fixed SQL `NOT IN` literal, not a filter. */
        val EXCLUDED_TRIGGERS_SQL: String = OWNED_ELSEWHERE_TRIGGERS.joinToString(", ", "(", ")") { "'$it'" }
    }
}

/** Current state of a queue row's target, for the reviewer. */
enum class TargetState(val label: String) {
    VISIBLE("visible"),
    AUTO_HIDDEN("auto-hidden"),
    DELETED("deleted"),
    REDACTED("redacted"),
    GONE("gone"),
}

data class ModerationQueueRow(
    val id: UUID,
    val createdAt: Instant,
    val targetType: String,
    val targetId: UUID,
    val trigger: String,
    val priority: Int,
    val status: String,
    val resolution: String?,
    val notes: String?,
    val reportCount: Long,
    val actionUserId: UUID?,
    val targetState: TargetState,
)

data class ModerationQueueQuery(
    val status: String? = null,
    val trigger: String? = null,
    val targetType: String? = null,
    val cursor: ActionLogCursor? = null,
    val pageSize: Int = ModerationQueueListRepository.PAGE_SIZE,
)

data class ModerationQueuePage(
    val rows: List<ModerationQueueRow>,
    val nextCursor: ActionLogCursor?,
)
