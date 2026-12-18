package id.nearyou.app.account

import id.nearyou.app.core.domain.lint.AllowMissingBlockJoin
import id.nearyou.app.infra.r2.ObjectStore
import id.nearyou.app.infra.repo.effectivePrivateSql
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import java.sql.Connection
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import javax.sql.DataSource
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private val logger = LoggerFactory.getLogger("id.nearyou.app.account.AccountHardDeleteWorker")

/** Result of one [AccountHardDeleteWorker.execute] run. */
data class HardDeleteResult(
    val deletedCount: Int,
    val durationMs: Long,
)

/**
 * Daily worker (Cloud-Scheduler-invoked via `/internal/account-hard-delete-worker`)
 * that executes due account deletions per the `account-hard-delete-worker`
 * capability + docs/06 § Account Deletion (the **tombstone** model — the `users`
 * row is `UPDATE`d, never row-deleted).
 *
 * For each due `deletion_requests` row, in its OWN transaction:
 *  1. Claim it with `FOR UPDATE SKIP LOCKED` (re-checking due/un-cancelled/un-executed)
 *     so concurrent invocations never double-process and a cancel racing the worker
 *     resolves deterministically.
 *  2. Tombstone the user (set `deleted_at`, erase PII — placeholder/sentinel for the
 *     `NOT NULL` columns, NULL the nullable ones, rename `username`, rotate
 *     `invite_code_prefix`) and record whether the account was private, so its posts stay
 *     hidden whatever happens to the subscription afterwards (#718).
 *  3. Scrub the user's identity out of every `chat_messages.embedded_post_snapshot` of a
 *     post they authored (keyed on `embedded_post_author_id`), overwriting the two author
 *     keys with the values the tombstone just wrote (`embedded-snapshot-author-erasure`).
 *  4. Cascade-DELETE the ephemeral/relational data (refresh tokens, follows + blocks
 *     both directions, FCM tokens, addressed notifications) — explicit DELETEs because
 *     the un-row-deleted user never fires the FK cascades.
 *  5. Insert a `deletion_log` row and stamp `executed_at` — atomic with the mutations.
 *
 * Authored content (posts/replies/likes/edits/chat/reports) is deliberately RETAINED;
 * it anonymizes against the tombstoned row. A failing row is rolled back (no partial
 * tombstone), logged, and left due (`executed_at IS NULL`) for the next run — it does
 * NOT block the rest of the batch. Re-runs skip executed rows.
 *
 * After the commits it copies the recent `deletion_log` rows to [deletionLogStore]
 * ([publishDeletionLog]), because a database restored from a backup has lost both the
 * deletions made since that backup and the log of them (`database-backup`).
 * `dev/backup/reconcile.sql` replays this worker's mutations on such a database: a change to
 * the tombstone or the cascade below goes there too (`BackupReconcileParityTest` compares them).
 *
 * Thread-safe: holds no state across calls; one connection per row.
 */
