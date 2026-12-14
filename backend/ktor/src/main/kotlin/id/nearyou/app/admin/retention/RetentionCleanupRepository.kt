package id.nearyou.app.admin.retention

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.sql.DataSource

/**
 * The retention sweeps that the `scheduled-retention-cleanup` worker
 * (`POST /internal/cleanup`) runs on each invocation. Each sweep is one
 * idempotent threshold `DELETE` returning the number of rows it reclaimed
 * (`executeUpdate()`), per `docs/05-Implementation.md` §§112/582/750/1120 and
 * `docs/06` § Retention Policy.
 *
 * The thresholds are fixed literals from `docs/05` / `docs/06`; none is client-
 * or query-supplied (design Risks/Trade-offs).
 *
 * The expired export-archive removal is the one sweep that is not a single
 * `DELETE`: its object lives in object storage, so the worker
 * ([RetentionCleanupWorker]) lists the rows here ([findExpiredExportArchives]),
 * deletes each object, and only then marks the row ([markExportArchiveExpired]).
 *
 * [recordDbSizeSnapshot] is not a sweep: it upserts the day's database size
 * into `db_size_snapshots`, which this feature owns (docs/11 §3.1).
 */
interface RetentionCleanupRepository {
    /**
     * Delete every `refresh_tokens` row that is expired
     * (`expires_at < NOW() - INTERVAL '1 day'`) OR stale
     * (`last_used_at < NOW() - INTERVAL '90 days'`), including rows already
     * marked `revoked_at` (the sweep is NOT filtered by `revoked_at`; design
     * D2). `last_used_at` is nullable — a never-used row (`last_used_at IS
     * NULL`) is reaped only via the `expires_at` branch (a NULL comparison is
     * UNKNOWN, never true), so it survives while its expiry is in the future.
     */
    suspend fun deleteExpiredAndStaleRefreshTokens(): Int

    /**
     * Delete every `notifications` row older than the 90-day window
     * (`created_at < NOW() - INTERVAL '90 days'`). Type-agnostic (no `type` is
     * exempted) and NOT filtered by `read_at` (design D2 / spec).
     */
    suspend fun purgeOldNotifications(): Int

    /**
     * Delete every `user_fcm_tokens` row unseen for more than 30 days
     * (`last_seen_at < NOW() - INTERVAL '30 days'`). The scheduled bulk
     * backstop only — the on-send `404/410` single-token delete is owned by
     * `fcm-push-dispatch` and is NOT touched here.
     */
    suspend fun deleteStaleFcmTokens(): Int

    /**
     * Delete every `login_events` row older than the 90-day window
     * (`occurred_at < NOW() - INTERVAL '90 days'`) — the canonical "Session trail"
     * retention (`docs/06` § Retention Policy). The login-history PII purge added by
     * `login-history-tracking`.
     */
    suspend fun deleteOldLoginEvents(): Int

    /**
     * Delete every expired-and-unconsumed `admin_webauthn_challenges` row
     * (`expires_at < NOW() - INTERVAL '1 day' AND consumed_at IS NULL`) —
     * verbatim `docs/05` §750; the predicate matches the
     * `admin_webauthn_challenges_cleanup_idx` partial index (V16). Consumed
     * rows are deliberately NOT swept (design D4 — docs/05 prescribes only the
     * unconsumed-expired cleanup).
     */
    suspend fun deleteExpiredWebauthnChallenges(): Int

    /**
     * Delete every resolved `moderation_queue` row past the 1-year retention
     * window (`status = 'resolved' AND resolved_at < NOW() - INTERVAL
     * '1 year'`) — `docs/06` § Retention Policy. The clock starts at
     * resolution; pending rows and resolved rows with a NULL `resolved_at`
     * survive (design D3, fail-safe NULL comparison).
     */
    suspend fun deleteOldResolvedModerationQueueRows(): Int

    /**
     * Delete every resolved `reports` row past the 1-year retention window
     * (`status IN ('actioned', 'dismissed') AND reviewed_at < NOW() - INTERVAL
     * '1 year'`) — `docs/06` § Retention Policy. `actioned`/`dismissed` are the
     * two resolved states of the V9 CHECK (there is no `resolved` value);
     * pending rows and rows with a NULL `reviewed_at` survive (design D3).
     */
    suspend fun deleteOldResolvedReports(): Int

