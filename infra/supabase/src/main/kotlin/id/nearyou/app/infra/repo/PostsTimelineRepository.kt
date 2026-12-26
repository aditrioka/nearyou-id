package id.nearyou.app.infra.repo

import java.time.Instant
import java.util.UUID

data class TimelineRow(
    val id: UUID,
    val authorId: UUID,
    // Author display identity (NOT NULL since V2): visible_users on the visible arm; raw
    // users on the own-content self arm, whose rows are always the viewer's own
    // (shadow-ban-feed-self-visibility).
    val authorUsername: String,
    val authorDisplayName: String,
    // Whether the author shows the Premium badge, via [premiumBadgeSql]. No default, so no mapper can forget it.
    val authorIsPremium: Boolean,
    val content: String,
    val distanceMeters: Double,
    val createdAt: Instant,
    val likedByViewer: Boolean,
    val replyCount: Int,
    // The public like count, via [VISIBLE_LIKE_COUNT_SQL]. No default, so no mapper can forget it.
    val likeCount: Long,
    val cityName: String? = null,
    // Author's effective hide-distance preference, projected from the per-arm author join
    // (hide-distance capability): `hide_distance_opt_in AND subscription_status IN
    // ('premium_active','premium_billing_retry')`. Defaulted FALSE so Following/Global rows
    // (which carry no distance) and existing constructors are unaffected. Combined with the
    // viewer's preference by `effectiveDistanceMeters` to decide Nearby distance suppression.
    val authorHidesDistance: Boolean = false,
    // Cloudflare image id of an attached image (`posts.image_id`), or null for a text-only post
    // (image-attached-posts). Projected in BOTH UNION arms (visible + own-content self arm) so an
    // author's own image surfaces on their self-arm read. Defaulted null so existing constructors
    // are unaffected. The route maps this to the public delivery URL via the shared builder; the
    // raw id never reaches the wire.
    val imageId: String? = null,
    // The post's most recent `post_edits.edited_at` (timeline-card-edited-badge), or null when never edited.
    // Projected via [POST_EDITED_AT_SQL]; defaulted null so existing constructors are unaffected.
    val editedAt: Instant? = null,
)

/**
 * The ONE "is this post edited" source (timeline-card-edited-badge, design D2): the most recent
 * `post_edits.edited_at` for the outer row aliased `p`, or NULL when the post was never edited. Every query
 * that feeds the shared post card (Nearby / Following / Global, the profile lists) and the post-detail read
 * (`single-post-read`) projects it as `$POST_EDITED_AT_SQL AS edited_at`, so a card and its detail never
 * disagree. Keyed on the already-resolved row, so a post hidden from the viewer yields no edit signal. Never
 * `posts.updated_at` (not a reliable edited signal). The MAX is a one-row probe on a `post_id`-leading
 * `post_edits` index, pinned by `PostEditedAtIndexTest`. `post_edits` matches neither raw-read lint rule.
 */
const val POST_EDITED_AT_SQL: String = "(SELECT MAX(pe.edited_at) FROM post_edits pe WHERE pe.post_id = p.id)"

/**
 * The ONE public like count (`post-likes` § "Post reads carry the public like count"), without the post id it
 * counts for: `GET /likes/count` appends `?`, and every post read projects `($VISIBLE_LIKE_COUNT_SQL p.id) AS
 * like_count` in its outer select. Likes by shadow-banned and deleted accounts do not count. Viewer blocks are
 * deliberately NOT applied: a number that changes with the reader's block list would give that list away.
 *
 * ponytail: counted at read time, one index range per listed post. If pages of very popular posts get slow, the
 * next step is a stored counter on `posts`, which must then also follow shadow bans and account deletions.
 */
const val VISIBLE_LIKE_COUNT_SQL: String =
    "SELECT COUNT(*) FROM post_likes pl JOIN visible_users vu ON vu.id = pl.user_id WHERE pl.post_id ="

/**
 * A post's approximate position (nearby-approximate-post-position): `display_location` on a 0.01 degree grid, a
 * cell of about 1.1 km in Indonesia. It is the only post position Nearby filters on and measures from.
 */
const val APPROXIMATE_LOCATION_SQL: String = "ST_SnapToGrid(p.display_location::geometry, 0.01)::geography"

/**
 * The Nearby radius filter for the row aliased `p`, shared by both arms of the query. Binds, in order:
 * lng, lat, radius, lng, lat, radius.
 *
 * The second condition decides: the approximate position is within the radius. The first is only there for the
 * index, because an index on `display_location` cannot serve a rounded position. It is a box that always contains
 * every row the second one keeps: rounding moves a point by at most 785 m, so 800 m is added to the radius, and a
 * degree is never shorter than 108 km up to 12 degrees of latitude.
 *
 * A box operator and not `ST_DWithin`, because PostGIS gives it a realistic row estimate. With `ST_DWithin` the
 * planner expects a handful of rows in a busy area and can pick a join order that takes seconds (issue #717).
 * The estimate needs the bound values, so it relies on `prepareThreshold=0` (`DataSourceFactory`).
 */
const val WITHIN_RADIUS_SQL: String =
    "p.display_location && ST_Expand(ST_SetSRID(ST_MakePoint(?, ?), 4326), (? + 800) / 108000.0)::geography " +
        "AND ST_Distance($APPROXIMATE_LOCATION_SQL, ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography) <= ?"

interface PostsTimelineRepository {
    /**
     * Canonical Nearby query — returns up to [limit] rows whose approximate position
     * ([APPROXIMATE_LOCATION_SQL]) is within [radiusMeters] of the viewer: `visible_posts`
     * with bidirectional `user_blocks` exclusion for everyone else's posts, UNION ALL'd with the viewer's own-content self arm
     * (shadow-ban-feed-self-visibility — a shadow-banned author still sees their own
     * posts). An effectively private author's posts are listed only to their followers.
     * Keyset on `(created_at DESC, id DESC)`.
     */
    fun nearby(
        viewerId: UUID,
        viewerLat: Double,
        viewerLng: Double,
        radiusMeters: Int,
        cursorCreatedAt: Instant?,
        cursorPostId: UUID?,
        limit: Int,
    ): List<TimelineRow>
}
