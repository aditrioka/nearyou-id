package id.nearyou.app.infra.repo

import id.nearyou.app.core.domain.lint.AllowMissingBlockJoin
import id.nearyou.app.core.domain.lint.AllowRawPostsRead
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

/** Whether a viewer may read another user's profile post list (`profile-post-lists`). */
enum class AuthorAccess {
    /** Unknown, soft-deleted, shadow-banned, or blocked in either direction: the constant 404. */
    NOT_FOUND,

    /** Effectively private and not followed by the viewer: `403 profile_private`. */
    PRIVATE,
    ALLOWED,
}

/** A liked-list row: the post plus WHEN the viewer liked it (the liked list's keyset is the like time). */
data class LikedPostRow(
    val row: TimelineRow,
    val likedAt: Instant,
)

/**
 * The profile post lists (`profile-post-lists`). No distance here, so [TimelineRow.distanceMeters] is a
 * `0.0` placeholder the route MUST NOT surface (the Global precedent). Every read is keyset-paginated,
 * newest first, top-N + probe.
 */
interface ProfilePostsRepository {
    /** The access decision for [targetId] as seen by [viewerId] (a block beats the private gate). */
    fun authorAccess(
        viewerId: UUID,
        targetId: UUID,
    ): AuthorAccess

    /** The viewer's own non-deleted posts (own-content path: a shadow-banned / auto-hidden author sees them). */
    fun ownPosts(
        viewerId: UUID,
        cursorCreatedAt: Instant?,
        cursorPostId: UUID?,
        limit: Int,
    ): List<TimelineRow>

    /** Another author's visible posts, block-excluded in both directions (empty when blocked). */
    fun authorPosts(
        viewerId: UUID,
        targetId: UUID,
        cursorCreatedAt: Instant?,
        cursorPostId: UUID?,
        limit: Int,
    ): List<TimelineRow>

    /** The viewer's liked posts, most recently liked first, keyset on `(post_likes.created_at, post id)`. */
    fun likedPosts(
        viewerId: UUID,
        cursorLikedAt: Instant?,
        cursorPostId: UUID?,
        limit: Int,
    ): List<LikedPostRow>
}

