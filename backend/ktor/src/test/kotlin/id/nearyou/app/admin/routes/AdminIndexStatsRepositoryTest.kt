package id.nearyou.app.admin.routes

import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.admin.auth.AdminAuthTestSupport
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import javax.sql.DataSource

/**
 * Data-level coverage of the Operational Dashboard aggregates
 * (`admin-operational-dashboard`). DB-backed; tagged `database`.
 *
 * Determinism: the repository is driven by a fixedNow clock far in the future
 * (`fixedNow`), and every operational widget is time-windowed (last-24h /
 * last-7d) ending at that instant. Real dev-DB rows (created "now", ~decades
 * earlier) fall outside the window, so the windowed counts see ONLY this
 * test's seeded rows — no global truncation needed, immune to seed pollution.
 * Each test cleans up exactly the rows it seeded (posts/reports before users
 * for the `ON DELETE RESTRICT` FK).
 */
@Tags("database")
class AdminIndexStatsRepositoryTest : StringSpec({

    val dataSource: HikariDataSource = AdminAuthTestSupport.hikari()
    afterSpec { dataSource.close() }

    val fixedNow: Instant = Instant.parse("2099-06-15T12:00:00Z")
    val repo = AdminIndexStatsRepository(dataSource, clock = { fixedNow })

    val postIds = mutableListOf<UUID>()
    val reportIds = mutableListOf<UUID>()
    val userIds = mutableListOf<UUID>()
    val rejectedHashes = mutableListOf<String>()
    afterEach {
        cleanup(dataSource, postIds = postIds, reportIds = reportIds, userIds = userIds, rejectedHashes = rejectedHashes)
        postIds.clear()
        reportIds.clear()
        userIds.clear()
        rejectedHashes.clear()
    }

    fun user(
        createdAt: Instant = fixedNow,
        shadowBanned: Boolean = false,
    ): UUID = seedUser(dataSource, createdAt, shadowBanned).also { userIds.add(it) }

    fun post(
        author: UUID,
        createdAt: Instant,
        cityName: String? = null,
        autoHidden: Boolean = false,
    ): UUID = seedPost(dataSource, author, createdAt, cityName, autoHidden).also { postIds.add(it) }

    "posts-volume counts ALL posts in the window incl. shadow-banned authors and auto-hidden" {
        val author = user()
        val shadowAuthor = user(shadowBanned = true)
        repeat(5) { post(author, fixedNow.minusSeconds(3600L * (it + 1))) } // 5 normal, -1h..-5h
        repeat(2) { post(shadowAuthor, fixedNow.minusSeconds(3600L * (it + 1))) } // 2 by shadow author
        post(author, fixedNow.minusSeconds(3600), autoHidden = true) // 1 auto-hidden
        post(author, fixedNow.minusSeconds(25 * 3600)) // 1 outside the 24 h window

        repo.load().postsLast24h shouldBe 8L
    }

    "posts per-hour series is a dense 24-bucket, zero-filled trend" {
        val author = user()
        repeat(2) { post(author, fixedNow.minusSeconds(2 * 3600)) } // bucket 21 (current hour − 2)
        post(author, fixedNow.minusSeconds(5 * 3600)) // bucket 18 (current hour − 5)

        val series = repo.load().postsByHour
        series shouldHaveSize 24
        series[21] shouldBe 2L
        series[18] shouldBe 1L
        series.sum() shouldBe 3L // every other bucket is zero-filled
    }

    "signups and age-gate counts reflect the last-24h window" {
        repeat(4) { user(createdAt = fixedNow.minusSeconds(3600L * (it + 1))) } // 4 in window
        user(createdAt = fixedNow.minusSeconds(25 * 3600)) // 1 outside the window
        repeat(3) { rejected(dataSource, "age_under_18", fixedNow.minusSeconds(3600L * (it + 1))).also { h -> rejectedHashes.add(h) } }
        repeat(2) {
            rejected(dataSource, "attestation_persistent_fail", fixedNow.minusSeconds(3600L * (it + 1))).also {
                    h ->
                rejectedHashes.add(h)
            }
        }
        rejected(dataSource, "age_under_18", fixedNow.minusSeconds(25 * 3600)).also { rejectedHashes.add(it) } // outside window

        val stats = repo.load()
        stats.signupsLast24h shouldBe 4L
        stats.ageGateRejections24h shouldBe 3L // attestation rows + the 25 h-old row excluded
    }

    "reports-volume counts reports created in the window" {
        val reporter = user()
        repeat(6) { report(dataSource, reporter, fixedNow.minusSeconds(3600L * (it + 1))).also { id -> reportIds.add(id) } }
        report(dataSource, reporter, fixedNow.minusSeconds(25 * 3600)).also { reportIds.add(it) } // outside window

        repo.load().reportsLast24h shouldBe 6L
    }

    "top cities ranks by post count with an alphabetical tie-break" {
        val author = user()
        val twoDaysAgo = fixedNow.minusSeconds(2 * 24 * 3600) // inside the 7-day window
        repeat(3) { post(author, twoDaysAgo, cityName = "Jakarta") }
        repeat(2) { post(author, twoDaysAgo, cityName = "Bandung") }
        repeat(2) { post(author, twoDaysAgo, cityName = "Surabaya") }
        post(author, twoDaysAgo, cityName = null) // NULL city_name → excluded

        // Bandung precedes Surabaya: the 2–2 tie breaks alphabetically.
        repo.load().topCities shouldBe
            listOf(
                AdminIndexStatsRepository.CityCount("Jakarta", 3L),
                AdminIndexStatsRepository.CityCount("Bandung", 2L),
                AdminIndexStatsRepository.CityCount("Surabaya", 2L),
            )
    }

    "top cities is empty when no windowed post carries a city_name" {
        val author = user()
        repeat(2) { post(author, fixedNow.minusSeconds(24 * 3600), cityName = null) }

        repo.load().topCities.shouldHaveSize(0)
    }

    "database size is reported as a positive byte count" {
        val size = repo.load().dbSizeBytes
        size.shouldNotBeNull()
        (size > 0L) shouldBe true
    }

    fun token(
        userId: UUID,
        createdAt: Instant,
        familyId: UUID = UUID.randomUUID(),
        usedAt: Instant? = null,
        revokedAt: Instant? = null,
    ) = seedRefreshToken(dataSource, userId, familyId, createdAt, usedAt, revokedAt)

    "active users count a user with several rotations once (DAU 1, MAU 2)" {
        val active = user()
        val family = UUID.randomUUID()
        repeat(3) { token(active, fixedNow.minusSeconds(3600L * (it + 1)), familyId = family) }
        token(user(), fixedNow.minusSeconds(10L * 24 * 3600))

        val stats = repo.load()
        stats.activeUsers24h shouldBe 1L
        stats.activeUsers30d shouldBe 2L
    }

    "active users exclude a row issued 31 days ago" {
        token(user(), fixedNow.minusSeconds(31L * 24 * 3600))

        val stats = repo.load()
        stats.activeUsers24h shouldBe 0L
        stats.activeUsers30d shouldBe 0L
    }

    "active users count a shadow-banned user (session activity, not visibility)" {
        token(user(shadowBanned = true), fixedNow.minusSeconds(3600L))

        val stats = repo.load()
        stats.activeUsers24h shouldBe 1L
        stats.activeUsers30d shouldBe 1L
    }

    "active users exclude a soft-deleted user's sessions" {
        val gone = user().also { setSubscriptionStatus(dataSource, it, "free", softDeleted = true) }
        token(gone, fixedNow.minusSeconds(3600L))

        val stats = repo.load()
        stats.activeUsers24h shouldBe 0L
        stats.activeUsers30d shouldBe 0L
    }

    "active users and token reuse render zero with no rows in the window" {
        val stats = repo.load()
        stats.activeUsers24h shouldBe 0L
        stats.activeUsers30d shouldBe 0L
        stats.tokenReuseFamilies24h shouldBe 0L
    }

    "a reuse-revoked three-row family counts once" {
        // Shape revokeFamily leaves: two used rows + the current unused one, all
        // revoked together 2 min after the reused row's first use, 1 h ago.
        val owner = user()
        val family = UUID.randomUUID()
        val revokedAt = fixedNow.minusSeconds(3600)
        val t0 = revokedAt.minusSeconds(3 * 3600)
        token(owner, t0, family, usedAt = revokedAt.minusSeconds(120), revokedAt = revokedAt)
        token(owner, t0.plusSeconds(900), family, usedAt = revokedAt.minusSeconds(60), revokedAt = revokedAt)
        token(owner, t0.plusSeconds(1800), family, revokedAt = revokedAt)

        repo.load().tokenReuseFamilies24h shouldBe 1L
    }

    "a sign-out revoke of the current unused token is not a reuse" {
        val owner = user()
        val family = UUID.randomUUID()
        val t0 = fixedNow.minusSeconds(5 * 3600)
        token(owner, t0, family, usedAt = t0.plusSeconds(900)) // rotated, never revoked
        token(owner, t0.plusSeconds(900), family, revokedAt = fixedNow.minusSeconds(3600)) // sign-out

        repo.load().tokenReuseFamilies24h shouldBe 0L
    }

    "a reuse revoked 25 h ago is outside the window" {
        val owner = user()
        val revokedAt = fixedNow.minusSeconds(25 * 3600)
        token(owner, revokedAt.minusSeconds(3600), usedAt = revokedAt.minusSeconds(120), revokedAt = revokedAt)

        repo.load().tokenReuseFamilies24h shouldBe 0L
    }

    "a use revoked inside the overlap window is not a reuse" {
        // Overlap bound comes from REFRESH_OVERLAP_SECONDS (30 s): rotate() only
        // revokes the family once the first use is older than that.
        val owner = user()
        val revokedAt = fixedNow.minusSeconds(3600)
        token(owner, revokedAt.minusSeconds(3600), usedAt = revokedAt.minusSeconds(10), revokedAt = revokedAt)

        repo.load().tokenReuseFamilies24h shouldBe 0L
    }

    "a sign-out revoke 30.5 s after first use is not a reuse (whole-second overlap)" {
        // rotate() and revokeSingle truncate to whole seconds: 30.5 s is still inside the overlap,
        // so sign-out may revoke it there, and reuse detection only fires from 31 s.
        val owner = user()
        val revokedAt = fixedNow.minusSeconds(3600)
        token(owner, revokedAt.minusSeconds(3600), usedAt = revokedAt.minusMillis(30_500), revokedAt = revokedAt)

        repo.load().tokenReuseFamilies24h shouldBe 0L
    }

    "a revoke 31 s after first use is a reuse (where reuse detection fires)" {
        val owner = user()
        val revokedAt = fixedNow.minusSeconds(3600)
        token(owner, revokedAt.minusSeconds(3600), usedAt = revokedAt.minusSeconds(31), revokedAt = revokedAt)

        repo.load().tokenReuseFamilies24h shouldBe 1L
    }

    "DB growth is omitted, not the page, when db_size_snapshots cannot be read (grant not yet applied)" {
        snapshot(dataSource, LocalDate.of(2099, 6, 8), 1_000_000L)
        snapshot(dataSource, LocalDate.of(2099, 6, 15), 4_500_000L)
        val denied = failingDataSource(dataSource, "db_size_snapshots")

        val stats = AdminIndexStatsRepository(denied, clock = { fixedNow }).load()
        stats.dbGrowthBytesPerDay.shouldBeNull()
        (stats.dbSizeBytes != null) shouldBe true
    }

    "the dashboard queries none of the deferred-cluster tables" {
        // Spec negative guard: these tables exist, but their widgets stay deferred (#303).
        val seen = mutableListOf<String>()
        AdminIndexStatsRepository(recordingDataSource(dataSource, seen), clock = { fixedNow }).load()

        seen.isNotEmpty() shouldBe true
        seen.forEach { sql ->
            listOf("granted_entitlements", "csam_detection_archive")
                .forEach { table -> sql shouldNotContain table }
        }
    }

    fun premiumUser(
        status: String = "premium_active",
        softDeleted: Boolean = false,
        shadowBanned: Boolean = false,
    ): UUID = user(shadowBanned = shadowBanned).also { setSubscriptionStatus(dataSource, it, status, softDeleted) }

    fun event(
        userId: UUID,
        type: String,
        source: String,
        at: Instant,
        eventTime: Instant? = null,
    ) = seedSubscriptionEvent(dataSource, userId, type, source, at, eventTime)

    "premium users split by the source of each user's latest purchase, renewal or grant" {
        // Status has no time window, so other suites' premium users are in the totals: assert deltas.
        val before = repo.load()
        val day = 24L * 3600
        premiumUser().also { event(it, "initial_purchase", "paid", fixedNow.minusSeconds(day)) }
        premiumUser().also { event(it, "grant", "referral", fixedNow.minusSeconds(day)) }
        premiumUser("premium_billing_retry").also {
            event(it, "renewal", "paid", fixedNow.minusSeconds(3 * day))
            event(it, "billing_issue", "paid", fixedNow.minusSeconds(day)) // not an activating event
        }
        premiumUser().also {
            event(it, "initial_purchase", "paid", fixedNow.minusSeconds(10 * day))
            event(it, "grant", "referral", fixedNow.minusSeconds(day)) // latest wins → referral
        }
        premiumUser().also {
            // Delivered out of order: the older purchase was processed after the grant. Event time wins → referral.
            event(it, "grant", "referral", fixedNow.minusSeconds(3 * day), eventTime = fixedNow.minusSeconds(2 * day))
            event(it, "initial_purchase", "paid", fixedNow.minusSeconds(day), eventTime = fixedNow.minusSeconds(10 * day))
        }
        premiumUser().also {
            event(it, "grant", "referral", fixedNow.minusSeconds(3 * day))
            event(it, "cancellation", "paid", fixedNow.minusSeconds(day)) // not activating: stays referral
        }
        premiumUser().also { event(it, "grant", "manual_admin", fixedNow.minusSeconds(day)) } // manual_admin → referral
        premiumUser(shadowBanned = true).also { event(it, "initial_purchase", "paid", fixedNow.minusSeconds(day)) }
        premiumUser() // status set with no event: total only
        user().also { event(it, "initial_purchase", "paid", fixedNow.minusSeconds(day)) } // free: not counted
        premiumUser(softDeleted = true).also { event(it, "initial_purchase", "paid", fixedNow.minusSeconds(day)) }

        val after = repo.load()
        (after.premiumActive - before.premiumActive) shouldBe 9L
        (after.premiumPaid - before.premiumPaid) shouldBe 3L
        (after.premiumReferral - before.premiumReferral) shouldBe 5L
    }

    "DB growth averages the snapshots in the last 7 days per day" {
        snapshot(dataSource, LocalDate.of(2099, 6, 1), 0L) // outside the window
        snapshot(dataSource, LocalDate.of(2099, 6, 8), 1_000_000L)
        snapshot(dataSource, LocalDate.of(2099, 6, 11), 1_500_000L)
        snapshot(dataSource, LocalDate.of(2099, 6, 15), 4_500_000L)

        repo.load().dbGrowthBytesPerDay shouldBe 500_000L
    }

    "DB growth is null with fewer than two snapshots in the window" {
        snapshot(dataSource, LocalDate.of(2099, 6, 1), 0L) // outside the window
        snapshot(dataSource, LocalDate.of(2099, 6, 15), 1_000_000L)

        repo.load().dbGrowthBytesPerDay.shouldBeNull()
    }
})

