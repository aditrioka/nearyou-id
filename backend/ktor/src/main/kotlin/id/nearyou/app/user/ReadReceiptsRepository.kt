package id.nearyou.app.user

import id.nearyou.app.core.domain.lint.AllowMissingBlockJoin
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.sql.DataSource

/**
 * The caller's read-receipts switch, `users.read_receipts_enabled` (V51, the `chat-read-receipts` capability):
 * one single-statement `UPDATE` and one own-row read, both scoped to the JWT `sub`.
 *
 * A copy of [HideDistanceRepository]: an own-row write that touches no `visible_*` view or RLS policy, and a flag
 * that is on neither the username-write nor the privacy-flag-write allowlist (openspec/project.md), so no
 * `@allow-*-write` annotation applies. Runs on the pool-bounded JDBC dispatcher (docs/11 §3.2).
 */
class ReadReceiptsRepository(
    private val dataSource: DataSource,
    private val dbDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /** The JWT-`sub` caller's row always exists (validated at auth), so the update count is not surfaced. */
    suspend fun update(
        userId: UUID,
        enabled: Boolean,
    ) {
        withContext(dbDispatcher) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(SQL_UPDATE).use { ps ->
                    ps.setBoolean(1, enabled)
                    ps.setObject(2, userId)
                    ps.executeUpdate()
                }
            }
        }
    }

    suspend fun get(userId: UUID): Boolean =
        withContext(dbDispatcher) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(SQL_SELECT).use { ps ->
                    ps.setObject(1, userId)
                    // The column default: a missing row is unreachable post-auth.
                    ps.executeQuery().use { rs -> if (rs.next()) rs.getBoolean(1) else true }
                }
            }
        }

    private companion object {
        const val SQL_UPDATE = "UPDATE users SET read_receipts_enabled = ? WHERE id = ?"

        @AllowMissingBlockJoin(
            "own-flag read: self read of raw users scoped to id = :caller — a shadow-banned caller " +
                "reads their own settings; no block predicate (you cannot block yourself), no shadow-ban " +
                "filter (own-row read). Precedent: HideDistanceRepository.SQL_SELECT.",
        )
        const val SQL_SELECT = "SELECT read_receipts_enabled FROM users WHERE id = ?"
    }
}
