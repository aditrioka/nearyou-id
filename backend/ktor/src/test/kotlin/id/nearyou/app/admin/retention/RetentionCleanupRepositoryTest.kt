package id.nearyou.app.admin.retention

import id.nearyou.app.admin.reportqueue.ReportQueueQuery
import id.nearyou.app.admin.reportqueue.ReportQueueRepository
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.FakeObjectStore
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.chatEmbed
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.cleanup
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.deleteRows
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.exportRow
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.fcmTokenExists
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.hikari
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.imageUploadStatus
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.likeExists
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.loginEventExists
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.maxEditedAt
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.moderationQueueRowExists
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.notificationExists
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.postEditExists
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.postExists
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.refreshTokenExists
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.replyExists
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.reportExists
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.seedChatEmbed
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.seedExportRequest
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.seedFcmToken
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.seedImageUpload
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.seedLike
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.seedLoginEvent
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.seedModerationQueueRow
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.seedNotification
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.seedPost
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.seedPostEdit
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.seedRefreshToken
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.seedReply
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.seedReport
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.seedUser
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.seedWebauthnChallenge
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.tag
import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.webauthnChallengeExists
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.sql.SQLException
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Repository-level sweep semantics for the `scheduled-retention-cleanup`
 * worker — every `#### Scenario:` from the capability spec's seven sweep
 * requirements + the worker-orchestration count contract. Real-Postgres
 * (`@Tags("database")`), mirroring
 * `PrivacyFlipWorkerTest`. The pool `autoClose(hikari())` is size 2 (CI
 * connection budget); each test cleans up only the rows it seeded (the tables
 * are shared with sibling suites in the full gate).
 */