private fun snapshot(
    dataSource: DataSource,
    day: LocalDate,
    sizeBytes: Long,
) {
    dataSource.connection.use { conn ->
        conn.prepareStatement("INSERT INTO db_size_snapshots (snapshot_date, size_bytes) VALUES (?, ?)").use { ps ->
            ps.setObject(1, day)
            ps.setLong(2, sizeBytes)
            ps.executeUpdate()
        }
    }
}

private fun setSubscriptionStatus(
    dataSource: DataSource,
    userId: UUID,
    status: String,
    softDeleted: Boolean,
) {
    dataSource.connection.use { conn ->
        conn.prepareStatement(
            "UPDATE users SET subscription_status = ?, deleted_at = CASE WHEN ? THEN NOW() END WHERE id = ?",
        ).use { ps ->
            ps.setString(1, status)
            ps.setBoolean(2, softDeleted)
            ps.setObject(3, userId)
            ps.executeUpdate()
        }
    }
}

private fun seedSubscriptionEvent(
    dataSource: DataSource,
    userId: UUID,
    type: String,
    source: String,
    at: Instant,
    eventTime: Instant?,
) {
    dataSource.connection.use { conn ->
        conn.prepareStatement(
            "INSERT INTO subscription_events (user_id, event_type, source, created_at, entitlement_start) VALUES (?, ?, ?, ?, ?)",
        ).use { ps ->
            ps.setObject(1, userId)
            ps.setString(2, type)
            ps.setString(3, source)
            ps.setTimestamp(4, Timestamp.from(at))
            ps.setTimestamp(5, eventTime?.let(Timestamp::from))
            ps.executeUpdate()
        }
    }
}

