package id.nearyou.app.user

import id.nearyou.app.core.domain.lint.AllowMissingBlockJoin
import id.nearyou.app.core.domain.lint.AllowRawPostsRead
import id.nearyou.app.infra.repo.effectivePrivateSql
import id.nearyou.data.repository.UserProfileReader
import id.nearyou.data.repository.UserProfileRow
import java.sql.ResultSet
import java.util.UUID
import javax.sql.DataSource

/**
 * Production [UserProfileReader] for `GET /api/v1/users/{user_id}`.
 *
 * Two read paths (design D5):
 *  - **Self** (`targetId == viewerId`): reads raw `users` on the own-content path so a
 *    shadow-banned viewer still sees their own profile (`visible_users` would filter the row and
 *    404 the viewer's own profile). Projects the self-only effective-private `is_private` and
 *    `username_last_changed_at`.
 *    `followed_by_viewer` is forced `false` (you cannot follow yourself), and no `user_blocks`
 *    predicate is applied (you cannot block yourself).
 *  - **Other** (`targetId != viewerId`): reads `visible_users` (shadow-ban + soft-delete safe) and
 *    folds in a bidirectional `user_blocks` exclusion (design D4). The self-only field is not
 *    selected → `null`. An absent row (unknown / soft-deleted / shadow-banned / blocked-either-
 *    direction) returns `null`, which the route maps to one constant `404 user_not_found`.
 *
 * `followerCount` / `followingCount` are RAW totals (design D1) — NOT viewer-block-filtered, unlike
 * the `/followers` `/following` list endpoints. `isPremium` is `subscription_status = 'premium_active'`
 * only; the effective-private premium-set additionally includes `premium_billing_retry` — the two
 * are deliberately different (design D2).
 */
class JdbcUserProfileReader(
    private val dataSource: DataSource,
) : UserProfileReader {
    override fun readProfile(
        viewerId: UUID,
        targetId: UUID,
    ): UserProfileRow? =
        if (targetId == viewerId) {
            readSelfProfile(viewerId)
        } else {
            readOtherProfile(viewerId = viewerId, targetId = targetId)
        }

    /**
     * Self read of raw `users` (own-content path). The raw-`users` allowlist annotation lives on the
     * [SQL_SELF] property where the SQL literal is declared (the `BlockExclusionJoinRule` walks up
     * from the string literal, so it must find the annotation on an enclosing declaration of that
     * literal — annotating this function would not cover the companion-object constant).
     */
    private fun readSelfProfile(viewerId: UUID): UserProfileRow? {
        dataSource.connection.use { conn ->
            conn.prepareStatement(SQL_SELF).use { ps ->
                ps.setObject(1, viewerId)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) return null
                    return rs.toRow(isSelf = true)
                }
            }
        }
    }

    private fun readOtherProfile(
        viewerId: UUID,
        targetId: UUID,
    ): UserProfileRow? {
        dataSource.connection.use { conn ->
            conn.prepareStatement(SQL_OTHER).use { ps ->
                // followed_by_viewer EXISTS subquery
                ps.setObject(1, viewerId)
                // location_city (personCitySql): the follow gate, then both block sides
                ps.setObject(2, viewerId)
                ps.setObject(3, viewerId)
                ps.setObject(4, viewerId)
                // target id
                ps.setObject(5, targetId)
                // bidirectional user_blocks exclusion (viewer->target OR target->viewer)
                ps.setObject(6, viewerId)
                ps.setObject(7, targetId)
                ps.setObject(8, targetId)
                ps.setObject(9, viewerId)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) return null
                    return rs.toRow(isSelf = false)
                }
            }
        }
    }

    /**
     * Map the current result-set row to a [UserProfileRow]. On the self read the self-only columns
     * `is_private` / `username_last_changed_at` are present and projected; on the other read they are
     * absent and forced to `null`, and `followed_by_viewer` is read from the EXISTS projection.
     */
    private fun ResultSet.toRow(isSelf: Boolean): UserProfileRow =
        UserProfileRow(
            userId = getObject("id", UUID::class.java),
            username = getString("username"),
            displayName = getString("display_name"),
            bio = getString("bio"),
            followerCount = getLong("follower_count"),
            followingCount = getLong("following_count"),
            followedByViewer = if (isSelf) false else getBoolean("followed_by_viewer"),
            isPremium = getBoolean("is_premium"),
            isPrivate = if (isSelf) getBoolean("is_private") else null,
            usernameLastChangedAt = if (isSelf) getTimestamp("username_last_changed_at")?.toInstant() else null,
            postCount = getLong("post_count"),
            // users.created_at is nullable in V2 (DEFAULT NOW(), no NOT NULL).
            joinedAt = getTimestamp("joined_at")?.toInstant(),
            locationCity = getString("location_city"),
        )

    private companion object {
        /**
         * Self read — raw `users` (own-content path, no shadow-ban filter, no block predicate).
         * Projects the canonical effective-private `is_private` (`docs/05-Implementation.md`
         * § Effective private): the `private_profile_opt_in` term is gated on the premium-status
         * conjunct (a Free user with a stale opt-in is NOT effectively private), OR the 72h
         * privacy-flip grace short-circuit (`privacy_flip_scheduled_at` in the future —
         * forward-looking plumbing; the populating worker is DESIGN-status). Also projects the raw
         * `username_last_changed_at` (self-only; the client's proactive username cooldown + "previously
         * customized" signal — read only, the username write allowlist is untouched).
         *
         * Allowlisted from `BlockExclusionJoinRule`: `users` is in the rule's `PROTECTED_TABLE_PATTERN`,
         * but a self read needs no `user_blocks` predicate (you cannot block yourself) and MUST NOT be
         * shadow-ban-filtered (a shadow-banned viewer must still see their own profile). Precedent:
         * `JdbcActorUsernameLookup`.
         *
         * `profile-post-tabs`: `post_count` / `location_city` read the caller's own non-deleted raw `posts`
         * (the own-content path, so an auto-hidden post counts for its author and a shadow-banned caller still
         * sees theirs), matching the own post list. `is_private` is the shared effective-private fragment.
         */
        @AllowMissingBlockJoin(
            "own-profile-read: self read of raw users — a shadow-banned viewer must see their own " +
                "profile; no block predicate because you cannot block yourself",
        )
        @AllowRawPostsRead(
            "own-profile-read: post_count / location_city over the caller's own raw posts (author_id = u.id, " +
                "deleted_at IS NULL) — the own-content path the caller's own post list uses",
        )
        val SQL_SELF =
            """
            SELECT u.id,
                   u.username,
                   u.display_name,
                   u.bio,
                   (SELECT COUNT(*) FROM follows WHERE followee_id = u.id) AS follower_count,
                   (SELECT COUNT(*) FROM follows WHERE follower_id = u.id) AS following_count,
                   (u.subscription_status = 'premium_active') AS is_premium,
                   ${effectivePrivateSql("u")} AS is_private,
                   u.username_last_changed_at,
                   (SELECT COUNT(*) FROM posts sp WHERE sp.author_id = u.id AND sp.deleted_at IS NULL) AS post_count,
                   u.created_at AS joined_at,
                   (SELECT NULLIF(sp.city_name, '')
                      FROM posts sp
                     WHERE sp.author_id = u.id AND sp.deleted_at IS NULL
                     ORDER BY sp.created_at DESC, sp.id DESC
                     LIMIT 1) AS location_city
              FROM users u
             WHERE u.id = ?
            """.trimIndent()

        /**
         * Other-user read — `visible_users` (shadow-ban + soft-delete safe) with the bidirectional
         * `user_blocks` exclusion folded in (design D4). The directional-fragment form matches
         * `ChatRepository.isBlockedBidirectional`. NOTE this predicate is a CORRECTNESS guardrail,
         * not a lint one — `visible_users` does not match `BlockExclusionJoinRule`'s pattern, so the
         * both-direction 404 tests are the real guardrail.
         *
         * `profile-post-tabs`: `post_count` and `location_city` read the same `visible_posts` set the post list
         * shows. The count is viewer-independent; the location is [personCitySql], shared with the chat thread
         * header, so the header never reveals a location the list hides.
         */
        val SQL_OTHER =
            """
            SELECT vu.id,
                   vu.username,
                   vu.display_name,
                   vu.bio,
                   (SELECT COUNT(*) FROM follows WHERE followee_id = vu.id) AS follower_count,
                   (SELECT COUNT(*) FROM follows WHERE follower_id = vu.id) AS following_count,
                   EXISTS (SELECT 1 FROM follows WHERE follower_id = ? AND followee_id = vu.id) AS followed_by_viewer,
                   (vu.subscription_status = 'premium_active') AS is_premium,
                   (SELECT COUNT(*) FROM visible_posts vp WHERE vp.author_id = vu.id) AS post_count,
                   vu.created_at AS joined_at,
                   ${personCitySql(personId = "vu.id", viewerId = "?")} AS location_city
              FROM visible_users vu
             WHERE vu.id = ?
               AND NOT EXISTS (
                   SELECT 1 FROM user_blocks
                    WHERE (blocker_id = ? AND blocked_id = ?)
                       OR (blocker_id = ? AND blocked_id = ?)
               )
            """.trimIndent()
    }
}

