package id.nearyou.app.user

import id.nearyou.app.core.domain.lint.AllowMissingBlockJoin
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.sql.DataSource

/** The caller's stored consent triple (domain shape; the route maps it to `ConsentResponse`). */
data class StoredConsent(
    val analytics: Boolean,
    val crash: Boolean,
    val adsPersonalization: Boolean,
)

/**
 * Full-object write and own-row read of `users.analytics_consent` for the
 * `analytics-consent-update` capability: `UPDATE users SET analytics_consent = ?::jsonb WHERE id = ?`
 * and the per-key `SELECT` behind `GET /api/v1/user/consent`.
 *
 * Own-content write (the `id` is always the verified JWT `sub` of the caller —
 * the route never accepts a `user_id` body/path param), scoped to a single row.
 * It changes no RLS policy and touches no `visible_*` view, so it is exempt from
 * the shadow-ban / block-exclusion read rules (which match `FROM`/`JOIN`, not
 * `UPDATE`). `analytics_consent` is on neither the username-write nor the
 * privacy-flag-write convention allowlist, so no `@allow-*-write` annotation
 * applies.
 *
 * The JSONB object is built from three `Boolean` literals (no injection surface —
 * a `Boolean` renders only as `true`/`false`) and written with an explicit
 * `?::jsonb` cast. The whole object is replaced (no partial merge), since the
 * caller always submits the complete triple. The read is a raw-`users` own-row
 * `SELECT` (`@AllowMissingBlockJoin`, same rationale as the hide-distance read).
 *
 * Runs on the injected pool-bounded JDBC dispatcher.
 */
class ConsentRepository(
    private val dataSource: DataSource,
    // Pool-bounded JDBC dispatcher (docs/11 §3.2); production passes DbDispatchers.db.
    private val dbDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /**
     * Writes the consent triple for [userId] (full-object replace). The JWT-`sub`
     * caller's row always exists — the `sub` is FK-anchored (`configureUserJwt`
     * validates `sub ∈ public.users`) and `analytics_consent` is `NOT NULL DEFAULT`
     * — so a 0-row update is unreachable post-auth; the result is therefore not
     * surfaced.
     */
    suspend fun updateConsent(
        userId: UUID,
        analytics: Boolean,
        crash: Boolean,
        adsPersonalization: Boolean,
    ) {
        withContext(dbDispatcher) {
            val json =
                """{"analytics":$analytics,"crash":$crash,"ads_personalization":$adsPersonalization}"""
            dataSource.connection.use { conn ->
                conn.prepareStatement(SQL_UPDATE).use { ps ->
                    ps.setString(1, json)
                    ps.setObject(2, userId)
                    ps.executeUpdate()
                }
            }
        }
    }

    /**
     * Reads the caller's stored consent triple (`GET /api/v1/user/consent`). Each key falls back to its
     * V2 column default when absent, so a partial object can never read a missing `crash` as a decline
     * (JDBC `getBoolean` maps SQL `NULL` to `false`). The JWT-`sub` caller's row always exists post-auth,
     * so a missing row is an internal error, never fabricated defaults.
     */
    suspend fun readConsent(userId: UUID): StoredConsent =
        withContext(dbDispatcher) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(SQL_SELECT).use { ps ->
                    ps.setObject(1, userId)
                    ps.executeQuery().use { rs ->
                        check(rs.next()) { "consent row missing for an authenticated caller" }
                        StoredConsent(
                            analytics = rs.getBoolean("analytics"),
                            crash = rs.getBoolean("crash"),
                            adsPersonalization = rs.getBoolean("ads_personalization"),
                        )
                    }
                }
            }
        }

    private companion object {
        const val SQL_UPDATE =
            "UPDATE users SET analytics_consent = ?::jsonb WHERE id = ?"

        @AllowMissingBlockJoin(
            "own-consent read: self read of raw users scoped to id = :caller — a shadow-banned caller " +
                "reads their own consent; no block predicate (you cannot block yourself), no shadow-ban " +
                "filter (own-row read). Precedent: HideDistanceRepository.SQL_SELECT.",
        )
        const val SQL_SELECT =
            """
            SELECT COALESCE((analytics_consent->>'analytics')::boolean, FALSE) AS analytics,
                   COALESCE((analytics_consent->>'crash')::boolean, TRUE) AS crash,
                   COALESCE((analytics_consent->>'ads_personalization')::boolean, FALSE) AS ads_personalization
              FROM users
             WHERE id = ?
            """
    }
}
