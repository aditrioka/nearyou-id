package id.nearyou.app.admin.retention

import id.nearyou.app.infra.r2.ObjectStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val logger = LoggerFactory.getLogger("id.nearyou.app.admin.retention.RetentionCleanupWorker")

/**
 * Result of a single [RetentionCleanupWorker.execute] run — the per-sweep
 * reclaimed counts the route ([retentionCleanupRoutes]) returns in the
 * response body.
 */
data class RetentionCleanupResult(
    val refreshTokensDeleted: Int,
    val notificationsDeleted: Int,
    val fcmTokensDeleted: Int,
    val loginEventsDeleted: Int,
    val webauthnChallengesDeleted: Int,
    val moderationQueueDeleted: Int,
    val reportsDeleted: Int,
    val postsDeleted: Int,
    val postEditsDeleted: Int,
    val exportArchivesDeleted: Int,
)

/**
 * Daily worker (Cloud-Scheduler-invoked via `/internal/cleanup`) that enforces
 * the written retention windows (`scheduled-retention-cleanup`
 * capability + `docs/05` §§112/582/1120, `docs/06` § Retention):
 *
 *  1. `refresh_tokens` — expired (`expires_at < NOW() - INTERVAL '1 day'`) OR
 *     stale (`last_used_at < NOW() - INTERVAL '90 days'`), revoked rows included.
 *  2. `notifications`  — `created_at < NOW() - INTERVAL '90 days'` (type-agnostic).
 *  3. `user_fcm_tokens` — `last_seen_at < NOW() - INTERVAL '30 days'`.
 *  4. `login_events`   — `occurred_at < NOW() - INTERVAL '90 days'` (the "Session trail" PII purge).
 *  5. `admin_webauthn_challenges` — expired unconsumed rows (`docs/05` §750).
 *  6. `moderation_queue` — resolved rows past the 1-year window (`docs/06` § Retention).
 *  7. `reports` — actioned/dismissed rows past the 1-year window (`docs/06` § Retention).
 *  8. `posts` — soft-deleted more than 30 days ago, held while under moderation: a pending
 *     report or a pending non-`csam_detected` queue row on the post or one of its replies
 *     (`docs/06` § Retention).
 *  9. `post_edits` — older than 1 year, held while the post is under moderation (`docs/06` § Retention).
 * 10. Export archives — the stored object of every `ready` export past its
 *     download window is deleted through [objectStore], then the row becomes
 *     `expired` with no key (`account-data-export` § download window).
 *
 * Between the database sweeps and the export step it also records the day's
 * database size (`db_size_snapshots`) for the admin dashboard's DB-size trend.
 * That step is fail-soft: a failure logs `event=db_size_snapshot_failed` and the
 * run carries on, since a missed reading costs one trend point and nothing else.
 *
 * The database sweeps run first, sequentially, each an independent statement on
 * its own connection (design D4 — one sweep's failure does not roll back a
 * sibling's reclaimed rows); posts run before `post_edits` so the edit count
 * measures the 1-year window only. The export archives run last, one
 * delete-then-mark step per row: a failed object delete leaves that row `ready`
 * with its key for the next run and does not fail the run. With an unconfigured
 * store nothing is read or marked, so a key is never dropped while its object
 * may still exist.
 *
 * The run emits exactly ONE structured INFO log line (`event=retention_cleanup`)
 * carrying the ten counts + `duration_ms` (no per-row logging, no
 * `admin_actions_log` writes: routine hygiene, not a user-visible state change).
 * Mirrors the single-log discipline of [id.nearyou.app.admin.PrivacyFlipWorker].
 *
 * Idempotent: each sweep is a threshold `DELETE` (or, for exports, leaves the row
 * `expired` with no key), so a re-run with no newly-aged rows returns all-zero counts.
 *
 * Thread-safe: holds no state across calls.
 */