/** A DataSource whose connections throw on any statement whose SQL contains [needle] (a missing grant). */
private fun failingDataSource(
    delegate: DataSource,
    needle: String,
): DataSource =
    Proxy.newProxyInstance(DataSource::class.java.classLoader, arrayOf(DataSource::class.java)) { _, method, args ->
        val result = method.invoke(delegate, *(args ?: emptyArray()))
        if (method.name != "getConnection") return@newProxyInstance result
        val conn = result as Connection
        Proxy.newProxyInstance(Connection::class.java.classLoader, arrayOf(Connection::class.java)) { _, m, a ->
            if (m.name == "prepareStatement" && (a[0] as String).contains(needle)) {
                throw java.sql.SQLException("permission denied for table $needle")
            }
            m.invoke(conn, *(a ?: emptyArray()))
        }
    } as DataSource

/** A DataSource whose connections record every `prepareStatement` SQL string into [seen]. */
private fun recordingDataSource(
    delegate: DataSource,
    seen: MutableList<String>,
): DataSource =
    Proxy.newProxyInstance(DataSource::class.java.classLoader, arrayOf(DataSource::class.java)) { _, method, args ->
        val result = method.invoke(delegate, *(args ?: emptyArray()))
        if (method.name != "getConnection") return@newProxyInstance result
        val conn = result as Connection
        Proxy.newProxyInstance(Connection::class.java.classLoader, arrayOf(Connection::class.java)) { _, m, a ->
            if (m.name == "prepareStatement") seen += a[0] as String
            m.invoke(conn, *(a ?: emptyArray()))
        }
    } as DataSource

