# following-timeline Specification

## Purpose

The following-timeline capability defines `GET /api/v1/timeline/following`, the chronological feed of posts authored by users the viewer follows. The query reads `FROM visible_posts` joined to `follows` with bidirectional `user_blocks` NOT-IN exclusion and keyset-paginates on `(created_at DESC, id DESC)` exactly like Nearby and Global, returning the same per-post shape minus `distance_m`. There is no spatial filter, no radius, and no algorithmic ranking — strictly chronological — and the same shadow-ban + auto-hide invariants enforced by `visible_posts` apply.
## Requirements
### Requirement: GET /api/v1/timeline/following endpoint exists

A Ktor route SHALL be registered at `GET /api/v1/timeline/following`. The route MUST require Bearer JWT authentication via the existing `auth-jwt` plugin; an unauthenticated request MUST receive HTTP 401 with error code `unauthenticated`. The route handler MUST live under `backend/ktor/src/main/kotlin/id/nearyou/app/timeline/` alongside `NearbyTimelineService`.

#### Scenario: Unauthenticated rejected
- **WHEN** `GET /api/v1/timeline/following` is called with no `Authorization` header
- **THEN** the response is HTTP 401 with `error.code = "unauthenticated"`

#### Scenario: Authenticated routed to handler
- **WHEN** the same request is made with a valid Bearer JWT
- **THEN** the request reaches the handler (HTTP status is not 401)

### Requirement: Query parameters

The endpoint SHALL accept only `cursor` as an optional query parameter. No `lat`/`lng`/`radius_m` parameters are accepted; the endpoint is purely chronological-over-follows. Unknown query parameters MUST be ignored (not rejected).

#### Scenario: No geo params required
- **WHEN** the request supplies no query params
- **THEN** the response is HTTP 200 with the first page of the caller's Following timeline

#### Scenario: Malformed cursor rejected
- **WHEN** `cursor=not-a-base64-json`
- **THEN** the response is HTTP 400 with `error.code = "invalid_cursor"`

### Requirement: Canonical query joins visible_posts, follows, and excludes blocks bidirectionally

The endpoint's data query SHALL be the canonical Following query from `docs/05-Implementation.md` § Timeline Implementation: `FROM visible_posts` (NOT `FROM posts`), with `author_id IN (SELECT followee_id FROM follows WHERE follower_id = :viewer)`, AND two NOT-IN subqueries excluding `user_blocks` rows in BOTH directions:
- `author_id NOT IN (SELECT blocked_id FROM user_blocks WHERE blocker_id = :viewer)`
- `author_id NOT IN (SELECT blocker_id FROM user_blocks WHERE blocked_id = :viewer)`

Both block-exclusion subqueries MUST be present simultaneously so `BlockExclusionJoinRule` passes.

As of V7, the query SHALL additionally `LEFT JOIN post_likes pl ON pl.post_id = p.id AND pl.user_id = :viewer` and project `(pl.user_id IS NOT NULL) AS liked_by_viewer` into the result set. The LEFT JOIN is PK-scoped (`post_likes_pk = (post_id, user_id)`), so at most one `post_likes` row matches per primary-query row — the join MUST NOT fan out rows, MUST NOT alter `COUNT(*)` over the result, MUST NOT appear in the `ORDER BY`, and MUST NOT appear in the keyset predicate `(p.created_at, p.id) < (:c, :i)`.

As of V8, the query SHALL additionally include a `LEFT JOIN LATERAL (SELECT COUNT(*) AS n FROM post_replies pr JOIN visible_users vu ON vu.id = pr.author_id WHERE pr.post_id = p.id AND pr.deleted_at IS NULL) c ON TRUE` and project `c.n AS reply_count` into the result set. The LATERAL sub-scalar evaluates to exactly one row per primary-query row — the join MUST NOT fan out rows, MUST NOT alter `COUNT(*)` over the result, MUST NOT appear in the `ORDER BY`, and MUST NOT appear in the keyset predicate. The counter MUST JOIN `visible_users` on the reply's `author_id` so shadow-banned repliers do NOT inflate the counter (shadow-ban parity with `likes/count` and with the Nearby-timeline counter). The counter MUST filter `pr.deleted_at IS NULL` so tombstoned replies do NOT inflate the counter. The counter MUST NOT apply viewer-block exclusion on `pr.author_id` — a per-viewer count would leak block state, the same privacy tradeoff documented for `likes/count` in V7 and for the Nearby-timeline counter in V8.