    /**
     * Hard-delete every `posts` row soft-deleted more than 30 days ago
     * (`deleted_at < NOW() - INTERVAL '30 days'`) — `docs/06` § Retention Policy.
     * A post is held while it, or one of its replies, has a `pending` report or a
     * `pending` moderation_queue row other than `csam_detected`, so moderation can
     * still act on it (design D2). `post_likes` / `post_replies` / `post_edits` cascade;
     * chat's `embedded_post_id` goes NULL by FK (the snapshot stays); reports,
     * queue rows and notifications keep their polymorphic `target_id`. Served by
     * `posts_deleted_at_idx` (V46).
     */
    suspend fun deleteOldSoftDeletedPosts(): Int

    /**
     * Delete every `post_edits` row older than 1 year
     * (`edited_at < NOW() - INTERVAL '1 year'`) — `docs/06` § Retention Policy —
     * except the rows of a post under moderation, held exactly as the post purge is (design D2).
     * Live and soft-deleted posts alike; chat's `embedded_post_edit_id` goes NULL by FK.
     */
    suspend fun deleteOldPostEdits(): Int

    /**
     * Upsert today's (UTC) `db_size_snapshots` row with `pg_database_size(current_database())`,
     * the admin dashboard's DB-size trend source. Not a sweep: a same-day re-run
     * overwrites that day's reading.
     */
    suspend fun recordDbSizeSnapshot()

    /**
     * The `data_export_requests` rows whose archive is due for removal: `ready`,
     * past `download_expires_at`, still carrying an object key. Oldest deadline first.
     */
    suspend fun findExpiredExportArchives(): List<ExpiredExportArchive>

    /**
     * Mark one archive removed (`status = 'expired'`, `r2_object_key = NULL`),
     * guarded on the row still being `ready` with the same key. Called only after
     * the object delete succeeded. Returns whether the row changed.
     */
    suspend fun markExportArchiveExpired(archive: ExpiredExportArchive): Boolean
}

/** A `ready` export past its download window whose stored archive is still present. */
data class ExpiredExportArchive(
    val requestId: UUID,
    val objectKey: String,
)

/**
 * JDBC [RetentionCleanupRepository]. All work runs on the pool-bounded DB
 * dispatcher (`docs/11-Engineering-Standards.md` §3.2 — never raw
 * `Dispatchers.IO`; production passes `DbDispatchers.db`), mirroring
 * [id.nearyou.app.user.FcmTokenRepository].
 *
 * Each sweep is an independent single-statement `DELETE` on its OWN
 * auto-commit connection (design D4): the tables are unrelated and there are
 * no audit rows to keep atomic, so a failure in one sweep MUST NOT roll back a
 * sibling sweep's already-reclaimed rows. The worker
 * ([RetentionCleanupWorker]) orchestrates the sequencing and count
 * aggregation.
 */