private fun seedRefreshToken(
    dataSource: DataSource,
    userId: UUID,
    familyId: UUID,
    createdAt: Instant,
    usedAt: Instant?,
    revokedAt: Instant?,
) {
    dataSource.connection.use { conn ->
        conn.prepareStatement(
            """
            INSERT INTO refresh_tokens (id, family_id, user_id, token_hash, created_at, used_at, last_used_at, revoked_at, expires_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, UUID.randomUUID())
            ps.setObject(2, familyId)
            ps.setObject(3, userId)
            ps.setString(4, "dash-rt-${UUID.randomUUID()}")
            ps.setTimestamp(5, Timestamp.from(createdAt))
            ps.setTimestamp(6, usedAt?.let(Timestamp::from))
            ps.setTimestamp(7, usedAt?.let(Timestamp::from))
            ps.setTimestamp(8, revokedAt?.let(Timestamp::from))
            ps.setTimestamp(9, Timestamp.from(createdAt.plusSeconds(30L * 24 * 3600)))
            ps.executeUpdate()
        }
    }
}

private fun seedUser(
    dataSource: DataSource,
    createdAt: Instant,
    shadowBanned: Boolean,
): UUID {
    val id = UUID.randomUUID()
    val short = id.toString().replace("-", "").take(8)
    dataSource.connection.use { conn ->
        conn.prepareStatement(
            """
            INSERT INTO users (
                id, username, display_name, date_of_birth, invite_code_prefix, is_shadow_banned, created_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, id)
            ps.setString(2, "dash_$short")
            ps.setString(3, "Dash $short")
            ps.setObject(4, LocalDate.of(1995, 1, 1))
            ps.setString(5, short)
            ps.setBoolean(6, shadowBanned)
            ps.setTimestamp(7, Timestamp.from(createdAt))
            ps.executeUpdate()
        }
    }
    return id
}

