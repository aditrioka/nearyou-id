# nearby-timeline Specification

## Purpose

Defines the HTTP contract for `GET /api/v1/timeline/nearby` — the first read endpoint that surfaces visible, geographically-relevant posts to authenticated viewers. Specifies authentication, required query parameters, coordinate envelope and radius validation, the canonical SQL query (joining `visible_posts` with bidirectional `user_blocks` exclusion), keyset cursor format, server-side distance computation from a post's approximate position, the time limit of the query, per-page cap, response shape, and integration test coverage.

See `docs/05-Implementation.md § Timeline Implementation` for the canonical Nearby query and `docs/08-Roadmap-Risk.md` Phase 1 item 30 for cap rationale.
## Requirements
### Requirement: GET /api/v1/timeline/nearby endpoint exists

A Ktor route SHALL be registered at `GET /api/v1/timeline/nearby`. The route MUST require Bearer JWT authentication via the existing `auth-jwt` plugin; an unauthenticated request MUST receive HTTP 401 with error code `unauthenticated`. The route handler MUST live under `backend/ktor/src/main/kotlin/id/nearyou/app/timeline/`.

#### Scenario: Unauthenticated rejected
- **WHEN** `GET /api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=1000` is called with no `Authorization` header
- **THEN** the response is HTTP 401 with `error.code = "unauthenticated"`

#### Scenario: Authenticated routed to handler
- **WHEN** the same request is made with a valid Bearer JWT
- **THEN** the request reaches the handler (HTTP status is not 401)

### Requirement: Required query parameters

The endpoint SHALL require `lat`, `lng`, and `radius_m` as query parameters. Missing or non-numeric values MUST yield HTTP 400 with error code `invalid_request`. The `cursor` parameter is optional; if absent, the endpoint returns the first page.

#### Scenario: Missing lat rejected
- **WHEN** the request omits `lat`
- **THEN** the response is HTTP 400 with `error.code = "invalid_request"`

#### Scenario: Non-numeric radius rejected
- **WHEN** `radius_m=abc`
- **THEN** the response is HTTP 400 with `error.code = "invalid_request"`

### Requirement: Coordinate envelope check (reuses post-creation guard)

The endpoint SHALL reject requests where `lat` is outside `[-11.0, 6.5]` or `lng` is outside `[94.0, 142.0]` with HTTP 400 code `location_out_of_bounds`. This MUST use the same envelope and error code as `post-creation`'s envelope check.

#### Scenario: Out-of-envelope rejected
- **WHEN** the request has `lat=10.0, lng=120.0`
- **THEN** the response is HTTP 400 with `error.code = "location_out_of_bounds"` AND no DB query executes

### Requirement: Radius bounds

`radius_m` SHALL be validated against the **discrete allowed set** `{10000, 20000, 50000, 100000}` (the 10 / 20 / 50 / 100 km filter positions per `docs/02-Product.md` § Nearby Timeline). A value not in this set — whether out of range or an in-range non-member (e.g. `15000`, `30000`) — MUST yield HTTP 400 with error code `radius_out_of_bounds`. This narrows the prior continuous `[100, 50000]` contract; the 100 km position is now valid and intermediate values are now rejected (no shipped client sends a non-member value).

#### Scenario: Radius below the set rejected
- **WHEN** `radius_m=50`
- **THEN** the response is HTTP 400 with `error.code = "radius_out_of_bounds"`

#### Scenario: In-range non-member rejected
- **WHEN** `radius_m=15000`
- **THEN** the response is HTTP 400 with `error.code = "radius_out_of_bounds"`

#### Scenario: Above the set rejected
- **WHEN** `radius_m=200000`
- **THEN** the response is HTTP 400 with `error.code = "radius_out_of_bounds"`

#### Scenario: Each set member is accepted for radius bounds
- **WHEN** `radius_m` is `10000`, `20000`, `50000`, or `100000` (from a Premium caller)
- **THEN** the request is not rejected for radius bounds (HTTP is not 400 `radius_out_of_bounds`)

### Requirement: Canonical query joins visible_posts and excludes blocks bidirectionally

The endpoint's data query SHALL be the canonical Nearby query from `docs/05-Implementation.md` § Timeline Implementation. As of `shadow-ban-feed-self-visibility`, the canonical shape is a viewer-aware `UNION ALL` of two arms inside a derived table, with the V7/V8 projection joins applied OUTSIDE the union:

