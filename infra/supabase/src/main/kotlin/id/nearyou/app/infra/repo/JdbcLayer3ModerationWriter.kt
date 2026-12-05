package id.nearyou.app.infra.repo

import id.nearyou.data.repository.Layer3ModerationWriter
import id.nearyou.data.repository.Layer3WriteResult
import id.nearyou.data.repository.ReportTargetType
import java.sql.SQLException
import java.util.UUID
import javax.sql.DataSource

/**
 * JDBC-backed [Layer3ModerationWriter]. Each helper opens its own connection
 * + transaction (the orchestrator does NOT supply a `Connection` — the writer
 * owns the transaction lifecycle per `text-moderation-perspective-api-layer/spec.md`
 * `### Requirement: AutoHide outcome flips is_auto_hidden and writes queue row in
 * one SQL transaction (with soft-delete guard)`).
 *
 * **Vendor history**: the SQL trigger string `'perspective_api_high_score'` is fixed
 * in the V9 schema `moderation_queue.trigger` CHECK constraint enum and persists as
 * a historical artifact (vendor pivoted from Perspective → OpenAI Moderation
 * mid-implementation; renaming the trigger would require a Flyway migration,
 * deferred to a future change).
 *
 * The `AND deleted_at IS NULL` predicate on the UPDATE matches the canonical V9
 * writer pattern at [`V9__reports_moderation.sql:36`](backend/ktor/src/main/resources/db/migration/V9__reports_moderation.sql).
 * If the UPDATE returns zero rows (the author soft-deleted the target before the async
 * dispatch), the deleted row's flag is left alone but the queue INSERT still runs and
 * commits, so the evidence row is kept (#617). Zero rows would also match a target that
 * never existed; that cannot happen here because dispatch runs after the content's own
 * INSERT commits, and the FlagOnly path has the same unconditional INSERT.
 */
class JdbcLayer3ModerationWriter(
    private val dataSource: DataSource,
) : Layer3ModerationWriter {
    override fun applyAutoHideAndQueue(
        targetType: ReportTargetType,
        targetId: UUID,
        score: Double,
    ): Layer3WriteResult {
        require(targetType == ReportTargetType.POST || targetType == ReportTargetType.REPLY) {
            "Layer 3 only applies to POST / REPLY targets; got $targetType"
        }
        val updateSql =
            when (targetType) {
                ReportTargetType.POST ->
                    "UPDATE posts SET is_auto_hidden = TRUE WHERE id = ? AND deleted_at IS NULL"
                ReportTargetType.REPLY ->
                    "UPDATE post_replies SET is_auto_hidden = TRUE WHERE id = ? AND deleted_at IS NULL"
                ReportTargetType.USER, ReportTargetType.CHAT_MESSAGE ->
                    error("unreachable — guarded by require() above")
            }
        dataSource.connection.use { conn ->
            val previousAutoCommit = conn.autoCommit
            conn.autoCommit = false
            try {
                val flipped =
                    conn.prepareStatement(updateSql).use { ps ->
                        ps.setObject(1, targetId)
                        ps.executeUpdate()
                    }
                // flipped == 0: the author soft-deleted the target before this dispatch. The
                // guarded UPDATE leaves the deleted row's flag alone; the queue row is still
                // written (the same INSERT the FlagOnly path runs) so the evidence is kept.
                val inserted =
                    conn.prepareStatement(QUEUE_INSERT_SQL).use { ps ->
                        ps.setString(1, targetType.wire)
                        ps.setObject(2, targetId)
                        ps.executeUpdate()
                    }
                conn.commit()
                return when {
                    flipped == 0 -> Layer3WriteResult.SoftDeletedTarget
                    inserted == 1 -> Layer3WriteResult.Applied
                    else -> Layer3WriteResult.QueueConflictNoOp
                }
            } catch (t: Throwable) {
                try {
                    conn.rollback()
                } catch (_: SQLException) {
                    // Defense in depth — if rollback also fails, surface the original cause.
                }
                throw t
            } finally {
                conn.autoCommit = previousAutoCommit
            }
        }
    }

    override fun applyFlagQueue(
        targetType: ReportTargetType,
        targetId: UUID,
        score: Double,
    ): Layer3WriteResult {
        require(targetType == ReportTargetType.POST || targetType == ReportTargetType.REPLY) {
            "Layer 3 only applies to POST / REPLY targets; got $targetType"
        }
        dataSource.connection.use { conn ->
            val previousAutoCommit = conn.autoCommit
            conn.autoCommit = false
            try {
                val inserted =
                    conn.prepareStatement(QUEUE_INSERT_SQL).use { ps ->
                        ps.setString(1, targetType.wire)
                        ps.setObject(2, targetId)
                        ps.executeUpdate()
                    }
                conn.commit()
                return if (inserted == 1) Layer3WriteResult.Applied else Layer3WriteResult.QueueConflictNoOp
            } catch (t: Throwable) {
                try {
                    conn.rollback()
                } catch (_: SQLException) {
                    // Defense in depth.
                }
                throw t
            } finally {
                conn.autoCommit = previousAutoCommit
            }
        }
    }

    companion object {
        internal const val QUEUE_INSERT_SQL: String =
            "INSERT INTO moderation_queue (target_type, target_id, trigger) " +
                "VALUES (?, ?, 'perspective_api_high_score') " +
                "ON CONFLICT (target_type, target_id, trigger) DO NOTHING"
    }
}
