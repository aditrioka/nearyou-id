package id.nearyou.app.referral

import id.nearyou.app.core.domain.lint.AllowMissingBlockJoin
import id.nearyou.app.core.domain.lint.AllowRawPostsRead
import java.sql.Connection
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

/** A `pending_activity` ticket the activity-gate worker must evaluate. */
data class PendingTicket(
    val id: UUID,
    val inviterId: UUID,
    val inviteeId: UUID,
    val createdAt: Instant,
)

/** The inviter ban-status legs re-checked at grant time (docs/01 §233: shadow OR hard). */
data class InviterStanding(
    val isBanned: Boolean,
    val isShadowBanned: Boolean,
) {
    /** A ticket whose inviter is banned by either flag is voided, never granted. */
    val isVoiding: Boolean get() = isBanned || isShadowBanned
}

/** A committed grant whose RevenueCat dispatch has not yet succeeded — fed to the reconcile pass. */
data class DispatchableGrant(
    val userId: UUID,
    val entitlementEnd: Instant,
    val dedupKey: String,
)

/**
 * Blocking-JDBC queries for the referral activity-gate worker
 * (`referral-grant-worker`). Every method takes the caller's [Connection] so the
 * service ([ReferralActivityCheckWorker]) owns the transaction boundary (the
 * `SubscriptionEventRepository` precedent); the service wraps invocations in
 * `withContext(dbDispatcher)` (docs/11 §3.2 bounded-dispatcher discipline).
 *
 * Owns `referral_tickets` (V23) + `granted_entitlements` (V32). Read-only
 * cross-feature signals — the invitee's own post count (`posts`), the inviter
 * ban flags (`users`), and a recipient's current entitlement end
 * (`subscription_events`) — are inlined here with the sanctioned lint
 * annotations; `subscription_events` is not a block/shadow-ban-protected table.
 */
class ReferralGrantRepository {
    /** Pass 1: set-based expiry of stale pending tickets. Returns the count expired. */
    fun expireStaleTickets(conn: Connection): Int =
        conn.prepareStatement(
            """
            UPDATE referral_tickets
               SET status = 'expired'
             WHERE status = 'pending_activity'
               AND expires_at < NOW()
            """.trimIndent(),
        ).use { ps -> ps.executeUpdate() }

