package id.nearyou.app.admin.appealreview

import id.nearyou.app.admin.actionslog.ActionLogCursor
import id.nearyou.app.admin.auth.AdminAuditLogger
import id.nearyou.app.admin.moderation.BanPrimitives
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.sql.Connection
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

/** A pending appeal projected for the admin review queue. */
data class AppealQueueRow(
    val id: UUID,
    val userId: UUID,
    val actionType: String,
    val appealText: String,
    val createdAt: Instant,
    /** The appellant's LIVE ban is CSAM-origin (`is_banned AND ban_origin = 'csam'`): labelled, owner-only to approve. */
    val csamOrigin: Boolean = false,
)

/** One page of the pending queue plus the cursor for the next-newer page (null = last page). */
data class AppealQueuePage(
    val rows: List<AppealQueueRow>,
    val nextCursor: ActionLogCursor?,
)

/** Typed result of an appeal decision (approve / reject). */
sealed interface AppealDecisionOutcome {
    /**
     * The appeal transitioned `pending → approved | rejected` (+ the unban on approve) + one audit row
     * + one `appeal_decided` notification.
     */
    data object Applied : AppealDecisionOutcome

    /** The appeal was already decided — benign no-op, no enforcement, no second audit row. */
    data object NoOpAlreadyResolved : AppealDecisionOutcome

    /** No appeal resolves to the id. */
    data object NotFound : AppealDecisionOutcome

    /**
     * Approve only: the appellant is banned under a DIFFERENT action than the one the
     * appeal was filed against, so the appeal was closed as `superseded` and nothing
     * was lifted (no audit row, no notification).
     */
    data object Superseded : AppealDecisionOutcome

    /** Approve only: the live ban is CSAM-origin and the acting admin is not `owner` — nothing written. */
    data object ForbiddenCsamOrigin : AppealDecisionOutcome
}

/**
 * Write repository for the admin appeals-review surface (`admin-appeal-review`).
 * Backs `GET /admin/appeals` (pending queue), `POST /admin/appeals/{id}/approve`
 * (lifts the moderation action → unban), and `POST /admin/appeals/{id}/reject`.
 *
 * Admin module (`id.nearyou.app.admin.*`) — exempt from the `RawFromPostsRule` /
 * `BlockExclusionJoinRule` Detekt rules; raw `UPDATE users` is the sanctioned
 * admin moderation write (mirrors `ReportResolutionRepository`). NO destructive-
 * action rate limiter: approve is RESTORATIVE and reject alters no user state, so
 * neither is counted by `admin-destructive-action-rate-limit` (design D6).
 *
 * Idempotency + the two-admins race are serialized by the row
 * locks — `users` first, then `appeals`, the order every ban path takes too, so a
 * decision racing a ban cannot deadlock — + the `WHERE status = 'pending'`
 * precondition (the report-resolution precedent): a re-decision of an already-decided appeal is a benign no-op with
 * no `users` write, no second audit row, and no second notification.
 *
 * Each applied decision also writes one `appeal_decided` notification for the
 * appellant (`appeal-decision-notification`) via the shipped admin notification
 * pattern — a RAW in-tx `INSERT INTO notifications` (like `account_action_applied`
 * / `chat_message_redacted`), NOT the social `NotificationEmitter`. In-app feed
 * only: nothing is handed to the push dispatcher, so no FCM push.
 */
