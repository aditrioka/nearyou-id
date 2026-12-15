package id.nearyou.app.admin.accountsecurity

import id.nearyou.app.admin.auth.AdminAuditLogger
import id.nearyou.app.admin.auth.AdminAuditLogger.AccountSecurityAction
import id.nearyou.app.admin.auth.AdminAuditLogger.LoginFailureReason
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.sql.Connection
import java.sql.SQLException
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

/** The session making a request, with its audit context. */
class SessionActor(val adminId: UUID, val sessionId: UUID, val ip: String, val userAgent: String?)

/**
 * Passkeys, WebAuthn challenges and own sessions of one admin
 * (`admin-account-security`). Every statement is scoped to the admin it is
 * called for, so another admin's row behaves exactly like a missing one.
 *
 * Each write is one transaction that first locks the admin's `admin_users` row
 * `FOR NO KEY UPDATE` (the lock `AdminAccountRepository` takes), then re-checks
 * under it that the admin is active and the requesting session unrevoked: the
 * session gate ran before the request body was read, so an owner's reset or
 * sign-out may have committed in between.
 */
class AccountSecurityRepository(
    private val dataSource: DataSource,
    private val auditLogger: AdminAuditLogger,
) {
    // ---- Read --------------------------------------------------------------

    fun passkeys(adminId: UUID): List<PasskeyRow> =
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                SELECT id, credential_id, device_label, created_at, last_used_at
                  FROM admin_webauthn_credentials
                 WHERE admin_id = ?
                 ORDER BY created_at, id
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, adminId)
                ps.executeQuery().use { rs ->
                    buildList {
                        while (rs.next()) {
                            add(
                                PasskeyRow(
                                    id = rs.getObject("id", UUID::class.java),
                                    credentialId = rs.getBytes("credential_id"),
                                    label = rs.getString("device_label").orEmpty(),
                                    createdAt = rs.getTimestamp("created_at").toInstant(),
                                    lastUsedAt = rs.getTimestamp("last_used_at")?.toInstant(),
                                ),
                            )
                        }
                    }
                }
            }
        }

    /** Live by the session gate's own definition, newest first. */
    fun liveSessions(
        adminId: UUID,
        idleTimeout: Duration,
    ): List<LiveSessionRow> =
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                SELECT id, host(ip) AS ip, user_agent, created_at
                  FROM admin_sessions
                 WHERE admin_id = ? AND $LIVE
                 ORDER BY created_at DESC, id
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, adminId)
                ps.setLong(2, idleTimeout.seconds)
                ps.executeQuery().use { rs ->
                    buildList {
                        while (rs.next()) {
                            add(
                                LiveSessionRow(
                                    id = rs.getObject("id", UUID::class.java),
                                    ip = rs.getString("ip"),
                                    userAgent = rs.getString("user_agent"),
                                    startedAt = rs.getTimestamp("created_at").toInstant(),
                                ),
                            )
                        }
                    }
                }
            }
        }

    // ---- Challenges --------------------------------------------------------

    fun issueChallenge(
        adminId: UUID,
        ceremony: Ceremony,
        challenge: ByteArray,
    ): UUID =
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO admin_webauthn_challenges (admin_id, challenge, ceremony, expires_at)
                VALUES (?, ?, ?, NOW() + INTERVAL '5 minutes')
                RETURNING id
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, adminId)
                ps.setBytes(2, challenge)
                ps.setString(3, ceremony.code)
                ps.executeQuery().use { rs ->
                    check(rs.next()) { "INSERT … RETURNING yielded no row" }
                    rs.getObject(1, UUID::class.java)
                }
            }
        }

    /**
     * Consume a challenge, before anything is verified, so it allows exactly one
     * attempt. A registration passes [adminId]; a sign-in has no session yet and
     * learns the admin from the claimed row.
     */
    fun claimChallenge(
        id: UUID,
        ceremony: Ceremony,
        adminId: UUID? = null,
    ): ClaimedChallenge? =
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                UPDATE admin_webauthn_challenges
                   SET consumed_at = NOW()
                 WHERE id = ?
                   AND ceremony = ?
                   AND admin_id = COALESCE(?::uuid, admin_id)
                   AND consumed_at IS NULL
                   AND expires_at > NOW()
                RETURNING admin_id, challenge
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setString(2, ceremony.code)
                ps.setString(3, adminId?.toString())
                ps.executeQuery().use { rs ->
                    if (rs.next()) ClaimedChallenge(rs.getObject("admin_id", UUID::class.java), rs.getBytes("challenge")) else null
                }
            }
        }

    // ---- Sign-in -----------------------------------------------------------

    /**
     * Open a session after password + TOTP, unless the account changed while the
     * credentials were being checked: deactivated, given another password, or
     * given its first passkey, after which a TOTP code signs nobody in.
     * [insertSession] runs in the transaction that holds the admin row, so an
     * owner's write on the account either sees the session or prevents it.
     */
    fun signInWithTotp(
        adminId: UUID,
        verifiedPasswordHash: String,
        insertSession: (Connection) -> UUID,
    ): SignInOutcome =
        inTransaction { conn ->
            val passwordHash =
                lockActiveAdmin(conn, adminId) ?: return@inTransaction SignInOutcome.Refused(LoginFailureReason.INACTIVE_ADMIN)
            if (passwordHash != verifiedPasswordHash) return@inTransaction SignInOutcome.Refused(LoginFailureReason.PASSWORD_MISMATCH)
            val hasPasskey =
                conn.prepareStatement("SELECT 1 FROM admin_webauthn_credentials WHERE admin_id = ?").use { ps ->
                    ps.setObject(1, adminId)
                    ps.executeQuery().use { it.next() }
                }
            if (hasPasskey) return@inTransaction SignInOutcome.Refused(LoginFailureReason.TOTP_MISMATCH)
            SignInOutcome.SignedIn(insertSession(conn))
        }

    /**
     * Open a session with the passkey [credentialId] of [adminId] when [verify]
     * accepts it, storing the counter it returns. The admin row is locked first,
     * so two assertions cannot both pass against one stored counter.
     */
    fun signInWithPasskey(
        adminId: UUID,
        credentialId: ByteArray,
        verify: (StoredPasskey) -> Long?,
        insertSession: (Connection) -> UUID,
    ): SignInOutcome =
        inTransaction { conn ->
            lockActiveAdmin(conn, adminId) ?: return@inTransaction SignInOutcome.Refused(LoginFailureReason.INACTIVE_ADMIN)
            val stored =
                conn.prepareStatement(
                    "SELECT public_key, sign_count FROM admin_webauthn_credentials WHERE admin_id = ? AND credential_id = ?",
                ).use { ps ->
                    ps.setObject(1, adminId)
                    ps.setBytes(2, credentialId)
                    ps.executeQuery().use { rs ->
                        if (rs.next()) StoredPasskey(credentialId, rs.getBytes("public_key"), rs.getLong("sign_count")) else null
                    }
                }
            val signCount = stored?.let(verify) ?: return@inTransaction SignInOutcome.Refused(LoginFailureReason.PASSKEY_FAILED)
            conn.prepareStatement(
                "UPDATE admin_webauthn_credentials SET sign_count = ?, last_used_at = NOW() WHERE admin_id = ? AND credential_id = ?",
            ).use { ps ->
                ps.setLong(1, signCount)
                ps.setObject(2, adminId)
                ps.setBytes(3, credentialId)
                ps.executeUpdate()
            }
            SignInOutcome.SignedIn(insertSession(conn))
        }

    // ---- Writes ------------------------------------------------------------

    /**
     * Store a verified passkey and end the admin's other sessions, which were
     * opened without it. False when the session ended meanwhile or the
     * credential id is already registered.
     */
    fun addPasskey(
        actor: SessionActor,
        label: String,
        passkey: NewPasskey,
    ): Boolean =
        try {
            inTransaction { conn ->
                if (!lockActor(conn, actor)) return@inTransaction false
                val id =
                    conn.prepareStatement(
                        """
                        INSERT INTO admin_webauthn_credentials (admin_id, credential_id, public_key, sign_count, device_label)
                        VALUES (?, ?, ?, ?, ?)
                        RETURNING id
                        """.trimIndent(),
                    ).use { ps ->
                        ps.setObject(1, actor.adminId)
                        ps.setBytes(2, passkey.credentialId)
                        ps.setBytes(3, passkey.publicKey)
                        ps.setLong(4, passkey.signCount)
                        ps.setString(5, label)
                        ps.executeQuery().use { rs ->
                            check(rs.next()) { "INSERT … RETURNING yielded no row" }
                            rs.getObject(1, UUID::class.java)
                        }
                    }
                syncEnrolledFlag(conn, actor.adminId)
                val after =
                    buildJsonObject {
                        put("label", label)
                        put("sessions_revoked", revokeOtherSessions(conn, actor))
                    }
                audit(conn, AccountSecurityAction.PASSKEY_REGISTERED, actor, id, before = null, after = after)
                true
            }
        } catch (e: SQLException) {
            if (e.sqlState != UNIQUE_VIOLATION) throw e
            false
        }

    /** Remove an own passkey and end the other sessions, one of which it may have opened. */
    fun removePasskey(
        actor: SessionActor,
        id: UUID,
        passkeyRequired: Boolean,
    ): RemoveOutcome =
        inTransaction { conn ->
            if (!lockActor(conn, actor)) return@inTransaction RemoveOutcome.NOT_FOUND
            val labels =
                conn.prepareStatement("SELECT id, device_label FROM admin_webauthn_credentials WHERE admin_id = ?").use { ps ->
                    ps.setObject(1, actor.adminId)
                    ps.executeQuery().use { rs ->
                        buildMap { while (rs.next()) put(rs.getObject("id", UUID::class.java), rs.getString("device_label").orEmpty()) }
                    }
                }
            val label = labels[id] ?: return@inTransaction RemoveOutcome.NOT_FOUND
            if (passkeyRequired && labels.size == 1) return@inTransaction RemoveOutcome.LAST_REQUIRED
            conn.prepareStatement("DELETE FROM admin_webauthn_credentials WHERE id = ?").use { ps ->
                ps.setObject(1, id)
                ps.executeUpdate()
            }
            syncEnrolledFlag(conn, actor.adminId)
            val before = buildJsonObject { put("label", label) }
            val after = buildJsonObject { put("sessions_revoked", revokeOtherSessions(conn, actor)) }
            audit(conn, AccountSecurityAction.PASSKEY_REMOVED, actor, id, before, after)
            RemoveOutcome.REMOVED
        }

    /** End another live session of the same admin. False when there is no such live session. */
    fun revokeSession(
        actor: SessionActor,
        id: UUID,
        idleTimeout: Duration,
    ): Boolean =
        inTransaction { conn ->
            if (!lockActor(conn, actor)) return@inTransaction false
            val revoked =
                conn.prepareStatement(
                    "UPDATE admin_sessions SET revoked_at = NOW() WHERE id = ? AND admin_id = ? AND $LIVE",
                ).use { ps ->
                    ps.setObject(1, id)
                    ps.setObject(2, actor.adminId)
                    ps.setLong(3, idleTimeout.seconds)
                    ps.executeUpdate()
                }
            if (revoked == 0) return@inTransaction false
            audit(conn, AccountSecurityAction.SESSION_REVOKED, actor, id, before = null, after = null)
            true
        }

    // ---- Internals ---------------------------------------------------------

    /**
     * Lock the admin row, then look at the session with a fresh snapshot: in one
     * statement a wait on the lock would leave the session check on old data.
     */
    private fun lockActor(
        conn: Connection,
        actor: SessionActor,
    ): Boolean =
        lockActiveAdmin(conn, actor.adminId) != null &&
            conn.prepareStatement("SELECT 1 FROM admin_sessions WHERE id = ? AND admin_id = ? AND revoked_at IS NULL").use { ps ->
                ps.setObject(1, actor.sessionId)
                ps.setObject(2, actor.adminId)
                ps.executeQuery().use { it.next() }
            }

    /** The password hash of the locked row, or null when there is no such active admin. */
    private fun lockActiveAdmin(
        conn: Connection,
        adminId: UUID,
    ): String? =
        conn.prepareStatement("SELECT password_hash FROM admin_users WHERE id = ? AND is_active FOR NO KEY UPDATE").use { ps ->
            ps.setObject(1, adminId)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
        }

    /** `webauthn_enrolled` = "has at least one passkey"; correct because the admin row is locked. */
    private fun syncEnrolledFlag(
        conn: Connection,
        adminId: UUID,
    ) {
        conn.prepareStatement(
            """
            UPDATE admin_users u
               SET webauthn_enrolled = EXISTS (SELECT 1 FROM admin_webauthn_credentials c WHERE c.admin_id = u.id)
             WHERE id = ?
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, adminId)
            ps.executeUpdate()
        }
    }

    private fun revokeOtherSessions(
        conn: Connection,
        actor: SessionActor,
    ): Int =
        conn.prepareStatement(
            "UPDATE admin_sessions SET revoked_at = NOW() WHERE admin_id = ? AND id <> ? AND revoked_at IS NULL",
        ).use { ps ->
            ps.setObject(1, actor.adminId)
            ps.setObject(2, actor.sessionId)
            ps.executeUpdate()
        }

    private fun audit(
        conn: Connection,
        action: AccountSecurityAction,
        actor: SessionActor,
        targetId: UUID,
        before: JsonObject?,
        after: JsonObject?,
    ) = auditLogger.logAccountSecurityAction(conn, action, actor.adminId, targetId, before, after, actor.ip, actor.userAgent)

    /** Commits whatever [block] returns: a refusal returns before its first write. */
    private fun <T> inTransaction(block: (Connection) -> T): T =
        dataSource.connection.use { conn ->
            conn.autoCommit = false
            try {
                block(conn).also { conn.commit() }
            } catch (e: Throwable) {
                runCatching { conn.rollback() }
                throw e
            } finally {
                runCatching { conn.autoCommit = true }
            }
        }

    private companion object {
        const val UNIQUE_VIOLATION = "23505"
        const val LIVE = "revoked_at IS NULL AND expires_at > NOW() AND last_active_at > NOW() - make_interval(secs => ?)"
    }
}

/** `admin_webauthn_challenges.ceremony` values (V16 CHECK). */
enum class Ceremony(val code: String) {
    REGISTRATION("registration"),
    AUTHENTICATION("authentication"),
}

class ClaimedChallenge(val adminId: UUID, val challenge: ByteArray)

class PasskeyRow(
    val id: UUID,
    val credentialId: ByteArray,
    val label: String,
    val createdAt: Instant,
    val lastUsedAt: Instant?,
)

class LiveSessionRow(val id: UUID, val ip: String, val userAgent: String?, val startedAt: Instant)

sealed interface SignInOutcome {
    class SignedIn(val sessionId: UUID) : SignInOutcome

    class Refused(val reason: LoginFailureReason) : SignInOutcome
}

enum class RemoveOutcome { REMOVED, NOT_FOUND, LAST_REQUIRED }
