package id.nearyou.app.admin.adminaccounts

import id.nearyou.app.admin.SuspensionUnbanWorker
import id.nearyou.app.admin.auth.AdminAuditLogger
import id.nearyou.app.admin.auth.AdminAuditLogger.AdminAccountAction
import id.nearyou.app.admin.auth.AdminRoleGate
import id.nearyou.app.admin.auth.sessionUnrevoked
import id.nearyou.app.admin.ratelimit.AdminAccountActionRateLimiter
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.sql.Connection
import java.sql.SQLException
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

/**
 * Repository for `admin-account-management`: the owner-only list + writes over
 * `admin_users` / `admin_sessions`, and the enrollment-link reads/completion.
 *
 * Writes follow the admin-module precedent (design D11, as in
 * `ReservedUsernamesRepository`): one transaction per action that locks, checks
 * the no-op outcomes, checks the [AdminAccountActionRateLimiter] cap on the same
 * connection, mutates, and writes exactly one `admin_actions_log` row before
 * committing — or rolls back leaving nothing. Nothing here ever DELETEs an
 * `admin_users` row.
 *
 * Every write locks, in one `ORDER BY id … FOR NO KEY UPDATE` statement, the
 * target, the acting owner and every sign-in-capable owner (active, role `owner`,
 * TOTP enrolled — design D7). Rows are locked in sorted id order, so every
 * transaction takes its locks in the same global order and concurrent writes
 * serialize instead of deadlocking. The waiting one re-reads the committed rows:
 * when two last owners step down together the second sees one owner and gets the
 * in-band last-owner refusal; when two owners demote each other the second fails
 * the actor re-check (403). `NO KEY UPDATE` still conflicts with itself but not
 * with the `KEY SHARE` lock a foreign-key insert takes, so a concurrent audit row
 * for a locked owner does not wait on it; a sign-in does wait, because it takes the
 * same lock (`AccountSecurityRepository`). A pending (unenrolled)
 * owner cannot sign in, so it never counts toward the last-owner guard. The acting
 * owner and their session are re-checked under the lock, so a request already past
 * the route's role gate cannot act after its owner was demoted, deactivated, reset or
 * signed out.
 *
 * `password_hash`, `totp_secret_encrypted` and `enrollment_token_hash` are never
 * selected by a read here (the enrollment lookup filters on the hash, it does not
 * return it).
 */