class AppealReviewRepository(
    private val dataSource: DataSource,
    private val auditLogger: AdminAuditLogger,
) {
    /**
     * Oldest-first page of pending appeals (the `appeals_pending_created_idx` scan
     * path), keyset-paginated over `(created_at, id)` ASC — reusing the
     * [ActionLogCursor] codec, NOT a second one (the `admin-report-queue`
     * precedent). Fetches `pageSize + 1` rows: the extra row signals "there is a
     * newer page" and its predecessor becomes the next cursor — no `OFFSET`, no
     * total-count query (docs/11 §3).
     */
    fun listPending(
        pageSize: Int,
        cursor: ActionLogCursor?,
    ): AppealQueuePage {
        require(pageSize > 0) { "pageSize must be positive" }
        val sql =
            buildString {
                // The users join projects the live ban's origin for the CSAM label (V42). An
                // inner join is safe: appeals.user_id is ON DELETE CASCADE, so every appeal has its user.
                append("SELECT a.id, a.user_id, a.action_type, a.appeal_text, a.created_at,\n")
                append("       (u.is_banned AND u.ban_origin IS NOT DISTINCT FROM 'csam') AS csam_origin\n")
                append("  FROM appeals a\n  JOIN users u ON u.id = a.user_id\n WHERE a.status = 'pending'")
                // Keyset "newer" predicate aligned with the ASC ordering; `id` breaks created_at ties.
                if (cursor != null) append("\n   AND (a.created_at, a.id) > (?, ?)")
                append("\n ORDER BY a.created_at ASC, a.id ASC\n LIMIT ?")
            }
        val fetched =
            dataSource.connection.use { conn ->
                conn.prepareStatement(sql).use { ps ->
                    var i = 1
                    if (cursor != null) {
                        ps.setTimestamp(i++, Timestamp.from(cursor.createdAt))
                        ps.setObject(i++, cursor.id)
                    }
                    ps.setInt(i, pageSize + 1)
                    ps.executeQuery().use { rs ->
                        buildList {
                            while (rs.next()) {
                                add(
                                    AppealQueueRow(
                                        id = rs.getObject("id", UUID::class.java),
                                        userId = rs.getObject("user_id", UUID::class.java),
                                        actionType = rs.getString("action_type"),
                                        appealText = rs.getString("appeal_text"),
                                        createdAt = rs.getTimestamp("created_at").toInstant(),
                                        csamOrigin = rs.getBoolean("csam_origin"),
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        val rows = fetched.take(pageSize)
        val nextCursor = if (fetched.size > pageSize) rows.last().let { ActionLogCursor(it.createdAt, it.id) } else null
        return AppealQueuePage(rows = rows, nextCursor = nextCursor)
    }

    /**
     * Approve a pending appeal: transition `pending → approved` (+ `reviewed_by` /
     * `reviewed_at`), LIFT the moderation action on the appellant (`is_banned =
     * FALSE`, `suspended_until = NULL` — the unban shape the suspension worker
     * applies), write one `appeal_approved` audit row, and insert one `appeal_decided`
     * notification for the appellant — all in ONE transaction.
     *
     * Locks the appellant's `users` row BEFORE the appeal row — the `users` →
     * `appeals` order every ban path takes when it supersedes a pending appeal
     * ([id.nearyou.app.admin.moderation.BanPrimitives.supersedePendingAppeals]), so an
     * approve racing a ban cannot deadlock.
     *
     * Never lifts an action the appeal was not filed against (#632): when the appellant
     * is banned and the live action does not match the appeal (`action_type` differs,
     * or the action started after the appeal was filed — `banned_at > created_at`), the
     * appeal is closed `superseded` instead ([AppealDecisionOutcome.Superseded]). A
     * CSAM-origin live ban is owner-only to lift ([AppealDecisionOutcome.ForbiddenCsamOrigin],
     * checked in-tx like `unban`'s moderator check).
     *
     * A NON-banned appellant (the daily unban worker or a manual unban already lifted
     * the action) still transitions cleanly — the unban UPDATE is a harmless no-op.
     * `token_version` is never modified (mirrors the shipped suspend/unban).
     */
    fun approve(
        appealId: UUID,
        actingAdminId: UUID,
        actingAdminRole: String,
        ip: String,
        userAgent: String?,
    ): AppealDecisionOutcome =
        dataSource.connection.use { conn ->
            conn.autoCommit = false
            try {
                val userId =
                    appealUserId(conn, appealId) ?: run {
                        conn.rollback()
                        return AppealDecisionOutcome.NotFound
                    }
                val live = lockUser(conn, userId)
                val locked =
                    lockAppeal(conn, appealId) ?: run {
                        conn.rollback()
                        return AppealDecisionOutcome.NotFound
                    }
                if (locked.status != STATUS_PENDING) {
                    conn.rollback()
                    return AppealDecisionOutcome.NoOpAlreadyResolved
                }
                if (live != null && live.isBanned) {
                    val liveType = if (live.suspendedUntil == null) ACTION_PERMANENT_BAN else ACTION_SUSPENSION
                    val startedAfterAppeal = live.bannedAt != null && live.bannedAt.isAfter(locked.createdAt)
                    if (locked.actionType != liveType || startedAfterAppeal) {
                        BanPrimitives.supersedePendingAppeals(conn, userId)
                        conn.commit()
                        return AppealDecisionOutcome.Superseded
                    }
                    if (BanPrimitives.liftRequiresOwner(live.banOrigin, actingAdminRole)) {
                        conn.rollback()
                        return AppealDecisionOutcome.ForbiddenCsamOrigin
                    }
                }

                conn.prepareStatement(
                    "UPDATE appeals SET status = 'approved', reviewed_by = ?, reviewed_at = NOW() " +
                        "WHERE id = ? AND status = 'pending'",
                ).use { ps ->
                    ps.setObject(1, actingAdminId)
                    ps.setObject(2, appealId)
                    ps.executeUpdate()
                }
                conn.prepareStatement("UPDATE users SET is_banned = FALSE, suspended_until = NULL WHERE id = ?").use { ps ->
                    ps.setObject(1, userId)
                    ps.executeUpdate()
                }
                auditLogger.logAppealApproved(
                    conn = conn,
                    adminId = actingAdminId,
                    appealId = appealId,
                    beforeState = buildJsonObject { put("status", JsonPrimitive(STATUS_PENDING)) },
                    afterState =
                        buildJsonObject {
                            put("status", JsonPrimitive("approved"))
                            put("lifted_ban", JsonPrimitive(true))
                            put("user_id", JsonPrimitive(userId.toString()))
                        },
                    ip = ip,
                    userAgent = userAgent,
                )
                insertDecisionNotification(conn, userId, appealId, decision = "approved")

                conn.commit()
                AppealDecisionOutcome.Applied
            } catch (e: Throwable) {
                runCatching { conn.rollback() }
                throw e
            } finally {
                runCatching { conn.autoCommit = true }
            }
        }

    /**
     * Reject a pending appeal: transition `pending → rejected` (+ optional
     * `decision_reason`, `reviewed_by` / `reviewed_at`), write one
     * `appeal_rejected` audit row, and insert one `appeal_decided` notification in
     * ONE transaction. The moderation action is LEFT INTACT (no `users` write) —
     * the appellant stays banned/suspended (they see the row once access returns).
     * Like approve, the audit `after_state` names the appellant as `user_id` so the
     * decision surfaces in their admin profile history.
     */
    fun reject(
        appealId: UUID,
        actingAdminId: UUID,
        decisionReason: String?,
        ip: String,
        userAgent: String?,
    ): AppealDecisionOutcome =
        dataSource.connection.use { conn ->
            conn.autoCommit = false
            try {
                // Same lock order as approve and every ban path (users → appeals). The
                // notification INSERT's FK check takes a KEY SHARE on the users row, so
                // locking the appeal first could deadlock against a concurrent ban.
                val userId =
                    appealUserId(conn, appealId) ?: run {
                        conn.rollback()
                        return AppealDecisionOutcome.NotFound
                    }
                lockUser(conn, userId)
                val locked =
                    lockAppeal(conn, appealId) ?: run {
                        conn.rollback()
                        return AppealDecisionOutcome.NotFound
                    }
                if (locked.status != STATUS_PENDING) {
                    conn.rollback()
                    return AppealDecisionOutcome.NoOpAlreadyResolved
                }

                conn.prepareStatement(
                    "UPDATE appeals SET status = 'rejected', decision_reason = ?, reviewed_by = ?, reviewed_at = NOW() " +
                        "WHERE id = ? AND status = 'pending'",
                ).use { ps ->
                    ps.setString(1, decisionReason)
                    ps.setObject(2, actingAdminId)
                    ps.setObject(3, appealId)
                    ps.executeUpdate()
                }
                auditLogger.logAppealRejected(
                    conn = conn,
                    adminId = actingAdminId,
                    appealId = appealId,
                    reason = decisionReason,
                    beforeState = buildJsonObject { put("status", JsonPrimitive(STATUS_PENDING)) },
                    afterState =
                        buildJsonObject {
                            put("status", JsonPrimitive("rejected"))
                            put("user_id", JsonPrimitive(locked.userId.toString()))
                        },
                    ip = ip,
                    userAgent = userAgent,
                )
                insertDecisionNotification(conn, locked.userId, appealId, decision = "rejected")

                conn.commit()
                AppealDecisionOutcome.Applied
            } catch (e: Throwable) {
                runCatching { conn.rollback() }
                throw e
            } finally {
                runCatching { conn.autoCommit = true }
            }
        }

    /**
     * Insert the appellant's `appeal_decided` notification on [conn] (joins the
     * decision transaction). `(target_type, target_id) = ('appeal', appealId)` is
     * the deep-link address; `body_data` is exactly `{"decision": …}` — never the
     * admin's free-text `decision_reason` (the appellant reads it through the
     * own-status read), never the appeal id (it is `target_id`). `actor_user_id`
     * stays NULL (the actor is an admin, not a `public.users` row).
     */
    private fun insertDecisionNotification(
        conn: Connection,
        userId: UUID,
        appealId: UUID,
        decision: String,
    ) {
        conn.prepareStatement(
            "INSERT INTO notifications (user_id, type, target_type, target_id, body_data) " +
                "VALUES (?, 'appeal_decided', 'appeal', ?, ?::jsonb)",
        ).use { ps ->
            ps.setObject(1, userId)
            ps.setObject(2, appealId)
            ps.setString(3, buildJsonObject { put("decision", JsonPrimitive(decision)) }.toString())
            ps.executeUpdate()
        }
    }

    /** Unlocked read of the appeal's owner — lets [approve] / [reject] lock `users` before `appeals`. */
    private fun appealUserId(
        conn: Connection,
        appealId: UUID,
    ): UUID? =
        conn.prepareStatement("SELECT user_id FROM appeals WHERE id = ?").use { ps ->
            ps.setObject(1, appealId)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getObject("user_id", UUID::class.java) else null }
        }

    /**
     * `SELECT … FOR NO KEY UPDATE` the appellant's live moderation state (admin module: raw `users` read
     * sanctioned). It serializes against every ban / unban write (they update or lock the same row) but,
     * unlike `FOR UPDATE`, does not block the user's own foreign-key inserts (posts, notifications, …).
     */
    private fun lockUser(
        conn: Connection,
        userId: UUID,
    ): LiveAction? =
        conn.prepareStatement(
            "SELECT is_banned, suspended_until, banned_at, ban_origin FROM users WHERE id = ? FOR NO KEY UPDATE",
        ).use { ps ->
            ps.setObject(1, userId)
            ps.executeQuery().use { rs ->
                if (rs.next()) {
                    LiveAction(
                        isBanned = rs.getBoolean("is_banned"),
                        suspendedUntil = rs.getTimestamp("suspended_until")?.toInstant(),
                        bannedAt = rs.getTimestamp("banned_at")?.toInstant(),
                        banOrigin = rs.getString("ban_origin"),
                    )
                } else {
                    null
                }
            }
        }

    /** `SELECT … FOR UPDATE` the appeal's user_id + status + filing facts, locking the row for the tx. */
    private fun lockAppeal(
        conn: Connection,
        appealId: UUID,
    ): LockedAppeal? =
        conn.prepareStatement("SELECT user_id, status, action_type, created_at FROM appeals WHERE id = ? FOR UPDATE").use { ps ->
            ps.setObject(1, appealId)
            ps.executeQuery().use { rs ->
                if (rs.next()) {
                    LockedAppeal(
                        userId = rs.getObject("user_id", UUID::class.java),
                        status = rs.getString("status"),
                        actionType = rs.getString("action_type"),
                        createdAt = rs.getTimestamp("created_at").toInstant(),
                    )
                } else {
                    null
                }
            }
        }

    private data class LockedAppeal(
        val userId: UUID,
        val status: String,
        val actionType: String,
        val createdAt: Instant,
    )

    private data class LiveAction(
        val isBanned: Boolean,
        val suspendedUntil: Instant?,
        val bannedAt: Instant?,
        val banOrigin: String?,
    )

    private companion object {
        const val STATUS_PENDING = "pending"
        const val ACTION_SUSPENSION = "suspension"
        const val ACTION_PERMANENT_BAN = "permanent_ban"
    }
}
