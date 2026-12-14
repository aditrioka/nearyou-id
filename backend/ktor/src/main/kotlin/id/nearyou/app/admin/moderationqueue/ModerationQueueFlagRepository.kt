package id.nearyou.app.admin.moderationqueue

import id.nearyou.app.admin.auth.AdminAuditLogger
import id.nearyou.app.admin.ratelimit.ModerationQueueFlagRateLimiter
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.sql.Connection
import java.util.UUID
import javax.sql.DataSource

/**
 * The only writer of `moderation_queue.trigger = 'admin_flag'` rows
 * (`admin-flag-for-review`): backs `POST /admin/moderation-queue/flag`.
 *
 * One transaction (design D4): the per-admin cap, the target lookup, a
 * `SELECT … FOR UPDATE` on the target's existing `admin_flag` row, then insert /
 * reopen / no-op, then one `moderation_queue_flagged` audit row — commit or roll
 * back together. Idempotency rests on the V9 `UNIQUE (target_type, target_id,
 * trigger)`: a pending flag is a no-op, a resolved one reopens (the
 * `username_flagged` precedent), and a racing first insert loses to
 * `ON CONFLICT DO NOTHING`. A flag enforces nothing and notifies no one.
 */
class ModerationQueueFlagRepository(
    private val dataSource: DataSource,
    private val auditLogger: AdminAuditLogger,
    private val rateLimiter: ModerationQueueFlagRateLimiter,
) {
    fun flag(
        targetType: FlagTargetType,
        targetId: UUID,
        note: String,
        actingAdminId: UUID,
        ip: String,
        userAgent: String?,
    ): FlagOutcome =
        dataSource.connection.use { conn ->
            conn.autoCommit = false
            try {
                val outcome = flagInTx(conn, targetType, targetId, note, actingAdminId, ip, userAgent)
                if (outcome is FlagOutcome.Flagged || outcome is FlagOutcome.Reopened) conn.commit() else conn.rollback()
                outcome
            } catch (e: Throwable) {
                runCatching { conn.rollback() }
                throw e
            } finally {
                runCatching { conn.autoCommit = true }
            }
        }

    @Suppress("LongParameterList")
    private fun flagInTx(
        conn: Connection,
        targetType: FlagTargetType,
        targetId: UUID,
        note: String,
        actingAdminId: UUID,
        ip: String,
        userAgent: String?,
    ): FlagOutcome {
        if (rateLimiter.isAtOrOverCap(conn, actingAdminId)) return FlagOutcome.RateLimited
        val userId = resolveQueueTargetUser(conn, targetType.wire, targetId) ?: return FlagOutcome.TargetNotFound

        val existing = lockExisting(conn, targetType, targetId)
        val (queueId, priorResolution) =
            when {
                existing == null ->
                    (insert(conn, targetType, targetId, note) ?: return FlagOutcome.AlreadyPending) to null
                existing.status == STATUS_PENDING -> return FlagOutcome.AlreadyPending
                else -> {
                    reopen(conn, existing.id, note)
                    existing.id to existing.resolution
                }
            }

        auditLogger.logModerationQueueFlagged(
            conn = conn,
            adminId = actingAdminId,
            queueId = queueId,
            note = note,
            beforeState =
                if (existing == null) {
                    null
                } else {
                    buildJsonObject {
                        put("status", JsonPrimitive(existing.status))
                        put("resolution", priorResolution?.let { JsonPrimitive(it) } ?: JsonNull)
                    }
                },
            afterState =
                buildJsonObject {
                    put("status", JsonPrimitive(STATUS_PENDING))
                    put("trigger", JsonPrimitive(TRIGGER_ADMIN_FLAG))
                    put("target_type", JsonPrimitive(targetType.wire))
                    put("target_id", JsonPrimitive(targetId.toString()))
                    put("user_id", JsonPrimitive(userId.toString()))
                },
            ip = ip,
            userAgent = userAgent,
        )
        return if (existing == null) FlagOutcome.Flagged(queueId) else FlagOutcome.Reopened(queueId)
    }

    private fun lockExisting(
        conn: Connection,
        targetType: FlagTargetType,
        targetId: UUID,
    ): ExistingFlag? =
        conn.prepareStatement(
            "SELECT id, status, resolution FROM moderation_queue " +
                "WHERE target_type = ? AND target_id = ? AND trigger = 'admin_flag' FOR UPDATE",
        ).use { ps ->
            ps.setString(1, targetType.wire)
            ps.setObject(2, targetId)
            ps.executeQuery().use { rs ->
                if (rs.next()) {
                    ExistingFlag(rs.getObject("id", UUID::class.java), rs.getString("status"), rs.getString("resolution"))
                } else {
                    null
                }
            }
        }

    /** The new row's id, or null when a concurrent flag inserted first. */
    private fun insert(
        conn: Connection,
        targetType: FlagTargetType,
        targetId: UUID,
        note: String,
    ): UUID? =
        conn.prepareStatement(
            "INSERT INTO moderation_queue (target_type, target_id, trigger, notes) " +
                "VALUES (?, ?, 'admin_flag', ?) " +
                "ON CONFLICT (target_type, target_id, trigger) DO NOTHING RETURNING id",
        ).use { ps ->
            ps.setString(1, targetType.wire)
            ps.setObject(2, targetId)
            ps.setString(3, note)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getObject("id", UUID::class.java) else null }
        }

    private fun reopen(
        conn: Connection,
        queueId: UUID,
        note: String,
    ) {
        conn.prepareStatement(
            "UPDATE moderation_queue SET status = 'pending', resolution = NULL, resolved_by = NULL, " +
                "resolved_at = NULL, notes = ?, created_at = NOW() WHERE id = ? AND status = 'resolved'",
        ).use { ps ->
            ps.setString(1, note)
            ps.setObject(2, queueId)
            check(ps.executeUpdate() == 1) { "locked resolved admin_flag row did not reopen" }
        }
    }

    private data class ExistingFlag(
        val id: UUID,
        val status: String,
        val resolution: String?,
    )

    private companion object {
        const val STATUS_PENDING = "pending"
        const val TRIGGER_ADMIN_FLAG = "admin_flag"
    }
}

/** The flaggable target types — the `moderation_queue.target_type` CHECK enum
 *  (V9). The route maps the form field onto this allowlist before any write. */
enum class FlagTargetType(val wire: String) {
    POST("post"),
    REPLY("reply"),
    USER("user"),
    CHAT_MESSAGE("chat_message"),
    ;

    companion object {
        fun fromWire(value: String?): FlagTargetType? = entries.firstOrNull { it.wire == value }
    }
}

sealed interface FlagOutcome {
    /** A new `admin_flag` row was inserted. */
    data class Flagged(val queueId: UUID) : FlagOutcome

    /** A resolved `admin_flag` row was reopened. */
    data class Reopened(val queueId: UUID) : FlagOutcome

    /** The target already has a pending `admin_flag` row (or a concurrent flag won). */
    data object AlreadyPending : FlagOutcome

    /** No row exists for the target. */
    data object TargetNotFound : FlagOutcome

    /** The acting admin is at the per-hour flag cap. */
    data object RateLimited : FlagOutcome
}