private fun seedPost(
    dataSource: DataSource,
    authorId: UUID,
    createdAt: Instant,
    cityName: String?,
    autoHidden: Boolean,
): UUID {
    val id = UUID.randomUUID()
    dataSource.connection.use { conn ->
        conn.prepareStatement(
            """
            INSERT INTO posts (id, author_id, content, display_location, actual_location, is_auto_hidden, created_at)
            VALUES (?, ?, 'dashboard test post',
                    ST_GeographyFromText('SRID=4326;POINT(106.8 -6.2)'),
                    ST_GeographyFromText('SRID=4326;POINT(106.8 -6.2)'), ?, ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, id)
            ps.setObject(2, authorId)
            ps.setBoolean(3, autoHidden)
            ps.setTimestamp(4, Timestamp.from(createdAt))
            ps.executeUpdate()
        }
        // The BEFORE INSERT `posts_set_city_tg` trigger derives city_name from
        // the location; override it here so the test is independent of the
        // polygon seed (UPDATE does not re-fire the INSERT-only trigger).
        conn.prepareStatement("UPDATE posts SET city_name = ? WHERE id = ?").use { ps ->
            ps.setString(1, cityName)
            ps.setObject(2, id)
            ps.executeUpdate()
        }
    }
    return id
}

private fun report(
    dataSource: DataSource,
    reporterId: UUID,
    createdAt: Instant,
): UUID {
    val id = UUID.randomUUID()
    dataSource.connection.use { conn ->
        conn.prepareStatement(
            """
            INSERT INTO reports (id, reporter_id, target_type, target_id, reason_category, status, created_at)
            VALUES (?, ?, 'post', ?, 'spam', 'pending', ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, id)
            ps.setObject(2, reporterId)
            ps.setObject(3, UUID.randomUUID())
            ps.setTimestamp(4, Timestamp.from(createdAt))
            ps.executeUpdate()
        }
    }
    return id
}