private val CITY_SQL_ARG = Regex("^(\\?|[a-z][a-z0-9_]*\\.[a-z][a-z0-9_]*)$")

/**
 * A person's city as the profile header and the chat thread header show it (`user-profile-read`, `chat-conversations`
 * § "Partner city on the by-id read"): the non-empty `city_name` of their newest post in `visible_posts`, or NULL when
 * they are hidden or deleted (no `visible_users` row), when a `user_blocks` row exists either way, or when they are
 * effectively private and the viewer does not follow them. A place name only, never a coordinate or a distance: the
 * operator-accepted exception to "non-admin reads use `display_location` only" (`openspec/project.md`).
 *
 * The lookup and the block check live inside, so no caller can leave either out. [personId] and [viewerId] are SQL
 * expressions fixed at the call site, `?` or `alias.column`, checked so nothing else is ever spliced in. A `?`
 * viewer is bound three times, in this order: the follow gate, then both block sides.
 */
internal fun personCitySql(
    personId: String,
    viewerId: String,
): String {
    require(CITY_SQL_ARG.matches(personId)) { "not a ? or alias.column: $personId" }
    require(CITY_SQL_ARG.matches(viewerId)) { "not a ? or alias.column: $viewerId" }
    val sql =
        """
        (SELECT CASE
                    WHEN ${effectivePrivateSql("city_u")}
                         AND NOT EXISTS (SELECT 1 FROM follows city_f
                                          WHERE city_f.follower_id = $viewerId AND city_f.followee_id = city_u.id)
                    THEN NULL
                    ELSE (SELECT NULLIF(city_p.city_name, '')
                            FROM visible_posts city_p
                           WHERE city_p.author_id = city_u.id
                           ORDER BY city_p.created_at DESC, city_p.id DESC
                           LIMIT 1)
                END
           FROM visible_users city_u
          WHERE city_u.id = $personId
            AND NOT EXISTS (SELECT 1 FROM user_blocks city_b
                             WHERE (city_b.blocker_id = $viewerId AND city_b.blocked_id = city_u.id)
                                OR (city_b.blocker_id = city_u.id AND city_b.blocked_id = $viewerId)))
        """.trimIndent()
    return sql
}
