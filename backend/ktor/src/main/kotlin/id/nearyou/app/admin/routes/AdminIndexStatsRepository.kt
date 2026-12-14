package id.nearyou.app.admin.routes

import id.nearyou.app.admin.moderationqueue.ModerationQueueListRepository
import id.nearyou.app.auth.session.REFRESH_OVERLAP_SECONDS
import java.sql.Connection
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import javax.sql.DataSource

/**
 * Aggregates for the admin Operational Dashboard at `GET /admin/`
 * (`admin-operational-dashboard` spec; expands the three scaffold cards from
 * `admin-mockup-parity` into the full frame-3 dashboard).
 *
 * Admin surface — raw-table reads are the established admin precedent. The
 * whole `.../app/admin/` module is **path-exempt** from `RawFromPostsRule`
 * and `BlockExclusionJoinRule` (project.md § Coding Conventions; the shipped
 * `ReportResolutionRepository` reads raw `posts` un-annotated), so the raw
 * `posts` / `users` aggregate reads below need NO `@AllowRawPostsRead` /
 * `@AllowMissingBlockJoin` annotation. They count ALL rows — including posts
 * by shadow-banned authors and auto-hidden posts — on purpose: an operator
 * monitoring true platform volume needs the full total, not the member-facing
 * `visible_posts` subset. (Excluding moderated content would defeat the
 * health signal.)
 *
 * All time arithmetic is UTC, computed in Kotlin and bound as parameters (no
 * `NOW()`; keeps the queries clock-injectable for tests). Per-hour buckets are
 * keyed by the TZ-independent epoch-hour (`floor(extract(epoch …)/3600)`), so
 * the bucketing is immune to the DB session timezone. Per-request with no
 * cache: solo-operator panel, a handful of indexed aggregates.
 */
