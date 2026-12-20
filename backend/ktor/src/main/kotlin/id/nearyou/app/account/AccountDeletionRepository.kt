package id.nearyou.app.account

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.sql.Connection
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

/**
 * JDBC for the user-initiated account-deletion lifecycle (`account-deletion`
 * capability): request (idempotent), cancel/restore within grace, and status read
 * against the `deletion_requests` table (V23).
 *
 * Own-account writes — the `userId` is always the verified JWT `sub` of the caller
 * (the routes accept no `user_id` param, so there is no IDOR surface). The table is
 * not a `visible_*` view nor one of the block/shadow-ban-protected tables, so no
 * `@allow-*-write` annotation and no block/shadow-ban join applies (the lint rules
 * match `FROM posts|users|...`).
 *
 * Every write that starts or ends a pending deletion also moves the account's privacy window in the same
 * transaction ([holdPrivacyWindow], [releasePrivacyWindow]).
 *
 * Runs on the pool-bounded JDBC dispatcher (docs/11 §3.2); production passes
 * `DbDispatchers.db`.
 */
class AccountDeletionRepository(
    private val dataSource: DataSource,
    private val dbDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /**
     * Idempotently schedules deletion for [userId] with a 30-day grace. If a
     * pending (un-cancelled, un-executed) request already exists, returns its
     * existing `scheduled_hard_delete_at` WITHOUT inserting a second row; otherwise
     * inserts a fresh `source = 'user'` row at `NOW() + 30 days` and returns that.
     * The insert is one atomic statement, so a sequential re-request is a pure no-op insert.
     *
     * Concurrent double-request: the V39 `deletion_requests_one_pending_grace_idx`
     * makes the loser's INSERT a no-op (`ON CONFLICT DO NOTHING`), but its statement
     * snapshot predates the winner's commit, so it returns zero rows — one re-run
     * (READ COMMITTED → fresh snapshot per statement) reads the winner's schedule.
     */
    suspend fun requestDeletion(userId: UUID): Instant = inTransaction { conn -> requestInTx(conn, userId) }

    internal fun requestInTx(
        conn: Connection,
        userId: UUID,
    ): Instant {
        val scheduled =
            requestOnce(conn, userId)
                ?: checkNotNull(requestOnce(conn, userId)) { "deletion-request returned no scheduled timestamp" }
        holdPrivacyWindow(conn, userId)
        return scheduled
    }

    private fun requestOnce(
        conn: Connection,
        userId: UUID,
    ): Instant? =
        conn.prepareStatement(SQL_REQUEST).use { ps ->
            ps.setObject(1, userId)
            ps.setObject(2, userId)
            ps.executeQuery().use { rs ->
                if (rs.next()) rs.getTimestamp("scheduled_hard_delete_at").toInstant() else null
            }
        }

    /**
     * Apple S2S `consent-revoked` (`apple-s2s-deletion-flows` capability, design D4):
     * idempotently schedules a **30-day-grace** deletion for [userId] with
     * `source = 'apple_s2s_consent_revoked'`. Reuses the exact [requestDeletion]
     * idempotent-CTE shape — a pending (un-cancelled, un-executed) row short-circuits
     * the insert (no second row). Returns `true` when a fresh row was inserted, `false`
     * when an existing pending row suppressed it.
     *
     * NOT session-terminating on its own: the `token_version` session-kick is a
     * SEPARATE write (`UserRepository.incrementTokenVersion`) the handler issues on
     * every receipt — deliberately not folded into this insert (the no-op-insert path
     * must still kick sessions; design D4). The row stays cancellable during grace
     * (the cancel guard excludes only `apple_s2s_account_delete`).
     */
    suspend fun scheduleConsentRevoked(userId: UUID): Boolean =
        inTransaction { conn ->
            val inserted =
                conn.prepareStatement(SQL_SCHEDULE_CONSENT_REVOKED).use { ps ->
                    ps.setObject(1, userId)
                    ps.setObject(2, userId)
                    ps.executeQuery().use { rs -> rs.next() }
                }
            holdPrivacyWindow(conn, userId)
            inserted
        }

    /**
     * Apple S2S `account-delete` (`apple-s2s-deletion-flows` capability, design D7):
     * always inserts an **immediate** (`scheduled_hard_delete_at = NOW()`)
     * `source = 'apple_s2s_account_delete'` row and returns its id so the handler can
     * synchronously execute the tombstone. **No pending-row guard** — Apple requires
     * immediate deletion when the Apple ID itself is deleted, so this escalates any
     * existing `'user'`/`'apple_s2s_consent_revoked'` grace row to immediate (the now-moot
     * grace row is harmlessly no-op'd by the idempotent worker after the tombstone).
     *
     * The row is committed before this returns, so the daily worker
     * backstops a synchronous-execution failure via `deletion_requests_immediate_idx`.
     */
    suspend fun scheduleAppleAccountDelete(userId: UUID): UUID? =
        inTransaction { conn ->
            val requestId =
                conn.prepareStatement(SQL_SCHEDULE_ACCOUNT_DELETE).use { ps ->
                    ps.setObject(1, userId)
                    ps.executeQuery().use { rs ->
                        if (rs.next()) rs.getObject("id", UUID::class.java) else null
                    }
                }
            holdPrivacyWindow(conn, userId)
            requestId
        }

    /**
     * Cancels the caller's pending deletion (sets `cancelled_at = NOW()`), restoring
     * the account. Matches only an un-executed, un-cancelled, non-`apple_s2s_account_delete`
     * row. Returns `true` when a row was cancelled, `false` when there was nothing to
     * cancel (no pending request, already executed, or a non-cancellable source).
     *
     * When the restore ends an extended privacy window, [onWindowCut] runs in the same transaction with the new
     * end: the service writes the warning there ([AccountDeletionService.cancelDeletion]).
     */
    suspend fun cancelDeletion(
        userId: UUID,
        onWindowCut: (Connection, Instant) -> Unit = { _, _ -> },
    ): Boolean = inTransaction { conn -> cancelInTx(conn, userId, onWindowCut) }

    internal fun cancelInTx(
        conn: Connection,
        userId: UUID,
        onWindowCut: (Connection, Instant) -> Unit,
    ): Boolean {
        val cancelled =
            conn.prepareStatement(SQL_CANCEL).use { ps ->
                ps.setObject(1, userId)
                ps.executeQuery().use { rs -> rs.next() }
            }
        if (cancelled) releasePrivacyWindow(conn, userId)?.let { onWindowCut(conn, it) }
        return cancelled
    }

    /**
     * Returns the `scheduled_hard_delete_at` of the caller's pending deletion, or
     * `null` when none is scheduled. Never leaks another user's state (filtered on
     * `user_id`).
     */
    suspend fun getStatus(userId: UUID): Instant? =
        withContext(dbDispatcher) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(SQL_STATUS).use { ps ->
                    ps.setObject(1, userId)
                    ps.executeQuery().use { rs ->
                        if (rs.next()) rs.getTimestamp("scheduled_hard_delete_at").toInstant() else null
                    }
                }
            }
        }

    private suspend fun <T> inTransaction(block: (Connection) -> T): T =
        withContext(dbDispatcher) {
            dataSource.connection.use { conn ->
                conn.autoCommit = false
                try {
                    block(conn).also { conn.commit() }
                } catch (t: Throwable) {
                    conn.rollback()
                    throw t
                } finally {
                    conn.autoCommit = true
                }
            }
        }

    private companion object {
        // Arbiter for the V39 partial-unique index (one pending grace row per user); the
        // predicate must match the index's so Postgres infers it.
        const val PENDING_GRACE_CONFLICT =
            "(user_id) WHERE cancelled_at IS NULL AND executed_at IS NULL AND source <> 'apple_s2s_account_delete'"

        // Atomic idempotent request: return the existing pending schedule if one
        // exists, else INSERT a fresh 30-day-grace row and return its schedule.
        const val SQL_REQUEST =
            """
            WITH existing AS (
                SELECT scheduled_hard_delete_at
                  FROM deletion_requests
                 WHERE user_id = ? AND cancelled_at IS NULL AND executed_at IS NULL
                 LIMIT 1
            ),
            inserted AS (
                INSERT INTO deletion_requests (user_id, scheduled_hard_delete_at, source)
                SELECT ?, NOW() + INTERVAL '30 days', 'user'
                 WHERE NOT EXISTS (SELECT 1 FROM existing)
                ON CONFLICT $PENDING_GRACE_CONFLICT DO NOTHING
                RETURNING scheduled_hard_delete_at
            )
            SELECT scheduled_hard_delete_at FROM inserted
            UNION ALL
            SELECT scheduled_hard_delete_at FROM existing
            LIMIT 1
            """

        // Apple consent-revoked: same idempotent-CTE shape as SQL_REQUEST but a
        // 'apple_s2s_consent_revoked' source. Returns one `id` row iff a fresh row was
        // inserted (the pending-row guard short-circuits to zero rows on a no-op).
        const val SQL_SCHEDULE_CONSENT_REVOKED =
            """
            WITH existing AS (
                SELECT 1
                  FROM deletion_requests
                 WHERE user_id = ? AND cancelled_at IS NULL AND executed_at IS NULL
                 LIMIT 1
            )
            INSERT INTO deletion_requests (user_id, scheduled_hard_delete_at, source)
            SELECT ?, NOW() + INTERVAL '30 days', 'apple_s2s_consent_revoked'
             WHERE NOT EXISTS (SELECT 1 FROM existing)
            ON CONFLICT $PENDING_GRACE_CONFLICT DO NOTHING
            RETURNING id
            """

        // Apple account-delete: UNCONDITIONAL immediate insert (no pending-row guard,
        // design D7), returning the new id for the synchronous executor.
        const val SQL_SCHEDULE_ACCOUNT_DELETE =
            """
            INSERT INTO deletion_requests (user_id, scheduled_hard_delete_at, source)
            VALUES (?, NOW(), 'apple_s2s_account_delete')
            RETURNING id
            """

        const val SQL_CANCEL =
            """
            UPDATE deletion_requests
               SET cancelled_at = NOW()
             WHERE user_id = ?
               AND executed_at IS NULL
               AND cancelled_at IS NULL
               AND source <> 'apple_s2s_account_delete'
            RETURNING id
            """

        const val SQL_STATUS =
            """
            SELECT scheduled_hard_delete_at
              FROM deletion_requests
             WHERE user_id = ? AND cancelled_at IS NULL AND executed_at IS NULL
             ORDER BY requested_at DESC
             LIMIT 1
            """
    }
}
