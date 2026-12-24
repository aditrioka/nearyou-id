package id.nearyou.app.infra.repo

import id.nearyou.app.core.domain.lint.AllowMissingBlockJoin
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

/** A post on the guest feed. It has no author id, coordinates or photo, so none can leak further up. */
data class GuestPostRow(
    val id: UUID,
    val authorUsername: String,
    val authorDisplayName: String,
    val authorIsPremium: Boolean,
    val content: String,
    val cityName: String?,
    val createdAt: Instant,
    val replyCount: Int,
    val likeCount: Long,
    val editedAt: Instant?,
)

fun interface PostsGuestRepository {
    /** The [limit] newest posts a guest may see, by `(created_at DESC, id DESC)`. */
    fun newest(limit: Int): List<GuestPostRow>
}

class JdbcPostsGuestRepository(
    private val dataSource: DataSource,
) : PostsGuestRepository {
    /**
     * Reads only the moderation-safe views, so shadow-banned and deleted authors and hidden posts never
     * appear. Effective-private authors are left out too: a guest follows nobody. The reply and
     * like counts are the same expressions as the signed-in feed (`JdbcPostsGlobalRepository`).
     */
    @AllowMissingBlockJoin("guest feed: the caller is anonymous, so there is no viewer whose blocks could apply")
    override fun newest(limit: Int): List<GuestPostRow> {
        val sql =
            """
            SELECT p.id,
                   u.username AS author_username,
                   u.display_name AS author_display_name,
                   ${premiumBadgeSql("u")} AS author_is_premium,
                   p.content,
                   p.city_name,
                   p.created_at,
                   c.n AS reply_count,
                   ($VISIBLE_LIKE_COUNT_SQL p.id) AS like_count,
                   $POST_EDITED_AT_SQL AS edited_at
              FROM visible_posts p
              JOIN visible_users u ON u.id = p.author_id
              LEFT JOIN LATERAL (
                  SELECT COUNT(*) AS n
                    FROM post_replies pr
                    JOIN visible_users vu ON vu.id = pr.author_id
                   WHERE pr.post_id = p.id
                     AND pr.deleted_at IS NULL
              ) c ON TRUE
             WHERE NOT ${effectivePrivateSql("u")}
             ORDER BY p.created_at DESC, p.id DESC
             LIMIT ?
            """.trimIndent()
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                ps.setInt(1, limit)
                ps.executeQuery().use { rs ->
                    return buildList {
                        while (rs.next()) {
                            add(
                                GuestPostRow(
                                    id = rs.getObject("id", UUID::class.java),
                                    authorUsername = rs.getString("author_username"),
                                    authorDisplayName = rs.getString("author_display_name"),
                                    authorIsPremium = rs.getBoolean("author_is_premium"),
                                    content = rs.getString("content"),
                                    cityName = rs.getString("city_name"),
                                    createdAt = rs.getTimestamp("created_at").toInstant(),
                                    replyCount = rs.getInt("reply_count"),
                                    likeCount = rs.getLong("like_count"),
                                    editedAt = rs.getTimestamp("edited_at")?.toInstant(),
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}