class RetentionCleanupWorker(
    private val repository: RetentionCleanupRepository,
    private val objectStore: ObjectStore,
    // A hung object-store call must not push the run past Cloud Run's 60 s request
    // timeout (a 504 makes the Scheduler retry the whole run): each delete gets
    // [deleteTimeout], and no new delete starts once the step has used [exportStepBudget].
    // Rows left over wait for the next run.
    private val deleteTimeout: Duration = 10.seconds,
    private val exportStepBudget: Duration = 30.seconds,
) {
    suspend fun execute(): RetentionCleanupResult {
        val startNanos = System.nanoTime()
        val refreshTokensDeleted = repository.deleteExpiredAndStaleRefreshTokens()
        val notificationsDeleted = repository.purgeOldNotifications()
        val fcmTokensDeleted = repository.deleteStaleFcmTokens()
        val loginEventsDeleted = repository.deleteOldLoginEvents()
        val webauthnChallengesDeleted = repository.deleteExpiredWebauthnChallenges()
        val moderationQueueDeleted = repository.deleteOldResolvedModerationQueueRows()
        val reportsDeleted = repository.deleteOldResolvedReports()
        val postsDeleted = repository.deleteOldSoftDeletedPosts()
        val postEditsDeleted = repository.deleteOldPostEdits()
        recordDbSizeSnapshot()
        val exports = removeExpiredExportArchives()
        val exportArchivesDeleted = exports.removed
        val durationMs = (System.nanoTime() - startNanos) / 1_000_000L

        logger.info(
            "event=retention_cleanup refresh_tokens_deleted={} notifications_deleted={} " +
                "fcm_tokens_deleted={} login_events_deleted={} webauthn_challenges_deleted={} " +
                "moderation_queue_deleted={} reports_deleted={} posts_deleted={} " +
                "post_edits_deleted={} export_archives_deleted={} export_archive_delete_failures={} " +
                "export_store_configured={} duration_ms={}",
            refreshTokensDeleted,
            notificationsDeleted,
            fcmTokensDeleted,
            loginEventsDeleted,
            webauthnChallengesDeleted,
            moderationQueueDeleted,
            reportsDeleted,
            postsDeleted,
            postEditsDeleted,
            exportArchivesDeleted,
            exports.failures,
            exports.storeConfigured,
            durationMs,
        )

        return RetentionCleanupResult(
            refreshTokensDeleted = refreshTokensDeleted,
            notificationsDeleted = notificationsDeleted,
            fcmTokensDeleted = fcmTokensDeleted,
            loginEventsDeleted = loginEventsDeleted,
            webauthnChallengesDeleted = webauthnChallengesDeleted,
            moderationQueueDeleted = moderationQueueDeleted,
            reportsDeleted = reportsDeleted,
            postsDeleted = postsDeleted,
            postEditsDeleted = postEditsDeleted,
            exportArchivesDeleted = exportArchivesDeleted,
        )
    }

    private suspend fun recordDbSizeSnapshot() {
        try {
            repository.recordDbSizeSnapshot()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("event=db_size_snapshot_failed error_class={}", e::class.simpleName)
        }
    }

    private class ExportStep(val removed: Int, val failures: Int, val storeConfigured: Boolean)

    /**
     * Delete each expired archive's object, then mark its row (design D3). The key
     * embeds the request id, so neither it nor any URL is logged — only the error class.
     */
    private suspend fun removeExpiredExportArchives(): ExportStep {
        if (!objectStore.isConfigured()) return ExportStep(removed = 0, failures = 0, storeConfigured = false)
        val started = TimeSource.Monotonic.markNow()
        var removed = 0
        var failures = 0
        for (archive in repository.findExpiredExportArchives()) {
            if (started.elapsedNow() >= exportStepBudget) break
            val errorClass =
                try {
                    if (withTimeoutOrNull(deleteTimeout) { objectStore.delete(archive.objectKey) } == null) "Timeout" else null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    e::class.simpleName
                }
            if (errorClass != null) {
                failures++
                logger.warn("event=retention_export_archive_delete_failed error_class={}", errorClass)
                continue
            }
            if (repository.markExportArchiveExpired(archive)) removed++
        }
        return ExportStep(removed = removed, failures = failures, storeConfigured = true)
    }
}
