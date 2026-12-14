package id.nearyou.app.admin.adminaccounts

import id.nearyou.app.admin.auth.AdminAuthTestSupport
import id.nearyou.app.admin.auth.HashUtil
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

/** Shared fixtures for the `admin-account-management` suites. */
object AdminAccountTestSupport {
    class Pending(val admin: AdminAuthTestSupport.SeededAdmin, val token: String)

    class AuditRow(
        val adminId: UUID,
        val actionType: String,
        val targetType: String?,
        val targetId: String?,
        val reason: String?,
        val beforeState: String?,
        val afterState: String?,
        val ip: String?,
        val userAgent: String?,
    ) {
        /** Every column as one string, for "no secret anywhere in the row" checks. */
        val allColumns: String
            get() =
                listOf(adminId, actionType, targetType, targetId, reason, beforeState, afterState, ip, userAgent)
                    .joinToString("|")
    }

    /** An active account that has not enrolled, holding an enrollment token that expires in [expiresIn]. */
    fun seedPending(
        ds: DataSource,
        role: String = "moderator",
        expiresIn: Duration = Duration.ofHours(24),
    ): Pending {
        val admin = AdminAuthTestSupport.seedAdmin(ds, totpSecret = null, role = role)
        val token = EnrollmentTokens.mint()
        ds.connection.use { conn ->
            conn.prepareStatement("UPDATE admin_users SET enrollment_token_hash = ?, enrollment_expires_at = ? WHERE id = ?").use { ps ->
                ps.setString(1, token.hash)
                ps.setTimestamp(2, Timestamp.from(Instant.now().plus(expiresIn)))
                ps.setObject(3, admin.id)
                ps.executeUpdate()
            }
        }
        return Pending(admin, token.token)
    }

