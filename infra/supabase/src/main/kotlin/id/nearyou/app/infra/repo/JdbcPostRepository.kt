package id.nearyou.app.infra.repo

import id.nearyou.app.core.domain.lint.AllowContentWriteWithoutModeration
import id.nearyou.app.core.domain.lint.AllowMissingBlockJoin
import id.nearyou.app.core.domain.lint.AllowRawPostsRead
import java.nio.ByteBuffer
import java.sql.Connection
import java.util.UUID

class JdbcPostRepository : PostRepository {
    // CreatePostService runs TextModerator.moderate() before invoking this sink
    // (PostCreationModerationIntegrationTest pins the call order).
    @AllowContentWriteWithoutModeration("service_layer_moderated")
    override fun create(
        conn: Connection,
        row: NewPostRow,
    ): UUID {
        // Single-statement INSERT writes both geographies — the author's-own-content
        // INSERT path; no `FROM posts` here so the raw-posts lint rule does not fire.
        conn.prepareStatement(
            """
            INSERT INTO posts (
                id, author_id, content,
                display_location,
                actual_location,
                image_id
            ) VALUES (
                ?, ?, ?,
                ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography,
                ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography,
                ?
            )
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, row.id)
            ps.setObject(2, row.authorId)
            ps.setString(3, row.content)
            // ST_MakePoint takes (x = longitude, y = latitude)
            ps.setDouble(4, row.displayLng)
            ps.setDouble(5, row.displayLat)
            ps.setDouble(6, row.actualLng)
            ps.setDouble(7, row.actualLat)
            // Nullable Cloudflare image id; setString(null) writes SQL NULL (text-only post).
            ps.setString(8, row.imageId)
            ps.executeUpdate()
        }
        return row.id
    }

    // Oldest first, so later posts never change the answer. The comparison uses display_location only.
    // The new post stores what this returns, so it must be exact. float8send gives the 8 bytes of the double. As text,
    // a server with extra_float_digits = 0, as the staging database has, rounds it to 15 digits.
    // ponytail: the cost grows with all posts around the position, not with the author's. If a spot gets very busy,
    // add an index on author_id that includes deleted rows (posts_author_idx leaves them out).
    @AllowRawPostsRead(
        "place lookup: scoped to author_id = :uid (the caller's own posts); deleted and hidden posts count, and " +
            "visible_posts leaves them out. Nothing is returned to the client",
    )
    @AllowMissingBlockJoin(
        "place lookup: scoped to author_id = :uid (the caller's own posts); block exclusion is meaningless on one's own content",
    )
    override fun findPlacePosition(
        conn: Connection,
        authorId: UUID,
        lat: Double,
        lng: Double,
        withinMeters: Double,
    ): ShownPosition? =
        conn.prepareStatement(
            """
            SELECT float8send(ST_Y(display_location::geometry)) AS lat,
                   float8send(ST_X(display_location::geometry)) AS lng
              FROM posts
             WHERE author_id = ?
               AND ST_DWithin(display_location, ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography, ?)
             ORDER BY created_at, id
             LIMIT 1
            """.trimIndent(),
        ).use { ps ->
            ps.queryTimeout = QUERY_TIMEOUT_SECONDS
            ps.setObject(1, authorId)
            ps.setDouble(2, lng)
            ps.setDouble(3, lat)
            ps.setDouble(4, withinMeters)
            ps.executeQuery().use { rs ->
                if (rs.next()) {
                    ShownPosition(
                        lat = ByteBuffer.wrap(rs.getBytes("lat")).double,
                        lng = ByteBuffer.wrap(rs.getBytes("lng")).double,
                    )
                } else {
                    null
                }
            }
        }

    // The edit `FOR UPDATE` read is scoped to the caller's OWN post
    // (author_id = :uid) — a self-content read. RawFromPostsRule: the author editing
    // their own post legitimately reads raw `posts` (shadow-ban filtering would hide
    // an author's own row, and the locked row feeds the snapshot of `actual_location`,
    // which `visible_posts` does not expose). BlockExclusionJoinRule: no block/shadow-
    // ban filtering is meaningful — a user cannot block themselves; the row is theirs.
    @AllowRawPostsRead(
        "edit select-for-edit: scoped to author_id = :uid (the caller's own post); raw " +
            "posts is required because actual_location (not exposed by visible_posts) is " +
            "snapshotted, and an author must be able to edit their own post even if shadow-banned",
    )
    @AllowMissingBlockJoin(
        "self-content edit: the row is scoped to author_id = :uid (the caller's own post); " +
            "block exclusion is meaningless on one's own content (a user cannot block themselves)",
    )
    override fun selectForEdit(
        conn: Connection,
        postId: UUID,
        authorId: UUID,
    ): LockedPostForEdit? {
        // docs/05 § Transactional Atomicity (verbatim): lock the author's own,
        // in-window, non-deleted post. A 0-row result is disambiguated by
        // eligibilityForEdit (design D7).
        conn.prepareStatement(
            """
            SELECT id, content, actual_location, author_id
              FROM posts
             WHERE id = ?
               AND author_id = ?
               AND created_at > NOW() - INTERVAL '30 minutes'
               AND deleted_at IS NULL
             FOR UPDATE
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, postId)
            ps.setObject(2, authorId)
            ps.executeQuery().use { rs ->
                if (!rs.next()) return null
                return LockedPostForEdit(
                    id = rs.getObject("id", UUID::class.java),
                    content = rs.getString("content"),
                    authorId = rs.getObject("author_id", UUID::class.java),
                )
            }
        }
    }

    // Author-scoped disambiguation read (design D7) — scoped to author_id = :uid (the
    // caller's own post), so it can never reveal another user's post. Returns ONLY
    // created_at + deleted_at (no content / no location surface). Same self-content
    // rationale as selectForEdit for both lint rules.
    @AllowRawPostsRead(
        "edit disambiguation: scoped to author_id = :uid (the caller's own post); reads only " +
            "created_at + deleted_at (no content surface) to tell window-expired (409) from a " +
            "uniform 404 without leaking another user's post existence (design D7)",
    )
    @AllowMissingBlockJoin(
        "self-content edit disambiguation: scoped to author_id = :uid; block exclusion is " +
            "meaningless on one's own post and this read returns no content surface",
    )
    override fun eligibilityForEdit(
        conn: Connection,
        postId: UUID,
        authorId: UUID,
    ): PostEditEligibility? {
        conn.prepareStatement(
            "SELECT created_at, deleted_at FROM posts WHERE id = ? AND author_id = ?",
        ).use { ps ->
            ps.setObject(1, postId)
            ps.setObject(2, authorId)
            ps.executeQuery().use { rs ->
                if (!rs.next()) return null
                return PostEditEligibility(
                    createdAt = rs.getTimestamp("created_at").toInstant(),
                    softDeleted = rs.getTimestamp("deleted_at") != null,
                )
            }
        }
    }

    // INSERT ... SELECT copies the post's pre-edit content + actual_location + author
    // into post_edits (docs/05 § Transactional Atomicity, verbatim). The SELECT arm is
    // scoped to id = :post_id — the row is already locked FOR UPDATE by selectForEdit
    // earlier in the same transaction (the caller's own post). RawFromPostsRule needs
    // the annotation because of the `FROM posts`; no block join (self-content, locked
    // row). No content moderation annotation: this writes into post_edits (a snapshot
    // of already-live, already-moderated content), NOT into posts.content, so
    // ContentWriteRequiresModerationRule does not apply.
    @AllowRawPostsRead(
        "edit snapshot INSERT...SELECT: copies the author's own (already locked FOR UPDATE) " +
            "post's content + actual_location into post_edits; scoped to id = :post_id, the " +
            "caller's own row",
    )
    @AllowMissingBlockJoin(
        "self-content edit snapshot: scoped to id = :post_id, the author's own row already " +
            "locked FOR UPDATE; block exclusion is meaningless on one's own content",
    )
    override fun insertEditSnapshot(
        conn: Connection,
        postId: UUID,
    ) {
        conn.prepareStatement(
            """
            INSERT INTO post_edits (post_id, content_snapshot, location_snapshot, edited_at, edited_by)
            SELECT id, content, actual_location, clock_timestamp(), author_id
              FROM posts
             WHERE id = ?
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, postId)
            ps.executeUpdate()
        }
    }

    // PostEditService runs TextModerator.moderate() before invoking this sink
    // (PostEditLayer3DispatchCallSiteTest pins the call order) — same service-layer
    // moderation contract as the create path.
    @AllowContentWriteWithoutModeration("service_layer_moderated")
    override fun updateContent(
        conn: Connection,
        postId: UUID,
        newContent: String,
    ) {
        // No `FROM posts` (UPDATE target table only) — the raw-posts lint rule does
        // not fire on this literal.
        conn.prepareStatement(
            "UPDATE posts SET content = ?, updated_at = NOW() WHERE id = ?",
        ).use { ps ->
            ps.setString(1, newContent)
            ps.setObject(2, postId)
            ps.executeUpdate()
        }
    }

    // Author-scoped UPDATE only (no `FROM posts`) — the raw-posts lint rule does not
    // fire. The `deleted_at IS NULL` guard keeps the first delete timestamp on a repeat.
    override fun softDeleteOwn(
        conn: Connection,
        postId: UUID,
        authorId: UUID,
    ): Boolean =
        conn.prepareStatement(
            "UPDATE posts SET deleted_at = NOW() WHERE id = ? AND author_id = ? AND deleted_at IS NULL",
        ).use { ps ->
            ps.setObject(1, postId)
            ps.setObject(2, authorId)
            ps.executeUpdate() == 1
        }
}
