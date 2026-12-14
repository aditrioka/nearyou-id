package id.nearyou.app.infra.repo

import java.sql.Connection
import java.time.Instant
import java.util.UUID

data class RefreshTokenRow(
    val id: UUID,
    val familyId: UUID,
    val userId: UUID,
    val deviceFingerprintHash: String?,
    val tokenHash: String,
    val createdAt: Instant,
    val usedAt: Instant?,
    val lastUsedAt: Instant?,
    val revokedAt: Instant?,
    val expiresAt: Instant,
)

interface RefreshTokenRepository {
    fun insert(row: RefreshTokenRow)

    fun findByHash(tokenHash: String): RefreshTokenRow?

    fun markUsed(
        id: UUID,
        usedAt: Instant,
    )

    /**
     * Single-row revoke (sign-out). `RefreshTokenService.revokeSingle` never calls it for
     * a row used more than the overlap window ago: the admin dashboard's token-reuse count
     * (`AdminIndexStatsRepository`, admin-operational-dashboard design D3) reads "a used
     * row revoked after the overlap window" as a reuse event.
     */
    fun revoke(
        id: UUID,
        revokedAt: Instant,
    )

    /**
     * Family-wide revoke. Its only caller is reuse detection (`RefreshTokenService.rotate`),
     * which the admin dashboard's token-reuse count relies on (design D3). A new caller
     * that revokes used rows for another reason must give the count its own signal
     * (e.g. a `revoked_reason` column) in the same change.
     */
    fun revokeFamily(
        familyId: UUID,
        revokedAt: Instant,
    )

    fun deleteAllForUser(userId: UUID): Int

    /** In-transaction variant (logout-all runs this atomically with the token_version bump + FCM deletes). */
    fun deleteAllForUser(
        conn: Connection,
        userId: UUID,
    ): Int
}