class AdminAccountRepository(
    private val dataSource: DataSource,
    private val auditLogger: AdminAuditLogger,
    private val rateLimiter: AdminAccountActionRateLimiter,
) {
    // ---- Read --------------------------------------------------------------

    /** Every account except the `system` sentinel, oldest first. */
    fun list(sessionIdleTimeout: Duration): List<AdminAccountRow> =
        dataSource.connection.use { conn ->
            conn.prepareStatement(LIST_SQL).use { ps ->
                ps.setLong(1, sessionIdleTimeout.seconds)
                ps.setObject(2, SuspensionUnbanWorker.SYSTEM_ACTOR_ID)
                ps.executeQuery().use { rs ->
                    buildList {
                        while (rs.next()) {
                            add(
                                AdminAccountRow(
                                    id = rs.getObject("id", UUID::class.java),
                                    email = rs.getString("email"),
                                    displayName = rs.getString("display_name"),
                                    role = rs.getString("role"),
                                    isActive = rs.getBoolean("is_active"),
                                    enrolled = rs.getBoolean("enrolled"),
                                    linkLive = rs.getBoolean("link_live"),
                                    createdAt = rs.getTimestamp("created_at").toInstant(),
                                    lastSignInAt = rs.getTimestamp("last_sign_in_at")?.toInstant(),
                                    liveSessions = rs.getInt("live_sessions"),
                                    passkeys = rs.getInt("passkeys"),
                                ),
                            )
                        }
                    }
                }
            }
        }

    /** The pending account a valid enrollment token belongs to, or null. */
    fun findPendingEnrollment(tokenHash: String): PendingEnrollment? =
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                SELECT id, email FROM admin_users
                 WHERE enrollment_token_hash = ?
                   AND enrollment_expires_at > NOW()
                   AND is_active
                   AND totp_secret_encrypted IS NULL
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, tokenHash)
                ps.executeQuery().use { rs ->
                    if (rs.next()) PendingEnrollment(rs.getObject("id", UUID::class.java), rs.getString("email")) else null
                }
            }
        }

    // ---- Writes ------------------------------------------------------------

    /**
     * Insert a pending account (`totp_secret_encrypted` NULL, placeholder
     * [placeholderPasswordHash]) carrying the enrollment [tokenHash], expiring in
     * [EnrollmentTokens.TTL_HOURS] hours. A `lower(email)` collision is
     * [CreateOutcome.DuplicateEmail].
     */
    fun create(
        email: String,
        displayName: String,
        role: String,
        placeholderPasswordHash: String,
        tokenHash: String,
        actor: Actor,
    ): CreateOutcome =
        inTransaction { conn ->
            val locked = lockAccounts(conn, actor.id, actor.id)
            if (!locked.actorMayWrite(conn, actor)) return@inTransaction CreateOutcome.ActorNotOwner
            if (emailTaken(conn, email)) return@inTransaction CreateOutcome.DuplicateEmail
            if (rateLimiter.isAtOrOverCap(conn, actor.id)) return@inTransaction CreateOutcome.RateLimited
            val (id, expiresAt) =
                try {
                    insertAccount(conn, email, displayName, role, placeholderPasswordHash, tokenHash)
                } catch (e: SQLException) {
                    // A same-email create committed between our check and INSERT.
                    if (e.sqlState == UNIQUE_VIOLATION) return@inTransaction CreateOutcome.DuplicateEmail
                    throw e
                }
            val after =
                buildJsonObject {
                    put("email", JsonPrimitive(email))
                    put("display_name", JsonPrimitive(displayName))
                    put("role", JsonPrimitive(role))
                    put("is_active", JsonPrimitive(true))
                    put("enrollment_expires_at", JsonPrimitive(expiresAt.toString()))
                }
            auditLogger.logAdminAccountAction(conn, AdminAccountAction.CREATED, actor.id, id, null, after, actor.ip, actor.userAgent)
            Commit(CreateOutcome.Created(id, expiresAt))
        }

    /** Replace the enrollment link of an active, not-yet-enrolled account. */
    fun reissueEnrollment(
        targetId: UUID,
        tokenHash: String,
        actor: Actor,
    ): MutationOutcome =
        mutate(targetId, actor) { conn, target, _ ->
            if (!target.isActive || target.enrolled) return@mutate MutationOutcome.NoOp
            if (rateLimiter.isAtOrOverCap(conn, actor.id)) return@mutate MutationOutcome.RateLimited
            val expiresAt = storeEnrollmentLink(conn, targetId, tokenHash)
            auditLogger.logAdminAccountAction(
                conn,
                AdminAccountAction.ENROLLMENT_REISSUED,
                actor.id,
                targetId,
                null,
                buildJsonObject { put("enrollment_expires_at", JsonPrimitive(expiresAt.toString())) },
                actor.ip,
                actor.userAgent,
            )
            MutationOutcome.Applied(sessionsRevoked = 0, link = IssuedLink(target.email, expiresAt))
        }

    /**
     * Reset how an active, enrolled admin signs in: passkeys, TOTP secret and
     * password go together, every session ends, and a new enrollment link is the
     * only way back in. A request of theirs already past the session gate, or a
     * sign-in in flight, re-checks the account under the same row lock and fails.
     */
    fun resetSignIn(
        targetId: UUID,
        placeholderPasswordHash: String,
        tokenHash: String,
        actor: Actor,
    ): MutationOutcome =
        mutate(targetId, actor) { conn, target, signInOwners ->
            if (!target.isActive || !target.enrolled) return@mutate MutationOutcome.NoOp
            if (target.isSignInOwner && signInOwners <= 1) return@mutate MutationOutcome.LastOwner
            if (rateLimiter.isAtOrOverCap(conn, actor.id)) return@mutate MutationOutcome.RateLimited
            val passkeys =
                conn.prepareStatement("DELETE FROM admin_webauthn_credentials WHERE admin_id = ?").use { ps ->
                    ps.setObject(1, targetId)
                    ps.executeUpdate()
                }
            conn.prepareStatement(
                """
                UPDATE admin_users
                   SET password_hash = ?, totp_secret_encrypted = NULL, webauthn_enrolled = FALSE
                 WHERE id = ?
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, placeholderPasswordHash)
                ps.setObject(2, targetId)
                ps.executeUpdate()
            }
            val expiresAt = storeEnrollmentLink(conn, targetId, tokenHash)
            val revoked = revokeSessions(conn, targetId)
            auditLogger.logAdminAccountAction(
                conn,
                AdminAccountAction.SIGN_IN_RESET,
                actor.id,
                targetId,
                null,
                buildJsonObject {
                    put("passkeys_removed", JsonPrimitive(passkeys))
                    put("sessions_revoked", JsonPrimitive(revoked))
                    put("enrollment_expires_at", JsonPrimitive(expiresAt.toString()))
                },
                actor.ip,
                actor.userAgent,
            )
            MutationOutcome.Applied(revoked, IssuedLink(target.email, expiresAt))
        }

    /** Deactivate: `is_active = FALSE`, void the enrollment link, revoke every session. */
    fun deactivate(
        targetId: UUID,
        actor: Actor,
    ): MutationOutcome =
        mutate(targetId, actor) { conn, target, signInOwners ->
            if (!target.isActive) return@mutate MutationOutcome.NoOp
            if (target.isSignInOwner && signInOwners <= 1) return@mutate MutationOutcome.LastOwner
            if (rateLimiter.isAtOrOverCap(conn, actor.id)) return@mutate MutationOutcome.RateLimited
            conn.prepareStatement(
                """
                UPDATE admin_users
                   SET is_active = FALSE, enrollment_token_hash = NULL, enrollment_expires_at = NULL
                 WHERE id = ?
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, targetId)
                ps.executeUpdate()
            }
            val revoked = revokeSessions(conn, targetId)
            auditLogger.logAdminAccountAction(
                conn,
                AdminAccountAction.DEACTIVATED,
                actor.id,
                targetId,
                buildJsonObject { put("is_active", JsonPrimitive(true)) },
                buildJsonObject {
                    put("is_active", JsonPrimitive(false))
                    put("sessions_revoked", JsonPrimitive(revoked))
                },
                actor.ip,
                actor.userAgent,
            )
            MutationOutcome.Applied(revoked)
        }

    /** Reactivate: `is_active = TRUE`. Revoked sessions stay revoked. */
    fun reactivate(
        targetId: UUID,
        actor: Actor,
    ): MutationOutcome =
        mutate(targetId, actor) { conn, target, _ ->
            if (target.isActive) return@mutate MutationOutcome.NoOp
            if (rateLimiter.isAtOrOverCap(conn, actor.id)) return@mutate MutationOutcome.RateLimited
            conn.prepareStatement("UPDATE admin_users SET is_active = TRUE WHERE id = ?").use { ps ->
                ps.setObject(1, targetId)
                ps.executeUpdate()
            }
            auditLogger.logAdminAccountAction(
                conn,
                AdminAccountAction.REACTIVATED,
                actor.id,
                targetId,
                buildJsonObject { put("is_active", JsonPrimitive(false)) },
                buildJsonObject { put("is_active", JsonPrimitive(true)) },
                actor.ip,
                actor.userAgent,
            )
            MutationOutcome.Applied(sessionsRevoked = 0)
        }

    /** Change the role and revoke every session of the account (docs/05 § Admin Session Cookie). */
    fun changeRole(
        targetId: UUID,
        newRole: String,
        actor: Actor,
    ): MutationOutcome =
        mutate(targetId, actor) { conn, target, signInOwners ->
            if (target.role == newRole) return@mutate MutationOutcome.NoOp
            if (target.isSignInOwner && signInOwners <= 1) return@mutate MutationOutcome.LastOwner
            if (rateLimiter.isAtOrOverCap(conn, actor.id)) return@mutate MutationOutcome.RateLimited
            conn.prepareStatement("UPDATE admin_users SET role = ? WHERE id = ?").use { ps ->
                ps.setString(1, newRole)
                ps.setObject(2, targetId)
                ps.executeUpdate()
            }
            val revoked = revokeSessions(conn, targetId)
            auditLogger.logAdminAccountAction(
                conn,
                AdminAccountAction.ROLE_CHANGED,
                actor.id,
                targetId,
                buildJsonObject { put("role", JsonPrimitive(target.role)) },
                buildJsonObject {
                    put("role", JsonPrimitive(newRole))
                    put("sessions_revoked", JsonPrimitive(revoked))
                },
                actor.ip,
                actor.userAgent,
            )
            MutationOutcome.Applied(revoked)
        }

    /** Revoke every session of another admin; nothing else about the account changes. */
    fun signOutEverywhere(
        targetId: UUID,
        actor: Actor,
    ): MutationOutcome =
        mutate(targetId, actor) { conn, _, _ ->
            if (rateLimiter.isAtOrOverCap(conn, actor.id)) return@mutate MutationOutcome.RateLimited
            val revoked = revokeSessions(conn, targetId)
            if (revoked == 0) return@mutate MutationOutcome.NoOp
            auditLogger.logAdminAccountAction(
                conn,
                AdminAccountAction.SESSIONS_REVOKED,
                actor.id,
                targetId,
                null,
                buildJsonObject { put("sessions_revoked", JsonPrimitive(revoked)) },
                actor.ip,
                actor.userAgent,
            )
            MutationOutcome.Applied(revoked)
        }

    /**
     * Enrollment completion (design D4): one conditional UPDATE guarded by the
     * token hash, the expiry, `is_active` and a NULL TOTP secret, plus the
     * `admin_account_enrolled` row whose actor and target are the account. False
     * when zero rows match (consumed, expired, re-issued or deactivated).
     */
    fun completeEnrollment(
        accountId: UUID,
        tokenHash: String,
        passwordHash: String,
        totpSecretEncrypted: ByteArray,
        email: String,
        ip: String,
        userAgent: String?,
    ): Boolean =
        inTransaction { conn ->
            val updated =
                conn.prepareStatement(
                    """
                    UPDATE admin_users
                       SET password_hash = ?, totp_secret_encrypted = ?,
                           enrollment_token_hash = NULL, enrollment_expires_at = NULL
                     WHERE id = ?
                       AND enrollment_token_hash = ?
                       AND enrollment_expires_at > NOW()
                       AND is_active
                       AND totp_secret_encrypted IS NULL
                    """.trimIndent(),
                ).use { ps ->
                    ps.setString(1, passwordHash)
                    ps.setBytes(2, totpSecretEncrypted)
                    ps.setObject(3, accountId)
                    ps.setString(4, tokenHash)
                    ps.executeUpdate()
                }
            if (updated == 0) return@inTransaction false
            auditLogger.logAdminAccountAction(
                conn,
                AdminAccountAction.ENROLLED,
                accountId,
                accountId,
                null,
                buildJsonObject { put("email", JsonPrimitive(email)) },
                ip,
                userAgent,
            )
            Commit(true)
        }

    // ---- Internals ---------------------------------------------------------

    /** Lock + actor check + not-found for the writes on an existing account. */
    private fun mutate(
        targetId: UUID,
        actor: Actor,
        block: (Connection, LockedAccount, Int) -> MutationOutcome,
    ): MutationOutcome =
        inTransaction { conn ->
            if (targetId == SuspensionUnbanWorker.SYSTEM_ACTOR_ID) return@inTransaction MutationOutcome.NotFound
            val locked = lockAccounts(conn, targetId, actor.id)
            if (!locked.actorMayWrite(conn, actor)) return@inTransaction MutationOutcome.ActorNotOwner
            val target = locked.firstOrNull { it.id == targetId } ?: return@inTransaction MutationOutcome.NotFound
            val outcome = block(conn, target, locked.count { it.isSignInOwner })
            if (outcome is MutationOutcome.Applied) Commit(outcome) else outcome
        }

    /**
     * Marks a transaction result to commit; any other return value rolls back. A
     * success outcome returned WITHOUT this wrapper is silently rolled back while
     * the caller still sees success, so every write path ends in `Commit(...)`.
     */
    private class Commit<T>(val value: T)

    /**
     * Run [block] in one transaction. A [Commit] return commits and unwraps; any
     * other value (a refusal / no-op outcome) rolls back so nothing is written.
     */
    @Suppress("UNCHECKED_CAST")
    private fun <T> inTransaction(block: (Connection) -> Any?): T =
        dataSource.connection.use { conn ->
            conn.autoCommit = false
            try {
                val result = block(conn)
                if (result is Commit<*>) {
                    conn.commit()
                    result.value as T
                } else {
                    conn.rollback()
                    result as T
                }
            } catch (e: Throwable) {
                runCatching { conn.rollback() }
                throw e
            } finally {
                runCatching { conn.autoCommit = true }
            }
        }

    private fun lockAccounts(
        conn: Connection,
        targetId: UUID,
        actorId: UUID,
    ): List<LockedAccount> =
        conn.prepareStatement(
            """
            SELECT id, email, role, is_active, totp_secret_encrypted IS NOT NULL AS enrolled
              FROM admin_users
             WHERE id = ? OR id = ? OR (role = 'owner' AND is_active AND totp_secret_encrypted IS NOT NULL)
             ORDER BY id
               FOR NO KEY UPDATE
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, targetId)
            ps.setObject(2, actorId)
            ps.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) {
                        add(
                            LockedAccount(
                                id = rs.getObject("id", UUID::class.java),
                                email = rs.getString("email"),
                                role = rs.getString("role"),
                                isActive = rs.getBoolean("is_active"),
                                enrolled = rs.getBoolean("enrolled"),
                            ),
                        )
                    }
                }
            }
        }

    private fun List<LockedAccount>.actorMayWrite(
        conn: Connection,
        actor: Actor,
    ): Boolean = any { it.id == actor.id && it.isSignInOwner } && sessionUnrevoked(conn, actor.sessionId, actor.id)

    private fun emailTaken(
        conn: Connection,
        email: String,
    ): Boolean =
        conn.prepareStatement("SELECT 1 FROM admin_users WHERE lower(email) = ?").use { ps ->
            ps.setString(1, email)
            ps.executeQuery().use { it.next() }
        }

    private fun insertAccount(
        conn: Connection,
        email: String,
        displayName: String,
        role: String,
        placeholderPasswordHash: String,
        tokenHash: String,
    ): Pair<UUID, Instant> =
        conn.prepareStatement(
            """
            INSERT INTO admin_users (
                email, display_name, password_hash, role, is_active,
                enrollment_token_hash, enrollment_expires_at
            ) VALUES (?, ?, ?, ?, TRUE, ?, NOW() + make_interval(hours => ?))
            RETURNING id, enrollment_expires_at
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, email)
            ps.setString(2, displayName)
            ps.setString(3, placeholderPasswordHash)
            ps.setString(4, role)
            ps.setString(5, tokenHash)
            ps.setInt(6, EnrollmentTokens.TTL_HOURS)
            ps.executeQuery().use { rs ->
                check(rs.next()) { "INSERT … RETURNING yielded no row" }
                rs.getObject("id", UUID::class.java) to rs.getTimestamp("enrollment_expires_at").toInstant()
            }
        }

    /** Store [tokenHash] as the account's only enrollment link; returns when it expires. */
    private fun storeEnrollmentLink(
        conn: Connection,
        adminId: UUID,
        tokenHash: String,
    ): Instant =
        conn.prepareStatement(
            """
            UPDATE admin_users
               SET enrollment_token_hash = ?,
                   enrollment_expires_at = NOW() + make_interval(hours => ?)
             WHERE id = ?
            RETURNING enrollment_expires_at
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, tokenHash)
            ps.setInt(2, EnrollmentTokens.TTL_HOURS)
            ps.setObject(3, adminId)
            ps.executeQuery().use { rs ->
                check(rs.next()) { "locked row vanished" }
                rs.getTimestamp(1).toInstant()
            }
        }

    private fun revokeSessions(
        conn: Connection,
        adminId: UUID,
    ): Int =
        conn.prepareStatement("UPDATE admin_sessions SET revoked_at = NOW() WHERE admin_id = ? AND revoked_at IS NULL").use { ps ->
            ps.setObject(1, adminId)
            ps.executeUpdate()
        }

    private class LockedAccount(
        val id: UUID,
        val email: String,
        val role: String,
        val isActive: Boolean,
        val enrolled: Boolean,
    ) {
        /** An owner who can sign in — the only kind the last-owner guard counts. */
        val isSignInOwner: Boolean get() = isActive && enrolled && role == AdminRoleGate.OWNER_ROLE
    }

    private companion object {
        const val UNIQUE_VIOLATION = "23505"

        // Live = the session gate's own definition (AdminAuthProvider): not revoked,
        // not expired, active within the idle timeout.
        val LIST_SQL =
            """
            SELECT u.id, u.email, u.display_name, u.role, u.is_active, u.created_at,
                   -- admin_users.last_login_at is never written; the newest session is the sign-in record.
                   (SELECT MAX(s.created_at) FROM admin_sessions s WHERE s.admin_id = u.id) AS last_sign_in_at,
                   u.totp_secret_encrypted IS NOT NULL AS enrolled,
                   COALESCE(u.enrollment_expires_at > NOW(), FALSE) AS link_live,
                   (SELECT COUNT(*) FROM admin_sessions s
                     WHERE s.admin_id = u.id
                       AND s.revoked_at IS NULL
                       AND s.expires_at > NOW()
                       AND s.last_active_at > NOW() - make_interval(secs => ?)) AS live_sessions,
                   (SELECT COUNT(*) FROM admin_webauthn_credentials c WHERE c.admin_id = u.id) AS passkeys
              FROM admin_users u
             WHERE u.id <> ?
             ORDER BY u.created_at, u.id
            """.trimIndent()
    }
}

/** The admin behind a write and the session it came through, with the request's audit context. */
class Actor(val id: UUID, val sessionId: UUID, val ip: String, val userAgent: String?)

data class AdminAccountRow(
    val id: UUID,
    val email: String,
    val displayName: String,
    val role: String,
    val isActive: Boolean,
    val enrolled: Boolean,
    val linkLive: Boolean,
    val createdAt: Instant,
    val lastSignInAt: Instant?,
    val liveSessions: Int,
    val passkeys: Int,
)

class PendingEnrollment(val id: UUID, val email: String)

sealed interface CreateOutcome {
    data class Created(val id: UUID, val expiresAt: Instant) : CreateOutcome

    data object DuplicateEmail : CreateOutcome

    data object RateLimited : CreateOutcome

    data object ActorNotOwner : CreateOutcome
}

/** A fresh enrollment link of the account with [email]. */
data class IssuedLink(val email: String, val expiresAt: Instant)

sealed interface MutationOutcome {
    /** [link] is set by the writes that issue one (re-issue, sign-in reset). */
    data class Applied(val sessionsRevoked: Int, val link: IssuedLink? = null) : MutationOutcome

    data object NotFound : MutationOutcome

    data object NoOp : MutationOutcome

    data object LastOwner : MutationOutcome

    data object RateLimited : MutationOutcome

    data object ActorNotOwner : MutationOutcome
}