class AccountHardDeleteWorker(
    private val dataSource: DataSource,
    private val dbDispatcher: CoroutineDispatcher = Dispatchers.IO,
    // No default: a call site that forgets it would silently stop the off-site copies.
    private val deletionLogStore: ObjectStore,
    private val publishTimeout: Duration = 10.seconds,
) {
    suspend fun execute(): HardDeleteResult {
        val result =
            withContext(dbDispatcher) {
                val startNanos = System.nanoTime()
                val candidates = snapshotCandidates()
                var deleted = 0
                for (requestId in candidates) {
                    if (processOne(requestId)) deleted++
                }
                HardDeleteResult(
                    deletedCount = deleted,
                    durationMs = (System.nanoTime() - startNanos) / 1_000_000L,
                )
            }
        // Also when nothing was due: a copy that failed on an earlier run is made up for here.
        publishDeletionLog()
        return result
    }

    /**
     * Synchronously execute a single due deletion row by id, reusing the exact
     * per-row path [execute] uses ([processOne]: claim `FOR UPDATE SKIP LOCKED` →
     * tombstone+cascade → `deletion_log` → stamp `executed_at`). Idempotent and a
     * no-op if the row was already executed/cancelled or is claimed concurrently.
     *
     * The `apple-s2s-deletion-flows` handler calls this inline for an
     * `apple_s2s_account_delete` row (immediate, before the `200` to Apple). If it
     * throws or no-ops, the row stays due (`executed_at IS NULL`) and the daily
     * worker backstops it via `deletion_requests_immediate_idx`. Returns `true` iff
     * this call tombstoned the row.
     */
    suspend fun executeImmediate(requestId: UUID): Boolean {
        val tombstoned = withContext(dbDispatcher) { processOne(requestId) }
        if (tombstoned) publishDeletionLog()
        return tombstoned
    }

    /**
     * Writes the `deletion_log` rows of the last 30 days as ONE new JSONL object under
     * `deletion-log/yyyy/MM/dd/`. Every run writes a new key and repeats the window: S3 has no
     * append, the bucket lock on that prefix forbids overwriting, and a copy that failed (or
     * raced another run) is repaired by the next one. The reader de-duplicates on `id`.
     *
     * Never throws: the deletions are committed, so a failed copy must not fail the run (the
     * Scheduler would retry it) or the `200` to Apple. Logs carry a count and an error class only.
     */
    private suspend fun publishDeletionLog() {
        var entries = 0
        val error =
            try {
                val lines = withContext(dbDispatcher) { recentDeletionLogLines() }
                entries = lines.size
                when {
                    lines.isEmpty() -> return
                    !deletionLogStore.isConfigured() -> "StoreUnconfigured"
                    else -> {
                        val bytes = lines.joinToString(separator = "\n", postfix = "\n").toByteArray()
                        val key = DELETION_LOG_KEY.format(Instant.now()) + "-${UUID.randomUUID()}.jsonl"
                        val stored = withTimeoutOrNull(publishTimeout) { deletionLogStore.put(key, bytes, "application/x-ndjson") }
                        if (stored == null) "Timeout" else null
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e::class.simpleName
            }
        if (error == null) {
            logger.info("event=deletion_log_publish status=ok entries={}", entries)
        } else {
            logger.warn("event=deletion_log_publish status=failed entries={} error_class={}", entries, error)
        }
    }

    private fun recentDeletionLogLines(): List<String> =
        dataSource.connection.use { conn ->
            conn.prepareStatement(SQL_RECENT_LOG).use { ps ->
                ps.executeQuery().use { rs ->
                    buildList {
                        while (rs.next()) {
                            add(
                                buildJsonObject {
                                    put("id", rs.getString("id"))
                                    put("user_id", rs.getString("user_id"))
                                    put("executed_at", rs.getTimestamp("executed_at").toInstant().toString())
                                    put("source", rs.getString("source"))
                                    put("private", rs.getObject("private") as Boolean?)
                                }.toString(),
                            )
                        }
                    }
                }
            }
        }

    /** Phase 1: snapshot the due, un-cancelled, un-executed request ids (no lock held). */
    private fun snapshotCandidates(): List<UUID> {
        val ids = mutableListOf<UUID>()
        dataSource.connection.use { conn ->
            conn.prepareStatement(SQL_CANDIDATES).use { ps ->
                ps.executeQuery().use { rs ->
                    while (rs.next()) ids += UUID.fromString(rs.getString("id"))
                }
            }
        }
        return ids
    }

    /**
     * Phase 2: process one candidate in its own transaction. Returns true if it was
     * tombstoned, false if it was skipped (claimed/cancelled by another runner) or
     * failed (rolled back, left due for retry).
     */
    private fun processOne(requestId: UUID): Boolean {
        dataSource.connection.use { conn ->
            conn.autoCommit = false
            return try {
                val claim = claimRow(conn, requestId)
                if (claim == null) {
                    conn.rollback()
                    false // already taken (SKIP LOCKED), cancelled, or executed since the snapshot
                } else {
                    val tombstoned = tombstoneAndCascade(conn, requestId, claim.userId, claim.source)
                    conn.commit()
                    tombstoned
                }
            } catch (e: Throwable) {
                runCatching { conn.rollback() }
                // Failing row stays due (executed_at IS NULL) for the next scheduled run;
                // does NOT block the batch. Error CLASS only — no throwable arg: an
                // SQLException message can embed bound key values (a user_id), and the
                // apple-s2s-deletion-flows spec requires no PII on any log path.
                logger.warn("event=account_hard_delete_row_failed error_class={}", e::class.simpleName)
                false
            }
        }
    }

    private data class Claim(val userId: UUID, val source: String)

    /** Lock + re-check the row; null when another runner holds it or it is no longer due. */
    private fun claimRow(
        conn: Connection,
        requestId: UUID,
    ): Claim? =
        conn.prepareStatement(SQL_CLAIM).use { ps ->
            ps.setObject(1, requestId)
            ps.executeQuery().use { rs ->
                if (rs.next()) {
                    Claim(UUID.fromString(rs.getString("user_id")), rs.getString("source"))
                } else {
                    null
                }
            }
        }

    /**
     * Returns `true` iff THIS call tombstoned the user. Per-USER idempotency guard
     * (apple-s2s-deletion-flows review): an `apple_s2s_account_delete` escalation can
     * leave an older grace row pending for an already-tombstoned user — when that row
     * later becomes due, the tombstone UPDATE matches nothing (`deleted_at IS NULL`
     * guard), and the row is mooted (stamped executed, NO second `deletion_log` entry,
     * no re-cascade) instead of re-processing the user.
     */
    private fun tombstoneAndCascade(
        conn: Connection,
        requestId: UUID,
        userId: UUID,
        source: String,
    ): Boolean {
        // Lock the user's embed rows BEFORE the users row — the order admin chat redaction takes
        // (chat row, then the participants' users rows via its notification FK), so a redaction of
        // an embed of this user's post cannot deadlock against the tombstone.
        conn.prepareStatement(SQL_LOCK_EMBEDDED_SNAPSHOTS).use { ps ->
            ps.setObject(1, userId)
            ps.executeQuery().use { rs -> while (rs.next()) Unit }
        }
        // 2. Tombstone the user (UPDATE — never a row-delete). No row returned =
        //    user already tombstoned by an earlier request row → moot row.
        val placeholder =
            conn.prepareStatement(SQL_TOMBSTONE).use { ps ->
                ps.setObject(1, userId)
                ps.executeQuery().use { rs -> if (rs.next()) rs.getString("username") to rs.getString("display_name") else null }
            }
        if (placeholder == null) {
            execOne(conn, SQL_MARK_EXECUTED, requestId)
            return false
        }
        // 3. Scrub the author identity out of their shared-post snapshots, reusing the
        //    tombstone's own values (one source of truth for the placeholder).
        conn.prepareStatement(SQL_SCRUB_EMBEDDED_SNAPSHOTS).use { ps ->
            ps.setString(1, placeholder.first)
            ps.setString(2, placeholder.second)
            ps.setObject(3, userId)
            ps.executeUpdate()
        }
        // 4. Cascade-DELETE ephemeral/relational data (explicit — the un-row-deleted
        //    user never fires the FK cascades). Both directions for follows + blocks.
        execOne(conn, SQL_DEL_REFRESH, userId)
        execTwo(conn, SQL_DEL_FOLLOWS, userId, userId)
        execTwo(conn, SQL_DEL_BLOCKS, userId, userId)
        execOne(conn, SQL_DEL_FCM, userId)
        execOne(conn, SQL_DEL_NOTIFS, userId)
        execOne(conn, SQL_DEL_LOGIN_EVENTS, userId)
        // 5. deletion_log + mark executed (atomic with the above; same transaction).
        conn.prepareStatement(SQL_INSERT_LOG).use { ps ->
            ps.setObject(1, userId)
            ps.setString(2, source)
            ps.executeUpdate()
        }
        execOne(conn, SQL_MARK_EXECUTED, requestId)
        return true
    }

    private fun execOne(
        conn: Connection,
        sql: String,
        id: UUID,
    ) {
        conn.prepareStatement(sql).use { ps ->
            ps.setObject(1, id)
            ps.executeUpdate()
        }
    }

    private fun execTwo(
        conn: Connection,
        sql: String,
        a: UUID,
        b: UUID,
    ) {
        conn.prepareStatement(sql).use { ps ->
            ps.setObject(1, a)
            ps.setObject(2, b)
            ps.executeUpdate()
        }
    }

    private companion object {
        val DELETION_LOG_KEY: DateTimeFormatter =
            DateTimeFormatter.ofPattern("'deletion-log/'yyyy/MM/dd/yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)

        const val SQL_CANDIDATES =
            """
            SELECT id FROM deletion_requests
             WHERE scheduled_hard_delete_at <= NOW()
               AND executed_at IS NULL
               AND cancelled_at IS NULL
            """

        const val SQL_CLAIM =
            """
            SELECT user_id, source FROM deletion_requests
             WHERE id = ?
               AND scheduled_hard_delete_at <= NOW()
               AND executed_at IS NULL
               AND cancelled_at IS NULL
             FOR UPDATE SKIP LOCKED
            """

        // Tombstone: erase PII. NOT-NULL columns (display_name, date_of_birth) take a
        // placeholder/sentinel (you cannot NULL them); nullable PII is NULLed; username
        // is renamed to a unique deleted_user_ handle. `invite_code_prefix` (NOT NULL
        // UNIQUE, the HMAC code the user shared with others) is rotated to a random value
        // so a known code no longer links to this row; the leading '0' is outside the
        // base32 alphabet live codes use, so it can never collide with one (a rare
        // tombstone-vs-tombstone collision rolls the row back and the next run retries
        // with a fresh value). `analytics_consent` is deliberately RETAINED as the
        // lawful-basis record (docs/06 § Account Deletion). `deleted_at IS NULL` = the
        // per-user idempotency guard (see tombstoneAndCascade KDoc).
        // `private_profile_opt_in` becomes the OUTCOME of the privacy rule, judged on the row as
        // it was: a Free account can hold an old opt-in that never took effect, and stays public.
        // @allow-username-write: deletion  (username + display_name erasure on the tombstoned row)
        // @allow-privacy-write: deletion  (records the outcome; nothing else writes it afterwards)
        val SQL_TOMBSTONE =
            """
            UPDATE users u SET
                deleted_at              = NOW(),
                display_name            = 'Akun Dihapus',
                bio                     = NULL,
                email                   = NULL,
                google_id_hash          = NULL,
                apple_id_hash           = NULL,
                device_fingerprint_hash = NULL,
                date_of_birth           = DATE '1900-01-01',
                apple_relay_email       = FALSE,
                invite_code_prefix      = '0' || left(gen_random_uuid()::text, 7),
                username                = 'deleted_user_' || left(id::text, 8),
                private_profile_opt_in  = ${effectivePrivateSql("u")},
                privacy_flip_scheduled_at = NULL
             WHERE id = ? AND deleted_at IS NULL
            RETURNING username, display_name
            """

        @AllowMissingBlockJoin("system erasure worker — locks the departing author's own linked embed rows, not a visibility read")
        const val SQL_LOCK_EMBEDDED_SNAPSHOTS =
            """
            SELECT 1 FROM chat_messages
             WHERE embedded_post_author_id = ?
               AND embedded_post_snapshot IS NOT NULL
             FOR NO KEY UPDATE
            """

        // Snapshot author-erasure (V38 linkage). Only the two identity keys change; content,
        // cityName, timestamps and every other column are untouched; no chat row is deleted.
        const val SQL_SCRUB_EMBEDDED_SNAPSHOTS =
            """
            UPDATE chat_messages
               SET embedded_post_snapshot = embedded_post_snapshot
                   || jsonb_build_object('authorUsername', ?::text, 'authorDisplayName', ?::text)
             WHERE embedded_post_author_id = ?
               AND embedded_post_snapshot IS NOT NULL
            """

        const val SQL_DEL_REFRESH = "DELETE FROM refresh_tokens WHERE user_id = ?"
        const val SQL_DEL_FOLLOWS = "DELETE FROM follows WHERE follower_id = ? OR followee_id = ?"
        const val SQL_DEL_BLOCKS = "DELETE FROM user_blocks WHERE blocker_id = ? OR blocked_id = ?"
        const val SQL_DEL_FCM = "DELETE FROM user_fcm_tokens WHERE user_id = ?"
        const val SQL_DEL_NOTIFS = "DELETE FROM notifications WHERE user_id = ?"

        // login-history (V35) — explicit (the tombstoned, un-row-deleted user never fires the
        // login_events FK ON DELETE CASCADE). Erases the departing user's IP / device / identity.
        const val SQL_DEL_LOGIN_EVENTS = "DELETE FROM login_events WHERE user_id = ?"

        // `private` = the outcome the tombstone recorded. A restored backup cannot work it out again: the
        // person may have changed the setting, or the Premium may have ended, after that backup.
        @AllowMissingBlockJoin("system worker: reads the tombstoned account's own recorded privacy for the off-site log, no viewer")
        const val SQL_RECENT_LOG =
            """
            SELECT l.id, l.user_id, l.executed_at, l.source, u.private_profile_opt_in AS private
              FROM deletion_log l
              LEFT JOIN users u ON u.id = l.user_id AND u.deleted_at IS NOT NULL
             WHERE l.executed_at > NOW() - INTERVAL '30 days'
             ORDER BY l.executed_at
            """
        const val SQL_INSERT_LOG = "INSERT INTO deletion_log (user_id, source) VALUES (?, ?)"
        const val SQL_MARK_EXECUTED = "UPDATE deletion_requests SET executed_at = NOW() WHERE id = ?"
    }
}