    /**
     * Run [block] while [keep] are the only sign-in-capable owners (active, role
     * owner, TOTP enrolled): every other such owner — other suites' leftovers in the
     * shared test DB — is deactivated first and reactivated after. Kotest runs specs
     * sequentially in one JVM, so no other test observes the window. Needed by the
     * last-owner scenarios, whose guard counts owners database-wide.
     */
    suspend fun <T> withOnlyOwners(
        ds: DataSource,
        keep: Set<UUID>,
        block: suspend () -> T,
    ): T {
        val parked =
            ds.connection.use { conn ->
                conn.prepareStatement(
                    """
                    UPDATE admin_users SET is_active = FALSE
                     WHERE role = 'owner' AND is_active AND totp_secret_encrypted IS NOT NULL AND NOT (id = ANY (?))
                    RETURNING id
                    """.trimIndent(),
                ).use { ps ->
                    ps.setArray(1, conn.createArrayOf("uuid", keep.toTypedArray()))
                    ps.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getObject(1, UUID::class.java)) } }
                }
            }
        try {
            return block()
        } finally {
            ds.connection.use { conn ->
                conn.prepareStatement("UPDATE admin_users SET is_active = TRUE WHERE id = ANY (?)").use { ps ->
                    ps.setArray(1, conn.createArrayOf("uuid", parked.toTypedArray()))
                    ps.executeUpdate()
                }
            }
        }
    }

    /** `admin_actions_log` rows whose target is [targetId], oldest first. */
    fun auditRowsFor(
        ds: DataSource,
        targetId: UUID,
    ): List<AuditRow> =
        ds.connection.use { conn ->
            conn.prepareStatement(
                """
                SELECT admin_id, action_type, target_type, target_id, reason, before_state::text AS bs,
                       after_state::text AS afs, host(ip) AS ip, user_agent
                  FROM admin_actions_log WHERE target_id = ? ORDER BY created_at, id
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, targetId.toString())
                ps.executeQuery().use { rs ->
                    buildList {
                        while (rs.next()) {
                            add(
                                AuditRow(
                                    adminId = rs.getObject("admin_id", UUID::class.java),
                                    actionType = rs.getString("action_type"),
                                    targetType = rs.getString("target_type"),
                                    targetId = rs.getString("target_id"),
                                    reason = rs.getString("reason"),
                                    beforeState = rs.getString("bs"),
                                    afterState = rs.getString("afs"),
                                    ip = rs.getString("ip"),
                                    userAgent = rs.getString("user_agent"),
                                ),
                            )
                        }
                    }
                }
            }
        }

    /** Count of `admin_account_*` rows written by [actorId]. */
    fun accountActionCount(
        ds: DataSource,
        actorId: UUID,
    ): Int =
        ds.connection.use { conn ->
            conn.prepareStatement(
                "SELECT COUNT(*) FROM admin_actions_log WHERE admin_id = ? AND action_type LIKE 'admin\\_account\\_%'",
            ).use { ps ->
                ps.setObject(1, actorId)
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.getInt(1)
                }
            }
        }

    class AccountState(
        val email: String,
        val role: String,
        val isActive: Boolean,
        val passwordHash: String,
        val totpSecretEncrypted: ByteArray?,
        val enrollmentTokenHash: String?,
        val enrollmentExpiresAt: Instant?,
    )

    fun account(
        ds: DataSource,
        id: UUID,
    ): AccountState? =
        ds.connection.use { conn ->
            conn.prepareStatement(
                """
                SELECT email, role, is_active, password_hash, totp_secret_encrypted, enrollment_token_hash, enrollment_expires_at
                  FROM admin_users WHERE id = ?
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) return null
                    AccountState(
                        email = rs.getString(1),
                        role = rs.getString(2),
                        isActive = rs.getBoolean(3),
                        passwordHash = rs.getString(4),
                        totpSecretEncrypted = rs.getBytes(5),
                        enrollmentTokenHash = rs.getString(6),
                        enrollmentExpiresAt = rs.getTimestamp(7)?.toInstant(),
                    )
                }
            }
        }

    fun idByEmail(
        ds: DataSource,
        email: String,
    ): UUID? =
        ds.connection.use { conn ->
            conn.prepareStatement("SELECT id FROM admin_users WHERE email = ?").use { ps ->
                ps.setString(1, email)
                ps.executeQuery().use { rs -> if (rs.next()) rs.getObject(1, UUID::class.java) else null }
            }
        }

    fun adminCount(ds: DataSource): Int =
        ds.connection.use { conn ->
            conn.createStatement().use { st ->
                st.executeQuery("SELECT COUNT(*) FROM admin_users").use { rs ->
                    rs.next()
                    rs.getInt(1)
                }
            }
        }

    fun revokedAt(
        ds: DataSource,
        sessionToken: String,
    ): Instant? =
        ds.connection.use { conn ->
            conn.prepareStatement("SELECT revoked_at FROM admin_sessions WHERE session_token_hash = ?").use { ps ->
                ps.setString(1, HashUtil.sha256Hex(sessionToken))
                ps.executeQuery().use { rs ->
                    check(rs.next()) { "no such session" }
                    rs.getTimestamp(1)?.toInstant()
                }
            }
        }

    /** Insert [count] audit rows of [actionType] by [adminId], [ageMinutes] old (a quota fixture). */
    fun insertAuditRows(
        ds: DataSource,
        adminId: UUID,
        actionType: String,
        count: Int,
        ageMinutes: Int = 0,
    ) {
        ds.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO admin_actions_log (admin_id, action_type, target_type, target_id, created_at)
                VALUES (?, ?, 'fixture', 'x', NOW() - make_interval(mins => ?))
                """.trimIndent(),
            ).use { ps ->
                repeat(count) {
                    ps.setObject(1, adminId)
                    ps.setString(2, actionType)
                    ps.setInt(3, ageMinutes)
                    ps.addBatch()
                }
                ps.executeBatch()
            }
        }
    }

    /** The `/admin/enroll/<token>` token inside a rendered one-time link. */
    val ENROLL_LINK = Regex("""/admin/enroll/([A-Za-z0-9_-]{43})""")
}
