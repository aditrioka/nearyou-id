package id.nearyou.app.user

import id.nearyou.app.core.domain.lint.AllowMissingBlockJoin
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.sql.Types
import java.util.UUID
import javax.sql.DataSource

/**
 * Own-row write of `users.display_name` + `users.bio`, and the read of the stored name, for the `profile-edit`
 * capability.
 *
 * The `id` is always the verified JWT `sub` (the route takes no `user_id` parameter), so the
 * statements are scoped to the caller's row. Neither column is `username` nor a privacy flag, so no
 * `@allow-*-write` annotation applies; the shadow-ban / block read rules match `FROM` / `JOIN`,
 * not `UPDATE`, and the read states its exemption on [SQL_STORED_NAME].
 *
 * `deleted_at IS NULL` keeps a save that races the hard-delete worker from writing the name and bio back
 * onto a tombstoned row: the worker holds the row lock through its cascade, and READ COMMITTED re-checks
 * only the WHERE predicate after it commits. Returns `false` when no live row was updated.
 *
 * Runs on the pool-bounded JDBC dispatcher (docs/11 §3.2).
 */
class UserProfileUpdateRepository(
    private val dataSource: DataSource,
    private val dbDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun updateProfileText(
        userId: UUID,
        displayName: String,
        bio: String?,
    ): Boolean =
        withContext(dbDispatcher) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(SQL_UPDATE).use { ps ->
                    ps.setString(1, displayName)
                    if (bio == null) ps.setNull(2, Types.VARCHAR) else ps.setString(2, bio)
                    ps.setObject(3, userId)
                    ps.executeUpdate() == 1
                }
            }
        }

    /** The caller's stored display name, or `null` without a row. Read only when a new name is reserved. */
    suspend fun storedDisplayName(userId: UUID): String? =
        withContext(dbDispatcher) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(SQL_STORED_NAME).use { ps ->
                    ps.setObject(1, userId)
                    ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
                }
            }
        }

    private companion object {
        @AllowMissingBlockJoin("own-row self read scoped to id = caller; a user cannot block themselves")
        const val SQL_STORED_NAME = "SELECT display_name FROM users WHERE id = ?"
        const val SQL_UPDATE = "UPDATE users SET display_name = ?, bio = ? WHERE id = ? AND deleted_at IS NULL"
    }
}
