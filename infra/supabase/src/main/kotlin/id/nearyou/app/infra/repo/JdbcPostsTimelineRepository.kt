package id.nearyou.app.infra.repo

import id.nearyou.app.core.domain.lint.AllowRawPostsRead
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

class JdbcPostsTimelineRepository(
    private val dataSource: DataSource,
) : PostsTimelineRepository {
    @AllowRawPostsRead(
        "own-content self-arm (shadow-ban-feed-self-visibility): the raw posts read is scoped to " +
            "author_id = :viewer so a shadow-banned author keeps seeing their own posts in Nearby; " +
            "every other row comes from the visible_posts arm. Both arms join raw `users` for the " +
            "author identity, shadow-ban-safe because visible_posts already excludes those authors",
    )
    override fun nearby(
        viewerId: UUID,
        viewerLat: Double,
        viewerLng: Double,
        radiusMeters: Int,
        cursorCreatedAt: Instant?,
        cursorPostId: UUID?,
        limit: Int,
    ): List<TimelineRow> {
        // Canonical Nearby query per docs/05-Implementation.md § Timeline Implementation —
        // viewer-aware two-arm UNION ALL since shadow-ban-feed-self-visibility:
        // - Visible arm: FROM visible_posts (auto-hide + post-soft-delete + author shadow-ban
        //   via the V24 view; V24 surfaces tombstoned authors) restricted to author_id <> :viewer,
        //   with bidirectional user_blocks exclusion (viewer-blocked authors AND
        //   authors-who-blocked-viewer both hidden). Author identity via raw `users` so a
        //   tombstoned author renders anonymized ('Akun Dihapus') — shadow-ban-safe since
        //   visible_posts already excluded shadow-banned authors (account-deletion-tombstone).
        //   Private gate: an effectively private author's posts are listed only to followers
        //   (private-profile-timeline-gate). Before the LIMIT, so a hidden post never shortens a
        //   page. Keep the uncorrelated IN: a correlated EXISTS cannot run in a parallel worker
        //   on PG16 and, with 100k posts in the radius, took 8 s instead of 0.3 s (design D3).
        // - Self arm: the docs/05 own-content exception at the feed layer — raw posts scoped to
        //   author_id = :viewer AND deleted_at IS NULL (no is_auto_hidden filter: auto-hide is
        //   transparent to the author, reply-list parity; no shadow-ban filter: self-visibility
        //   is the point; soft-deleted stays hidden). No user_blocks subqueries: the arm only
        //   returns the viewer's own rows and self-blocks are CHECK-impossible. Identity via raw
        //   users (a shadow-banned author has no visible_users row).
        // - Arms are disjoint (author_id <> :viewer on the visible arm), each parenthesized with
        //   its own keyset predicate + ORDER BY + LIMIT so each stays independently
        //   index-serviceable (V4 partial indexes / posts_author_idx) with top-N early exit; the
        //   outer query merges <= 2 * limit rows. Keyset on (created_at, id).
        // - Radius filter (WITHIN_RADIUS_SQL) and distance use the post's approximate position,
        //   derived from the display_location both arms project (spatial fuzzing invariant:
        //   display_location only, never actual_location). ST_Distance returns meters; the route
        //   rounds them (effectiveDistanceMeters). No coordinates are selected.
        // - LEFT JOIN post_likes on (post_id, :viewer) projects `liked_by_viewer`. PK on
        //   post_likes keeps at most one row per page row — cardinality unchanged.
        // - LEFT JOIN LATERAL reply-counter projects `reply_count`. One row per outer row.
        //   JOIN visible_users for shadow-ban exclusion on the reply author — INCLUDING on the
        //   viewer's own self-arm rows (counts are public and viewer-independent). Viewer-block
        //   exclusion DELIBERATELY NOT applied (per-viewer count would leak block state;
        //   post-replies-v8 design Decision 5 + spec privacy tradeoff).
        // - `edited_at` via the shared POST_EDITED_AT_SQL fragment (timeline-card-edited-badge): a
        //   one-row post_edits index probe on the merged, resolved outer row (self rows included).
        // - `like_count` via the shared VISIBLE_LIKE_COUNT_SQL constant (feed-like-count), on the same outer row:
        //   the number GET /likes/count returns, the same for every viewer.
        //
        // Lint literal-structure pin (design Decision 6): BlockExclusionJoinRule checks each
        // string template in isolation, so the self arm MUST live in this same template as the
        // four block-exclusion tokens — the conditional keyset fragment is interpolated
        // ($cursorPredicate), NOT appended as a separate literal.
        val cursorPredicate =
            if (cursorCreatedAt != null && cursorPostId != null) {
                "AND (p.created_at, p.id) < (?, ?)"
            } else {
                ""
            }
        val sql =
            """
            SELECT p.id,
                   p.author_id,
                   p.author_username,
                   p.author_display_name,
                   p.author_is_premium,
                   p.content,
                   ST_Distance($APPROXIMATE_LOCATION_SQL, ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography) AS distance_m,
                   p.city_name,
                   p.image_id,
                   p.author_hides_distance,
                   p.created_at,
                   (pl.user_id IS NOT NULL) AS liked_by_viewer,
                   c.n AS reply_count,
                   ($VISIBLE_LIKE_COUNT_SQL p.id) AS like_count,
                   $POST_EDITED_AT_SQL AS edited_at
              FROM (
                  (
                      SELECT p.id, p.author_id, u.username AS author_username,
                             u.display_name AS author_display_name,
                             ${premiumBadgeSql("u")} AS author_is_premium, p.content,
                             p.display_location, p.city_name, p.image_id, p.created_at,
                             (u.hide_distance_opt_in AND u.subscription_status IN ('premium_active', 'premium_billing_retry')) AS author_hides_distance
                        FROM visible_posts p
                        JOIN users u ON u.id = p.author_id
                       WHERE p.author_id <> ?
                         AND $WITHIN_RADIUS_SQL
                         AND p.author_id NOT IN (SELECT blocked_id FROM user_blocks WHERE blocker_id = ?)
                         AND p.author_id NOT IN (SELECT blocker_id FROM user_blocks WHERE blocked_id = ?)
                         AND (
                                 NOT ${effectivePrivateSql("u")}
                              OR p.author_id IN (SELECT followee_id FROM follows WHERE follower_id = ?)
                             )
                         $cursorPredicate
                       ORDER BY p.created_at DESC, p.id DESC
                       LIMIT ?
                  )
                  UNION ALL
                  (
                      SELECT p.id, p.author_id, u.username AS author_username,
                             u.display_name AS author_display_name,
                             ${premiumBadgeSql("u")} AS author_is_premium, p.content,
                             p.display_location, p.city_name, p.image_id, p.created_at,
                             (u.hide_distance_opt_in AND u.subscription_status IN ('premium_active', 'premium_billing_retry')) AS author_hides_distance
                        FROM posts p
                        JOIN users u ON u.id = p.author_id
                       WHERE p.author_id = ?
                         AND p.deleted_at IS NULL
                         AND $WITHIN_RADIUS_SQL
                         $cursorPredicate
                       ORDER BY p.created_at DESC, p.id DESC
                       LIMIT ?
                  )
              ) p
              LEFT JOIN post_likes pl ON pl.post_id = p.id AND pl.user_id = ?
              LEFT JOIN LATERAL (
                  SELECT COUNT(*) AS n
                    FROM post_replies pr
                    JOIN visible_users vu ON vu.id = pr.author_id
                   WHERE pr.post_id = p.id
                     AND pr.deleted_at IS NULL
              ) c ON TRUE
             ORDER BY p.created_at DESC, p.id DESC
             LIMIT ?
            """.trimIndent()
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                ps.queryTimeout = QUERY_TIMEOUT_SECONDS
                var i = 1

                fun bindRadius() =
                    repeat(2) {
                        ps.setDouble(i++, viewerLng)
                        ps.setDouble(i++, viewerLat)
                        ps.setInt(i++, radiusMeters)
                    }
                // Outer ST_Distance — ST_MakePoint(lng, lat): order matters
                ps.setDouble(i++, viewerLng)
                ps.setDouble(i++, viewerLat)
                // Visible arm
                ps.setObject(i++, viewerId) // p.author_id <> ?
                bindRadius()
                ps.setObject(i++, viewerId) // blocker_id = ?
                ps.setObject(i++, viewerId) // blocked_id = ?
                ps.setObject(i++, viewerId) // follower_id = ?
                if (cursorCreatedAt != null && cursorPostId != null) {
                    ps.setTimestamp(i++, Timestamp.from(cursorCreatedAt))
                    ps.setObject(i++, cursorPostId)
                }
                ps.setInt(i++, limit)
                // Self arm
                ps.setObject(i++, viewerId) // p.author_id = ?
                bindRadius()
                if (cursorCreatedAt != null && cursorPostId != null) {
                    ps.setTimestamp(i++, Timestamp.from(cursorCreatedAt))
                    ps.setObject(i++, cursorPostId)
                }
                ps.setInt(i++, limit)
                // Outer joins + final LIMIT
                ps.setObject(i++, viewerId) // pl.user_id = ?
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
                                distanceMeters = rs.getDouble("distance_m"),
                                createdAt = rs.getTimestamp("created_at").toInstant(),
                                likedByViewer = rs.getBoolean("liked_by_viewer"),
                                replyCount = rs.getInt("reply_count"),
                                likeCount = rs.getLong("like_count"),
                                cityName = rs.getString("city_name"),
                                authorHidesDistance = rs.getBoolean("author_hides_distance"),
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

// The driver stops a slower query, which then fails like any other server error. The limit has to stay below the
// database's log threshold for slow statements: those entries carry the bound values, and the caller's position is
// request-only (docs/07 § Log settings for the Nearby request position). JdbcPostRepository.findPlacePosition has the same limit.
internal const val QUERY_TIMEOUT_SECONDS = 5
