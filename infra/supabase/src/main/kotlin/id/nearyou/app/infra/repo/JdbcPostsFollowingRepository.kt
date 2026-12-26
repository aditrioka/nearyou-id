package id.nearyou.app.infra.repo

import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

interface PostsFollowingRepository {
    /**
     * Canonical Following query — returns up to [limit] rows from `visible_posts` where
     * the author is in the viewer's outbound follows set, with bidirectional `user_blocks`
     * exclusion baked in. Keyset on `(created_at DESC, id DESC)`.
     *
     * Response rows reuse [TimelineRow] but `distanceMeters` is always `0.0` and MUST NOT
     * be surfaced in the HTTP response — Following is chronological-over-follows, not
     * geographic.
     */
    fun following(
        viewerId: UUID,
        cursorCreatedAt: Instant?,
        cursorPostId: UUID?,
        limit: Int,
    ): List<TimelineRow>
}

class JdbcPostsFollowingRepository(
    private val dataSource: DataSource,
) : PostsFollowingRepository {
    override fun following(
        viewerId: UUID,
        cursorCreatedAt: Instant?,
        cursorPostId: UUID?,
        limit: Int,
    ): List<TimelineRow> {
        // Canonical Following query per docs/05-Implementation.md §1057–1067 and design
        // Decision 3.
        //
        // DELIBERATELY NO own-content self-arm here (shadow-ban-feed-self-visibility
        // Decision 3 + the following-timeline "Following carries NO own-content self-arm"
        // requirement): self-follow is impossible (V6 follows_no_self_follow CHECK +
        // app-layer 400 cannot_follow_self), so own posts never appear in Following for
        // ANY user — adding the Nearby/Global self-arm here would INVERT the shadow-ban
        // oracle (a banned user would see own posts where a normal user sees none).
        // Do not "complete the trio".
        //
        // No private gate either: the IN below returns only followed authors, and a follow is what
        // lifts the Nearby/Global gate, so the clause could never remove a row.
        //
        // Shape differences from Nearby:
        //  - FROM visible_posts joined against the viewer's `follows` set via IN.
        //  - No ST_DWithin / ST_Distance, no radius, no distance and no coordinate projection.
        //  - LEFT JOIN post_likes for `liked_by_viewer`, PK-scoped to viewer so the
        //    JOIN adds at most one row per page row (keyset / ORDER BY / LIMIT intact).
        //  - LEFT JOIN LATERAL for `reply_count` — same sub-scalar shape as Nearby.
        //    Shadow-ban exclusion applied; viewer-block exclusion deliberately NOT
        //    applied (privacy tradeoff; post-replies-v8 design Decision 5).
        //  - `edited_at` via the shared POST_EDITED_AT_SQL fragment (timeline-card-edited-badge):
        //    a one-row post_edits index probe per page row, keyed on the resolved p.id.
        //  - `like_count` via the shared VISIBLE_LIKE_COUNT_SQL constant (feed-like-count): the number
        //    GET /likes/count returns, the same for every viewer.
        //
        // Both user_blocks NOT-IN subqueries are required for BlockExclusionJoinRule.
        //
        // JOIN raw `users` on p.author_id projects the author display identity
        // (author_username / author_display_name). PK-equality INNER JOIN; visible_posts
        // already filters shadow-banned authors + soft-deleted posts (V24), so raw users is
        // shadow-ban-safe AND surfaces a tombstoned author anonymized ('Akun Dihapus',
        // account-deletion-tombstone). BlockExclusionJoinRule is satisfied: this JOIN literal
        // also carries both user_blocks NOT-IN block tokens. Cardinality unchanged.
        val sql =
            buildString {
                append(
                    """
                    SELECT p.id,
                           p.author_id,
                           u.username AS author_username,
                           u.display_name AS author_display_name,
                           ${premiumBadgeSql("u")} AS author_is_premium,
                           p.content,
                           p.city_name,
                           p.image_id,
                           p.created_at,
                           (pl.user_id IS NOT NULL) AS liked_by_viewer,
                           c.n AS reply_count,
                           ($VISIBLE_LIKE_COUNT_SQL p.id) AS like_count,
                           $POST_EDITED_AT_SQL AS edited_at
                      FROM visible_posts p
                      JOIN users u ON u.id = p.author_id
                      LEFT JOIN post_likes pl ON pl.post_id = p.id AND pl.user_id = ?
                      LEFT JOIN LATERAL (
                          SELECT COUNT(*) AS n
                            FROM post_replies pr
                            JOIN visible_users vu ON vu.id = pr.author_id
                           WHERE pr.post_id = p.id
                             AND pr.deleted_at IS NULL
                      ) c ON TRUE
                     WHERE p.author_id IN (SELECT followee_id FROM follows WHERE follower_id = ?)
                       AND p.author_id NOT IN (SELECT blocked_id FROM user_blocks WHERE blocker_id = ?)
                       AND p.author_id NOT IN (SELECT blocker_id FROM user_blocks WHERE blocked_id = ?)
                    """.trimIndent(),
                )
                if (cursorCreatedAt != null && cursorPostId != null) {
                    append("\n   AND (p.created_at, p.id) < (?, ?)")
                }
                append("\n ORDER BY p.created_at DESC, p.id DESC")
                append("\n LIMIT ?")
            }
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                var i = 1
                ps.setObject(i++, viewerId) // pl.user_id = ?
                ps.setObject(i++, viewerId)
                ps.setObject(i++, viewerId)
                ps.setObject(i++, viewerId)
                if (cursorCreatedAt != null && cursorPostId != null) {
                    ps.setTimestamp(i++, Timestamp.from(cursorCreatedAt))
                    ps.setObject(i++, cursorPostId)
                }
                ps.setInt(i, limit)
                ps.executeQuery().use { rs ->
                    val out = mutableListOf<TimelineRow>()
                    while (rs.next()) {
                        out +=
                            TimelineRow(
                                id = rs.getObject("id", UUID::class.java),
                                authorId = rs.getObject("author_id", UUID::class.java),
                                authorUsername = rs.getString("author_username"),
                                authorDisplayName = rs.getString("author_display_name"),
                                authorIsPremium = rs.getBoolean("author_is_premium"),
                                content = rs.getString("content"),
                                distanceMeters = 0.0,
                                createdAt = rs.getTimestamp("created_at").toInstant(),
                                likedByViewer = rs.getBoolean("liked_by_viewer"),
                                replyCount = rs.getInt("reply_count"),
                                likeCount = rs.getLong("like_count"),
                                cityName = rs.getString("city_name"),
                                imageId = rs.getString("image_id"),
                                editedAt = rs.getTimestamp("edited_at")?.toInstant(),
                            )
                    }
                    return out
                }
            }
        }
    }
}