@Tags("database")
class RetentionCleanupRepositoryTest : StringSpec({

    val dataSource = autoClose(hikari())
    val repository = JdbcRetentionCleanupRepository(dataSource)
    val objectStore = FakeObjectStore()
    val worker = RetentionCleanupWorker(repository, objectStore)

    // ----- Refresh-token sweep (spec: Scheduled refresh-token retention sweep) -----

    "an expired-by-expires_at refresh token is deleted" {
        val t = tag()
        val u = seedUser(dataSource, t)
        // expires_at 2 days ago (> 1 day), last_used_at recent (within 90d).
        val tok =
            seedRefreshToken(
                dataSource,
                u,
                t,
                expiresAt = Instant.now().minus(2, ChronoUnit.DAYS),
                lastUsedAt = Instant.now().minus(1, ChronoUnit.DAYS),
            )
        try {
            repository.deleteExpiredAndStaleRefreshTokens() shouldBeGreaterThanOrEqual 1
            refreshTokenExists(dataSource, tok) shouldBe false
        } finally {
            cleanup(dataSource, listOf(u))
        }
    }

    "a long-unused refresh token is deleted even if not yet expired" {
        val t = tag()
        val u = seedUser(dataSource, t)
        // expires_at in the FUTURE, but last_used_at 91 days ago (> 90d stale).
        val tok =
            seedRefreshToken(
                dataSource,
                u,
                t,
                expiresAt = Instant.now().plus(7, ChronoUnit.DAYS),
                lastUsedAt = Instant.now().minus(91, ChronoUnit.DAYS),
            )
        try {
            repository.deleteExpiredAndStaleRefreshTokens() shouldBeGreaterThanOrEqual 1
            refreshTokenExists(dataSource, tok) shouldBe false
        } finally {
            cleanup(dataSource, listOf(u))
        }
    }

    "a revoked-and-expired refresh token is deleted (sweep does not exclude revoked)" {
        val t = tag()
        val u = seedUser(dataSource, t)
        val tok =
            seedRefreshToken(
                dataSource,
                u,
                t,
                expiresAt = Instant.now().minus(2, ChronoUnit.DAYS),
                lastUsedAt = Instant.now().minus(1, ChronoUnit.DAYS),
                revokedAt = Instant.now().minus(2, ChronoUnit.DAYS),
            )
        try {
            repository.deleteExpiredAndStaleRefreshTokens() shouldBeGreaterThanOrEqual 1
            refreshTokenExists(dataSource, tok) shouldBe false
        } finally {
            cleanup(dataSource, listOf(u))
        }
    }

    "a still-valid recently-used refresh token survives" {
        val t = tag()
        val u = seedUser(dataSource, t)
        // expires_at future, last_used_at within 90d → inside both windows.
        val tok =
            seedRefreshToken(
                dataSource,
                u,
                t,
                expiresAt = Instant.now().plus(7, ChronoUnit.DAYS),
                lastUsedAt = Instant.now().minus(1, ChronoUnit.DAYS),
            )
        try {
            repository.deleteExpiredAndStaleRefreshTokens()
            refreshTokenExists(dataSource, tok) shouldBe true
        } finally {
            cleanup(dataSource, listOf(u))
        }
    }

    "a never-used token (last_used_at NULL) survives when expires_at is future" {
        val t = tag()
        val u = seedUser(dataSource, t)
        // last_used_at NULL (never used), expires_at future → the stale predicate
        // is UNKNOWN, the expiry branch does not match → row survives.
        val tok =
            seedRefreshToken(
                dataSource,
                u,
                t,
                expiresAt = Instant.now().plus(7, ChronoUnit.DAYS),
                lastUsedAt = null,
            )
        try {
            repository.deleteExpiredAndStaleRefreshTokens()
            refreshTokenExists(dataSource, tok) shouldBe true
        } finally {
            cleanup(dataSource, listOf(u))
        }
    }

    "a never-used token (last_used_at NULL) is deleted when expires_at has passed" {
        val t = tag()
        val u = seedUser(dataSource, t)
        // last_used_at NULL, expires_at 2 days ago → reaped via the expiry branch.
        val tok =
            seedRefreshToken(
                dataSource,
                u,
                t,
                expiresAt = Instant.now().minus(2, ChronoUnit.DAYS),
                lastUsedAt = null,
            )
        try {
            repository.deleteExpiredAndStaleRefreshTokens() shouldBeGreaterThanOrEqual 1
            refreshTokenExists(dataSource, tok) shouldBe false
        } finally {
            cleanup(dataSource, listOf(u))
        }
    }

    // ----- Notifications purge (spec: Scheduled notifications retention purge) -----

    "a notification older than 90 days is purged" {
        val t = tag()
        val u = seedUser(dataSource, t)
        val n = seedNotification(dataSource, u, createdAt = Instant.now().minus(91, ChronoUnit.DAYS))
        try {
            repository.purgeOldNotifications() shouldBeGreaterThanOrEqual 1
            notificationExists(dataSource, n) shouldBe false
        } finally {
            cleanup(dataSource, listOf(u))
        }
    }

    "a notification within 90 days survives" {
        val t = tag()
        val u = seedUser(dataSource, t)
        val n = seedNotification(dataSource, u, createdAt = Instant.now().minus(89, ChronoUnit.DAYS))
        try {
            repository.purgeOldNotifications()
            notificationExists(dataSource, n) shouldBe true
        } finally {
            cleanup(dataSource, listOf(u))
        }
    }

    "the purge does not exempt any notification type" {
        val t = tag()
        val u = seedUser(dataSource, t)
        // A non-default type, >90 days old → still purged (type-agnostic).
        val n =
            seedNotification(
                dataSource,
                u,
                createdAt = Instant.now().minus(91, ChronoUnit.DAYS),
                type = "data_export_ready",
            )
        try {
            repository.purgeOldNotifications() shouldBeGreaterThanOrEqual 1
            notificationExists(dataSource, n) shouldBe false
        } finally {
            cleanup(dataSource, listOf(u))
        }
    }

    // ----- FCM stale sweep (spec: Scheduled FCM stale-token sweep) -----

    "a token unseen for over 30 days is deleted" {
        val t = tag()
        val u = seedUser(dataSource, t)
        val tok = seedFcmToken(dataSource, u, t, lastSeenAt = Instant.now().minus(31, ChronoUnit.DAYS))
        try {
            repository.deleteStaleFcmTokens() shouldBeGreaterThanOrEqual 1
            fcmTokenExists(dataSource, tok) shouldBe false
        } finally {
            cleanup(dataSource, listOf(u))
        }
    }

    "a recently-seen token survives" {
        val t = tag()
        val u = seedUser(dataSource, t)
        val tok = seedFcmToken(dataSource, u, t, lastSeenAt = Instant.now().minus(29, ChronoUnit.DAYS))
        try {
            repository.deleteStaleFcmTokens()
            fcmTokenExists(dataSource, tok) shouldBe true
        } finally {
            cleanup(dataSource, listOf(u))
        }
    }

    // ----- Login-events sweep (spec: Scheduled login-events retention sweep) -----

    "a login event older than 90 days is purged; one within 90 days (and one ~at the boundary) survive" {
        val t = tag()
        val u = seedUser(dataSource, t)
        val old = seedLoginEvent(dataSource, u, occurredAt = Instant.now().minus(91, ChronoUnit.DAYS))
        val recent = seedLoginEvent(dataSource, u, occurredAt = Instant.now().minus(89, ChronoUnit.DAYS))
        // 89d23h ago — just INSIDE the 90-day window; the strict-`<` predicate lets it survive
        // (a true fencepost-exact 90d is avoided per the macOS-micros vs Linux-nanos clock caveat).
        val nearBoundary =
            seedLoginEvent(dataSource, u, occurredAt = Instant.now().minus(90, ChronoUnit.DAYS).plus(1, ChronoUnit.HOURS))
        try {
            repository.deleteOldLoginEvents() shouldBeGreaterThanOrEqual 1
            loginEventExists(dataSource, old) shouldBe false
            loginEventExists(dataSource, recent) shouldBe true
            loginEventExists(dataSource, nearBoundary) shouldBe true
        } finally {
            cleanup(dataSource, listOf(u))
        }
    }

    // ----- Worker: all sweeps run + per-sweep counts (spec: runs all sweeps per invocation) -----

    "a worker run reclaims from every sweep and reports a count for each" {
        val t = tag()
        val u = seedUser(dataSource, t)
        seedPost(dataSource, u, deletedAt = Instant.now().minus(31, ChronoUnit.DAYS))
        val live = seedPost(dataSource, u, deletedAt = null)
        seedPostEdit(dataSource, live, u, editedAt = Instant.now().minus(400, ChronoUnit.DAYS))
        seedExportRequest(dataSource, u, "ready", Instant.now().minus(1, ChronoUnit.HOURS), "exports/rc_$t/all.zip")
        seedRefreshToken(
            dataSource,
            u,
            t,
            expiresAt = Instant.now().minus(2, ChronoUnit.DAYS),
            lastUsedAt = Instant.now().minus(1, ChronoUnit.DAYS),
        )
        seedNotification(dataSource, u, createdAt = Instant.now().minus(91, ChronoUnit.DAYS))
        seedFcmToken(dataSource, u, t, lastSeenAt = Instant.now().minus(31, ChronoUnit.DAYS))
        seedLoginEvent(dataSource, u, occurredAt = Instant.now().minus(91, ChronoUnit.DAYS))
        val challenge = seedWebauthnChallenge(dataSource, expiresAt = Instant.now().minus(2, ChronoUnit.DAYS))
        val mod = seedModerationQueueRow(dataSource, status = "resolved", resolvedAt = Instant.now().minus(400, ChronoUnit.DAYS))
        seedReport(dataSource, u, status = "actioned", reviewedAt = Instant.now().minus(400, ChronoUnit.DAYS))
        try {
            val result = worker.execute()
            // Other suites' aged rows may also be reaped in the shared DB, so the
            // floor is >= 1 for each sweep (our seeded eligible row guarantees it).
            result.refreshTokensDeleted shouldBeGreaterThanOrEqual 1
            result.notificationsDeleted shouldBeGreaterThanOrEqual 1
            result.fcmTokensDeleted shouldBeGreaterThanOrEqual 1
            result.loginEventsDeleted shouldBeGreaterThanOrEqual 1
            result.webauthnChallengesDeleted shouldBeGreaterThanOrEqual 1
            result.moderationQueueDeleted shouldBeGreaterThanOrEqual 1
            result.reportsDeleted shouldBeGreaterThanOrEqual 1
            result.postsDeleted shouldBeGreaterThanOrEqual 1
            result.postEditsDeleted shouldBeGreaterThanOrEqual 1
            result.exportArchivesDeleted shouldBeGreaterThanOrEqual 1
        } finally {
            deleteRows(dataSource, "admin_webauthn_challenges", listOf(challenge))
            deleteRows(dataSource, "moderation_queue", listOf(mod))
            cleanup(dataSource, listOf(u))
        }
    }

    // ----- Idempotency: a re-run does not re-count already-reclaimed rows -----

    "two back-to-back runs reclaim the seeded rows once, then zero" {
        // First clear every currently-eligible row so the post-seed counts are
        // exact (mirrors the route suite's determinism trick; Kotest runs specs
        // single-fork-sequentially, so nothing ages in the sub-second gap).
        worker.execute()
        val t = tag()
        val u = seedUser(dataSource, t)
        seedRefreshToken(
            dataSource,
            u,
            t,
            expiresAt = Instant.now().minus(2, ChronoUnit.DAYS),
            lastUsedAt = Instant.now().minus(1, ChronoUnit.DAYS),
        )
        seedNotification(dataSource, u, createdAt = Instant.now().minus(91, ChronoUnit.DAYS))
        seedFcmToken(dataSource, u, t, lastSeenAt = Instant.now().minus(31, ChronoUnit.DAYS))
        seedLoginEvent(dataSource, u, occurredAt = Instant.now().minus(91, ChronoUnit.DAYS))
        val challenge = seedWebauthnChallenge(dataSource, expiresAt = Instant.now().minus(2, ChronoUnit.DAYS))
        val mod = seedModerationQueueRow(dataSource, status = "resolved", resolvedAt = Instant.now().minus(400, ChronoUnit.DAYS))
        seedReport(dataSource, u, status = "dismissed", reviewedAt = Instant.now().minus(400, ChronoUnit.DAYS))
        seedPost(dataSource, u, deletedAt = Instant.now().minus(31, ChronoUnit.DAYS))
        val live = seedPost(dataSource, u, deletedAt = null)
        seedPostEdit(dataSource, live, u, editedAt = Instant.now().minus(400, ChronoUnit.DAYS))
        seedExportRequest(dataSource, u, "ready", Instant.now().minus(1, ChronoUnit.HOURS), "exports/rc_$t/twice.zip")
        try {
            // First run reclaims exactly the N=1-per-table we just seeded.
            val first = worker.execute()
            first.refreshTokensDeleted shouldBe 1
            first.notificationsDeleted shouldBe 1
            first.fcmTokensDeleted shouldBe 1
            first.loginEventsDeleted shouldBe 1
            first.webauthnChallengesDeleted shouldBe 1
            first.moderationQueueDeleted shouldBe 1
            first.reportsDeleted shouldBe 1
            first.postsDeleted shouldBe 1
            first.postEditsDeleted shouldBe 1
            first.exportArchivesDeleted shouldBe 1
            // Immediate re-run: the same rows are gone, nothing newly aged → all zero
            // (proves the threshold DELETEs do not re-count already-reclaimed rows).
            val second = worker.execute()
            second.refreshTokensDeleted shouldBe 0
            second.notificationsDeleted shouldBe 0
            second.fcmTokensDeleted shouldBe 0
            second.loginEventsDeleted shouldBe 0
            second.webauthnChallengesDeleted shouldBe 0
            second.moderationQueueDeleted shouldBe 0
            second.reportsDeleted shouldBe 0
            second.postsDeleted shouldBe 0
            second.postEditsDeleted shouldBe 0
            second.exportArchivesDeleted shouldBe 0
        } finally {
            deleteRows(dataSource, "admin_webauthn_challenges", listOf(challenge))
            deleteRows(dataSource, "moderation_queue", listOf(mod))
            cleanup(dataSource, listOf(u))
        }
    }

    // ----- Sweep-failure isolation (spec/design D4: an independent statement per sweep) -----

    "a later sweep's failure does not roll back an earlier sweep's committed deletes" {
        val t = tag()
        val u = seedUser(dataSource, t)
        val tok =
            seedRefreshToken(
                dataSource,
                u,
                t,
                expiresAt = Instant.now().minus(2, ChronoUnit.DAYS),
                lastUsedAt = Instant.now().minus(1, ChronoUnit.DAYS),
            )
        // Sweep 1 (refresh tokens) delegates to the REAL JDBC repo, so it commits
        // on its own auto-commit connection; sweep 2 (notifications) throws. D4
        // requires sweep 1's reclaimed rows to survive sweep 2's failure.
        val failAfterFirstSweep =
            object : RetentionCleanupRepository {
                override suspend fun deleteExpiredAndStaleRefreshTokens(): Int = repository.deleteExpiredAndStaleRefreshTokens()

                override suspend fun purgeOldNotifications(): Int = throw SQLException("simulated notifications-sweep failure")

                override suspend fun deleteStaleFcmTokens(): Int = error("not reached — sweep 2 failed first")

                override suspend fun deleteOldLoginEvents(): Int = error("not reached — sweep 2 failed first")

                override suspend fun deleteExpiredWebauthnChallenges(): Int = error("not reached — sweep 2 failed first")

                override suspend fun deleteOldResolvedModerationQueueRows(): Int = error("not reached — sweep 2 failed first")

                override suspend fun deleteOldResolvedReports(): Int = error("not reached — sweep 2 failed first")

                override suspend fun deleteOldSoftDeletedPosts(): Int = error("not reached — sweep 2 failed first")

                override suspend fun deleteOldPostEdits(): Int = error("not reached — sweep 2 failed first")

                override suspend fun recordDbSizeSnapshot(): Unit = error("not reached — sweep 2 failed first")

                override suspend fun findExpiredExportArchives(): List<ExpiredExportArchive> = error("not reached — sweep 2 failed first")

                override suspend fun markExportArchiveExpired(archive: ExpiredExportArchive): Boolean =
                    error("not reached — sweep 2 failed first")
            }
        val failingWorker = RetentionCleanupWorker(failAfterFirstSweep, objectStore)
        try {
            var thrown: Throwable? = null
            try {
                failingWorker.execute()
            } catch (e: SQLException) {
                thrown = e
            }
            // The notifications-sweep exception propagated out of execute().
            thrown shouldNotBe null
            // Fresh DB read: the refresh-token sweep committed before sweep 2 blew up.
            refreshTokenExists(dataSource, tok) shouldBe false
        } finally {
            cleanup(dataSource, listOf(u))
        }
    }

    // ----- WebAuthn-challenge sweep (spec: Scheduled WebAuthn-challenge cleanup sweep) -----

    "an expired unconsumed webauthn challenge is deleted" {
        val c = seedWebauthnChallenge(dataSource, expiresAt = Instant.now().minus(2, ChronoUnit.DAYS))
        try {
            repository.deleteExpiredWebauthnChallenges() shouldBeGreaterThanOrEqual 1
            webauthnChallengeExists(dataSource, c) shouldBe false
        } finally {
            deleteRows(dataSource, "admin_webauthn_challenges", listOf(c))
        }
    }

    "a recently-expired unconsumed challenge survives the 1-day grace" {
        // Expired 1 hour ago — inside the 1-day grace window.
        val c = seedWebauthnChallenge(dataSource, expiresAt = Instant.now().minus(1, ChronoUnit.HOURS))
        try {
            repository.deleteExpiredWebauthnChallenges()
            webauthnChallengeExists(dataSource, c) shouldBe true
        } finally {
            deleteRows(dataSource, "admin_webauthn_challenges", listOf(c))
        }
    }

    "a consumed challenge is not touched regardless of age" {
        val c =
            seedWebauthnChallenge(
                dataSource,
                expiresAt = Instant.now().minus(30, ChronoUnit.DAYS),
                consumedAt = Instant.now().minus(30, ChronoUnit.DAYS),
            )
        try {
            repository.deleteExpiredWebauthnChallenges()
            webauthnChallengeExists(dataSource, c) shouldBe true
        } finally {
            deleteRows(dataSource, "admin_webauthn_challenges", listOf(c))
        }
    }

    // ----- Moderation-queue + reports retention sweeps (spec: 1-year resolved-row windows) -----

    "a resolved moderation_queue row older than one year is deleted; a recent and a pending one survive" {
        val old = seedModerationQueueRow(dataSource, status = "resolved", resolvedAt = Instant.now().minus(400, ChronoUnit.DAYS))
        val recent = seedModerationQueueRow(dataSource, status = "resolved", resolvedAt = Instant.now().minus(300, ChronoUnit.DAYS))
        // Pending row far older than a year — the sweep must never touch pending rows.
        val pending =
            seedModerationQueueRow(
                dataSource,
                status = "pending",
                resolvedAt = null,
                createdAt = Instant.now().minus(400, ChronoUnit.DAYS),
            )
        try {
            repository.deleteOldResolvedModerationQueueRows() shouldBeGreaterThanOrEqual 1
            moderationQueueRowExists(dataSource, old) shouldBe false
            moderationQueueRowExists(dataSource, recent) shouldBe true
            moderationQueueRowExists(dataSource, pending) shouldBe true
        } finally {
            deleteRows(dataSource, "moderation_queue", listOf(old, recent, pending))
        }
    }

    "actioned and dismissed reports older than one year are deleted; recent and pending ones survive" {
        val t = tag()
        val u = seedUser(dataSource, t)
        val actioned = seedReport(dataSource, u, status = "actioned", reviewedAt = Instant.now().minus(400, ChronoUnit.DAYS))
        val dismissed = seedReport(dataSource, u, status = "dismissed", reviewedAt = Instant.now().minus(400, ChronoUnit.DAYS))
        val recent = seedReport(dataSource, u, status = "actioned", reviewedAt = Instant.now().minus(300, ChronoUnit.DAYS))
        val pending =
            seedReport(
                dataSource,
                u,
                status = "pending",
                reviewedAt = null,
                createdAt = Instant.now().minus(400, ChronoUnit.DAYS),
            )
        try {
            repository.deleteOldResolvedReports() shouldBeGreaterThanOrEqual 2
            reportExists(dataSource, actioned) shouldBe false
            reportExists(dataSource, dismissed) shouldBe false
            reportExists(dataSource, recent) shouldBe true
            reportExists(dataSource, pending) shouldBe true
        } finally {
            cleanup(dataSource, listOf(u)) // reports cascade with the reporter user
        }
    }

    "a resolved-status row with a NULL resolution timestamp survives (fail-safe)" {
        val t = tag()
        val u = seedUser(dataSource, t)
        // Hypothetically-inconsistent rows: resolved status but NULL timestamp — a NULL
        // comparison is UNKNOWN, so the sweeps must leave them (design D3 fail-safe).
        val mod = seedModerationQueueRow(dataSource, status = "resolved", resolvedAt = null)
        val rep = seedReport(dataSource, u, status = "dismissed", reviewedAt = null)
        try {
            repository.deleteOldResolvedModerationQueueRows()
            repository.deleteOldResolvedReports()
            moderationQueueRowExists(dataSource, mod) shouldBe true
            reportExists(dataSource, rep) shouldBe true
        } finally {
            deleteRows(dataSource, "moderation_queue", listOf(mod))
            cleanup(dataSource, listOf(u))
        }
    }

    "a swept resolved row is removed without any archive copy (no archive table exists)" {
        val old = seedModerationQueueRow(dataSource, status = "resolved", resolvedAt = Instant.now().minus(400, ChronoUnit.DAYS))
        try {
            repository.deleteOldResolvedModerationQueueRows() shouldBeGreaterThanOrEqual 1
            moderationQueueRowExists(dataSource, old) shouldBe false
            // Spec "No archive copy is made": the delete is not a move — the schema has
            // no archive table to move to (audit trail is admin_actions_log). Deliberate
            // tripwire: a future *archive* table for these rows must revisit the spec's
            // no-archive requirement (extend the exclusion list only if it's unrelated).
            val archiveTables =
                dataSource.connection.use { conn ->
                    conn.prepareStatement(
                        // csam_detection_archive is excluded: an unrelated DESIGN-reserved table.
                        "SELECT COUNT(*) FROM information_schema.tables " +
                            "WHERE table_schema = 'public' AND table_name LIKE '%archive%' " +
                            "AND table_name <> 'csam_detection_archive'",
                    ).use { ps ->
                        ps.executeQuery().use { rs ->
                            rs.next()
                            rs.getInt(1)
                        }
                    }
                }
            archiveTables shouldBe 0
        } finally {
            deleteRows(dataSource, "moderation_queue", listOf(old))
        }
    }

    // ----- Soft-deleted post purge (spec: Scheduled soft-deleted post purge, #548) -----

    fun daysAgo(days: Long): Instant = Instant.now().minus(days, ChronoUnit.DAYS)

    // An hour either side of the 30-day purge window (the exact fencepost moves with NOW()).
    fun pastPostWindow(): Instant = daysAgo(30).minus(1, ChronoUnit.HOURS)

    fun insidePostWindow(): Instant = daysAgo(30).plus(1, ChronoUnit.HOURS)

    "a post soft-deleted over 30 days ago is purged with its likes, replies and edits" {
        val t = tag()
        val author = seedUser(dataSource, t)
        val other = seedUser(dataSource, tag())
        val post = seedPost(dataSource, author, deletedAt = pastPostWindow())
        seedLike(dataSource, post, other)
        val reply = seedReply(dataSource, post, other)
        val edit = seedPostEdit(dataSource, post, author, editedAt = daysAgo(40))
        val notification = seedNotification(dataSource, author, createdAt = Instant.now(), targetId = post)
        try {
            repository.deleteOldSoftDeletedPosts() shouldBeGreaterThanOrEqual 1
            postExists(dataSource, post) shouldBe false
            likeExists(dataSource, post) shouldBe false
            replyExists(dataSource, reply) shouldBe false
            postEditExists(dataSource, edit) shouldBe false
            // The notification keeps its dangling target_id under its own 90-day window.
            notificationExists(dataSource, notification) shouldBe true
        } finally {
            cleanup(dataSource, listOf(author, other))
        }
    }

    "a post soft-deleted just inside 30 days survives, and a two-year-old live post is never purged" {
        val u = seedUser(dataSource, tag())
        val recent = seedPost(dataSource, u, deletedAt = insidePostWindow())
        val live = seedPost(dataSource, u, deletedAt = null, createdAt = daysAgo(730))
        try {
            repository.deleteOldSoftDeletedPosts()
            postExists(dataSource, recent) shouldBe true
            postExists(dataSource, live) shouldBe true
        } finally {
            cleanup(dataSource, listOf(u))
        }
    }

    "a pending report on the post holds it past 30 days" {
        val author = seedUser(dataSource, tag())
        val reporter = seedUser(dataSource, tag())
        val post = seedPost(dataSource, author, deletedAt = pastPostWindow())
        val since = Instant.now().minusSeconds(5)
        val report = seedReport(dataSource, reporter, status = "pending", reviewedAt = null, targetType = "post", targetId = post)
        try {
            repository.deleteOldSoftDeletedPosts()
            postExists(dataSource, post) shouldBe true
            // The admin report queue still resolves the action user from the held post.
            val row =
                ReportQueueRepository(dataSource)
                    .query(ReportQueueQuery(targetType = "post", fromInclusive = since))
                    .rows
                    .single { it.id == report }
            row.actionUserId shouldBe author
        } finally {
            cleanup(dataSource, listOf(reporter, author))
        }
    }

    "a pending report on one of its replies holds that post only, even when the reply is deleted" {
        val author = seedUser(dataSource, tag())
        val replier = seedUser(dataSource, tag())
        val reporter = seedUser(dataSource, tag())
        val post = seedPost(dataSource, author, deletedAt = pastPostWindow())
        // The replier deleted the reported reply; the report still holds the post.
        val reply = seedReply(dataSource, post, replier, deletedAt = daysAgo(2))
        seedReport(dataSource, reporter, status = "pending", reviewedAt = null, targetType = "reply", targetId = reply)
        val sibling = seedPost(dataSource, author, deletedAt = pastPostWindow())
        try {
            repository.deleteOldSoftDeletedPosts() shouldBeGreaterThanOrEqual 1
            postExists(dataSource, post) shouldBe true
            replyExists(dataSource, reply) shouldBe true
            postExists(dataSource, sibling) shouldBe false
        } finally {
            cleanup(dataSource, listOf(reporter, replier, author))
        }
    }

    "resolved reports do not hold the post, and the report rows are kept" {
        val author = seedUser(dataSource, tag())
        val reporterA = seedUser(dataSource, tag())
        val reporterB = seedUser(dataSource, tag())
        val post = seedPost(dataSource, author, deletedAt = pastPostWindow())
        val actioned = seedReport(dataSource, reporterA, status = "actioned", reviewedAt = daysAgo(1), targetId = post)
        val dismissed = seedReport(dataSource, reporterB, status = "dismissed", reviewedAt = daysAgo(1), targetId = post)
        try {
            repository.deleteOldSoftDeletedPosts() shouldBeGreaterThanOrEqual 1
            postExists(dataSource, post) shouldBe false
            reportExists(dataSource, actioned) shouldBe true
            reportExists(dataSource, dismissed) shouldBe true
        } finally {
            cleanup(dataSource, listOf(reporterA, reporterB, author))
        }
    }

    "a pending moderation_queue row on the post, or on one of its replies, holds it" {
        val author = seedUser(dataSource, tag())
        val replier = seedUser(dataSource, tag())
        val flagged = seedPost(dataSource, author, deletedAt = pastPostWindow())
        val withFlaggedReply = seedPost(dataSource, author, deletedAt = pastPostWindow())
        val reply = seedReply(dataSource, withFlaggedReply, replier)
        val onPost = seedModerationQueueRow(dataSource, status = "pending", resolvedAt = null, targetId = flagged)
        val onReply =
            seedModerationQueueRow(
                dataSource,
                status = "pending",
                resolvedAt = null,
                targetId = reply,
                targetType = "reply",
                trigger = "auto_hide_3_reports",
            )
        try {
            repository.deleteOldSoftDeletedPosts()
            postExists(dataSource, flagged) shouldBe true
            postExists(dataSource, withFlaggedReply) shouldBe true
            replyExists(dataSource, reply) shouldBe true
        } finally {
            deleteRows(dataSource, "moderation_queue", listOf(onPost, onReply))
            cleanup(dataSource, listOf(replier, author))
        }
    }

    "a pending csam_detected row (on the post or a reply) and a resolved queue row do not hold the post, and the rows are kept" {
        val author = seedUser(dataSource, tag())
        val replier = seedUser(dataSource, tag())
        val post = seedPost(dataSource, author, deletedAt = pastPostWindow())
        val reply = seedReply(dataSource, post, replier)
        val csam = seedModerationQueueRow(dataSource, status = "pending", resolvedAt = null, targetId = post, trigger = "csam_detected")
        val csamOnReply =
            seedModerationQueueRow(
                dataSource,
                status = "pending",
                resolvedAt = null,
                targetId = reply,
                targetType = "reply",
                trigger = "csam_detected",
            )
        val resolved = seedModerationQueueRow(dataSource, status = "resolved", resolvedAt = daysAgo(1), targetId = post)
        try {
            repository.deleteOldSoftDeletedPosts() shouldBeGreaterThanOrEqual 1
            postExists(dataSource, post) shouldBe false
            moderationQueueRowExists(dataSource, csam) shouldBe true
            moderationQueueRowExists(dataSource, csamOnReply) shouldBe true
            moderationQueueRowExists(dataSource, resolved) shouldBe true
        } finally {
            deleteRows(dataSource, "moderation_queue", listOf(csam, csamOnReply, resolved))
            cleanup(dataSource, listOf(replier, author))
        }
    }

    "a chat share of the purged post keeps its snapshot with embedded_post_id set NULL" {
        val author = seedUser(dataSource, tag())
        val sender = seedUser(dataSource, tag())
        val post = seedPost(dataSource, author, deletedAt = pastPostWindow())
        val message = seedChatEmbed(dataSource, sender, post)
        try {
            val snapshotBefore = chatEmbed(dataSource, message).shouldNotBeNull().snapshotJson.shouldNotBeNull()
            repository.deleteOldSoftDeletedPosts() shouldBeGreaterThanOrEqual 1
            postExists(dataSource, post) shouldBe false
            val embed = chatEmbed(dataSource, message).shouldNotBeNull()
            embed.postId.shouldBeNull()
            embed.snapshotJson shouldBe snapshotBefore
        } finally {
            cleanup(dataSource, listOf(sender, author))
        }
    }

    // Spec: The soft-deleted post purge does not reap attached images (deferred to #381).
    "a purged post's image ledger row is left attached" {
        val t = tag()
        val author = seedUser(dataSource, t)
        val imageId = "rc_img_$t"
        seedImageUpload(dataSource, imageId, author)
        val post = seedPost(dataSource, author, deletedAt = pastPostWindow(), imageId = imageId)
        try {
            repository.deleteOldSoftDeletedPosts() shouldBeGreaterThanOrEqual 1
            postExists(dataSource, post) shouldBe false
            imageUploadStatus(dataSource, imageId) shouldBe "attached"
        } finally {
            cleanup(dataSource, listOf(author))
        }
    }

    // ----- Post-edit-history purge (spec: Scheduled post-edit-history purge, #548) -----

    "an edit just past one year is purged and one just inside it survives" {
        val u = seedUser(dataSource, tag())
        val post = seedPost(dataSource, u, deletedAt = null)
        val old = seedPostEdit(dataSource, post, u, editedAt = daysAgo(367))
        val recent = seedPostEdit(dataSource, post, u, editedAt = daysAgo(363))
        try {
            repository.deleteOldPostEdits() shouldBeGreaterThanOrEqual 1
            postEditExists(dataSource, old) shouldBe false
            postEditExists(dataSource, recent) shouldBe true
        } finally {
            cleanup(dataSource, listOf(u))
        }
    }

    "a pending report on the post holds its edit history past one year" {
        val u = seedUser(dataSource, tag())
        val reporter = seedUser(dataSource, tag())
        val post = seedPost(dataSource, u, deletedAt = null)
        val old = seedPostEdit(dataSource, post, u, editedAt = daysAgo(367))
        seedReport(dataSource, reporter, status = "pending", reviewedAt = null, targetId = post)
        try {
            repository.deleteOldPostEdits()
            postEditExists(dataSource, old) shouldBe true
        } finally {
            cleanup(dataSource, listOf(reporter, u))
        }
    }

    "a pending report on a reply, or a pending queue row on the post, holds its edit history" {
        val u = seedUser(dataSource, tag())
        val replier = seedUser(dataSource, tag())
        val reporter = seedUser(dataSource, tag())
        val reportedReplyPost = seedPost(dataSource, u, deletedAt = null)
        val reply = seedReply(dataSource, reportedReplyPost, replier)
        val editA = seedPostEdit(dataSource, reportedReplyPost, u, editedAt = daysAgo(367))
        seedReport(dataSource, reporter, status = "pending", reviewedAt = null, targetType = "reply", targetId = reply)
        val flaggedPost = seedPost(dataSource, u, deletedAt = null)
        val editB = seedPostEdit(dataSource, flaggedPost, u, editedAt = daysAgo(367))
        val flag = seedModerationQueueRow(dataSource, status = "pending", resolvedAt = null, targetId = flaggedPost)
        try {
            repository.deleteOldPostEdits()
            postEditExists(dataSource, editA) shouldBe true
            postEditExists(dataSource, editB) shouldBe true
        } finally {
            deleteRows(dataSource, "moderation_queue", listOf(flag))
            cleanup(dataSource, listOf(reporter, replier, u))
        }
    }

    "an edit past one year is purged from a soft-deleted post that is not yet purged itself" {
        val u = seedUser(dataSource, tag())
        val post = seedPost(dataSource, u, deletedAt = daysAgo(10))
        val old = seedPostEdit(dataSource, post, u, editedAt = daysAgo(367))
        try {
            repository.deleteOldPostEdits() shouldBeGreaterThanOrEqual 1
            postEditExists(dataSource, old) shouldBe false
            postExists(dataSource, post) shouldBe true
        } finally {
            cleanup(dataSource, listOf(u))
        }
    }

    "a pending csam_detected row and a resolved queue row do not hold the edit history" {
        val u = seedUser(dataSource, tag())
        val post = seedPost(dataSource, u, deletedAt = null)
        val old = seedPostEdit(dataSource, post, u, editedAt = daysAgo(367))
        val csam = seedModerationQueueRow(dataSource, status = "pending", resolvedAt = null, targetId = post, trigger = "csam_detected")
        val resolved = seedModerationQueueRow(dataSource, status = "resolved", resolvedAt = daysAgo(1), targetId = post)
        try {
            repository.deleteOldPostEdits() shouldBeGreaterThanOrEqual 1
            postEditExists(dataSource, old) shouldBe false
        } finally {
            deleteRows(dataSource, "moderation_queue", listOf(csam, resolved))
            cleanup(dataSource, listOf(u))
        }
    }

    "a post whose only edit aged out reads as unedited" {
        val u = seedUser(dataSource, tag())
        val post = seedPost(dataSource, u, deletedAt = null)
        seedPostEdit(dataSource, post, u, editedAt = daysAgo(367))
        try {
            maxEditedAt(dataSource, post).shouldNotBeNull()
            repository.deleteOldPostEdits() shouldBeGreaterThanOrEqual 1
            maxEditedAt(dataSource, post).shouldBeNull()
        } finally {
            cleanup(dataSource, listOf(u))
        }
    }

    "a chat share pinned to a purged edit keeps its snapshot with embedded_post_edit_id set NULL" {
        val u = seedUser(dataSource, tag())
        val sender = seedUser(dataSource, tag())
        val post = seedPost(dataSource, u, deletedAt = null)
        val edit = seedPostEdit(dataSource, post, u, editedAt = daysAgo(367))
        val message = seedChatEmbed(dataSource, sender, post, postEditId = edit)
        try {
            val snapshotBefore = chatEmbed(dataSource, message).shouldNotBeNull().snapshotJson.shouldNotBeNull()
            repository.deleteOldPostEdits() shouldBeGreaterThanOrEqual 1
            val embed = chatEmbed(dataSource, message).shouldNotBeNull()
            embed.postEditId.shouldBeNull()
            embed.postId shouldBe post
            embed.snapshotJson shouldBe snapshotBefore
        } finally {
            cleanup(dataSource, listOf(sender, u))
        }
    }

    // ----- Expired export-archive removal (spec: Scheduled expired export-archive removal, #548) -----

    "an expired export's object is deleted and the row becomes expired with no key" {
        val t = tag()
        val u = seedUser(dataSource, t)
        val key = "exports/rc_$t/expired.zip"
        val request = seedExportRequest(dataSource, u, "ready", Instant.now().minus(1, ChronoUnit.HOURS), key)
        val store = FakeObjectStore()
        try {
            RetentionCleanupWorker(repository, store).execute().exportArchivesDeleted shouldBeGreaterThanOrEqual 1
            store.deletedKeys shouldContain key
            exportRow(dataSource, request) shouldBe ("expired" to null)
        } finally {
            cleanup(dataSource, listOf(u))
        }
    }

    "an unexpired ready export, and failed / processing / expired rows past the deadline with a key, are untouched" {
        val t = tag()
        val u = seedUser(dataSource, t)
        val past = Instant.now().minus(1, ChronoUnit.HOURS)
        val liveKey = "exports/rc_$t/live.zip"
        val failedKey = "exports/rc_$t/failed.zip"
        val processingKey = "exports/rc_$t/processing.zip"
        val expiredKey = "exports/rc_$t/expired-kept.zip"
        val live = seedExportRequest(dataSource, u, "ready", Instant.now().plus(1, ChronoUnit.HOURS), liveKey)
        val failed = seedExportRequest(dataSource, u, "failed", past, failedKey)
        val processing = seedExportRequest(dataSource, u, "processing", past, processingKey)
        val expired = seedExportRequest(dataSource, u, "expired", past, expiredKey)
        val store = FakeObjectStore()
        try {
            RetentionCleanupWorker(repository, store).execute()
            store.deletedKeys shouldNotContain liveKey
            store.deletedKeys shouldNotContain failedKey
            store.deletedKeys shouldNotContain processingKey
            store.deletedKeys shouldNotContain expiredKey
            exportRow(dataSource, live) shouldBe ("ready" to liveKey)
            exportRow(dataSource, failed) shouldBe ("failed" to failedKey)
            exportRow(dataSource, processing) shouldBe ("processing" to processingKey)
            exportRow(dataSource, expired) shouldBe ("expired" to expiredKey)
        } finally {
            cleanup(dataSource, listOf(u))
        }
    }

    "the expire mark only applies to a ready row that still holds the same key" {
        val t = tag()
        val u = seedUser(dataSource, t)
        val past = Instant.now().minus(1, ChronoUnit.HOURS)
        val key = "exports/rc_$t/guard.zip"
        val ready = seedExportRequest(dataSource, u, "ready", past, key)
        val failed = seedExportRequest(dataSource, u, "failed", past, key)
        try {
            repository.markExportArchiveExpired(ExpiredExportArchive(ready, "exports/rc_$t/other.zip")) shouldBe false
            exportRow(dataSource, ready) shouldBe ("ready" to key)
            repository.markExportArchiveExpired(ExpiredExportArchive(failed, key)) shouldBe false
            exportRow(dataSource, failed) shouldBe ("failed" to key)
            repository.markExportArchiveExpired(ExpiredExportArchive(ready, key)) shouldBe true
            exportRow(dataSource, ready) shouldBe ("expired" to null)
        } finally {
            cleanup(dataSource, listOf(u))
        }
    }

    "a hung object delete times out, leaves that row for the next run, and the sibling is removed" {
        val t = tag()
        val u = seedUser(dataSource, t)
        val hungKey = "exports/rc_$t/hung.zip"
        val goodKey = "exports/rc_$t/after-hung.zip"
        val hung = seedExportRequest(dataSource, u, "ready", Instant.now().minus(2, ChronoUnit.HOURS), hungKey)
        val good = seedExportRequest(dataSource, u, "ready", Instant.now().minus(1, ChronoUnit.HOURS), goodKey)
        val store = FakeObjectStore(hangingKeys = setOf(hungKey))
        try {
            RetentionCleanupWorker(repository, store, deleteTimeout = 200.milliseconds).execute()
            exportRow(dataSource, hung) shouldBe ("ready" to hungKey)
            exportRow(dataSource, good) shouldBe ("expired" to null)
        } finally {
            cleanup(dataSource, listOf(u))
        }
    }

    "no delete starts once the export step's time budget is spent; the rows wait for the next run" {
        val t = tag()
        val u = seedUser(dataSource, t)
        val key = "exports/rc_$t/over-budget.zip"
        val request = seedExportRequest(dataSource, u, "ready", Instant.now().minus(1, ChronoUnit.HOURS), key)
        val store = FakeObjectStore()
        try {
            RetentionCleanupWorker(repository, store, exportStepBudget = Duration.ZERO).execute().exportArchivesDeleted shouldBe 0
            store.deletedKeys.shouldBeEmpty()
            exportRow(dataSource, request) shouldBe ("ready" to key)
        } finally {
            cleanup(dataSource, listOf(u))
        }
    }

    "a failed object delete leaves that row for the next run while a sibling is removed" {
        val t = tag()
        val u = seedUser(dataSource, t)
        val badKey = "exports/rc_$t/bad.zip"
        val goodKey = "exports/rc_$t/good.zip"
        // The failing row has the older deadline, so it is attempted first.
        val bad = seedExportRequest(dataSource, u, "ready", Instant.now().minus(2, ChronoUnit.HOURS), badKey)
        val good = seedExportRequest(dataSource, u, "ready", Instant.now().minus(1, ChronoUnit.HOURS), goodKey)
        val store = FakeObjectStore(failingKeys = setOf(badKey))
        try {
            val result = RetentionCleanupWorker(repository, store).execute()
            exportRow(dataSource, bad) shouldBe ("ready" to badKey)
            exportRow(dataSource, good) shouldBe ("expired" to null)
            store.deletedKeys shouldContain goodKey
            store.deletedKeys shouldNotContain badKey
            result.exportArchivesDeleted shouldBe store.deletedKeys.size
        } finally {
            cleanup(dataSource, listOf(u))
        }
    }

    "an unconfigured object store touches no export row" {
        val t = tag()
        val u = seedUser(dataSource, t)
        val key = "exports/rc_$t/unconfigured.zip"
        val request = seedExportRequest(dataSource, u, "ready", Instant.now().minus(1, ChronoUnit.HOURS), key)
        val store = FakeObjectStore(configured = false)
        try {
            RetentionCleanupWorker(repository, store).execute().exportArchivesDeleted shouldBe 0
            store.deletedKeys.shouldBeEmpty()
            exportRow(dataSource, request) shouldBe ("ready" to key)
        } finally {
            cleanup(dataSource, listOf(u))
        }
    }

    // ----- DB-size snapshot (spec: Each run records the day's database size) -----

    "a run records today's DB size and a same-day re-run overwrites the one row" {
        try {
            // A stale reading for today: only an upsert that overwrites replaces it (a plain INSERT
            // or DO NOTHING would leave 1, the worker swallowing the failure).
            execSql(
                dataSource,
                "INSERT INTO db_size_snapshots (snapshot_date, size_bytes) VALUES ($UTC_TODAY, 1) " +
                    "ON CONFLICT (snapshot_date) DO UPDATE SET size_bytes = 1",
            )
            worker.execute()
            worker.execute()
            val sizes = todaySnapshotSizes(dataSource)
            sizes.size shouldBe 1
            sizes.single() shouldBeGreaterThan 1L
        } finally {
            execSql(dataSource, "DELETE FROM db_size_snapshots WHERE snapshot_date = $UTC_TODAY")
        }
    }

    "a failed DB-size snapshot does not fail the run" {
        val t = tag()
        val u = seedUser(dataSource, t)
        val key = "exports/rc_$t/after-snapshot.zip"
        val request = seedExportRequest(dataSource, u, "ready", Instant.now().minus(1, ChronoUnit.HOURS), key)
        val failingSnapshot =
            object : RetentionCleanupRepository by repository {
                override suspend fun recordDbSizeSnapshot(): Unit = throw SQLException("simulated snapshot failure")
            }
        try {
            // The export step runs after the snapshot, so its row expiring proves the run carried on.
            RetentionCleanupWorker(failingSnapshot, FakeObjectStore()).execute()
            exportRow(dataSource, request) shouldBe ("expired" to null)
        } finally {
            cleanup(dataSource, listOf(u))
        }
    }
})

// The writer's own UTC-date expression, so the test agrees with it across a midnight crossing.
private const val UTC_TODAY = "(NOW() AT TIME ZONE 'UTC')::date"

private fun execSql(
    dataSource: javax.sql.DataSource,
    sql: String,
) {
    dataSource.connection.use { conn -> conn.prepareStatement(sql).use { it.executeUpdate() } }
}

private fun todaySnapshotSizes(dataSource: javax.sql.DataSource): List<Long> =
    dataSource.connection.use { conn ->
        conn.prepareStatement("SELECT size_bytes FROM db_size_snapshots WHERE snapshot_date = $UTC_TODAY").use { ps ->
            ps.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getLong(1)) } }
        }
    }