As of `mobile-timeline-card-redesign`, the query SHALL additionally `JOIN users u ON u.id = p.author_id` (raw `users`, as in Nearby and Global since `account-deletion-tombstone`; shadow-ban-safe because `visible_posts` already excludes shadow-banned authors) and project `u.username AS author_username, u.display_name AS author_display_name` into the result set. The join is a PK-equality INNER JOIN and MUST NOT change the result row set (every post has exactly one `users` row); it MUST NOT appear in the `ORDER BY` or the keyset predicate. The mobile Following surface consumes these identity fields as of `mobile-following-timeline-screen` (the live `FollowingTimelineScreen`); all three timeline responses share one DTO shape, so that change shipped with no backend follow-up.

Both `user_blocks` NOT-IN subqueries (on the primary `FROM visible_posts` clause) MUST remain present simultaneously so `BlockExclusionJoinRule` continues to pass on the updated query literal. The V7 `LEFT JOIN post_likes` MUST remain unchanged.

#### Scenario: Post from a non-followed author excluded
- **WHEN** a post within the last day has `author_id = X` AND the caller does NOT follow X
- **THEN** that post does NOT appear in the response

#### Scenario: Auto-hidden followed-author post excluded
- **WHEN** the caller follows X AND X has a post with `is_auto_hidden = TRUE`
- **THEN** that post does NOT appear in the response (enforced by the `visible_posts` view filter)

#### Scenario: Viewer-blocked-author followed post excluded
- **WHEN** the caller follows X AND the caller has a `user_blocks` row `(caller, X)`
- **THEN** X's posts do NOT appear in the response (even though the follow row still exists)

#### Scenario: Author-blocked-by-viewer followed post excluded
- **WHEN** the caller follows X AND there is a `user_blocks` row `(X, caller)`
- **THEN** X's posts do NOT appear in the response

#### Scenario: LEFT JOIN post_likes does not alter row count
- **WHEN** 20 followed-author posts are eligible for the caller AND the caller has liked 6 of them
- **THEN** the query returns exactly 20 rows (not 26; the LEFT JOIN is at-most-one via PK on `(post_id, user_id)`)

#### Scenario: LEFT JOIN LATERAL reply counter does not alter row count
- **WHEN** 20 eligible followed-author posts exist AND those posts collectively have 150 non-tombstoned replies
- **THEN** the query returns exactly 20 rows (not 150 + 20; the LATERAL sub-scalar is one row per outer row)

#### Scenario: Reply counter excludes shadow-banned repliers
- **WHEN** post P has 3 replies, 1 of which is by a `is_shadow_banned = TRUE` user, and 2 are by visible users
- **THEN** the response item for P has `reply_count = 2`

#### Scenario: Reply counter excludes soft-deleted replies
- **WHEN** post P has 5 replies, 2 of which have `deleted_at IS NOT NULL`
- **THEN** the response item for P has `reply_count = 3`

