package id.nearyou.app.user

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.sql.Types
import java.util.UUID
import javax.sql.DataSource

/**
 * Own-row write of `users.display_name` + `users.bio` for the `profile-edit` capability.
 *
 * The `id` is always the verified JWT `sub` (the route takes no `user_id` parameter), so the
 * write is scoped to the caller's row. Neither column is `username` nor a privacy flag, so no
 * `@allow-*-write` annotation applies; the shadow-ban / block read rules match `FROM` / `JOIN`,
 * not `UPDATE`. The caller's row always exists post-auth, so the row count is not surfaced.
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
    ) {
        withContext(dbDispatcher) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(SQL_UPDATE).use { ps ->
                    ps.setString(1, displayName)
                    if (bio == null) ps.setNull(2, Types.VARCHAR) else ps.setString(2, bio)
                    ps.setObject(3, userId)
                    ps.executeUpdate()
                }
            }
        }
    }

    private companion object {
        const val SQL_UPDATE = "UPDATE users SET display_name = ?, bio = ? WHERE id = ?"
    }
}