class AdminIndexStatsRepository(
    private val dataSource: DataSource,
    private val clock: () -> Instant = Instant::now,
) {
    /** One row of the top-active-cities widget. */
    data class CityCount(
        val cityName: String,
        val count: Long,
    )

    data class IndexStats(
        /** Count of `reports.status = 'pending'`. */
        val pendingReports: Long,
        /** `created_at` of the oldest pending report; null when none. */
        val oldestPendingAt: Instant?,
        /** Pending `moderation_queue` rows in the `admin-moderation-queue` scope. */
        val pendingQueueItems: Long,
        /** `created_at` of the oldest such row; null when none. */
        val oldestPendingQueueAt: Instant?,
        /** `rejected_identifiers` rows in the last 24 h. */
        val rejectedLast24h: Long,
        /**
         * Most frequent rejection reason in that window (ties → alphabetical);
         * null when none. Safe to render: `reason` is CHECK-constrained to the
         * V3 enum, so the value space is server-controlled.
         */
        val rejectedTopReason: String?,
        /** `admin_actions_log` rows for the current UTC day. */
        val auditActionsToday: Long,
        /** `action_type` of the newest audit row (all-time); null when the log is empty. */
        val auditLastActionType: String?,
        /** Posts created in the last 24 h (raw `posts`, incl. moderated). */
        val postsLast24h: Long,
        /** Posts per hour over the last 24 hourly buckets (oldest → current), zero-filled. */
        val postsByHour: List<Long>,
        /** New `users` rows in the last 24 h. */
        val signupsLast24h: Long,
        /** Signups per hour over the last 24 hourly buckets, zero-filled. */
        val signupsByHour: List<Long>,
        /** `rejected_identifiers` rows with reason `age_under_18` in the last 24 h. */
        val ageGateRejections24h: Long,
        /** Reports created in the last 24 h (inflow rate, distinct from the pending-queue card). */
        val reportsLast24h: Long,
        /** Reports per hour over the last 24 hourly buckets, zero-filled. */
        val reportsByHour: List<Long>,
        /** Top 10 cities by post count over the last 7 days (denormalized `posts.city_name`). */
        val topCities: List<CityCount>,
        /** Current DB size in bytes; null when `pg_database_size` is unavailable to the role. */
        val dbSizeBytes: Long?,
        /** Distinct users with a `refresh_tokens` row issued in the last 24 h (sign-in or refresh). */
        val activeUsers24h: Long,
        /** Same over the last 30 days. */
        val activeUsers30d: Long,
        /** Refresh-token families revoked by reuse detection in the last 24 h. */
        val tokenReuseFamilies24h: Long,
        /** Live users whose `subscription_status` reads premium (active or billing retry). */
        val premiumActive: Long,
        /** Of those, users whose latest purchase / renewal / grant event is `source = 'paid'`. */
        val premiumPaid: Long,
        /** Of those, users whose latest such event is a referral or manual-admin grant. */
        val premiumReferral: Long,
        /**
         * Average daily growth in bytes over the last 7 days of `db_size_snapshots`; null with
         * fewer than two readings or when the table is unreadable to the role.
         */
        val dbGrowthBytesPerDay: Long?,
    )

    fun load(): IndexStats {
        val now = clock()
        val last24hStart = now.minusSeconds(24L * 60 * 60)
        val last7dStart = now.minusSeconds(7L * 24 * 60 * 60)
        val last30dStart = now.minusSeconds(30L * 24 * 60 * 60)
        val utcToday = LocalDate.ofInstant(now, ZoneOffset.UTC)
        val utcDayStart = utcToday.atStartOfDay(ZoneOffset.UTC).toInstant()
        // 24 hourly buckets ending at the current (partial) hour.
        val firstHour = now.truncatedTo(ChronoUnit.HOURS).minusSeconds(23L * 60 * 60)

        dataSource.connection.use { conn ->
            var pendingReports = 0L
            var oldestPendingAt: Instant? = null
            conn.prepareStatement(
                // Rides reports_status_idx (status, created_at DESC).
                "SELECT COUNT(*) AS pending_count, MIN(created_at) AS oldest_at FROM reports WHERE status = 'pending'",
            ).use { ps ->
                ps.executeQuery().use { rs ->
                    rs.next()
                    pendingReports = rs.getLong("pending_count")
                    oldestPendingAt = rs.getTimestamp("oldest_at")?.toInstant()
                }
            }

            var pendingQueueItems = 0L
            var oldestPendingQueueAt: Instant? = null
            conn.prepareStatement(
                // Same scope as the /admin/moderation-queue listing (design D3);
                // rides moderation_queue_status_idx (status, priority, created_at).
                "SELECT COUNT(*) AS pending_count, MIN(created_at) AS oldest_at FROM moderation_queue " +
                    "WHERE status = 'pending' AND trigger NOT IN ${ModerationQueueListRepository.EXCLUDED_TRIGGERS_SQL}",
            ).use { ps ->
                ps.executeQuery().use { rs ->
                    rs.next()
                    pendingQueueItems = rs.getLong("pending_count")
                    oldestPendingQueueAt = rs.getTimestamp("oldest_at")?.toInstant()
                }
            }

            var rejectedLast24h = 0L
            var rejectedTopReason: String? = null
            conn.prepareStatement(
                """
                SELECT reason, COUNT(*) AS reason_count
                  FROM rejected_identifiers
                 WHERE rejected_at >= ?
                 GROUP BY reason
                 ORDER BY reason_count DESC, reason ASC
                """.trimIndent(),
            ).use { ps ->
                ps.setTimestamp(1, Timestamp.from(last24hStart))
                ps.executeQuery().use { rs ->
                    while (rs.next()) {
                        if (rejectedTopReason == null) rejectedTopReason = rs.getString("reason")
                        rejectedLast24h += rs.getLong("reason_count")
                    }
                }
            }

            var auditActionsToday = 0L
            conn.prepareStatement(
                // Rides the V17 created_at index.
                "SELECT COUNT(*) AS today_count FROM admin_actions_log WHERE created_at >= ?",
            ).use { ps ->
                ps.setTimestamp(1, Timestamp.from(utcDayStart))
                ps.executeQuery().use { rs ->
                    rs.next()
                    auditActionsToday = rs.getLong("today_count")
                }
            }

            var auditLastActionType: String? = null
            conn.prepareStatement(
                "SELECT action_type FROM admin_actions_log ORDER BY created_at DESC LIMIT 1",
            ).use { ps ->
                ps.executeQuery().use { rs ->
                    if (rs.next()) auditLastActionType = rs.getString("action_type")
                }
            }

            // ---- Operational widgets (admin-path-exempt raw reads; see class header) ----

            val postsLast24h = countSince(conn, "SELECT COUNT(*) FROM posts WHERE created_at >= ?", last24hStart)
            val postsByHour = hourlyBuckets(conn, SQL_POSTS_BY_HOUR, firstHour)

            val signupsLast24h = countSince(conn, "SELECT COUNT(*) FROM users WHERE created_at >= ?", last24hStart)
            val signupsByHour = hourlyBuckets(conn, SQL_SIGNUPS_BY_HOUR, firstHour)
            val ageGateRejections24h =
                countSince(
                    conn,
                    "SELECT COUNT(*) FROM rejected_identifiers WHERE rejected_at >= ? AND reason = 'age_under_18'",
                    last24hStart,
                )

            val reportsLast24h = countSince(conn, "SELECT COUNT(*) FROM reports WHERE created_at >= ?", last24hStart)
            val reportsByHour = hourlyBuckets(conn, SQL_REPORTS_BY_HOUR, firstHour)

            val topCities = topCities(conn, last7dStart)
            val dbSizeBytes = dbSizeBytes(conn)

            var activeUsers24h = 0L
            var activeUsers30d = 0L
            conn.prepareStatement(SQL_ACTIVE_USERS).use { ps ->
                ps.setTimestamp(1, Timestamp.from(last24hStart))
                ps.setTimestamp(2, Timestamp.from(last30dStart))
                ps.executeQuery().use { rs ->
                    rs.next()
                    activeUsers24h = rs.getLong("dau")
                    activeUsers30d = rs.getLong("mau")
                }
            }
            val tokenReuseFamilies24h =
                conn.prepareStatement(SQL_TOKEN_REUSE_FAMILIES).use { ps ->
                    ps.setTimestamp(1, Timestamp.from(last24hStart))
                    ps.setLong(2, REFRESH_OVERLAP_SECONDS)
                    ps.executeQuery().use { rs ->
                        rs.next()
                        rs.getLong(1)
                    }
                }

            var premiumActive = 0L
            var premiumPaid = 0L
            var premiumReferral = 0L
            conn.prepareStatement(SQL_PREMIUM_BY_SOURCE).use { ps ->
                ps.executeQuery().use { rs ->
                    rs.next()
                    premiumActive = rs.getLong("total")
                    premiumPaid = rs.getLong("paid")
                    premiumReferral = rs.getLong("referral")
                }
            }
            val dbGrowthBytesPerDay = dbGrowthPerDay(conn, utcToday)

            return IndexStats(
                pendingReports = pendingReports,
                oldestPendingAt = oldestPendingAt,
                pendingQueueItems = pendingQueueItems,
                oldestPendingQueueAt = oldestPendingQueueAt,
                rejectedLast24h = rejectedLast24h,
                rejectedTopReason = rejectedTopReason,
                auditActionsToday = auditActionsToday,
                auditLastActionType = auditLastActionType,
                postsLast24h = postsLast24h,
                postsByHour = postsByHour,
                signupsLast24h = signupsLast24h,
                signupsByHour = signupsByHour,
                ageGateRejections24h = ageGateRejections24h,
                reportsLast24h = reportsLast24h,
                reportsByHour = reportsByHour,
                topCities = topCities,
                dbSizeBytes = dbSizeBytes,
                activeUsers24h = activeUsers24h,
                activeUsers30d = activeUsers30d,
                tokenReuseFamilies24h = tokenReuseFamilies24h,
                premiumActive = premiumActive,
                premiumPaid = premiumPaid,
                premiumReferral = premiumReferral,
                dbGrowthBytesPerDay = dbGrowthBytesPerDay,
            )
        }
    }

    private fun countSince(
        conn: Connection,
        sql: String,
        since: Instant,
    ): Long =
        conn.prepareStatement(sql).use { ps ->
            ps.setTimestamp(1, Timestamp.from(since))
            ps.executeQuery().use { rs ->
                rs.next()
                rs.getLong(1)
            }
        }

    /**
     * Run a `GROUP BY` epoch-hour query (one `Timestamp` bind = the window
     * start) and project a dense 24-element series, oldest → current hour,
     * with empty hours zero-filled in Kotlin.
     */
    private fun hourlyBuckets(
        conn: Connection,
        sql: String,
        firstHour: Instant,
    ): List<Long> {
        val firstHourIdx = firstHour.epochSecond / 3600
        val byHour = HashMap<Long, Long>()
        conn.prepareStatement(sql).use { ps ->
            ps.setTimestamp(1, Timestamp.from(firstHour))
            ps.executeQuery().use { rs ->
                while (rs.next()) byHour[rs.getLong("hr")] = rs.getLong("c")
            }
        }
        return (0 until HOURLY_BUCKETS).map { i -> byHour[firstHourIdx + i] ?: 0L }
    }

    private fun topCities(
        conn: Connection,
        since: Instant,
    ): List<CityCount> =
        conn.prepareStatement(SQL_TOP_CITIES).use { ps ->
            ps.setTimestamp(1, Timestamp.from(since))
            ps.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) add(CityCount(rs.getString("city_name"), rs.getLong("c")))
                }
            }
        }

    /**
     * Current database size, or null when the role can't run `pg_database_size`
     * — the widget is then omitted rather than erroring the page (spec
     * "Database-size widget is omitted when unavailable").
     */
    private fun dbSizeBytes(conn: Connection): Long? =
        runCatching {
            conn.prepareStatement("SELECT pg_database_size(current_database())").use { ps ->
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.getLong(1)
                }
            }
        }.getOrNull()

    /**
     * Average daily growth across the `db_size_snapshots` readings (one per UTC day,
     * written by the retention worker) in the last [TREND_DAYS] days: newest minus oldest,
     * over the days between them. Null with fewer than two readings, or when the role
     * cannot read the table (the `admin_app` grant not yet applied on an environment): the
     * trend row is then omitted, as [dbSizeBytes] is.
     */
    private fun dbGrowthPerDay(
        conn: Connection,
        today: LocalDate,
    ): Long? =
        runCatching {
            conn.prepareStatement(SQL_DB_SIZE_TREND).use { ps ->
                ps.setObject(1, today.minusDays(TREND_DAYS))
                ps.setObject(2, today)
                ps.executeQuery().use { rs ->
                    val points = buildList { while (rs.next()) add(rs.getObject(1, LocalDate::class.java) to rs.getLong(2)) }
                    if (points.size < 2) {
                        null
                    } else {
                        val (firstDay, firstSize) = points.first()
                        val (lastDay, lastSize) = points.last()
                        (lastSize - firstSize) / ChronoUnit.DAYS.between(firstDay, lastDay)
                    }
                }
            }
        }.getOrNull()

    private companion object {
        /** Window of the DB-size trend, in days. */
        const val TREND_DAYS = 7L

        /** 24 hourly buckets ending at the current (partial) hour. */
        const val HOURLY_BUCKETS = 24

        // Epoch-hour grouping is TZ-independent (epoch seconds are UTC), so the
        // buckets don't shift with the DB session timezone. Raw `posts`/`users`
        // reads are intentional + admin-path-exempt (see class header).
        const val SQL_POSTS_BY_HOUR =
            "SELECT floor(extract(epoch from created_at) / 3600)::bigint AS hr, COUNT(*) AS c " +
                "FROM posts WHERE created_at >= ? GROUP BY hr"
        const val SQL_SIGNUPS_BY_HOUR =
            "SELECT floor(extract(epoch from created_at) / 3600)::bigint AS hr, COUNT(*) AS c " +
                "FROM users WHERE created_at >= ? GROUP BY hr"
        const val SQL_REPORTS_BY_HOUR =
            "SELECT floor(extract(epoch from created_at) / 3600)::bigint AS hr, COUNT(*) AS c " +
                "FROM reports WHERE created_at >= ? GROUP BY hr"

        // Top cities by post count over the window. Groups by the denormalized
        // posts.city_name (V11 posts_set_city_tg) — NO admin_regions join / no
        // ST_Contains, matching the global-timeline read-time invariant.
        const val SQL_TOP_CITIES =
            "SELECT city_name, COUNT(*) AS c FROM posts " +
                "WHERE created_at >= ? AND city_name IS NOT NULL " +
                "GROUP BY city_name ORDER BY COUNT(*) DESC, city_name ASC LIMIT 10"

        // DAU / MAU as a labelled session-activity count (design D2): every sign-in,
        // sign-up and rotation inserts a refresh_tokens row and the access token lives
        // 15 min, so an active user issues a row inside any rolling window. Retention
        // keeps every row younger than 31 days, so the 30-day window is complete.
        // Soft-deleted users are excluded (account-hard-delete-worker spec).
        // Binds: 1 = 24 h start, 2 = 30 d start.
        // ponytail: seq scan (no created_at index); add one when prod row counts slow the page.
        const val SQL_ACTIVE_USERS =
            "SELECT COUNT(DISTINCT rt.user_id) FILTER (WHERE rt.created_at >= ?) AS dau, " +
                "COUNT(DISTINCT rt.user_id) AS mau FROM refresh_tokens rt " +
                "JOIN users u ON u.id = rt.user_id AND u.deleted_at IS NULL WHERE rt.created_at >= ?"

        // Reuse-detection families (design D3). RefreshTokenService.rotate's reuse branch
        // is the ONLY caller of revokeFamily, and it fires on a row whose first use
        // (used_at, kept by markUsed's COALESCE) is older than the overlap window;
        // sign-out (revokeSingle) never revokes a row used more than the overlap ago.
        // So "a used row revoked after used_at + overlap" is exactly a reuse event; one
        // revoked family can hold several used rows, hence DISTINCT family_id.
        // rotate() and revokeSingle compare whole seconds (SECONDS.between truncates), so a reuse
        // revoke lands at least overlap + 1 s after first use and a sign-out revoke before that.
        // Binds: 1 = window start, 2 = REFRESH_OVERLAP_SECONDS.
        // ponytail: derived from the revoke trace, exact only while revokeFamily is reuse-only and
        // sign-out skips rows used past the overlap; a new writer that revokes them inflates it. Upgrade:
        // a refresh_tokens.revoked_reason column (migration) — see RefreshTokenRepository KDoc.
        const val SQL_TOKEN_REUSE_FAMILIES =
            "SELECT COUNT(DISTINCT family_id) FROM refresh_tokens " +
                "WHERE revoked_at >= ? AND used_at IS NOT NULL " +
                "AND revoked_at >= used_at + ((? + 1) * INTERVAL '1 second')"

        // Premium users split by where their entitlement came from (design D6): the source of
        // each user's latest activating event (purchase, renewal or referral GRANT echo).
        // Premium = active or billing retry (only EXPIRATION flips to free). Users with no
        // such event (e.g. a status set by hand on staging) count in total only.
        // "Latest" is by event time (entitlement_start = RevenueCat purchased_at), falling back to
        // processing time, so a late-delivered webhook cannot flip the split.
        // Rides users_subscription_idx (partial, deleted_at IS NULL) + subscription_events_user_idx.
        // ponytail: a paying subscriber whose latest event is a referral grant counts as referral
        // until the next renewal; split on entitlement windows if that skew ever matters.
        const val SQL_PREMIUM_BY_SOURCE =
            """
            SELECT COUNT(*) AS total,
                   COUNT(*) FILTER (WHERE latest.source = 'paid') AS paid,
                   COUNT(*) FILTER (WHERE latest.source IN ('referral', 'manual_admin')) AS referral
              FROM users u
              LEFT JOIN LATERAL (
                   SELECT se.source
                     FROM subscription_events se
                    WHERE se.user_id = u.id
                      AND se.event_type IN ('initial_purchase', 'renewal', 'grant')
                    ORDER BY COALESCE(se.entitlement_start, se.created_at) DESC NULLS LAST, se.id DESC
                    LIMIT 1
                   ) latest ON TRUE
             WHERE u.subscription_status IN ('premium_active', 'premium_billing_retry')
               AND u.deleted_at IS NULL
            """

        // Binds: 1 = oldest day in the window, 2 = today (UTC).
        const val SQL_DB_SIZE_TREND =
            "SELECT snapshot_date, size_bytes FROM db_size_snapshots " +
                "WHERE snapshot_date >= ? AND snapshot_date <= ? ORDER BY snapshot_date"
    }
}