class JdbcRetentionCleanupRepository(
    private val dataSource: DataSource,
    // Pool-bounded JDBC dispatcher (docs/11 §3.2); production passes DbDispatchers.db.
    private val dbDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : RetentionCleanupRepository {
    override suspend fun deleteExpiredAndStaleRefreshTokens(): Int = executeDelete(SQL_REFRESH_TOKENS)

    override suspend fun purgeOldNotifications(): Int = executeDelete(SQL_NOTIFICATIONS)

    override suspend fun deleteStaleFcmTokens(): Int = executeDelete(SQL_FCM_TOKENS)

    override suspend fun deleteOldLoginEvents(): Int = executeDelete(SQL_LOGIN_EVENTS)

    override suspend fun deleteExpiredWebauthnChallenges(): Int = executeDelete(SQL_WEBAUTHN_CHALLENGES)

    override suspend fun deleteOldResolvedModerationQueueRows(): Int = executeDelete(SQL_MODERATION_QUEUE)

    override suspend fun deleteOldResolvedReports(): Int = executeDelete(SQL_REPORTS)

    override suspend fun deleteOldSoftDeletedPosts(): Int = executeDelete(SQL_SOFT_DELETED_POSTS)

    override suspend fun deleteOldPostEdits(): Int = executeDelete(SQL_POST_EDITS)

    override suspend fun recordDbSizeSnapshot() {
        withContext(dbDispatcher) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(SQL_DB_SIZE_SNAPSHOT).use { it.executeUpdate() }
            }
        }
    }

    override suspend fun findExpiredExportArchives(): List<ExpiredExportArchive> =
        withContext(dbDispatcher) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(SQL_EXPIRED_EXPORT_ARCHIVES).use { ps ->
                    ps.executeQuery().use { rs ->
                        buildList {
                            while (rs.next()) {
                                add(
                                    ExpiredExportArchive(
                                        requestId = rs.getObject("id", UUID::class.java),
                                        objectKey = rs.getString("r2_object_key"),
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }

    override suspend fun markExportArchiveExpired(archive: ExpiredExportArchive): Boolean =
        withContext(dbDispatcher) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(SQL_MARK_EXPORT_ARCHIVE_EXPIRED).use { ps ->
                    ps.setObject(1, archive.requestId)
                    ps.setString(2, archive.objectKey)
                    ps.executeUpdate() == 1
                }
            }
        }

    private suspend fun executeDelete(sql: String): Int =
        withContext(dbDispatcher) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(sql).use { ps ->
                    ps.executeUpdate()
                }
            }
        }

    companion object {
        /**
         * The posts purge's age window, shared with the EXPLAIN spec that pins it to
         * `posts_deleted_at_idx` (V46). Aliased `p` as in [SQL_SOFT_DELETED_POSTS].
         */
        internal const val SOFT_DELETED_POSTS_WINDOW = "p.deleted_at < NOW() - INTERVAL '30 days'"

        // Single OR sweep (design D2): expired-by-expires_at OR stale-by-last_used_at,
        // NOT filtered by revoked_at (revoked rows past either threshold are reclaimed
        // too). last_used_at is nullable → the OR lets the expires_at branch reap a
        // never-used expired row while a never-used unexpired row survives.
        private const val SQL_REFRESH_TOKENS =
            """
            DELETE FROM refresh_tokens
             WHERE expires_at < NOW() - INTERVAL '1 day'
                OR last_used_at < NOW() - INTERVAL '90 days'
            """

        // Type-agnostic 90-day purge (no type exempted, not filtered by read_at).
        private const val SQL_NOTIFICATIONS =
            "DELETE FROM notifications WHERE created_at < NOW() - INTERVAL '90 days'"

        // Stale FCM tokens unseen for >30 days (index-served by user_fcm_tokens_last_seen_idx, V14).
        private const val SQL_FCM_TOKENS =
            "DELETE FROM user_fcm_tokens WHERE last_seen_at < NOW() - INTERVAL '30 days'"

        // Login-history PII purge — the 90-day "Session trail" window (docs/06 § Retention),
        // index-served by login_events_user_occurred_idx (V35).
        private const val SQL_LOGIN_EVENTS =
            "DELETE FROM login_events WHERE occurred_at < NOW() - INTERVAL '90 days'"

        // Expired unconsumed WebAuthn challenges — verbatim docs/05 §750; the predicate
        // is the exact shape of the admin_webauthn_challenges_cleanup_idx partial index
        // (V16: (expires_at) WHERE consumed_at IS NULL). Consumed rows are not swept.
        private const val SQL_WEBAUTHN_CHALLENGES =
            """
            DELETE FROM admin_webauthn_challenges
             WHERE expires_at < NOW() - INTERVAL '1 day'
               AND consumed_at IS NULL
            """

        // Resolved moderation_queue rows past the 1-year window (docs/06 § Retention).
        // Clock starts at resolution; a resolved row with NULL resolved_at survives
        // (NULL comparison is UNKNOWN — fail-safe, design D3).
        private const val SQL_MODERATION_QUEUE =
            """
            DELETE FROM moderation_queue
             WHERE status = 'resolved'
               AND resolved_at < NOW() - INTERVAL '1 year'
            """

        // Resolved reports past the 1-year window — 'actioned'/'dismissed' are the two
        // resolved states of the V9 status CHECK (no 'resolved' value exists).
        private const val SQL_REPORTS =
            """
            DELETE FROM reports
             WHERE status IN ('actioned', 'dismissed')
               AND reviewed_at < NOW() - INTERVAL '1 year'
            """

        /**
         * "Not under moderation" for the post whose id is [postId] (a SQL expression): no
         * `pending` report, and no `pending` moderation_queue row other than `csam_detected`,
         * targets the post or one of its replies (design D2). Moderation resolves the
         * offending author through the raw posts / post_replies row, so purging the target
         * first would leave the report or queue row unenforceable. `csam_detected` is excluded:
         * it is never resolved, and `csam_detection_archive` holds its evidence. Probes are
         * served by reports_target_idx, moderation_queue_target_idx and
         * post_replies_post_id_idx (V46).
         */
        private fun notUnderModeration(postId: String): String =
            """
            NOT EXISTS (
                SELECT 1 FROM reports r
                 WHERE r.target_type = 'post' AND r.target_id = $postId AND r.status = 'pending'
            )
            AND NOT EXISTS (
                SELECT 1 FROM post_replies pr
                  JOIN reports r ON r.target_type = 'reply' AND r.target_id = pr.id
                 WHERE pr.post_id = $postId AND r.status = 'pending'
            )
            AND NOT EXISTS (
                SELECT 1 FROM moderation_queue mq
                 WHERE mq.target_type = 'post' AND mq.target_id = $postId
                   AND mq.status = 'pending' AND mq.trigger <> 'csam_detected'
            )
            AND NOT EXISTS (
                SELECT 1 FROM post_replies pr
                  JOIN moderation_queue mq ON mq.target_type = 'reply' AND mq.target_id = pr.id
                 WHERE pr.post_id = $postId
                   AND mq.status = 'pending' AND mq.trigger <> 'csam_detected'
            )
            """

        // Soft-deleted posts past the 30-day window (docs/06 § Retention), unless under
        // moderation. The deleted_at range is served by posts_deleted_at_idx (V46), and so are
        // the cascade lookups (post_replies.post_id, chat_messages.embedded_post_id). Admin
        // package: exempt from RawFromPostsRule / BlockExclusionJoinRule (a hard-delete sweep,
        // not a viewer read).
        private val SQL_SOFT_DELETED_POSTS =
            """
            DELETE FROM posts p
             WHERE $SOFT_DELETED_POSTS_WINDOW
               AND ${notUnderModeration("p.id")}
            """

        // Edit history past the 1-year window (docs/06 § Retention), unless its post is under
        // moderation (the history is what a moderator checks on a reported or flagged post).
        // ponytail: no edited_at index; post_edits is narrow and every row ages out, so a daily
        // scan is fine. Add (edited_at) if the sweep shows up in the retention_cleanup duration.
        // The chat embedded_post_edit_id SET NULL per deleted row is indexed (V46).
        private val SQL_POST_EDITS =
            """
            DELETE FROM post_edits pe
             WHERE pe.edited_at < NOW() - INTERVAL '1 year'
               AND ${notUnderModeration("pe.post_id")}
            """

        // One reading per UTC day; the date is UTC whatever the session timezone.
        private const val SQL_DB_SIZE_SNAPSHOT =
            "INSERT INTO db_size_snapshots (snapshot_date, size_bytes) " +
                "VALUES ((NOW() AT TIME ZONE 'UTC')::date, pg_database_size(current_database())) " +
                "ON CONFLICT (snapshot_date) DO UPDATE SET size_bytes = EXCLUDED.size_bytes"

        // Ready exports past their download window that still point at an object.
        // ponytail: unbounded; exports are rare (one active per user, 5 per worker run), so a
        // day's expired rows is a handful. Add LIMIT + a remaining count if that ever changes.
        private const val SQL_EXPIRED_EXPORT_ARCHIVES =
            """
            SELECT id, r2_object_key
              FROM data_export_requests
             WHERE status = 'ready'
               AND download_expires_at < NOW()
               AND r2_object_key IS NOT NULL
             ORDER BY download_expires_at
            """

        // Guarded on the same ready row + key, so a concurrent change is never overwritten.
        private const val SQL_MARK_EXPORT_ARCHIVE_EXPIRED =
            """
            UPDATE data_export_requests
               SET status = 'expired', r2_object_key = NULL
             WHERE id = ? AND status = 'ready' AND r2_object_key = ?
            """
    }
}