#### Scenario: Reply counter does NOT apply viewer-block exclusion
- **WHEN** post P has 3 visible replies, 1 of which is by a user X blocked by the viewer (via `user_blocks`)
- **THEN** the response item for P has `reply_count = 3` (the blocked replier's row IS counted)

#### Scenario: Author-identity JOIN does not alter row count
- **WHEN** 20 eligible followed-author posts exist for the caller
- **THEN** the query returns exactly 20 rows after adding `JOIN users u ON u.id = p.author_id`

#### Scenario: Identity is sourced via raw users on top of visible_posts
- **WHEN** inspecting the Following SQL literal in `JdbcPostsFollowingRepository`
- **THEN** the author-identity join references `users` AND the posts come from `visible_posts`, never raw `posts`

### Requirement: Keyset pagination on (created_at DESC, id DESC)

The endpoint SHALL paginate via keyset on `(created_at DESC, id DESC)` using the `posts_timeline_cursor_idx` index from `post-creation`. The cursor parameter is the SAME base64url-encoded JSON `{"c":"<created_at ISO-8601>","i":"<post UUID>"}` used by `nearby-timeline`. The endpoint MUST NOT use SQL `OFFSET`.

#### Scenario: First page no cursor
- **WHEN** the request has no `cursor`
- **THEN** the SQL query has no `(created_at, id) <` clause AND returns the most recent followed-author posts

#### Scenario: Subsequent page with cursor
- **WHEN** the response on page 1 contains `next_cursor = "<token>"` AND the next request supplies `cursor=<token>`
- **THEN** the SQL query includes `(created_at, id) < (cursor.c, cursor.i)` AND no row from page 1 appears in page 2

### Requirement: Per-page cap of 30

The endpoint SHALL `LIMIT` the SQL query to `31` (page-size 30 plus one probe row to detect a next page). The response `posts` array MUST contain at most 30 elements. The probe row, if present, MUST NOT appear in the response and MUST seed `next_cursor`.

#### Scenario: At most 30 posts in response
- **WHEN** the caller follows authors who have produced 100 eligible posts
- **THEN** `response.posts.length <= 30`

#### Scenario: next_cursor present when more exist
- **WHEN** there are >30 eligible posts AND the response contains 30 posts
- **THEN** `response.next_cursor` is a non-null base64url string

#### Scenario: next_cursor null on last page
- **WHEN** the response contains <30 posts (or exactly 30 with no further matches)
- **THEN** `response.next_cursor` is `null`

#### Scenario: Empty set when caller follows nobody
- **WHEN** the caller has zero `follows` rows AND calls the endpoint
- **THEN** the response is HTTP 200 with `posts = []` AND `next_cursor = null`

### Requirement: Response shape (posts minus distance)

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

(The example reflects the SHIPPED mixed-case wire of `TimelineRoutes.kt`; `city_name` was added by V11 per § "Response projects city_name on every post as of V11" and is included here for example accuracy.)

The response shape is IDENTICAL to `nearby-timeline` MINUS the `distanceM` field AND inclusive of the `liked_by_viewer` field (added in V7), the `reply_count` field (added in V8), and the `like_count` field. The only location field is `city_name`: a post object SHALL carry no key other than the ones above plus the optional `imageUrl` and `editedAt`, and in particular SHALL NOT carry the post's coordinates under any name. The canonical query SHALL NOT read `display_location` or `actual_location`.

The `liked_by_viewer` field MUST be a JSON Boolean and MUST be present on EVERY post in the response (never omitted, never null). It MUST be `true` if and only if a `post_likes` row exists with `(post_id = <that post's id>, user_id = <caller>)`; otherwise `false`. The value is derived from the `LEFT JOIN post_likes` in the canonical query.

The `reply_count` field (added in V8) MUST be a JSON integer ≥ 0 and MUST be present on EVERY post in the response (never omitted, never null). It MUST equal the count of `post_replies` rows for the post where the reply's author is shadow-ban-visible (`JOIN visible_users`) AND the reply is not soft-deleted (`deleted_at IS NULL`). Viewer-block exclusion is DELIBERATELY NOT applied to this counter (privacy tradeoff; per-viewer count would leak block state). The value is derived from the `LEFT JOIN LATERAL` sub-scalar in the canonical query.

The `like_count` field (added by `feed-like-count`) MUST be a JSON integer ≥ 0 and MUST be present on EVERY post in the response (never omitted, never null), per `post-likes` § "Post reads carry the public like count".

The `authorUsername` and `authorDisplayName` fields (added by `mobile-timeline-card-redesign`) MUST be JSON strings present on EVERY post in the response (never omitted, never null — the V2 columns are NOT NULL). Their wire names are declared EXPLICITLY as bare camelCase `authorUsername` / `authorDisplayName` (no `@SerialName`), following the shipped identity-field precedent (`authorUserId`; `username`/`displayName` in `UserProfileRoutes.kt`) — NOT snake_case. They MUST equal the post author's `users.username` / `users.display_name` values.

#### Scenario: No distance field under either casing
- **WHEN** a post appears in the response
- **THEN** the post object does NOT contain the key `distanceM` NOR the key `distance_m`

#### Scenario: A post object carries no coordinates
- **WHEN** the response contains any post
- **THEN** the post object has no `latitude`, `longitude`, `lat` or `lng` key AND no key outside the shape above

#### Scenario: actual_location not exposed
- **WHEN** searching the response JSON for `actual_location` or any value matching the post's actual coordinates
- **THEN** no match is found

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
- **WHEN** a post P in the response was authored by a followed user with `username = "fajar.r"`, `display_name = "Fajar Ramadhan"`
- **THEN** the response item for P has `authorUsername = "fajar.r"` AND `authorDisplayName = "Fajar Ramadhan"`

#### Scenario: like_count present on every post
- **WHEN** the response contains any number of posts, one of them with no likes
- **THEN** every post object contains the key `like_count` with a JSON integer value, `0` for the post with no likes, AND no post object contains a `likeCount` key

### Requirement: Integration test coverage

`FollowingTimelineServiceTest` (tagged `database`) SHALL cover, at minimum, end-to-end against a Postgres test DB:
1. Happy path: caller follows three authors with posts; all three appear ordered by `created_at DESC`.
2. Empty result: caller follows nobody → `posts = []`, `next_cursor = null`.
3. Cursor pagination: 35 eligible posts, page 1 returns 30 + cursor, page 2 returns 5, no overlap.
4. Auto-hidden exclusion: a followed-author post with `is_auto_hidden = TRUE` is excluded.
5. Bidirectional block exclusion (two sub-cases):
   - Caller follows X AND caller-blocked-X: X's posts hidden.
   - Caller follows X AND X-blocked-caller: X's posts hidden.
6. Non-followed-author posts excluded: a post from an author the caller does NOT follow is absent even if otherwise visible.
7. Response has no `distance_m` field.
8. Auth required: HTTP 401 without JWT.
9. Malformed cursor rejected: HTTP 400 `invalid_cursor`.
10. `liked_by_viewer = true` when caller has a `post_likes` row for the post.
11. `liked_by_viewer = false` when caller has no `post_likes` row for the post.
12. `liked_by_viewer` key present on every post (iterate response; assert key presence).
13. LEFT JOIN cardinality invariant with likes: 20 eligible posts with 6 liked → 20 returned, not 26.
14. `reply_count = 0` when a post has no replies.
15. `reply_count` = exact count of visible replies when a post has multiple replies.
16. `reply_count` excludes shadow-banned repliers (post has 3 replies, 1 by shadow-banned → `reply_count = 2`).
17. `reply_count` excludes soft-deleted replies (post has 5 replies, 2 tombstoned → `reply_count = 3`).
18. `reply_count` does NOT apply viewer-block exclusion (post has 3 visible replies, 1 by viewer-blocked user → `reply_count = 3`).
19. `reply_count` key present on every post (iterate response; assert key presence).
20. LEFT JOIN LATERAL cardinality invariant with replies: 20 eligible posts with 150 collective replies → 20 returned, not 150+20.
21. No post object has a key outside the specified shape (no coordinate key).

#### Scenario: Test class exists
- **WHEN** running `./gradlew :backend:ktor:test --tests '*FollowingTimelineServiceTest*'`
- **THEN** the class is discovered AND every numbered scenario above corresponds to at least one `@Test` method

### Requirement: Response projects city_name on every post as of V11

As of V11, the Following timeline response item SHALL include a `city_name` string field on every post, populated from the `posts.city_name` column that V11 adds. The field is additive — no existing field is removed or renamed. The field MUST be present on every post (never omitted); if the underlying DB value is NULL (legacy pre-trigger post or polygon-coverage gap), the field MUST serialize as the empty string `""` (never JSON `null`).

The Following canonical SQL (see existing `following-timeline` requirement "Canonical query joins visible_posts, follows, and excludes blocks bidirectionally") is extended to project `p.city_name` into the result set. No WHERE clause change, no ORDER BY change, no JOIN addition — the column is already visible through `visible_posts` as of V11.

#### Scenario: city_name key present on every Following post
- **WHEN** the Following response contains any number of posts (including zero, one, or many)
- **THEN** every post object in `response.posts` contains the key `city_name` with a JSON string value (never omitted, never `null`)

#### Scenario: city_name reflects trigger-populated value on Following
- **WHEN** a followed user posted after V11 with `actual_location` inside the "Bandung" polygon AND the post appears in a Following response
- **THEN** the response item has `city_name = "Bandung"`

#### Scenario: city_name empty string for legacy Following post
- **WHEN** a pre-V11 post by a followed user whose `posts.city_name` column is NULL appears in a Following response
- **THEN** the response item has `city_name = ""`

### Requirement: Existing Following response fields unchanged

V11 MUST NOT remove, rename, or change the type of any Following response field that existed before it. Following does NOT include `distance_m` (correct — Following is chronological, not geographic). The addition of `city_name` is the only response-shape change from V10 to V11 on the Following endpoint. `timeline-display-only-location` later removed `latitude` and `longitude` (see "Response shape (posts minus distance)").

#### Scenario: distance_m still absent
- **WHEN** the Following response contains any post
- **THEN** no post object contains a `distance_m` key (unchanged from V6)

#### Scenario: liked_by_viewer and reply_count still present
- **WHEN** the Following response contains any post
- **THEN** the post object contains `liked_by_viewer` (Boolean) AND `reply_count` (integer), both never omitted and never null (unchanged from V7/V8)

### Requirement: Integration test coverage extended for city_name

`FollowingTimelineServiceTest` SHALL add at minimum these scenarios:
1. `city_name` key present on every post in every response (assert key presence + type `string`).
2. `city_name` reflects trigger-populated value when a followed user's post was created after V11 inside a seeded kabupaten/kota polygon.
3. `city_name = ""` when the underlying `posts.city_name` is NULL (legacy pre-V11 row OR polygon gap).

The existing Following scenarios (V6/V7/V8) remain in force unchanged.

#### Scenario: Following test class covers city_name
- **WHEN** running `./gradlew :backend:ktor:test --tests '*FollowingTimelineServiceTest*'`
- **THEN** at least one `@Test` covers each of the three new `city_name` scenarios AND all pre-existing scenarios continue to pass

### Requirement: Following route delegates read-rate-limit accounting to `timeline-read-rate-limit`

The `GET /api/v1/timeline/following` route handler SHALL delegate read-side rate-limit accounting (rolling 150-posts/hour hard cap + 50-posts/session soft cap, Free-tier only, Premium exempt) to the `timeline-read-rate-limit` capability per its full contract.

The route handler MUST:

- Run the rolling pre-check + session pre-check BEFORE the canonical Following SQL query (per `timeline-read-rate-limit` § "Limiter ordering and pre-execution before DB"). Pre-check key shapes are `{scope:rate_timeline_rolling}:{user:<user_id>}` and `{scope:rate_timeline_session}:{session:<user_id>__<sanitized_session_id>}`.
- On rolling-cap `RateLimited`: return HTTP 200 with `{ "posts": [], "nextCursor": null, "upsell": { "hard": true } }`. Do NOT execute the canonical Following SQL query (which is especially wasteful since Following has the `IN (SELECT followee_id FROM follows ...)` subquery and bidirectional block exclusion). The existing Following query, block-exclusion, follows-filter, and `liked_by_viewer` / `reply_count` / `city_name` projection requirements remain unchanged for the non-cap-hit path.
- On a successful response (rolling pre-check admitted, query executed, returning `N` posts where `0 ≤ N ≤ 30`): bump both buckets via `(N - 1).coerceAtLeast(0)` additional best-effort `tryAcquire` calls (1 already consumed at pre-check). Build the response per the existing Following response shape PLUS the optional `upsell` object per the `timeline-read-rate-limit` contract.
- Validate the `X-Session-Id` header per `timeline-read-rate-limit` § "X-Session-Id header validation"; substitute with `no-session` on missing or malformed values.
- For Premium callers (`subscription_status IN ('premium_active', 'premium_billing_retry')`): SKIP both pre-checks and post-increment entirely. Run the canonical Following query and respond per the existing shape; never include the `upsell` field.

The existing Following requirements (route + auth, query parameters, the canonical query with follows-IN + bidirectional block exclusion + V7 likes LEFT JOIN + V8 reply-count LEFT JOIN LATERAL, keyset pagination, per-page cap of 30, response shape minus `distance_m` plus `city_name`, the V11 city_name extension, and the V11-extended integration test coverage) remain unchanged. The rate-limit gate is a NEW pre-DB short-circuit; it does NOT alter the SQL query, the response post shape, the cursor format, or any of the V6–V11 invariants.

#### Scenario: Free Following read at rolling cap returns empty + upsell.hard
- **WHEN** Free-tier caller A's rolling bucket holds 150 entries AND A issues `GET /api/v1/timeline/following`
- **THEN** the response is HTTP 200 with body `{ "posts": [], "nextCursor": null, "upsell": { "hard": true } }` AND zero `posts` SELECTs were issued to Postgres for the request (no `follows`-IN subquery executed either)

#### Scenario: Free Following read at session-soft-cap still returns posts
- **WHEN** Free-tier caller A's session bucket (under `X-Session-Id: SID`) is at 50/50 capacity AND the rolling bucket holds 90/150 entries AND A follows several authors AND A issues a Following read
- **THEN** the response is HTTP 200 with `posts.length > 0` (DB-permitting) AND `upsell.soft = true`

#### Scenario: Premium Following read bypasses rate limit
- **WHEN** Premium caller A (`subscription_status = 'premium_billing_retry'`) issues a Following read after having read 500 posts in the last hour
- **THEN** the response is HTTP 200 with the Following content AND no `upsell` field AND zero rate-limit Redis calls were issued for this request (verified via Redis-counter spy)

#### Scenario: Empty-follows result still consumes rolling slot exactly once
- **WHEN** Free-tier caller A follows nobody AND issues a Following read at slot 0/150
- **THEN** the response is HTTP 200 with `posts = []` AND `next_cursor = null` AND no `upsell` field (below caps) AND the rolling bucket holds exactly 1 entry after the response (the pre-check consumed 1 slot regardless of N=0; no post-increment occurred since `(0-1).coerceAtLeast(0) = 0` calls)

#### Scenario: Following below caps — response shape unchanged
- **WHEN** Free caller A is below both caps AND issues a Following read returning 12 posts
- **THEN** the response body matches the existing Following response shape exactly (the `upsell` key is NOT present, `distance_m` is absent, `city_name` is present per V11) AND all V6–V11 per-post fields are present

#### Scenario: Following follows-IN subquery NOT executed on cap-hit
- **WHEN** Free-tier caller A's rolling bucket is at 150/150 AND A issues a Following read
- **THEN** the response is HTTP 200 with `posts = []` + `upsell.hard = true` AND zero `follows`-IN subquery executions occur (no `IN (SELECT followee_id FROM follows ...)` issued to Postgres)

#### Scenario: Following per-page cap and post-increment math
- **WHEN** Free-tier caller A is at slot 0/150 rolling AND follows enough authors AND issues a Following read returning the page-cap of 30 posts
- **THEN** the rolling bucket holds exactly 30 entries after the response (1 from pre-check + `(30-1) = 29` best-effort additional `tryAcquire` calls all admitted) AND the response shape matches the existing Following shape (no `distance_m`, includes `city_name`)

### Requirement: Following carries NO own-content self-arm (deliberate)

`shadow-ban-feed-self-visibility` makes Nearby and Global viewer-aware (an own-content self-arm so shadow-banned authors keep seeing their own posts). The Following query MUST NOT gain such a self-arm, and MUST remain exactly the canonical shape of the "Canonical query joins visible_posts, follows, and excludes blocks bidirectionally" requirement.

Rationale (pinned so a future editor doesn't "complete" the trio): self-follow is impossible at two layers (`follows_no_self_follow CHECK (follower_id <> followee_id)` in V6; app-layer 400 `cannot_follow_self` per `follow-system`), so the `author_id IN (SELECT followee_id FROM follows WHERE follower_id = :viewer)` filter can never match the viewer's own posts — for ANY user, banned or not. The shadow-ban illusion standard is "the feed shows exactly what it would show if the user weren't banned"; for Following that is own posts ABSENT. Adding a self-arm would invert the oracle: a shadow-banned user would see their own posts in Following where a normal user sees none.

#### Scenario: Shadow-banned viewer's own posts absent from Following (parity with normal users)
- **WHEN** caller A has `is_shadow_banned = TRUE`, A has recent non-deleted posts, AND A requests `GET /api/v1/timeline/following`
- **THEN** A's own posts do NOT appear in the response — identical to a non-banned user's Following feed, which never contains own posts

#### Scenario: Following SQL literal carries no self-arm
- **WHEN** inspecting the Following SQL literal in `JdbcPostsFollowingRepository`
- **THEN** it contains no `UNION ALL`, no raw `FROM posts` arm, and no `author_id = :viewer` self-predicate — the single `FROM visible_posts` shape with the follows filter and bidirectional block exclusion is unchanged

### Requirement: Following posts carry an editedAt edited indicator from the shared index-served subquery

Every post element in the `GET /api/v1/timeline/following` response (`FollowingPostDto`) SHALL carry an optional bare camelCase `editedAt` field (ISO-8601 string, the same form as `createdAt`). It SHALL be the post's most recent `post_edits.edited_at`, i.e. `MAX(post_edits.edited_at)` for that post, and it SHALL be `null` and omitted from the JSON (the app-wide `explicitNulls = false`) when the post has no `post_edits` rows. It SHALL NOT be derived from `posts.updated_at`.

The value SHALL come from the shared scalar fragment `POST_EDITED_AT_SQL` (`(SELECT MAX(pe.edited_at) FROM post_edits pe WHERE pe.post_id = p.id)`, declared once in `infra/supabase/.../PostsTimelineRepository.kt` and also used by `profile-post-lists` and `single-post-read`), projected as `edited_at` on the query's outer select. It is therefore keyed on rows the visibility arms already resolved, and a post hidden from the viewer yields no edit-existence signal. Adding it SHALL NOT change anything else in the canonical query: the `visible_posts` source, the bidirectional `user_blocks` exclusion, the follows filter (and the deliberate absence of a self arm), the keyset, and the page cap. No migration and no new index are introduced. The fragment SHALL be served by a `post_id`-leading `post_edits` index, never a sequential scan of `post_edits`.

#### Scenario: An edited post carries editedAt

- **GIVEN** a post visible to the viewer on the Following feed has two `post_edits` rows
- **WHEN** the viewer requests `GET /api/v1/timeline/following`
- **THEN** that post's element carries a bare camelCase `editedAt` equal to the later of the two `edited_at` values AND no snake_case `edited_at` key

#### Scenario: A never-edited post omits editedAt

- **GIVEN** a post visible to the viewer on the Following feed has no `post_edits` rows
- **WHEN** the viewer requests `GET /api/v1/timeline/following`
- **THEN** that post's element has no `editedAt` key

#### Scenario: The edited-at fragment is index-served

- **WHEN** the shared `POST_EDITED_AT_SQL` fragment is planned alone for one outer row inside a rolled-back transaction with `enable_seqscan = off`
- **THEN** the plan reads `post_edits` through `post_edits_post_id_idx` or `post_edits_temporal_idx` AND contains no `Seq Scan on post_edits`

### Requirement: Following carries no private gate (deliberate)

Nearby and Global hide an effectively private author's posts from viewers who do not follow the author. The Following query MUST NOT carry that gate. Its `author_id IN (SELECT followee_id FROM follows WHERE follower_id = :viewer)` filter already returns only authors the viewer follows, and a follow is exactly what lifts the gate, so the clause could never remove a row.

#### Scenario: A private author appears in Following only while followed
- **GIVEN** an effectively private author A with a visible post
- **WHEN** V requests Following before following A, after following A, and after unfollowing A
- **THEN** A's post appears only in the second response

### Requirement: Following posts carry the author Premium flag

Every post element in the `GET /api/v1/timeline/following` response (`FollowingPostDto`) SHALL carry a bare camelCase boolean `authorIsPremium`, always present, per `content-author-premium` § "One rule decides the author Premium flag". The canonical query SHALL project it as `author_is_premium` from the author's `users` row it already joins. Everything else in the query SHALL stay the same: the `visible_posts` source, the bidirectional `user_blocks` exclusion, the follows filter (and the deliberate absence of a self arm), the keyset and the page cap.

#### Scenario: The flag follows the author's subscription

- **GIVEN** posts visible to the viewer on the Following feed by a `premium_active` author, a `free` author, an author whose subscription expired and a `premium_billing_retry` author
- **WHEN** the viewer requests `GET /api/v1/timeline/following`
- **THEN** `authorIsPremium` is `true` on the first author's post and `false` on the other three AND no element has a snake_case `author_is_premium` key