    /** Pass 2: snapshot the remaining (non-expired) pending tickets to evaluate. */
    fun fetchPendingTickets(conn: Connection): List<PendingTicket> =
        conn.prepareStatement(
            """
            SELECT id, inviter_user_id, invitee_user_id, created_at
              FROM referral_tickets
             WHERE status = 'pending_activity'
             ORDER BY created_at
            """.trimIndent(),
        ).use { ps ->
            ps.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) {
                        add(
                            PendingTicket(
                                id = rs.getObject("id", UUID::class.java),
                                inviterId = rs.getObject("inviter_user_id", UUID::class.java),
                                inviteeId = rs.getObject("invitee_user_id", UUID::class.java),
                                createdAt = rs.getObject("created_at", OffsetDateTime::class.java).toInstant(),
                            ),
                        )
                    }
                }
            }
        }

    /**
     * The invitee's authored-post count within `[since, NOW()]` — the durable
     * engagement leg (docs/01 §212, ≥ 2). A self-count of the invitee's OWN posts,
     * not a visibility-sensitive read: shadow-ban / block exclusion is irrelevant
     * (you measure the invitee's engagement regardless of who can see it), so the
     * two `posts` lint rules are satisfied by annotation, not a join. Deleted posts
     * (author self-delete — `post-deletion` — or a moderation tombstone) do not count:
     * post-then-delete throwaways must not clear the leg.
     */
    @AllowRawPostsRead("referral activity gate counts the invitee's OWN authored posts")
    @AllowMissingBlockJoin("referral self-count of the invitee's own posts — engagement signal, not a visibility read")
    fun countInviteePosts(
        conn: Connection,
        inviteeId: UUID,
        since: Instant,
    ): Int =
        conn.prepareStatement(
            """
            SELECT COUNT(*) FROM posts
             WHERE author_id = ?
               AND created_at >= ?
               AND deleted_at IS NULL
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, inviteeId)
            ps.setObject(2, OffsetDateTime.ofInstant(since, ZoneOffset.UTC))
            ps.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
        }

    /** Inviter ban-status read (docs/01 §233). Self-keyed lookup, not a feed read. */
    @AllowMissingBlockJoin("inviter ban-status re-check by id — not a content/feed read")
    fun inviterStanding(
        conn: Connection,
        inviterId: UUID,
    ): InviterStanding? =
        conn.prepareStatement(
            "SELECT is_banned, is_shadow_banned FROM users WHERE id = ?",
        ).use { ps ->
            ps.setObject(1, inviterId)
            ps.executeQuery().use { rs ->
                if (rs.next()) {
                    InviterStanding(
                        isBanned = rs.getBoolean("is_banned"),
                        isShadowBanned = rs.getBoolean("is_shadow_banned"),
                    )
                } else {
                    null
                }
            }
        }

    /**
     * Engagement leg (docs/01 §212): the count of DISTINCT calendar days — bucketed in
     * `Asia/Jakarta` (the app's single market; WIB is a fixed +07:00, no DST) — on which the
     * invitee has a `login_events` row within `[since, NOW()]`. `≥ 3` passes. Keyed by
     * `user_id` on `login_events`, not a content/feed read (no block/shadow-ban join applies).
     */
    fun countInviteeLoginDays(
        conn: Connection,
        inviteeId: UUID,
        since: Instant,
    ): Int =
        conn.prepareStatement(
            """
            SELECT COUNT(DISTINCT (occurred_at AT TIME ZONE 'Asia/Jakarta')::date)
              FROM login_events
             WHERE user_id = ?
               AND occurred_at >= ?
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, inviteeId)
            ps.setObject(2, OffsetDateTime.ofInstant(since, ZoneOffset.UTC))
            ps.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
        }

    /**
     * Engagement leg (docs/01 §212): the invitee's app-session count within `[since, NOW()]`,
     * server-side sessionized — a `login_events` row (signin or refresh) more than 30 minutes
     * after the invitee's prior event starts a new session; the first event (NULL `LAG`) counts.
     * `≥ 5` passes. This replaces the deferred, consent-gated client `session_start` signal.
     */
    fun countInviteeAppSessions(
        conn: Connection,
        inviteeId: UUID,
        since: Instant,
    ): Int =
        conn.prepareStatement(
            """
            SELECT COUNT(*) FROM (
                SELECT occurred_at - LAG(occurred_at) OVER (ORDER BY occurred_at) AS gap
                  FROM login_events
                 WHERE user_id = ?
                   AND occurred_at >= ?
            ) t
            WHERE t.gap IS NULL OR t.gap > INTERVAL '30 minutes'
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, inviteeId)
            ps.setObject(2, OffsetDateTime.ofInstant(since, ZoneOffset.UTC))
            ps.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
        }

    /**
     * Anti-collision leg 3 (docs/01 §213, device-fingerprint history): does the invitee's SIGNUP
     * device fingerprint (`users.device_fingerprint_hash`) appear among the inviter's
     * `login_events` device fingerprints since [since90d] (the inviter's last 90 days)? The
     * windowed/historical successor to the signup-time exact-equality check. A positive match
     * VOIDS the ticket (D8a). Self-keyed `users` read (not a content/feed read).
     */
    @AllowMissingBlockJoin("invitee signup-fingerprint vs inviter login history — keyed reads, not a feed")
    fun inviteeFingerprintInInviterHistory(
        conn: Connection,
        inviterId: UUID,
        inviteeId: UUID,
        since90d: Instant,
    ): Boolean =
        conn.prepareStatement(
            """
            SELECT EXISTS (
                SELECT 1
                  FROM users invitee
                  JOIN login_events inviter_le
                    ON inviter_le.device_fingerprint_hash = invitee.device_fingerprint_hash
                 WHERE invitee.id = ?
                   AND invitee.device_fingerprint_hash IS NOT NULL
                   AND inviter_le.user_id = ?
                   AND inviter_le.occurred_at >= ?
            )
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, inviteeId)
            ps.setObject(2, inviterId)
            ps.setObject(3, OffsetDateTime.ofInstant(since90d, ZoneOffset.UTC))
            ps.executeQuery().use { rs -> rs.next() && rs.getBoolean(1) }
        }

    /**
     * Anti-collision leg 5 (docs/01 §213, recently-seen identifier): has the invitee's provider
     * identity (`users.google_id_hash` / `apple_id_hash`) been seen on ANY `login_events` row
     * whose device fingerprint the inviter used in the last 90 days (since [since90d])? Catches a
     * "second provider account on the inviter's own device" even when the invitee's signup
     * fingerprint differs (so it is NOT subsumed by leg 3). A positive match VOIDS the ticket. The
     * `ip_subnet_24` is deliberately NOT a corroborating input (carrier-NAT safety, D8a).
     */
    @AllowMissingBlockJoin("invitee identity vs inviter device history — keyed reads, not a feed")
    fun inviteeIdentifierSeenOnInviterDevice(
        conn: Connection,
        inviterId: UUID,
        inviteeId: UUID,
        since90d: Instant,
    ): Boolean =
        conn.prepareStatement(
            """
            SELECT EXISTS (
                SELECT 1
                  FROM login_events seen
                 WHERE seen.identifier_hash = (
                           SELECT COALESCE(u.google_id_hash, u.apple_id_hash)
                             FROM users u WHERE u.id = ?
                       )
                   AND seen.device_fingerprint_hash IN (
                           SELECT inviter_le.device_fingerprint_hash
                             FROM login_events inviter_le
                            WHERE inviter_le.user_id = ?
                              AND inviter_le.occurred_at >= ?
                              AND inviter_le.device_fingerprint_hash IS NOT NULL
                       )
            )
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, inviteeId)
            ps.setObject(2, inviterId)
            ps.setObject(3, OffsetDateTime.ofInstant(since90d, ZoneOffset.UTC))
            ps.executeQuery().use { rs -> rs.next() && rs.getBoolean(1) }
        }

    /**
     * The recipient's current (furthest-future) entitlement end, for stacking. The
     * `GREATEST` of the paid/echoed window (`subscription_events`) AND this worker's own
     * already-written promo grants (`granted_entitlements`). Including the latter matters
     * when one user earns TWO grants in a single run (e.g. an invitee who also hits their
     * 5th-referral inviter milestone): the second grant must stack off the first's ledger
     * row, since the first's RevenueCat `GRANT` echo (which writes `subscription_events`)
     * has not arrived yet. NULL when the user has never had a window — the caller floors
     * with `NOW()` (fresh week). `GREATEST` ignores NULL operands in PostgreSQL.
     */
    fun currentEntitlementEnd(
        conn: Connection,
        userId: UUID,
    ): Instant? =
        conn.prepareStatement(
            """
            SELECT GREATEST(
                (SELECT MAX(entitlement_end) FROM subscription_events WHERE user_id = ?),
                (SELECT MAX(entitlement_end) FROM granted_entitlements WHERE user_id = ?)
            )
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, userId)
            ps.setObject(2, userId)
            ps.executeQuery().use { rs ->
                if (rs.next()) rs.getObject(1, OffsetDateTime::class.java)?.toInstant() else null
            }
        }

    /** Count of the inviter's `granted` tickets (the 5th-referral milestone signal). */
    fun grantedCountForInviter(
        conn: Connection,
        inviterId: UUID,
    ): Int =
        conn.prepareStatement(
            "SELECT COUNT(*) FROM referral_tickets WHERE inviter_user_id = ? AND status = 'granted'",
        ).use { ps ->
            ps.setObject(1, inviterId)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
        }

    /** Flip a passing ticket to `granted`. */
    fun markTicketGranted(
        conn: Connection,
        ticketId: UUID,
    ) {
        conn.prepareStatement(
            "UPDATE referral_tickets SET status = 'granted' WHERE id = ?",
        ).use { ps ->
            ps.setObject(1, ticketId)
            ps.executeUpdate()
        }
    }

    /**
     * Void a ticket whose inviter is banned (docs/01 §233) — no grant. Distinct
     * terminal status from TTL `'expired'` so analytics can tell a banned-inviter
     * void from a 14-day lapse (V33).
     */
    fun voidTicket(
        conn: Connection,
        ticketId: UUID,
    ) {
        conn.prepareStatement(
            "UPDATE referral_tickets SET status = 'voided' WHERE id = ?",
        ).use { ps ->
            ps.setObject(1, ticketId)
            ps.executeUpdate()
        }
    }

    /**
     * Insert one grant row, idempotent via `UNIQUE (referral_ticket_id, user_id)`
     * (invitee per-ticket cap) and `granted_entitlements_inviter_once_idx`
     * (inviter lifetime cap). Returns true if newly inserted, false on conflict.
     */
    fun insertGrantIfNew(
        conn: Connection,
        ticketId: UUID,
        userId: UUID,
        grantRole: String,
        start: Instant,
        end: Instant,
        dedupKey: String,
    ): Boolean =
        conn.prepareStatement(
            """
            INSERT INTO granted_entitlements
                (referral_ticket_id, user_id, grant_role, entitlement_start, entitlement_end, dedup_key)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT DO NOTHING
            RETURNING id
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, ticketId)
            ps.setObject(2, userId)
            ps.setString(3, grantRole)
            ps.setObject(4, OffsetDateTime.ofInstant(start, ZoneOffset.UTC))
            ps.setObject(5, OffsetDateTime.ofInstant(end, ZoneOffset.UTC))
            ps.setString(6, dedupKey)
            ps.executeQuery().use { rs -> rs.next() }
        }

    /**
     * Claim the inviter lifetime reward by setting the `inviter_reward_claimed_at`
     * sentinel iff still NULL. Returns true if THIS call claimed it — the fast-path
     * guard before the inviter grant (the partial-unique index is the structural
     * backstop). A deleted inviter claims nothing, so no grant for them reaches RevenueCat.
     * A keyed UPDATE, not a content read.
     */
    fun claimInviterReward(
        conn: Connection,
        inviterId: UUID,
    ): Boolean =
        conn.prepareStatement(
            """
            UPDATE users SET inviter_reward_claimed_at = NOW()
             WHERE id = ? AND inviter_reward_claimed_at IS NULL AND deleted_at IS NULL
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, inviterId)
            ps.executeUpdate() > 0
        }

    /** Stamp a grant row as successfully dispatched to RevenueCat (so the reconcile pass skips it). */
    fun markGrantDispatched(
        conn: Connection,
        dedupKey: String,
    ) {
        conn.prepareStatement(
            "UPDATE granted_entitlements SET revenuecat_dispatched_at = NOW() WHERE dedup_key = ?",
        ).use { ps ->
            ps.setString(1, dedupKey)
            ps.executeUpdate()
        }
    }

    /**
     * Grants whose RevenueCat dispatch never succeeded (`revenuecat_dispatched_at IS NULL`) — a
     * prior run's RC call failed after the ledger row committed, so the grant never reached
     * RevenueCat. The reconcile pass re-dispatches them (idempotent via RevenueCat + `dedup_key`).
     * Bounded by [limit] so one run can't fan out unboundedly while RC is down.
     *
     * A deleted recipient is left out: the grant client registers a customer RevenueCat does not
     * know, and a deleted account must not be registered with a processor.
     */
    @AllowMissingBlockJoin("deleted-recipient check by id — not a content/feed read")
    fun fetchUndispatchedGrants(
        conn: Connection,
        limit: Int,
    ): List<DispatchableGrant> =
        conn.prepareStatement(
            """
            SELECT g.user_id, g.entitlement_end, g.dedup_key
              FROM granted_entitlements g
              JOIN users u ON u.id = g.user_id
             WHERE g.revenuecat_dispatched_at IS NULL
               AND u.deleted_at IS NULL
             ORDER BY g.created_at
             LIMIT ?
            """.trimIndent(),
        ).use { ps ->
            ps.setInt(1, limit)
            ps.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) {
                        add(
                            DispatchableGrant(
                                userId = rs.getObject("user_id", UUID::class.java),
                                entitlementEnd = rs.getObject("entitlement_end", OffsetDateTime::class.java).toInstant(),
                                dedupKey = rs.getString("dedup_key"),
                            ),
                        )
                    }
                }
            }
        }
}