class JdbcProfilePostsRepository(
    private val dataSource: DataSource,
) : ProfilePostsRepository {
    override fun authorAccess(
        viewerId: UUID,
        targetId: UUID,
    ): AuthorAccess {
        val sql =
            """
            SELECT EXISTS (
                       SELECT 1 FROM user_blocks
                        WHERE (blocker_id = ? AND blocked_id = vu.id)
                           OR (blocker_id = vu.id AND blocked_id = ?)
                   ) AS blocked,
                   ${effectivePrivateSql("vu")} AS is_private,
                   EXISTS (SELECT 1 FROM follows f WHERE f.follower_id = ? AND f.followee_id = vu.id) AS followed
              FROM visible_users vu
             WHERE vu.id = ?
            """.trimIndent()
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                ps.setObject(1, viewerId)
                ps.setObject(2, viewerId)
                ps.setObject(3, viewerId)
                ps.setObject(4, targetId)
                ps.executeQuery().use { rs ->
                    return when {
                        !rs.next() || rs.getBoolean("blocked") -> AuthorAccess.NOT_FOUND
                        rs.getBoolean("is_private") && !rs.getBoolean("followed") -> AuthorAccess.PRIVATE
                        else -> AuthorAccess.ALLOWED
                    }
                }
            }
        }
    }

    @AllowRawPostsRead(
        "own-content path (profile-post-lists): the raw posts read is scoped to author_id = :viewer so a " +
            "shadow-banned author still sees their own list, incl. their auto-hidden posts; deleted posts stay hidden",
    )
    @AllowMissingBlockJoin(
        "own-content path: every row is the viewer's own post (author_id = :viewer); you cannot block yourself",
    )
    override fun ownPosts(
        viewerId: UUID,
        cursorCreatedAt: Instant?,
        cursorPostId: UUID?,
        limit: Int,
    ): List<TimelineRow> {
        val cursorPredicate = if (cursorCreatedAt != null && cursorPostId != null) "AND (p.created_at, p.id) < (?, ?)" else ""
        val sql =
            """
            SELECT p.id, p.author_id, u.username AS author_username, u.display_name AS author_display_name,
                   ${premiumBadgeSql("u")} AS author_is_premium,
                   p.content, p.city_name, p.image_id, p.created_at,
                   (pl.user_id IS NOT NULL) AS liked_by_viewer,
                   (SELECT COUNT(*) FROM post_replies pr JOIN visible_users vu ON vu.id = pr.author_id
                     WHERE pr.post_id = p.id AND pr.deleted_at IS NULL) AS reply_count,
                   ($VISIBLE_LIKE_COUNT_SQL p.id) AS like_count,
                   $POST_EDITED_AT_SQL AS edited_at
              FROM posts p
              JOIN users u ON u.id = p.author_id
              LEFT JOIN post_likes pl ON pl.post_id = p.id AND pl.user_id = ?
             WHERE p.author_id = ?
               AND p.deleted_at IS NULL
               $cursorPredicate
             ORDER BY p.created_at DESC, p.id DESC
             LIMIT ?
            """.trimIndent()
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                var i = 1
                ps.setObject(i++, viewerId) // pl.user_id = ?
                ps.setObject(i++, viewerId) // p.author_id = ?
                i = ps.bindCursor(i, cursorCreatedAt, cursorPostId)
                ps.setInt(i, limit)
                return ps.readRows()
            }
        }
    }

    override fun authorPosts(
        viewerId: UUID,
        targetId: UUID,
        cursorCreatedAt: Instant?,
        cursorPostId: UUID?,
        limit: Int,
    ): List<TimelineRow> {
        val cursorPredicate = if (cursorCreatedAt != null && cursorPostId != null) "AND (p.created_at, p.id) < (?, ?)" else ""
        // visible_posts (shadow-ban / auto-hide / soft-delete safe) + the bidirectional block exclusion + the private
        // gate, so the list is empty for a blocked pair or a gated private author even if a caller skips
        // authorAccess, or the author turns private between that check and this read. No coordinates are selected.
        val sql =
            """
            SELECT p.id, p.author_id, u.username AS author_username, u.display_name AS author_display_name,
                   ${premiumBadgeSql("u")} AS author_is_premium,
                   p.content, p.city_name, p.image_id, p.created_at,
                   (pl.user_id IS NOT NULL) AS liked_by_viewer,
                   (SELECT COUNT(*) FROM post_replies pr JOIN visible_users vu ON vu.id = pr.author_id
                     WHERE pr.post_id = p.id AND pr.deleted_at IS NULL) AS reply_count,
                   ($VISIBLE_LIKE_COUNT_SQL p.id) AS like_count,
                   $POST_EDITED_AT_SQL AS edited_at
              FROM visible_posts p
              JOIN visible_users u ON u.id = p.author_id
              LEFT JOIN post_likes pl ON pl.post_id = p.id AND pl.user_id = ?
             WHERE p.author_id = ?
               AND p.author_id NOT IN (SELECT blocked_id FROM user_blocks WHERE blocker_id = ?)
               AND p.author_id NOT IN (SELECT blocker_id FROM user_blocks WHERE blocked_id = ?)
               AND (
                       NOT ${effectivePrivateSql("u")}
                    OR EXISTS (SELECT 1 FROM follows f WHERE f.follower_id = ? AND f.followee_id = p.author_id)
                   )
               $cursorPredicate
             ORDER BY p.created_at DESC, p.id DESC
             LIMIT ?
            """.trimIndent()
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                var i = 1
                ps.setObject(i++, viewerId) // pl.user_id = ?
                ps.setObject(i++, targetId) // p.author_id = ?
                ps.setObject(i++, viewerId) // blocker_id = ?
                ps.setObject(i++, viewerId) // blocked_id = ?
                ps.setObject(i++, viewerId) // f.follower_id = ?
                i = ps.bindCursor(i, cursorCreatedAt, cursorPostId)
                ps.setInt(i, limit)
                return ps.readRows()
            }
        }
    }

    @AllowRawPostsRead(
        "own-content self arm (profile-post-lists): the raw posts read is scoped to author_id = :viewer so a " +
            "shadow-banned liker keeps seeing a liked own post; every other author's row is read via visible_posts",
    )
    override fun likedPosts(
        viewerId: UUID,
        cursorLikedAt: Instant?,
        cursorPostId: UUID?,
        limit: Int,
    ): List<LikedPostRow> {
        val cursorPredicate = if (cursorLikedAt != null && cursorPostId != null) "AND (pl.created_at, p.id) < (?, ?)" else ""
        // The viewer-aware two-arm shape (the Global precedent), keyed on the LIKE time:
        //  - visible arm: others' posts from visible_posts, bidirectional block NOT-INs, and the private gate
        //    (shared effective-private fragment incl. grace) unless the viewer follows the author;
        //  - self arm: the viewer's own non-deleted posts (raw posts, own-content), disjoint by author_id.
        // Author identity via raw users (visible_posts already dropped shadow-banned authors; a tombstoned
        // author renders anonymized, as in Global). No coordinates are selected. Every list's reply counter is
        // the Global one: shadow-banned repliers and deleted replies excluded, viewer blocks deliberately NOT
        // applied (counts are public + viewer-independent, post-replies-v8 Decision 5). `like_count` is the shared
        // VISIBLE_LIKE_COUNT_SQL, with the same two rules.
        val sql =
            """
            SELECT p.id, p.author_id, p.author_username, p.author_display_name, p.author_is_premium, p.content, p.city_name,
                   p.image_id, p.created_at, p.liked_at, TRUE AS liked_by_viewer,
                   (SELECT COUNT(*) FROM post_replies pr JOIN visible_users vu ON vu.id = pr.author_id
                     WHERE pr.post_id = p.id AND pr.deleted_at IS NULL) AS reply_count,
                   ($VISIBLE_LIKE_COUNT_SQL p.id) AS like_count,
                   $POST_EDITED_AT_SQL AS edited_at
              FROM (
                  (
                      SELECT p.id, p.author_id, u.username AS author_username,
                             u.display_name AS author_display_name,
                             ${premiumBadgeSql("u")} AS author_is_premium, p.content, p.city_name, p.image_id,
                             p.created_at, pl.created_at AS liked_at
                        FROM post_likes pl
                        JOIN visible_posts p ON p.id = pl.post_id
                        JOIN users u ON u.id = p.author_id
                       WHERE pl.user_id = ?
                         AND p.author_id <> ?
                         AND p.author_id NOT IN (SELECT blocked_id FROM user_blocks WHERE blocker_id = ?)
                         AND p.author_id NOT IN (SELECT blocker_id FROM user_blocks WHERE blocked_id = ?)
                         AND (
                                 NOT ${effectivePrivateSql("u")}
                              OR EXISTS (SELECT 1 FROM follows f WHERE f.follower_id = ? AND f.followee_id = p.author_id)
                             )
                         $cursorPredicate
                       ORDER BY pl.created_at DESC, p.id DESC
                       LIMIT ?
                  )
                  UNION ALL
                  (
                      SELECT p.id, p.author_id, u.username AS author_username,
                             u.display_name AS author_display_name,
                             ${premiumBadgeSql("u")} AS author_is_premium, p.content, p.city_name, p.image_id,
                             p.created_at, pl.created_at AS liked_at
                        FROM post_likes pl
                        JOIN posts p ON p.id = pl.post_id
                        JOIN users u ON u.id = p.author_id
                       WHERE pl.user_id = ?
                         AND p.author_id = ?
                         AND p.deleted_at IS NULL
                         $cursorPredicate
                       ORDER BY pl.created_at DESC, p.id DESC
                       LIMIT ?
                  )
              ) p
             ORDER BY p.liked_at DESC, p.id DESC
             LIMIT ?
            """.trimIndent()
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                var i = 1
                // Visible arm
                ps.setObject(i++, viewerId) // pl.user_id = ?
                ps.setObject(i++, viewerId) // p.author_id <> ?
                ps.setObject(i++, viewerId) // blocker_id = ?
                ps.setObject(i++, viewerId) // blocked_id = ?
                ps.setObject(i++, viewerId) // f.follower_id = ?
                i = ps.bindCursor(i, cursorLikedAt, cursorPostId)
                ps.setInt(i++, limit)
                // Self arm
                ps.setObject(i++, viewerId) // pl.user_id = ?
                ps.setObject(i++, viewerId) // p.author_id = ?
                i = ps.bindCursor(i, cursorLikedAt, cursorPostId)
                ps.setInt(i++, limit)
                ps.setInt(i, limit)
                ps.executeQuery().use { rs ->
                    val out = mutableListOf<LikedPostRow>()
                    while (rs.next()) out += LikedPostRow(rs.toRow(), rs.getTimestamp("liked_at").toInstant())
                    return out
                }
            }
        }
    }

    private companion object {
        fun PreparedStatement.bindCursor(
            start: Int,
            at: Instant?,
            id: UUID?,
        ): Int {
            if (at == null || id == null) return start
            setTimestamp(start, Timestamp.from(at))
            setObject(start + 1, id)
            return start + 2
        }

        fun PreparedStatement.readRows(): List<TimelineRow> =
            executeQuery().use { rs ->
                val out = mutableListOf<TimelineRow>()
                while (rs.next()) out += rs.toRow()
                out
            }

        fun ResultSet.toRow(): TimelineRow =
            TimelineRow(
                id = getObject("id", UUID::class.java),
                authorId = getObject("author_id", UUID::class.java),
                authorUsername = getString("author_username"),
                authorDisplayName = getString("author_display_name"),
                authorIsPremium = getBoolean("author_is_premium"),
                content = getString("content"),
                distanceMeters = 0.0,
                createdAt = getTimestamp("created_at").toInstant(),
                likedByViewer = getBoolean("liked_by_viewer"),
                replyCount = getInt("reply_count"),
                likeCount = getLong("like_count"),
                cityName = getString("city_name"),
                imageId = getString("image_id"),
                editedAt = getTimestamp("edited_at")?.toInstant(),
            )
    }
}