- **Visible arm** (everyone else's posts): `FROM visible_posts` (NOT `FROM posts`) restricted to `p.author_id <> :viewer`, with the radius filter (§ "Nearby uses a post's approximate position"), AND two NOT-IN subqueries excluding `user_blocks` rows in BOTH directions:
  - `author_id NOT IN (SELECT blocked_id FROM user_blocks WHERE blocker_id = :viewer)` (viewer-blocked authors hidden)
  - `author_id NOT IN (SELECT blocker_id FROM user_blocks WHERE blocked_id = :viewer)` (authors-who-blocked-viewer hidden)
- **Private gate (visible arm).** A post whose author is effectively private SHALL be listed only when the viewer follows that author: `NOT <effective private> OR p.author_id IN (SELECT followee_id FROM follows WHERE follower_id = :viewer)`.
  - "Effectively private" SHALL come from the shared `effectivePrivateSql` fragment over the arm's `users` row, so it covers the Premium opt-in and the 72-hour window after Premium ends (`private-profile`). The query MUST NOT carry its own copy of the formula.
  - The gate SHALL sit inside the visible arm, before that arm's `LIMIT`, so hidden posts never shorten a page or end paging early.
  - The self arm carries no gate: the author always sees their own posts.
- **Self arm** (the viewer's own posts — the docs/05 own-content exception applied at the feed layer): `FROM posts` with `p.author_id = :viewer AND p.deleted_at IS NULL` and the SAME radius filter. The self arm MUST NOT filter `is_auto_hidden` (the author sees their own auto-hidden posts — the same author bypass the reply-list query has carried since V8) and MUST NOT filter the author's `users.is_shadow_banned` (self-visibility for shadow-banned authors is the purpose of the arm). The self arm MUST keep `deleted_at IS NULL` — the author does NOT regain visibility of their own soft-deleted posts. The self arm carries NO `user_blocks` subqueries: it only ever returns rows authored by the viewer, and self-blocks are impossible (`user_blocks` CHECK).
- The two arms MUST be disjoint (`author_id <> :viewer` on the visible arm) so `UNION ALL` cannot duplicate a row. Each arm MUST be parenthesized and carry its own keyset predicate `(p.created_at, p.id) < (:c, :i)` (omitted on the first page), its own `ORDER BY p.created_at DESC, p.id DESC`, and its own `LIMIT 31` (the parameterized page-size + 1 probe limit), so each arm remains independently index-serviceable (the V4 partial indexes for the visible arm; `posts_author_idx` for the self arm) with top-N early exit. The outer query re-sorts the merged arms by `(created_at DESC, id DESC)` and applies the final `LIMIT 31`. The distance (`distance_m` via `ST_Distance`) SHALL be computed in the outer SELECT from the post's approximate position (§ "Nearby uses a post's approximate position"), derived from the `display_location` column both arms project through. The query SHALL NOT select a post's coordinates.

The V7 `LEFT JOIN post_likes pl ON pl.post_id = p.id AND pl.user_id = :viewer` projecting `(pl.user_id IS NOT NULL) AS liked_by_viewer` SHALL be applied to the union's result. The LEFT JOIN is PK-scoped (`post_likes_pk = (post_id, user_id)`), so at most one `post_likes` row matches per row — the join MUST NOT fan out rows, MUST NOT alter `COUNT(*)` over the result, MUST NOT appear in the outer `ORDER BY`, and MUST NOT appear in either arm's keyset predicate.

The V8 `LEFT JOIN LATERAL (SELECT COUNT(*) AS n FROM post_replies pr JOIN visible_users vu ON vu.id = pr.author_id WHERE pr.post_id = p.id AND pr.deleted_at IS NULL) c ON TRUE` projecting `c.n AS reply_count` SHALL be applied to the union's result. The LATERAL sub-scalar evaluates to exactly one row per outer row — the join MUST NOT fan out rows, MUST NOT alter `COUNT(*)` over the result, MUST NOT appear in the outer `ORDER BY`, and MUST NOT appear in either arm's keyset predicate. The counter MUST JOIN `visible_users` on the reply's `author_id` so shadow-banned repliers do NOT inflate the counter — INCLUDING on the viewer's own self-arm rows (the counter stays viewer-independent; per-viewer counts would leak block/ban state, the same privacy tradeoff documented for `likes/count` in V7). The counter MUST filter `pr.deleted_at IS NULL`. The counter MUST NOT apply viewer-block exclusion on `pr.author_id`.

Author display identity (`author_username` / `author_display_name`, added by `mobile-timeline-card-redesign`) SHALL be projected per arm by joining raw `users u ON u.id = p.author_id`. On the visible arm the raw join is what lets a deleted account's post render as "Akun Dihapus" (`account-deletion-tombstone`), and it is shadow-ban-safe because `visible_posts` has already excluded shadow-banned authors. The same row feeds the private gate. On the self arm the row set is pinned to `author_id = :viewer`. Both joins are PK-equality INNER JOINs that MUST NOT change either arm's result row set, MUST NOT appear in the `ORDER BY`, and MUST NOT appear in the keyset predicates.

The visible arm's two `user_blocks` NOT-IN subqueries MUST remain present simultaneously so `BlockExclusionJoinRule` continues to pass on the updated query literal. Because that rule checks each string template in isolation (it merges only `+`-concatenation chains, not `buildString` appends), the self arm MUST live in the SAME string template as the visible arm's four lint tokens — conditional fragments (the keyset predicates) are interpolated into that single template rather than appended as separate literals. The literal's raw `FROM posts` (self arm only) and raw `JOIN users` MUST be allowlisted via `@AllowRawPostsRead("<reason>")` on the SQL-holding declaration — the `RawFromPostsRule` rule itself MUST NOT be modified or weakened, and no `@AllowMissingBlockJoin` is introduced.

#### Scenario: Auto-hidden post excluded
- **WHEN** a post within radius has `is_auto_hidden = TRUE` AND the caller is NOT its author
- **THEN** that post does NOT appear in the response

#### Scenario: Viewer-blocked author excluded
- **WHEN** the calling user has a `user_blocks` row `(blocker_id = caller, blocked_id = X)` AND X has a post within radius
- **THEN** X's post does NOT appear in the response

#### Scenario: Viewer-blocked-by-author excluded
- **WHEN** there is a `user_blocks` row `(blocker_id = X, blocked_id = caller)` AND X has a post within radius
- **THEN** X's post does NOT appear in the response

#### Scenario: Shadow-banned author sees their own post
- **WHEN** caller A has `is_shadow_banned = TRUE` AND A has a non-deleted post within radius
- **THEN** A's post DOES appear in A's Nearby response (self arm), with `liked_by_viewer`, `reply_count`, `city_name`, `authorUsername`, and `authorDisplayName` populated like any other row

#### Scenario: Shadow-banned author's post stays hidden from other viewers
- **WHEN** author A has `is_shadow_banned = TRUE` AND A has a post within radius AND caller B (`B ≠ A`, no block relation) requests Nearby
- **THEN** A's post does NOT appear in B's response

#### Scenario: Un-shadow-banning restores normal feed behavior
- **WHEN** A's `is_shadow_banned` is flipped back to `FALSE`
- **THEN** A's post appears in BOTH A's and B's Nearby responses with no further state change

#### Scenario: Author sees their own auto-hidden post
- **WHEN** caller A's own post within radius has `is_auto_hidden = TRUE`
- **THEN** the post DOES appear in A's Nearby response (auto-hide is transparent to the author — `post_auto_hidden` notification; reply-list author-bypass parity) AND does NOT appear in any other caller's response

#### Scenario: Author does NOT see their own soft-deleted post
- **WHEN** caller A's own post within radius has `deleted_at IS NOT NULL`
- **THEN** the post does NOT appear in A's Nearby response (the self arm keeps `deleted_at IS NULL`)

#### Scenario: Cursor pagination correct with interleaved own-shadow-banned posts
- **WHEN** caller A has `is_shadow_banned = TRUE` AND 35 posts are eligible for A's Nearby feed (a mix of A's own posts and other visible authors' posts interleaved by `created_at` such that A's own posts land on BOTH sides of the page-30 boundary)
- **THEN** page 1 returns 30 rows + `next_cursor`, page 2 returns the remaining 5, no row appears twice, no eligible row is skipped, and A's own posts appear on both pages

#### Scenario: LEFT JOIN post_likes does not alter row count
- **WHEN** 35 visible posts exist for a viewer who has liked 7 of them
- **THEN** the query returns exactly 35 rows (not 42; the LEFT JOIN is at-most-one via PK on `(post_id, user_id)`)

#### Scenario: LEFT JOIN LATERAL reply counter does not alter row count
- **WHEN** 35 visible posts exist for a viewer AND those posts collectively have 200 non-tombstoned replies
- **THEN** the query returns exactly 35 rows (not 200 + 35; the LATERAL sub-scalar is one row per outer row)

#### Scenario: Reply counter excludes shadow-banned repliers
- **WHEN** post P has 3 replies, 1 of which is by a `is_shadow_banned = TRUE` user, and 2 are by visible users
- **THEN** the response item for P has `reply_count = 2`

#### Scenario: Reply counter excludes soft-deleted replies
- **WHEN** post P has 5 replies, 2 of which have `deleted_at IS NOT NULL`
- **THEN** the response item for P has `reply_count = 3`

#### Scenario: Reply counter does NOT apply viewer-block exclusion
- **WHEN** post P has 3 visible replies, 1 of which is by a user X blocked by the viewer (via `user_blocks`)
- **THEN** the response item for P has `reply_count = 3` (the blocked replier's row IS counted; the viewer simply does not see X's reply in the reply-list endpoint — the counter does not leak block state)

#### Scenario: Reply counter stays viewer-independent on self rows
- **WHEN** shadow-banned caller A views their own post P in Nearby AND P has 2 visible-author replies plus 1 reply by A
- **THEN** the response item for P has `reply_count = 2` (the counter keeps the `visible_users` filter even for the author — counts are public and viewer-independent)

#### Scenario: Author-identity JOIN does not alter row count
- **WHEN** 35 visible posts exist for a viewer
- **THEN** the query returns exactly 35 rows after the per-arm author-identity joins (PK-equality joins; the visible arm's author is guaranteed by `visible_posts`, the self arm's author is the authenticated caller)

#### Scenario: Author identity values come from the author's users row
- **WHEN** a visible post P was authored by a user whose `username = "raka.jkt"` and `display_name = "Raka Pratama"`
- **THEN** the query result row for P carries `author_username = "raka.jkt"` AND `author_display_name = "Raka Pratama"`

#### Scenario: Raw posts are read only on the self arm
- **WHEN** inspecting the Nearby SQL literal in `JdbcPostsTimelineRepository`
- **THEN** the visible arm reads `FROM visible_posts` AND the only raw `FROM posts` is the self arm's (scoped to `author_id = :viewer`) AND each arm joins raw `users` once for the author identity AND the SQL-holding declaration carries `@AllowRawPostsRead`

#### Scenario: A private author's post is hidden from a non-follower
- **GIVEN** author A with `private_profile_opt_in = TRUE` and `subscription_status` `premium_active` or `premium_billing_retry`, and a visible post by A within radius
- **WHEN** viewer V, who does not follow A, requests Nearby, including when A follows V
- **THEN** A's post does NOT appear in V's response

#### Scenario: A private author's post is listed to a follower and to the author
- **GIVEN** the same author A and post
- **WHEN** F, who follows A, requests Nearby, and A requests Nearby
- **THEN** the post appears in both responses AND it leaves F's response once F unfollows A

#### Scenario: The private gate covers the 72-hour window
- **GIVEN** a Free author A whose `privacy_flip_scheduled_at` is in the future, and a visible post by A within radius
- **WHEN** a non-follower and a follower request Nearby
- **THEN** the post appears only in the follower's response

#### Scenario: An opt-in that does not apply hides nothing
- **GIVEN** a Free author with `private_profile_opt_in = TRUE` whose `privacy_flip_scheduled_at` is null or in the past
- **WHEN** a non-follower requests Nearby
- **THEN** the author's visible posts within radius appear

#### Scenario: Hidden posts do not shorten a page
- **GIVEN** 35 eligible posts for V, with a private author's hidden post between each of them
- **WHEN** V reads page 1 and then page 2 with its cursor
- **THEN** page 1 holds the 30 newest eligible posts AND page 2 starts with the remaining 5 AND no hidden post appears AND no eligible post is skipped or repeated

### Requirement: Keyset pagination on (created_at DESC, id DESC)

The endpoint SHALL paginate via keyset on `(created_at DESC, id DESC)` using the `posts_timeline_cursor_idx` index. The cursor parameter is a base64url-encoded JSON object `{"c":"<created_at ISO-8601>","i":"<post UUID>"}`. The endpoint MUST NOT use SQL `OFFSET`. A malformed cursor MUST yield HTTP 400 with error code `invalid_cursor`.

#### Scenario: First page no cursor
- **WHEN** the request has no `cursor`
- **THEN** the SQL query has no `(created_at, id) <` clause AND returns the most recent posts

#### Scenario: Subsequent page with cursor
- **WHEN** the response on page 1 contains `next_cursor = "<token>"` AND the next request supplies `cursor=<token>`
- **THEN** the SQL query includes `(created_at, id) < (cursor.c, cursor.i)` AND no row from page 1 appears in page 2

#### Scenario: Malformed cursor rejected
- **WHEN** `cursor=not-a-base64-json`
- **THEN** the response is HTTP 400 with `error.code = "invalid_cursor"`

### Requirement: Per-page cap of 30

The endpoint SHALL `LIMIT` the SQL query to `31` (page-size 30 plus one probe row to detect a next page). The response `posts` array MUST contain at most 30 elements. The probe row, if present, MUST NOT appear in the response and MUST seed `next_cursor`.

#### Scenario: At most 30 posts in response
- **WHEN** there are 100 posts within radius for a given viewer
- **THEN** `response.posts.length <= 30`

#### Scenario: next_cursor present when more exist
- **WHEN** there are >30 matching posts AND the response contains 30 posts
- **THEN** `response.next_cursor` is a non-null base64url string

#### Scenario: next_cursor null on last page
- **WHEN** the response contains <30 posts (or exactly 30 with no further matches)
- **THEN** `response.next_cursor` is `null`

### Requirement: Response shape

A successful response SHALL be HTTP 200 with body:

```json
{
  "posts": [
    {
      "id": "<uuid>",
      "authorUserId": "<uuid>",
      "authorUsername": "<string>",
      "authorDisplayName": "<string>",
      "authorIsPremium": <Boolean>,
      "content": "<string>",
      "distanceM": <double, the shown distance in meters — omitted when the hide-distance rule applies>,
      "city_name": "<string>",
      "createdAt": "<ISO-8601 UTC>",
      "liked_by_viewer": <boolean>,
      "reply_count": <integer>,
      "like_count": <integer>
    }
  ],
  "nextCursor": "<string or null>"
}
```

(The example reflects the SHIPPED mixed-case wire of `TimelineRoutes.kt` — bare camelCase `authorUserId`/`authorUsername`/`authorDisplayName`/`distanceM`/`createdAt`/`nextCursor`; `@SerialName` snake_case `city_name`/`liked_by_viewer`/`reply_count`/`like_count`. `city_name` was added by V11 per § "Response projects city_name on every post as of V11" and is included here for example accuracy. The shape is UNCHANGED by `shadow-ban-feed-self-visibility` — self-arm rows serialize identically to visible-arm rows.)

**Location fields.** The app shows a city name and a rounded distance, so a post object SHALL carry only `city_name` and `distanceM` about where a post is.

- A post object SHALL carry no key other than the ones above plus the optional `imageUrl` and `editedAt`. In particular it SHALL NOT carry the post's coordinates under any name. This also holds for the viewer's own self-arm rows.
- The `distanceM` field, WHEN PRESENT, MUST be the distance the app shows, in meters: the distance from the caller to the post's approximate position (§ "Nearby uses a post's approximate position"), computed by `ST_Distance` in the SQL query and passed through `DistanceRenderer.roundMeters` (`distance-rendering`). It is therefore always a whole number of kilometres and never below `5000.0`.

**Hidden distance.** As of the `hide-distance` capability, `distanceM` is **conditionally present**: it MUST be OMITTED from a post's response object (via the app-wide `explicitNulls = false`; neither a number nor `null` on the wire) when the symmetric hide-distance rule applies to that (author, viewer) pair — i.e. when the post author's hide-distance preference is effective OR the requesting viewer's preference is effective (effectiveness = `hide_distance_opt_in = TRUE AND subscription_status IN ('premium_active','premium_billing_retry')`, per the `hide-distance` capability). Suppressing `distanceM` MUST NOT change which posts are returned, their order, the radius filter, or the `city_name` value — only the presence of the distance number. The canonical query is extended to project the **author's** effective-hide input from the existing per-arm author join (no new JOIN); the **viewer's** effective-hide is read from the auth principal (no per-request `users` SELECT in the timeline handler — preserving the `timeline-read-rate-limit` invariant), not from the query.

The `liked_by_viewer` field MUST be a JSON Boolean and MUST be present on EVERY post in the response (never omitted, never null). It MUST be `true` if and only if a `post_likes` row exists with `(post_id = <that post's id>, user_id = <caller>)`; otherwise `false`. The value is derived from the `LEFT JOIN post_likes` in the canonical query.

The `reply_count` field (added in V8) MUST be a JSON integer ≥ 0 and MUST be present on EVERY post in the response (never omitted, never null). It MUST equal the count of `post_replies` rows for the post where the reply's author is shadow-ban-visible (`JOIN visible_users`) AND the reply is not soft-deleted (`deleted_at IS NULL`). Viewer-block exclusion is DELIBERATELY NOT applied to this counter (privacy tradeoff; per-viewer count would leak block state). The value is derived from the `LEFT JOIN LATERAL` sub-scalar in the canonical query.

The `like_count` field (added by `feed-like-count`) MUST be a JSON integer ≥ 0 and MUST be present on EVERY post in the response (never omitted, never null), per `post-likes` § "Post reads carry the public like count".

The `authorUsername` and `authorDisplayName` fields (added by `mobile-timeline-card-redesign`) MUST be JSON strings present on EVERY post in the response (never omitted, never null — `users.username` and `users.display_name` are NOT NULL since V2). Their wire names are declared EXPLICITLY as bare camelCase `authorUsername` / `authorDisplayName` (no `@SerialName`), following the shipped identity-field precedent (`authorUserId` in the timeline DTOs; `username`/`displayName` in `UserProfileRoutes.kt`) — NOT snake_case. They MUST equal the post author's `users.username` / `users.display_name` values as projected by the canonical query's per-arm author-identity join (raw `users` on both arms: the visible arm so that a deleted account's post renders as "Akun Dihapus", the self arm because a shadow-banned author has no `visible_users` row).

#### Scenario: A post object carries no coordinates
- **WHEN** the response contains any post, including one of the viewer's own
- **THEN** the post object has no `latitude`, `longitude`, `lat` or `lng` key AND no key outside the shape above

#### Scenario: actual_location not exposed
- **WHEN** searching the response JSON for `actual_location` or any value matching the post's actual coordinates
- **THEN** no match is found

#### Scenario: Self-arm rows carry the same location fields as any other row
- **WHEN** shadow-banned caller A's own post appears in A's Nearby response
- **THEN** it has no coordinate key, like every other row (no `actual_location` leak on the own-content path), and `distanceM` (when present) is measured from the approximate position and rounded like every other row

#### Scenario: distanceM is the shown distance in meters when present
- **WHEN** the response contains posts whose distance is NOT hidden AND whose approximate positions are about 1.1, 6.6 and 7.7 km from the caller, the last one for a post that is 7.4 km away itself
- **THEN** their `distanceM` values are exactly `5000.0`, `7000.0` and `8000.0` (numbers, NOT formatted strings such as "5km")

#### Scenario: distanceM is omitted when the hide-distance rule applies
- **WHEN** a post's distance is suppressed for the requesting viewer (the author's hide-distance preference is effective, OR the viewer's preference is effective)
- **THEN** that post's response object contains NO `distanceM` key (neither a number nor `null`) AND still contains its `city_name`, `liked_by_viewer`, and `reply_count` fields unchanged

#### Scenario: liked_by_viewer true when caller has liked the post
- **WHEN** a post P is in the response AND a `post_likes` row `(P, caller)` exists
- **THEN** the response item for P has `liked_by_viewer = true`

#### Scenario: liked_by_viewer false when caller has not liked the post
- **WHEN** a post P is in the response AND no `post_likes` row `(P, caller)` exists
- **THEN** the response item for P has `liked_by_viewer = false`

#### Scenario: liked_by_viewer present on every post
- **WHEN** the response contains any number of posts (including zero, one, or many)
- **THEN** every post object in `response.posts` contains the key `liked_by_viewer` with a JSON Boolean value (never omitted, never `null`)

#### Scenario: reply_count is a non-negative JSON integer
- **WHEN** any post P is in the response
- **THEN** `P.reply_count` is a JSON number with no fractional component AND `P.reply_count >= 0`

#### Scenario: reply_count present on every post
- **WHEN** the response contains any number of posts (including zero, one, or many)
- **THEN** every post object in `response.posts` contains the key `reply_count` with a JSON integer value (never omitted, never `null`)

#### Scenario: reply_count = 0 for post with no replies
- **WHEN** a post P has zero `post_replies` rows
- **THEN** the response item for P has `reply_count = 0` (NOT omitted, NOT `null`)

#### Scenario: authorUsername and authorDisplayName present on every post with exact camelCase keys
- **WHEN** the response contains any number of posts
- **THEN** every post object contains the keys `authorUsername` and `authorDisplayName` with non-null JSON string values AND contains NO `author_username` / `author_display_name` snake_case variants

#### Scenario: Author identity values match the author's row
- **WHEN** a post P in the response was authored by a user with `username = "raka.jkt"`, `display_name = "Raka Pratama"`
- **THEN** the response item for P has `authorUsername = "raka.jkt"` AND `authorDisplayName = "Raka Pratama"`

#### Scenario: Identity fields populated on a shadow-banned author's own rows
- **WHEN** shadow-banned caller A's own post appears in A's Nearby response
- **THEN** `authorUsername` / `authorDisplayName` carry A's `users` row values (non-null strings — sourced via the self arm's raw `users` join, since A has no `visible_users` row)

#### Scenario: like_count present on every post
- **WHEN** the response contains any number of posts, one of them with no likes
- **THEN** every post object contains the key `like_count` with a JSON integer value, `0` for the post with no likes, AND no post object contains a `likeCount` key

### Requirement: Integration test coverage

`NearbyTimelineServiceTest` (tagged `database`) SHALL cover, at minimum, these scenarios end-to-end against a Postgres+PostGIS test DB:
1. Happy path: viewer at Jakarta, three posts within radius, ordered by `created_at DESC`.
2. Cursor pagination: 35 posts, page 1 returns 30 + cursor, page 2 returns 5, no overlap.
3. Radius filter: a post outside `radius_m` is excluded.
4. Auto-hidden exclusion: a post with `is_auto_hidden = TRUE` is excluded.
5. Bidirectional block exclusion (two sub-cases):
   - A blocked B (viewer = A): B's posts hidden.
   - B blocked A (viewer = A): B's posts hidden.
6. Out-of-envelope coordinates: HTTP 400 `location_out_of_bounds`.
7. Auth required: HTTP 401 without JWT.
8. `liked_by_viewer = true` when caller has a `post_likes` row for the post.
9. `liked_by_viewer = false` when caller has no `post_likes` row for the post.
10. `liked_by_viewer` key present on every post (iterate response; assert key presence).
11. LEFT JOIN cardinality invariant with likes: 35 visible posts with 7 liked → 35 returned, not 42.
12. `reply_count = 0` when a post has no replies.
13. `reply_count` = exact count of visible replies when a post has multiple replies.
14. `reply_count` excludes shadow-banned repliers (post has 3 replies, 1 by shadow-banned → `reply_count = 2`).
15. `reply_count` excludes soft-deleted replies (post has 5 replies, 2 tombstoned → `reply_count = 3`).
16. `reply_count` does NOT apply viewer-block exclusion (post has 3 visible replies, 1 by viewer-blocked user → `reply_count = 3`).
17. `reply_count` key present on every post (iterate response; assert key presence).
18. LEFT JOIN LATERAL cardinality invariant with replies: 35 visible posts with 200 collective replies → 35 returned, not 200+35.
19. No post object has a key outside the specified shape (no coordinate key), for another author's post and for the caller's own post.
20. `distanceM` is the rounded distance to the post's approximate position, for a post nearer than 5 km and for two farther away, one of which would round to another kilometre from its own position.

`NearbyApproximatePositionTest` (tagged `database`) SHALL cover, against the same kind of database:
1. Posts in one cell are listed together at the same distance, in both arms, although one of them is outside the radius itself.
2. A post inside the radius whose cell is out of range is not listed, in both arms.
3. The index condition keeps a post on the far side of a cell that is just in range, for every allowed radius and in four directions.
4. The row estimate of the radius filter on its own is realistic.
5. Newer posts that meet the index condition but are out of range do not use up the page, in both arms.

`NearbyTimelineServiceTest` SHALL also cover a query that reaches its time limit, against the app's own error mapping.

`DataSourceFactoryTest` (no database) SHALL check that the pool keeps `prepareThreshold = 0`.

#### Scenario: Test class exists
- **WHEN** running `./gradlew :backend:ktor:test --tests '*NearbyTimelineServiceTest*'`
- **THEN** the class is discovered AND every scenario above that names it corresponds to at least one `@Test` method

#### Scenario: The approximate position has its own test class
- **WHEN** running `./gradlew :backend:ktor:test --tests '*NearbyApproximatePositionTest*'`
- **THEN** the class is discovered AND each of its five items above corresponds to at least one `@Test` method

### Requirement: Response projects city_name on every post as of V11

As of V11, the Nearby timeline response item SHALL include a `city_name` string field on every post, populated from the `posts.city_name` column that V11 adds. The field is additive — no existing field is removed or renamed. The field MUST be present on every post (never omitted); if the underlying DB value is NULL (legacy pre-trigger post or polygon-coverage gap), the field MUST serialize as the empty string `""` (never JSON `null`).

The Nearby canonical SQL (see existing `nearby-timeline` requirement "Canonical query joins visible_posts and excludes blocks bidirectionally") is extended to project `p.city_name` into the result set. No WHERE clause change, no ORDER BY change, no JOIN addition — the column is already visible through `visible_posts` as of V11.

#### Scenario: city_name key present on every Nearby post
- **WHEN** the Nearby response contains any number of posts (including zero, one, or many)
- **THEN** every post object in `response.posts` contains the key `city_name` with a JSON string value (never omitted, never `null`)

#### Scenario: city_name reflects trigger-populated value on Nearby
- **WHEN** a post was created after V11 with `actual_location` inside the "Surabaya" polygon AND the post appears in a Nearby response
- **THEN** the response item has `city_name = "Surabaya"`

#### Scenario: city_name empty string for legacy Nearby post
- **WHEN** a pre-V11 post whose `posts.city_name` column is NULL appears in a Nearby response
- **THEN** the response item has `city_name = ""`

### Requirement: Existing Nearby response fields unchanged

V11 MUST NOT remove, rename, or change the type of any Nearby response field that existed before it. The addition of `city_name` is the only response-shape change from V10 to V11 on the Nearby endpoint.

Only three later changes altered a field that already existed. All are specified in the "Response shape" requirement:

- `hide-distance`: `distanceM` is omitted when the symmetric hide-distance rule applies.
- `timeline-display-only-location`: `latitude` and `longitude` are removed, and `distanceM` is rounded to the distance the app shows. Its name, type and unit stay the same.
- `nearby-approximate-post-position`: `distanceM` is measured to the post's approximate position. Its name, type, unit and rounding stay the same.

#### Scenario: distanceM present and rounded when not hidden
- **WHEN** a post in a Nearby response has an approximate position about 1.1 km from the caller AND the hide-distance rule does NOT apply to it
- **THEN** `response.posts[i].distanceM` is `5000.0`

#### Scenario: distanceM omitted only via the hide-distance rule
- **WHEN** the hide-distance rule applies to a post for the requesting viewer
- **THEN** `distanceM` is absent on that post object (the only sanctioned reason for omission) AND every other field keeps its presence and type

#### Scenario: liked_by_viewer and reply_count still present
- **WHEN** the Nearby response contains any post
- **THEN** the post object contains `liked_by_viewer` (Boolean) AND `reply_count` (integer), both never omitted and never null (unchanged from V7/V8)

### Requirement: Integration test coverage extended for city_name

`NearbyTimelineServiceTest` SHALL add at minimum these scenarios:
1. `city_name` key present on every post in every response (assert key presence + type `string`).
2. `city_name` reflects trigger-populated value when the post's `actual_location` falls inside a seeded kabupaten/kota polygon.
3. `city_name = ""` when the underlying `posts.city_name` is NULL (legacy pre-V11 row OR polygon gap).

The existing 18 scenarios (V5–V8) remain in force unchanged.

#### Scenario: Nearby test class covers city_name
- **WHEN** running `./gradlew :backend:ktor:test --tests '*NearbyTimelineServiceTest*'`
- **THEN** at least one `@Test` covers each of the three new `city_name` scenarios AND all 18 pre-existing scenarios continue to pass

### Requirement: Nearby route delegates read-rate-limit accounting to `timeline-read-rate-limit`

The `GET /api/v1/timeline/nearby` route handler SHALL delegate read-side rate-limit accounting (rolling 150-posts/hour hard cap + 50-posts/session soft cap, Free-tier only, Premium exempt) to the `timeline-read-rate-limit` capability per its full contract.

The route handler MUST:

- Run the rolling pre-check + session pre-check BEFORE the canonical Nearby SQL query (per `timeline-read-rate-limit` § "Limiter ordering and pre-execution before DB"). Pre-check key shapes are `{scope:rate_timeline_rolling}:{user:<user_id>}` and `{scope:rate_timeline_session}:{session:<user_id>__<sanitized_session_id>}`.
- On rolling-cap `RateLimited`: return HTTP 200 with `{ "posts": [], "nextCursor": null, "upsell": { "hard": true } }`. Do NOT execute the canonical Nearby SQL query (which is especially expensive for Nearby due to the PostGIS cost of the radius filter and the distance). The existing Nearby query, block-exclusion, and `liked_by_viewer` / `reply_count` / `city_name` projection requirements remain unchanged for the non-cap-hit path.
- On a successful response (rolling pre-check admitted, query executed, returning `N` posts where `0 ≤ N ≤ 30`): bump both buckets via `(N - 1).coerceAtLeast(0)` additional best-effort `tryAcquire` calls (1 already consumed at pre-check). Build the response per the existing Nearby response shape PLUS the optional `upsell` object per the `timeline-read-rate-limit` contract.
- Validate the `X-Session-Id` header per `timeline-read-rate-limit` § "X-Session-Id header validation"; substitute with `no-session` on missing or malformed values.
- For Premium callers (`subscription_status IN ('premium_active', 'premium_billing_retry')`): SKIP both pre-checks and post-increment entirely. Run the canonical Nearby query and respond per the existing shape; never include the `upsell` field.

The existing Nearby requirements ("Canonical query joins visible_posts and excludes blocks bidirectionally", "Keyset pagination on (created_at DESC, id DESC)", "Per-page cap of 30", "Response shape", "Response projects city_name on every post as of V11", and the V11-extended Integration test coverage requirement) remain unchanged. The rate-limit gate is a NEW pre-DB short-circuit; it does NOT alter the SQL query, the cursor format, or any of the V5–V11 invariants. The rate-limit gate does not change the post shape, which the "Response shape" requirement defines.

#### Scenario: Free Nearby read at rolling cap returns empty + upsell.hard
- **WHEN** Free-tier caller A's rolling bucket holds 150 entries AND A issues `GET /api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=1000`
- **THEN** the response is HTTP 200 with body `{ "posts": [], "nextCursor": null, "upsell": { "hard": true } }` AND zero `posts` SELECTs were issued to Postgres for the request AND no PostGIS function execution

#### Scenario: Free Nearby read at session-soft-cap still returns posts
- **WHEN** Free-tier caller A's session bucket (under `X-Session-Id: SID`) is at 50/50 capacity AND the rolling bucket holds 80/150 entries AND A issues a Nearby read
- **THEN** the response is HTTP 200 with `posts.length > 0` (DB-permitting) AND `upsell.soft = true` AND the canonical Nearby SQL DID execute

#### Scenario: Premium Nearby read bypasses rate limit
- **WHEN** Premium caller A (`subscription_status = 'premium_active'`) issues a Nearby read after having read 500 posts in the last hour
- **THEN** the response is HTTP 200 with the Nearby content AND no `upsell` field AND zero rate-limit Redis calls were issued for this request (verified via Redis-counter spy)

#### Scenario: Nearby below caps — response shape unchanged
- **WHEN** Free caller A is below both caps AND issues a Nearby read returning 5 posts
- **THEN** the response body matches the existing Nearby response shape exactly (the `upsell` key is NOT present) AND the per-post fields `id`, `authorUserId`, `content`, `createdAt`, `liked_by_viewer`, `reply_count` and `city_name` are present AND `distanceM` is present on each post UNLESS that post is subject to the `hide-distance` rule (per the "Response shape" requirement — the only sanctioned omission)

#### Scenario: Nearby empty radius result still consumes 1 rolling slot
- **WHEN** Free-tier caller A is at slot 0/150 rolling AND issues a Nearby read where the spatial filter returns zero posts (e.g., a remote ocean coordinate where no posts exist)
- **THEN** the response is HTTP 200 with `posts = []` AND `next_cursor = null` AND no `upsell` field (below caps) AND the rolling bucket holds exactly 1 entry after the response (the pre-check consumed 1 slot regardless of N=0; the post-increment is `(0-1).coerceAtLeast(0) = 0` — skipped)

#### Scenario: Nearby PostGIS query NOT executed on cap-hit
- **WHEN** Free-tier caller A's rolling bucket is at 150/150 AND A issues a Nearby read with valid `lat`/`lng`/`radius_m`
- **THEN** the response is HTTP 200 with `posts = []` + `upsell.hard = true` AND zero PostGIS function invocations are issued

#### Scenario: Nearby per-page cap and post-increment math
- **WHEN** Free-tier caller A is at slot 0/150 rolling AND issues a Nearby read returning the page-cap of 30 posts
- **THEN** the rolling bucket holds exactly 30 entries after the response (1 from pre-check + `(30-1) = 29` best-effort additional `tryAcquire` calls all admitted) AND the response body matches the existing Nearby response shape with 30 posts AND no `upsell` field

### Requirement: Integration test coverage extended for self-visibility

`NearbyTimelineServiceTest` SHALL add, at minimum, scenarios covering:
1. A shadow-banned author sees their own in-radius post; a second user does not see it; un-shadow-banning restores normal behavior for both viewers.
2. The author sees their own auto-hidden post; other viewers do not.
3. The author does NOT see their own soft-deleted post.
4. Cursor pagination with own-shadow-banned posts interleaved across the page-30 boundary (own posts on both pages; no duplicates, no gaps).
5. Self rows carry `liked_by_viewer` and `reply_count`; `reply_count` stays viewer-independent on self rows.
6. Literal inspection: the visible arm reads `FROM visible_posts`; the only raw `FROM posts` is the self arm's; each arm joins raw `users` once for the author identity; the SQL-holding declaration carries `@AllowRawPostsRead`.

The pre-existing scenario enumerations (V5–V11 + `timeline-read-rate-limit`) remain in force unchanged.

#### Scenario: Nearby test class covers self-visibility
- **WHEN** running `./gradlew :backend:ktor:test --tests '*NearbyTimelineServiceTest*'`
- **THEN** at least one test covers each of the six self-visibility items AND all pre-existing scenarios continue to pass

### Requirement: Premium radius gating

`GET /api/v1/timeline/nearby` SHALL gate non-default radii behind Premium. A **Free** principal — `subscription_status` NOT in `{premium_active, premium_billing_retry}` — MAY use only `radius_m=20000`; any other set member (`10000`, `50000`, `100000`) from a Free principal MUST yield HTTP 403 with error code `radius_premium_only`. A **Premium** principal (`subscription_status` in `{premium_active, premium_billing_retry}`, the same predicate as hide-distance at `TimelineRoutes.kt`) MAY use any set member. The tier SHALL be read from `UserPrincipal.subscriptionStatus` with NO per-request `users` SELECT (preserving the timeline-read-rate-limit "zero `users` SELECTs in the handler" invariant). Both the set-membership check (→ 400) and the tier gate (→ 403) SHALL run BEFORE the rate-limiter pre-check, so a rejected request never consumes a Free user's rolling or per-session read quota.

#### Scenario: Free caller at the default radius is admitted
- **WHEN** a Free principal calls Nearby with `radius_m=20000`
- **THEN** the request is not rejected for tier (no `radius_premium_only` 403) and proceeds to the normal Nearby flow

#### Scenario: Free caller at a Premium radius is 403'd
- **WHEN** a Free principal calls Nearby with `radius_m=50000` (a valid set member)
- **THEN** the response is HTTP 403 with `error.code = "radius_premium_only"`

#### Scenario: Premium caller may use any set member
- **WHEN** a principal with `subscription_status = premium_active` calls Nearby with `radius_m=100000`
- **AND** separately a principal with `subscription_status = premium_billing_retry` calls Nearby with `radius_m=10000`
- **THEN** neither is rejected for tier (no `radius_premium_only` 403)

#### Scenario: A rejected radius does not burn the Free read quota
- **GIVEN** a Free principal with read-quota accounting observable
- **WHEN** the caller requests `radius_m=50000` and receives the `radius_premium_only` 403 (or requests an out-of-set value and receives the `radius_out_of_bounds` 400)
- **THEN** the rolling/per-session read counters are NOT incremented (the gate runs ahead of the rate-limiter pre-check)

#### Scenario: Tier gate performs no users SELECT
- **WHEN** the Nearby handler evaluates the radius tier gate
- **THEN** the tier is read from the auth principal (`UserPrincipal.subscriptionStatus`) and the handler issues zero `users`-table SELECTs for the gate

### Requirement: Nearby posts carry an editedAt edited indicator from the shared index-served subquery

Every post element in the `GET /api/v1/timeline/nearby` response (`NearbyPostDto`) SHALL carry an optional bare camelCase `editedAt` field (ISO-8601 string, the same form as `createdAt`). It SHALL be the post's most recent `post_edits.edited_at`, i.e. `MAX(post_edits.edited_at)` for that post, and it SHALL be `null` and omitted from the JSON (the app-wide `explicitNulls = false`) when the post has no `post_edits` rows. It SHALL NOT be derived from `posts.updated_at`.

The value SHALL come from the shared scalar fragment `POST_EDITED_AT_SQL` (`(SELECT MAX(pe.edited_at) FROM post_edits pe WHERE pe.post_id = p.id)`, declared once in `infra/supabase/.../PostsTimelineRepository.kt` and also used by `profile-post-lists` and `single-post-read`), projected as `edited_at` on the query's outer select. It is therefore keyed on rows the visibility arms already resolved, and a post hidden from the viewer yields no edit-existence signal. Adding it SHALL NOT change anything else in the canonical query: the `visible_posts` source, the bidirectional `user_blocks` exclusion, the own-content self arm, the keyset, and the page cap. No migration and no new index are introduced. The fragment SHALL be served by a `post_id`-leading `post_edits` index, never a sequential scan of `post_edits`.

#### Scenario: An edited post carries editedAt

- **GIVEN** a post visible to the viewer on the Nearby feed has two `post_edits` rows
- **WHEN** the viewer requests `GET /api/v1/timeline/nearby`
- **THEN** that post's element carries a bare camelCase `editedAt` equal to the later of the two `edited_at` values AND no snake_case `edited_at` key

#### Scenario: A never-edited post omits editedAt

- **GIVEN** a post visible to the viewer on the Nearby feed has no `post_edits` rows
- **WHEN** the viewer requests `GET /api/v1/timeline/nearby`
- **THEN** that post's element has no `editedAt` key

#### Scenario: The edited-at fragment is index-served

- **WHEN** the shared `POST_EDITED_AT_SQL` fragment is planned alone for one outer row inside a rolled-back transaction with `enable_seqscan = off`
- **THEN** the plan reads `post_edits` through `post_edits_post_id_idx` or `post_edits_temporal_idx` AND contains no `Seq Scan on post_edits`

### Requirement: Nearby uses a post's approximate position

Nearby SHALL use an approximate position for every post: its `display_location` rounded to a `0.01` degree grid, `ST_SnapToGrid(display_location::geometry, 0.01)::geography`. Inside the coordinate envelope such a cell is about 1.1 km in both directions, and its centre is at most 785 m from any point in it.

- **One position.** The radius filter of both arms and the distance (`distance_m`) SHALL use the approximate position. A post SHALL be listed when the distance from the caller to it is at most `radius_m`. `display_location` itself SHALL serve only as the source of the approximate position and for the index condition below.
- **Index condition.** The radius filter SHALL also carry a bounding-box condition on `display_location`, so that the spatial index can serve the query. This condition SHALL never change the result: it SHALL keep every post that the distance condition keeps.
- **Row estimate.** The index condition SHALL use a form for which PostgreSQL estimates the number of matching rows from the column statistics, and SHALL NOT use `ST_DWithin`. The estimate needs the bound values at planning time, so the pool in `DataSourceFactory` SHALL keep `prepareThreshold = 0`.
- **One definition.** Both arms SHALL use the same shared SQL fragment for the filter, and the filter and the distance SHALL use the same shared fragment for the position.
- The caller's position SHALL be used as sent. The request, the response shape and the error codes do not change, and the approximate position SHALL NOT be returned.
- The approximate position SHALL be computed in the query. How a post's position is created and stored does not change.

#### Scenario: Posts in one cell are treated alike
- **GIVEN** two posts in one cell whose centre is 19.9 km north of the caller, 19.4 km and 20.5 km away themselves, by another author, and two more at the same positions by the caller
- **WHEN** the caller requests Nearby with `radius_m=20000`
- **THEN** all four posts are listed AND all four have the same distance

#### Scenario: A post whose cell is out of range is not listed
- **GIVEN** a post that is 19.9 km from the caller, in a cell whose centre is 20.5 km away, by another author, and one more by the caller
- **WHEN** the caller requests Nearby with `radius_m=20000`
- **THEN** neither post is listed

#### Scenario: Posts out of range do not use up a page
- **GIVEN** one post within the radius and 31 newer posts that meet the index condition but are out of range, by another author, and the same again by the caller
- **WHEN** the caller requests the first page of Nearby
- **THEN** exactly the two posts within the radius are listed

#### Scenario: The index condition never drops a post
- **GIVEN** for each allowed radius and for a caller to the north, east, south and west, a cell whose centre is 20 m inside the radius, and a post on the far side of that cell
- **WHEN** the caller requests Nearby with that radius
- **THEN** the post is listed

#### Scenario: The planner expects a realistic number of rows
- **GIVEN** a table with 300 positions within the radius and current statistics
- **WHEN** the radius filter is planned on its own
- **THEN** the estimated number of rows is above 50

#### Scenario: The pool keeps planning with the bound values
- **WHEN** `DataSourceFactory` creates a pool
- **THEN** its driver property `prepareThreshold` is `0`

### Requirement: The Nearby query has a time limit

The database driver SHALL stop the Nearby query after 5 seconds. The limit SHALL be set on the statement, not on the connection or the pool.

- A stopped query SHALL give the normal server error: HTTP 500 with `error.code = "internal_error"`.
- Neither that response nor the error log SHALL contain the caller's position.
- The limit SHALL stay below the database's log threshold for slow statements, because such a log entry carries the bound values and the caller's position is not stored (`docs/06-Security-Privacy.md` § Retention Policy). `docs/07-Operations.md` § Log settings for the Nearby request position lists the settings to compare in each environment.

#### Scenario: A query that reaches the limit
- **GIVEN** a table lock that keeps the Nearby query waiting
- **WHEN** a viewer requests Nearby
- **THEN** the response is HTTP 500 with the normal `internal_error` body once the limit is reached AND neither the response nor the logged error contains the position

#### Scenario: The endpoint works again afterwards
- **GIVEN** a Nearby query was stopped by the limit and the lock is gone
- **WHEN** the same viewer requests Nearby again
- **THEN** the response is HTTP 200

### Requirement: Nearby posts carry the author Premium flag

Every post element in the `GET /api/v1/timeline/nearby` response (`NearbyPostDto`) SHALL carry a bare camelCase boolean `authorIsPremium`, always present, per `content-author-premium` § "One rule decides the author Premium flag". The canonical query SHALL project it as `author_is_premium` from the author's `users` row it already joins (inside each arm, passed through the outer select). Everything else in the query SHALL stay the same: the `visible_posts` source, the bidirectional `user_blocks` exclusion, the own-content self arm, the radius filter, the approximate distance, the keyset and the page cap.

#### Scenario: The flag follows the author's subscription

- **GIVEN** posts visible to the viewer on the Nearby feed by a `premium_active` author, a `free` author, an author whose subscription expired and a `premium_billing_retry` author
- **WHEN** the viewer requests `GET /api/v1/timeline/nearby`
- **THEN** `authorIsPremium` is `true` on the first author's post and `false` on the other three AND no element has a snake_case `author_is_premium` key

#### Scenario: A deleted Premium author's post has no flag

- **GIVEN** a post by a deleted author whose row still says `premium_active` is visible on the Nearby feed as "Akun Dihapus"
- **WHEN** the viewer requests `GET /api/v1/timeline/nearby`
- **THEN** that element's `authorIsPremium` is `false`

#### Scenario: The viewer's own post carries the viewer's own flag

- **GIVEN** the viewer is `premium_active` and has a post on the Nearby feed
- **WHEN** the viewer requests `GET /api/v1/timeline/nearby`
- **THEN** that element's `authorIsPremium` is `true`

