package id.nearyou.app.infra.repo

import id.nearyou.app.core.domain.lint.AllowRawPostsRead
import java.util.UUID
import javax.sql.DataSource

class JdbcSinglePostRepository(
    private val dataSource: DataSource,
) : SinglePostRepository {
    @AllowRawPostsRead(
        "own-content self-arm (shadow-ban-feed-self-visibility): the raw posts/users reads are " +
            "scoped to id = :post_id AND author_id = :viewer so a shadow-banned author can still " +
            "read their own post by id; every other viewer resolves via the visible_posts arm and " +
            "keeps the constant opaque 404. The visible arm's author-identity JOIN is raw `users` " +
            "(not visible_users) so a tombstoned author's post surfaces anonymized as 'Akun Dihapus' " +
            "(account-deletion-tombstone V24) — shadow-ban-safe because visible_posts already " +
            "excludes shadow-banned/soft-deleted-post rows; block exclusion stays via the NOT-IN",
    )
    override fun findById(
        viewerId: UUID,
        postId: UUID,
    ): SinglePostRow? {
        // Single-post visibility gate + no-coordinate projection. Two arms (resolveVisiblePost shape,
        // Global projection), keyed on `p.id = ?` instead of a keyset:
        //  - Visible arm: FROM visible_posts (V24 author shadow-ban / post-soft-delete / auto-hide
        //    filters; V24 surfaces tombstoned authors) with bidirectional user_blocks NOT-IN
        //    (BlockExclusionJoinRule: the literal carries `visible_posts` + `user_blocks` + both
        //    `blocker_id =` / `blocked_id =` tokens). Author identity via raw `users` so a
        //    tombstoned author renders anonymized ('Akun Dihapus') — shadow-ban-safe since
        //    visible_posts already excluded shadow-banned authors.
        //  - Self arm: docs/05 own-content exception — raw posts scoped to author_id = :viewer
        //    AND deleted_at IS NULL (a shadow-banned/auto-hidden author still reads their OWN
        //    post; own soft-deleted stays 404). No user_blocks subqueries (self-blocks
        //    CHECK-impossible). Identity via raw users (a shadow-banned author has no
        //    visible_users row).
        //  - Arms may overlap for a normal author's own visible post — LIMIT 1 over identical
        //    ids makes that harmless (resolveVisiblePost precedent).
        //  - LEFT JOIN post_likes for `liked_by_viewer` (PK-scoped; <=1 match).
        //  - LEFT JOIN LATERAL reply counter with the shadow-ban exclusion (JOIN visible_users);
        //    viewer-block exclusion DELIBERATELY NOT applied (public viewer-independent counter,
        //    the documented post-replies-v8 Decision 5 tradeoff).
        //  - `edited_at` via the shared POST_EDITED_AT_SQL fragment (mobile-post-editing "Diedit" label;
        //    the same source the timeline + profile cards use, timeline-card-edited-badge), keyed on the
        //    RESOLVED p.id so an invisible/blocked post yields no edit-existence signal; post_edits is in
        //    neither lint rule's pattern, and the four block tokens stay co-located in this literal
        //    (BlockExclusionJoinRule integrity).
        //  - `like_count` via the shared VISIBLE_LIKE_COUNT_SQL constant (feed-like-count): the number
        //    GET /likes/count returns, on the RESOLVED p.id, so a post that does not resolve yields none.
        //  - No display_location / coordinates projected at all (the #202 coordinate discipline).
        //  - p.author_id backs the per-viewer is_author flag AND (mobile-block-from-content D1) the
        //    row's authorUserId — timeline-wire parity, never rendered client-side, block-action-only.
        //  - LEFT JOIN follows for `followed_by_viewer` (post-detail-follow-and-self-avatar D1): PK-scoped
        //    (follower_id, followee_id) on the RESOLVED p.author_id, so <=1 match and no follow signal for
        //    a post that does not resolve; never true on an own post (follows_no_self_follow CHECK).
        //    `author_deleted` flags a tombstoned author (V28 surfaces their posts as "Akun Dihapus"), who
        //    cannot be followed, so the route omits the follow state for them.
        val sql =
            """
            SELECT p.id,
                   p.author_id,
                   p.author_username,
                   p.author_display_name,
                   p.author_is_premium,
                   p.content,
                   p.city_name,
                   p.image_id,
                   p.created_at,
                   (pl.user_id IS NOT NULL) AS liked_by_viewer,
                   c.n AS reply_count,
                   ($VISIBLE_LIKE_COUNT_SQL p.id) AS like_count,
                   $POST_EDITED_AT_SQL AS edited_at,
                   (f.follower_id IS NOT NULL) AS followed_by_viewer,
                   p.author_deleted
              FROM (
                  (
                      SELECT p.id, p.author_id, u.username AS author_username,
                             u.display_name AS author_display_name,
                             ${premiumBadgeSql("u")} AS author_is_premium, p.content,
                             p.city_name, p.image_id, p.created_at,
                             (u.deleted_at IS NOT NULL) AS author_deleted
                        FROM visible_posts p
                        JOIN users u ON u.id = p.author_id
                       WHERE p.id = ?
                         AND p.author_id NOT IN (SELECT blocked_id FROM user_blocks WHERE blocker_id = ?)
                         AND p.author_id NOT IN (SELECT blocker_id FROM user_blocks WHERE blocked_id = ?)
                  )
                  UNION ALL
                  (
                      SELECT p.id, p.author_id, u.username AS author_username,
                             u.display_name AS author_display_name,
                             ${premiumBadgeSql("u")} AS author_is_premium, p.content,
                             p.city_name, p.image_id, p.created_at,
                             (u.deleted_at IS NOT NULL) AS author_deleted
                        FROM posts p
                        JOIN users u ON u.id = p.author_id
                       WHERE p.id = ?
                         AND p.author_id = ?
                         AND p.deleted_at IS NULL
                  )
                  LIMIT 1
              ) p
              LEFT JOIN post_likes pl ON pl.post_id = p.id AND pl.user_id = ?
              LEFT JOIN follows f ON f.follower_id = ? AND f.followee_id = p.author_id
              LEFT JOIN LATERAL (
                  SELECT COUNT(*) AS n
                    FROM post_replies pr
                    JOIN visible_users vu ON vu.id = pr.author_id
                   WHERE pr.post_id = p.id
                     AND pr.deleted_at IS NULL
              ) c ON TRUE
            """.trimIndent()
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                var i = 1
                ps.setObject(i++, postId) // visible arm: p.id = ?
                ps.setObject(i++, viewerId) // blocker_id = ?
                ps.setObject(i++, viewerId) // blocked_id = ?
                ps.setObject(i++, postId) // self arm: p.id = ?
                ps.setObject(i++, viewerId) // self arm: p.author_id = ?
                ps.setObject(i++, viewerId) // pl.user_id = ?
                ps.setObject(i, viewerId) // f.follower_id = ?
                ps.executeQuery().use { rs ->
                    return if (rs.next()) {
                        val authorId = rs.getObject("author_id", UUID::class.java)
                        SinglePostRow(
                            id = rs.getObject("id", UUID::class.java),
                            // author_id backs the per-viewer authorship flag AND (as of
                            // mobile-block-from-content) the authorUserId wire field — timeline-wire
                            // parity, never rendered client-side, block-action-only (design D1).
                            isAuthor = authorId == viewerId,
                            authorUserId = authorId,
                            authorUsername = rs.getString("author_username"),
                            authorDisplayName = rs.getString("author_display_name"),
                            authorIsPremium = rs.getBoolean("author_is_premium"),
                            content = rs.getString("content"),
                            cityName = rs.getString("city_name"),
                            imageId = rs.getString("image_id"),
                            createdAt = rs.getTimestamp("created_at").toInstant(),
                            likedByViewer = rs.getBoolean("liked_by_viewer"),
                            replyCount = rs.getInt("reply_count"),
                            likeCount = rs.getLong("like_count"),
                            editedAt = rs.getTimestamp("edited_at")?.toInstant(),
                            followedByViewer = rs.getBoolean("followed_by_viewer"),
                            authorDeleted = rs.getBoolean("author_deleted"),
                        )
                    } else {
                        null
                    }
                }
            }
        }
    }

    override fun findVisibleReplyParentId(
        viewerId: UUID,
        replyId: UUID,
    ): UUID? {
        // Reply gate for the reply-target deep-link: the JdbcPostReplyRepository.listByPost predicate set,
        // keyed on pr.id instead of pr.post_id (one literal, so BlockExclusionJoinRule sees all four tokens):
        //  - deleted_at IS NULL (excludes every soft-deleted reply, the viewer's own included);
        //  - LEFT JOIN visible_users + (vu.id IS NOT NULL OR author = viewer): shadow-ban exclusion with the
        //    own-reply bypass;
        //  - (is_auto_hidden = FALSE OR author = viewer): the auto-hide own-reply bypass. The post_auto_hidden
        //    recipient IS the hidden reply's author, so this arm is the main case;
        //  - bidirectional user_blocks NOT-IN on the reply author.
        // Only post_id is projected; the parent is then read via findById (its own visible_posts gate).
        val sql =
            """
            SELECT pr.post_id
              FROM post_replies pr
              LEFT JOIN visible_users vu ON vu.id = pr.author_id
             WHERE pr.id = ?
               AND pr.deleted_at IS NULL
               AND (vu.id IS NOT NULL OR pr.author_id = ?)
               AND (pr.is_auto_hidden = FALSE OR pr.author_id = ?)
               AND pr.author_id NOT IN (SELECT blocked_id FROM user_blocks WHERE blocker_id = ?)
               AND pr.author_id NOT IN (SELECT blocker_id FROM user_blocks WHERE blocked_id = ?)
            """.trimIndent()
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                ps.setObject(1, replyId)
                ps.setObject(2, viewerId) // shadow-ban own-reply bypass
                ps.setObject(3, viewerId) // auto-hide own-reply bypass
                ps.setObject(4, viewerId) // blocker_id direction
                ps.setObject(5, viewerId) // blocked_id direction
                ps.executeQuery().use { rs ->
                    return if (rs.next()) rs.getObject("post_id", UUID::class.java) else null
                }
            }
        }
    }
}
