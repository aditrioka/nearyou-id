package id.nearyou.app.infra.repo

import id.nearyou.app.core.domain.lint.AllowMissingBlockJoin
import java.sql.Connection
import java.sql.Date
import java.sql.ResultSet
import java.util.UUID
import javax.sql.DataSource

@AllowMissingBlockJoin(
    "auth-plane identity reads/writes keyed by id / identity-hash / invite-code prefix — " +
        "signin, signup and session validation must see the account regardless of block state; " +
        "no viewer-scoped content is returned",
)
class JdbcUserRepository(
    private val dataSource: DataSource,
) : UserRepository {
    private val baseSelect =
        """
        SELECT id, username, display_name, email,
               google_id_hash, apple_id_hash, apple_relay_email,
               is_shadow_banned, is_banned, suspended_until,
               token_version, deleted_at, subscription_status,
               username_last_changed_at, hide_distance_opt_in, banned_at
          FROM users
        """.trimIndent()

    override fun findById(id: UUID): UserRow? = single("$baseSelect WHERE id = ?") { it.setObject(1, id) }

    override fun findByGoogleIdHash(hash: String): UserRow? = single("$baseSelect WHERE google_id_hash = ?") { it.setString(1, hash) }

    override fun findByAppleIdHash(hash: String): UserRow? = single("$baseSelect WHERE apple_id_hash = ?") { it.setString(1, hash) }

    override fun incrementTokenVersion(id: UUID): Int {
        dataSource.connection.use { conn ->
            return incrementTokenVersion(conn, id)
        }
    }

    override fun incrementTokenVersion(
        conn: Connection,
        id: UUID,
    ): Int {
        conn.prepareStatement(
            "UPDATE users SET token_version = token_version + 1 WHERE id = ? RETURNING token_version",
        ).use { ps ->
            ps.setObject(1, id)
            ps.executeQuery().use { rs ->
                if (!rs.next()) error("user $id not found")
                return rs.getInt(1)
            }
        }
    }

    override fun setAppleRelayEmail(
        conn: Connection,
        appleIdHash: String,
        enabled: Boolean,
    ): Int {
        conn.prepareStatement(
            "UPDATE users SET apple_relay_email = ? WHERE apple_id_hash = ?",
        ).use { ps ->
            ps.setBoolean(1, enabled)
            ps.setString(2, appleIdHash)
            return ps.executeUpdate()
        }
    }

    override fun existsByInviteCodePrefix(prefix: String): Boolean {
        dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT 1 FROM users WHERE invite_code_prefix = ? LIMIT 1").use { ps ->
                ps.setString(1, prefix)
                ps.executeQuery().use { rs -> return rs.next() }
            }
        }
    }

    override fun findInviterByInviteCodePrefix(prefix: String): InviterRow? {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "SELECT id, is_banned, created_at, device_fingerprint_hash " +
                    "FROM users WHERE invite_code_prefix = ? AND deleted_at IS NULL",
            ).use { ps ->
                ps.setString(1, prefix)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) return null
                    // created_at is nullable in V2 (TIMESTAMPTZ DEFAULT NOW(), not NOT NULL);
                    // always populated in practice. Guard like the sibling nullable-timestamp
                    // reads — a null-age row is treated as unresolvable (no inviter).
                    val createdAt = rs.getTimestamp("created_at")?.toInstant() ?: return null
                    return InviterRow(
                        id = rs.getObject("id", UUID::class.java),
                        isBanned = rs.getBoolean("is_banned"),
                        createdAt = createdAt,
                        deviceFingerprintHash = rs.getString("device_fingerprint_hash"),
                    )
                }
            }
        }
    }

    override fun existsByProviderHash(
        conn: Connection,
        hash: String,
        type: IdentifierType,
    ): Boolean {
        val column =
            when (type) {
                IdentifierType.GOOGLE -> "google_id_hash"
                IdentifierType.APPLE -> "apple_id_hash"
            }
        conn.prepareStatement("SELECT 1 FROM users WHERE $column = ? LIMIT 1").use { ps ->
            ps.setString(1, hash)
            ps.executeQuery().use { rs -> return rs.next() }
        }
    }

    override fun create(
        conn: Connection,
        row: NewUserRow,
    ): UUID {
        conn.prepareStatement(
            """
            INSERT INTO users (
                id, username, display_name, date_of_birth,
                google_id_hash, apple_id_hash,
                invite_code_prefix, device_fingerprint_hash
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, row.id)
            ps.setString(2, row.username)
            ps.setString(3, row.displayName)
            ps.setDate(4, Date.valueOf(row.dateOfBirth))
            if (row.googleIdHash != null) ps.setString(5, row.googleIdHash) else ps.setNull(5, java.sql.Types.VARCHAR)
            if (row.appleIdHash != null) ps.setString(6, row.appleIdHash) else ps.setNull(6, java.sql.Types.VARCHAR)
            ps.setString(7, row.inviteCodePrefix)
            if (row.deviceFingerprintHash != null) {
                ps.setString(8, row.deviceFingerprintHash)
            } else {
                ps.setNull(8, java.sql.Types.VARCHAR)
            }
            ps.executeUpdate()
        }
        return row.id
    }

    override fun findByIdForUpdate(
        conn: Connection,
        id: UUID,
    ): UserRow? {
        conn.prepareStatement("$baseSelect WHERE id = ? FOR UPDATE").use { ps ->
            ps.setObject(1, id)
            ps.executeQuery().use { rs ->
                if (!rs.next()) return null
                return rs.toUserRow()
            }
        }
    }

    override fun usernameExists(
        conn: Connection,
        lowercaseCandidate: String,
    ): Boolean {
        conn.prepareStatement("SELECT 1 FROM users WHERE LOWER(username) = ? LIMIT 1").use { ps ->
            ps.setString(1, lowercaseCandidate)
            ps.executeQuery().use { rs -> return rs.next() }
        }
    }

    override fun updateUsername(
        conn: Connection,
        id: UUID,
        newUsername: String,
    ) {
        // @allow-username-write: customization
        conn.prepareStatement(
            "UPDATE users SET username = ?, username_last_changed_at = NOW() WHERE id = ?",
        ).use { ps ->
            ps.setString(1, newUsername)
            ps.setObject(2, id)
            ps.executeUpdate()
        }
    }

    private fun single(
        sql: String,
        bind: (java.sql.PreparedStatement) -> Unit,
    ): UserRow? {
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                bind(ps)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) return null
                    return rs.toUserRow()
                }
            }
        }
    }

    private fun ResultSet.toUserRow(): UserRow =
        UserRow(
            id = getObject("id", UUID::class.java),
            username = getString("username"),
            displayName = getString("display_name"),
            email = getString("email"),
            googleIdHash = getString("google_id_hash"),
            appleIdHash = getString("apple_id_hash"),
            appleRelayEmail = getBoolean("apple_relay_email"),
            isShadowBanned = getBoolean("is_shadow_banned"),
            isBanned = getBoolean("is_banned"),
            suspendedUntil = getTimestamp("suspended_until")?.toInstant(),
            tokenVersion = getInt("token_version"),
            deletedAt = getTimestamp("deleted_at")?.toInstant(),
            subscriptionStatus = getString("subscription_status") ?: "free",
            usernameLastChangedAt = getTimestamp("username_last_changed_at")?.toInstant(),
            hideDistanceOptIn = getBoolean("hide_distance_opt_in"),
            bannedAt = getTimestamp("banned_at")?.toInstant(),
        )
}