private fun rejected(
    dataSource: DataSource,
    reason: String,
    rejectedAt: Instant,
): String {
    val hash = "dash-rep-${UUID.randomUUID()}"
    dataSource.connection.use { conn ->
        conn.prepareStatement(
            """
            INSERT INTO rejected_identifiers (identifier_hash, identifier_type, reason, rejected_at)
            VALUES (?, 'google', ?, ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, hash)
            ps.setString(2, reason)
            ps.setTimestamp(3, Timestamp.from(rejectedAt))
            ps.executeUpdate()
        }
    }
    return hash
}

private fun cleanup(
    dataSource: DataSource,
    postIds: List<UUID>,
    reportIds: List<UUID>,
    userIds: List<UUID>,
    rejectedHashes: List<String>,
) {
    dataSource.connection.use { conn ->
        // posts + reports reference users (ON DELETE RESTRICT / FK) → delete them first.
        postIds.forEach { id ->
            conn.prepareStatement("DELETE FROM posts WHERE id = ?").use { ps ->
                ps.setObject(1, id)
                ps.executeUpdate()
            }
        }
        reportIds.forEach { id ->
            conn.prepareStatement("DELETE FROM reports WHERE id = ?").use { ps ->
                ps.setObject(1, id)
                ps.executeUpdate()
            }
        }
        rejectedHashes.forEach { h ->
            conn.prepareStatement("DELETE FROM rejected_identifiers WHERE identifier_hash = ?").use { ps ->
                ps.setString(1, h)
                ps.executeUpdate()
            }
        }
        // refresh_tokens.user_id and subscription_events.user_id reference users (no ON DELETE) → delete first.
        userIds.forEach { id ->
            listOf("refresh_tokens", "subscription_events").forEach { table ->
                conn.prepareStatement("DELETE FROM $table WHERE user_id = ?").use { ps ->
                    ps.setObject(1, id)
                    ps.executeUpdate()
                }
            }
        }
        // Only the far-future days the trend tests seed; a real run's rows are left alone.
        conn.prepareStatement("DELETE FROM db_size_snapshots WHERE snapshot_date >= DATE '2099-01-01'").use { it.executeUpdate() }
        userIds.forEach { id ->
            conn.prepareStatement("DELETE FROM users WHERE id = ?").use { ps ->
                ps.setObject(1, id)
                ps.executeUpdate()
            }
        }
    }
}
