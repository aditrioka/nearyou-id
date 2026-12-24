# global-timeline Specification

## Purpose

The global-timeline capability defines `GET /api/v1/timeline/global`, the third and final timeline tab — a chronological cross-Indonesia feed of posts. The query reads `FROM visible_posts` with the same bidirectional `user_blocks` NOT-IN exclusion + V7 likes LEFT JOIN + V8 reply-count LEFT JOIN LATERAL pattern as Nearby and Following, keyset-paginated on `(created_at DESC, id DESC)`, and adds a required `city_name` field to every item (denormalized at write time by the `posts_set_city_tg` trigger). The endpoint is for signed-in users only, strictly chronological with no province / island filter or ranking. Its read caps live in `timeline-read-rate-limit`. Guests read Global through a separate endpoint with its own token, query and response shape (`guest-global-feed`).
## Requirements
### Requirement: GET /api/v1/timeline/global endpoint exists

A Ktor route SHALL be registered at `GET /api/v1/timeline/global`. The route MUST require Bearer JWT authentication via the existing `auth-jwt` plugin; an unauthenticated request MUST receive HTTP 401 with error code `token_revoked` (the shared `auth-jwt` challenge body). The route handler MUST live under `backend/ktor/src/main/kotlin/id/nearyou/app/timeline/` alongside `NearbyTimelineService` and `FollowingTimelineService`. This route has no guest variant: a guest token is rejected with HTTP 401, and guests read the separate `GET /api/v1/guest/timeline/global` route owned by `guest-global-feed`.

#### Scenario: Unauthenticated rejected
- **WHEN** `GET /api/v1/timeline/global` is called with no `Authorization` header
- **THEN** the response is HTTP 401 with `error.code = "token_revoked"`

#### Scenario: Guest token rejected
- **WHEN** the request carries a valid guest token, as `Authorization: Guest` or `Authorization: Bearer`
- **THEN** the response is HTTP 401 AND the Global query does not run

#### Scenario: Authenticated routed to handler
- **WHEN** the same request is made with a valid Bearer JWT
- **THEN** the request reaches the handler (HTTP status is not 401)

### Requirement: Query parameters

The endpoint SHALL accept only `cursor` as an optional query parameter. No `lat`/`lng`/`radius_m` parameters are accepted; the endpoint is purely chronological-over-all-visible-authors. Unknown query parameters MUST be ignored (not rejected).

#### Scenario: No params returns first page
- **WHEN** the request supplies no query params
- **THEN** the response is HTTP 200 with the first page of Global posts

#### Scenario: Malformed cursor rejected
- **WHEN** `cursor=not-a-base64-json`
- **THEN** the response is HTTP 400 with `error.code = "invalid_cursor"`

### Requirement: Canonical query runs FROM visible_posts with bidirectional block exclusion

The endpoint's data query SHALL be the canonical Global query from `docs/05-Implementation.md` § Timeline Implementation. As of `shadow-ban-feed-self-visibility`, the canonical shape is a viewer-aware `UNION ALL` of two arms inside a derived table, with the V7/V8 projection joins applied OUTSIDE the union. There is NO `follows` filter: Global is chronological over every author whose posts the viewer may see, followed or not, and `follows` is read only by the private gate's exemption. There is NO `ST_DWithin` / `ST_Distance` in either arm.

- **Visible arm** (everyone else's posts): `FROM visible_posts` (NOT `FROM posts`) restricted to `p.author_id <> :viewer`, with two NOT-IN subqueries excluding `user_blocks` rows in BOTH directions:
  - `author_id NOT IN (SELECT blocked_id FROM user_blocks WHERE blocker_id = :viewer)`
  - `author_id NOT IN (SELECT blocker_id FROM user_blocks WHERE blocked_id = :viewer)`
- **Private gate (visible arm).** A post whose author is effectively private SHALL be listed only when the viewer follows that author: `NOT <effective private> OR p.author_id IN (SELECT followee_id FROM follows WHERE follower_id = :viewer)`.
  - "Effectively private" SHALL come from the shared `effectivePrivateSql` fragment over the arm's `users` row, so it covers the Premium opt-in and the 72-hour window after Premium ends (`private-profile`). The query MUST NOT carry its own copy of the formula.
  - The gate SHALL sit inside the visible arm, before that arm's `LIMIT`, so hidden posts never shorten a page or end paging early.
  - The self arm carries no gate: the author always sees their own posts.
- **Self arm** (the viewer's own posts — the docs/05 own-content exception applied at the feed layer): `FROM posts` with `p.author_id = :viewer AND p.deleted_at IS NULL`. The self arm MUST NOT filter `is_auto_hidden` (the author sees their own auto-hidden posts) and MUST NOT filter the author's `users.is_shadow_banned` (self-visibility for shadow-banned authors is the purpose of the arm). The self arm MUST keep `deleted_at IS NULL` — the author does NOT regain visibility of their own soft-deleted posts. The self arm carries NO `user_blocks` subqueries: it only ever returns rows authored by the viewer, and self-blocks are impossible (`user_blocks` CHECK).
- The two arms MUST be disjoint (`author_id <> :viewer` on the visible arm) so `UNION ALL` cannot duplicate a row. Each arm MUST be parenthesized and carry its own keyset predicate `(p.created_at, p.id) < (:c, :i)` (omitted on the first page), its own `ORDER BY p.created_at DESC, p.id DESC`, and its own `LIMIT 31` (the parameterized page-size + 1 probe limit), so each arm remains independently index-serviceable (`posts_timeline_cursor_idx` for the visible arm; `posts_author_idx` for the self arm) with top-N early exit. The outer query re-sorts the merged arms by `(created_at DESC, id DESC)` and applies the final `LIMIT 31`. The query SHALL NOT read `display_location` or `actual_location`: Global shows no distance, and the response carries no coordinates.

The visible arm's two block-exclusion subqueries MUST be present simultaneously so `BlockExclusionJoinRule` passes on the query literal. Because that rule checks each string template in isolation (it merges only `+`-concatenation chains, not `buildString` appends), the self arm MUST live in the SAME string template as the visible arm's four lint tokens — conditional fragments (the keyset predicates) are interpolated into that single template rather than appended as separate literals. The literal's raw `FROM posts` (self arm only) and raw `JOIN users` MUST be allowlisted via `@AllowRawPostsRead("<reason>")` on the SQL-holding declaration — the `RawFromPostsRule` rule itself MUST NOT be modified or weakened, and no `@AllowMissingBlockJoin` is introduced.

The query SHALL carry the V7 `LEFT JOIN post_likes pl ON pl.post_id = p.id AND pl.user_id = :viewer` projecting `(pl.user_id IS NOT NULL) AS liked_by_viewer`, and the V8 `LEFT JOIN LATERAL (SELECT COUNT(*) AS n FROM post_replies pr JOIN visible_users vu ON vu.id = pr.author_id WHERE pr.post_id = p.id AND pr.deleted_at IS NULL) c ON TRUE` projecting `c.n AS reply_count`, both applied to the union's result. Both joins MUST uphold the cardinality invariants already enforced on Nearby and Following (at most one `post_likes` row per outer row via PK; exactly one LATERAL scalar row per outer row; neither join appears in the outer `ORDER BY` or either arm's keyset predicate).

The reply counter MUST filter shadow-banned repliers via `JOIN visible_users` and tombstoned replies via `pr.deleted_at IS NULL` — INCLUDING on the viewer's own self-arm rows (counts stay viewer-independent) — and MUST NOT apply viewer-block exclusion to the counter (same privacy tradeoff as Nearby and Following).

Author display identity (`author_username` / `author_display_name`, added by `mobile-timeline-card-redesign`) SHALL be projected per arm by joining raw `users u ON u.id = p.author_id`. On the visible arm the raw join is what lets a deleted account's post render as "Akun Dihapus" (`account-deletion-tombstone`), and it is shadow-ban-safe because `visible_posts` has already excluded shadow-banned authors. The same row feeds the private gate. On the self arm the row set is pinned to `author_id = :viewer`. Both joins are PK-equality INNER JOINs that MUST NOT change either arm's result row set, MUST NOT appear in the `ORDER BY`, and MUST NOT appear in the keyset predicates.

The query SHALL project `p.city_name` directly from each arm and MUST NOT perform any `ST_Contains`, `admin_regions` JOIN, or other spatial work at read time.

#### Scenario: Post from auto-hidden author excluded
- **WHEN** a post has `is_auto_hidden = TRUE` AND the caller is NOT its author
- **THEN** that post does NOT appear in the response (enforced by the `visible_posts` filter on the visible arm)

#### Scenario: Viewer-blocked author excluded
- **WHEN** the calling user has a `user_blocks` row `(blocker_id = caller, blocked_id = X)` AND X has a recent post
- **THEN** X's post does NOT appear in the response

#### Scenario: Viewer-blocked-by-author excluded
- **WHEN** there is a `user_blocks` row `(blocker_id = X, blocked_id = caller)` AND X has a recent post
- **THEN** X's post does NOT appear in the response

#### Scenario: Shadow-banned author sees their own post
- **WHEN** caller A has `is_shadow_banned = TRUE` AND A has a non-deleted post
- **THEN** A's post DOES appear in A's Global response (self arm), with `liked_by_viewer`, `reply_count`, `city_name`, `authorUsername`, and `authorDisplayName` populated like any other row

#### Scenario: Shadow-banned author's post stays hidden from other viewers
- **WHEN** author A has `is_shadow_banned = TRUE` AND caller B (`B ≠ A`, no block relation) requests Global
- **THEN** A's post does NOT appear in B's response

#### Scenario: Un-shadow-banning restores normal feed behavior
- **WHEN** A's `is_shadow_banned` is flipped back to `FALSE`
- **THEN** A's post appears in BOTH A's and B's Global responses with no further state change

#### Scenario: Author sees their own auto-hidden post
- **WHEN** caller A's own post has `is_auto_hidden = TRUE`
- **THEN** the post DOES appear in A's Global response AND does NOT appear in any other caller's response

#### Scenario: Author does NOT see their own soft-deleted post
- **WHEN** caller A's own post has `deleted_at IS NOT NULL`
- **THEN** the post does NOT appear in A's Global response (the self arm keeps `deleted_at IS NULL`)

#### Scenario: Cursor pagination correct with interleaved own-shadow-banned posts
- **WHEN** caller A has `is_shadow_banned = TRUE` AND 35 posts are eligible for A's Global feed (a mix of A's own posts and other visible authors' posts interleaved by `created_at` such that A's own posts land on BOTH sides of the page-30 boundary)
- **THEN** page 1 returns 30 rows + `next_cursor`, page 2 returns the remaining 5, no row appears twice, no eligible row is skipped, and A's own posts appear on both pages

#### Scenario: Non-followed author NOT excluded (Global has no follows filter)
- **WHEN** a post has `author_id = X` AND the caller does NOT follow X AND X is not effectively private AND there is no `user_blocks` row between caller and X
- **THEN** X's post DOES appear in the response

#### Scenario: No admin_regions JOIN at read time
- **WHEN** inspecting the SQL issued by `GlobalTimelineService`
- **THEN** the SQL contains neither `admin_regions` as a table reference NOR `ST_Contains` as a function call

#### Scenario: LEFT JOIN post_likes does not alter row count
- **WHEN** 35 visible posts exist for a viewer who has liked 7 of them
- **THEN** the query returns exactly 35 rows

#### Scenario: Reply counter excludes shadow-banned repliers
- **WHEN** post P has 3 replies, 1 of which is by a `is_shadow_banned = TRUE` user
- **THEN** the response item for P has `reply_count = 2`

#### Scenario: Reply counter stays viewer-independent on self rows
- **WHEN** shadow-banned caller A views their own post P in Global AND P has 2 visible-author replies plus 1 reply by A
- **THEN** the response item for P has `reply_count = 2` (the counter keeps the `visible_users` filter even for the author — counts are public and viewer-independent)

#### Scenario: Author-identity JOIN does not alter row count
- **WHEN** 35 visible posts exist for a viewer
- **THEN** the query returns exactly 35 rows after the per-arm author-identity joins

#### Scenario: Raw posts are read only on the self arm
- **WHEN** inspecting the Global SQL literal in `JdbcPostsGlobalRepository`
- **THEN** the visible arm reads `FROM visible_posts` AND the only raw `FROM posts` is the self arm's (scoped to `author_id = :viewer`) AND each arm joins raw `users` once for the author identity AND the SQL-holding declaration carries `@AllowRawPostsRead`

#### Scenario: A private author's post is hidden from a non-follower
- **GIVEN** author A with `private_profile_opt_in = TRUE` and `subscription_status` `premium_active` or `premium_billing_retry`, and a visible post by A
- **WHEN** viewer V, who does not follow A, requests Global, including when A follows V
- **THEN** A's post does NOT appear in V's response

#### Scenario: A private author's post is listed to a follower and to the author
- **GIVEN** the same author A and post
- **WHEN** F, who follows A, requests Global, and A requests Global
- **THEN** the post appears in both responses AND it leaves F's response once F unfollows A

#### Scenario: The private gate covers the 72-hour window
- **GIVEN** a Free author A whose `privacy_flip_scheduled_at` is in the future, and a visible post by A
- **WHEN** a non-follower and a follower request Global
- **THEN** the post appears only in the follower's response

#### Scenario: An opt-in that does not apply hides nothing
- **GIVEN** a Free author with `private_profile_opt_in = TRUE` whose `privacy_flip_scheduled_at` is null or in the past
- **WHEN** a non-follower requests Global
- **THEN** the author's visible posts appear

#### Scenario: Hidden posts do not shorten a page
- **GIVEN** 35 eligible posts for V, with a private author's hidden post between each of them
- **WHEN** V reads page 1 and then page 2 with its cursor
- **THEN** page 1 holds the 30 newest eligible posts AND page 2 starts with the remaining 5 AND no hidden post appears AND no eligible post is skipped or repeated

### Requirement: Keyset pagination on (created_at DESC, id DESC)

The endpoint SHALL paginate via keyset on `(created_at DESC, id DESC)` using the existing `posts_timeline_cursor_idx` index. The cursor parameter is a base64url-encoded JSON object `{"c":"<created_at ISO-8601>","i":"<post UUID>"}`, identical in shape and codec to Nearby and Following. The endpoint MUST NOT use SQL `OFFSET`. A malformed cursor MUST yield HTTP 400 with error code `invalid_cursor`.

#### Scenario: First page no cursor
- **WHEN** the request has no `cursor`
- **THEN** the SQL has no `(p.created_at, p.id) <` clause AND returns the most recent posts

#### Scenario: Subsequent page with cursor
- **WHEN** the response on page 1 contains `next_cursor` AND the next request supplies that cursor
- **THEN** the SQL includes `(p.created_at, p.id) < (cursor.c, cursor.i)` AND no row from page 1 appears in page 2

#### Scenario: Malformed cursor rejected
- **WHEN** `cursor=not-a-base64-json`
- **THEN** the response is HTTP 400 with `error.code = "invalid_cursor"`

### Requirement: Per-page cap of 30

The endpoint SHALL `LIMIT` the SQL query to `31` (page-size 30 plus one probe row). The response `posts` array MUST contain at most 30 elements. The probe row, if present, MUST NOT appear in the response and MUST seed `next_cursor`. Redis-backed session/hour soft+hard caps are explicitly out of scope for this change.

#### Scenario: At most 30 posts in response
- **WHEN** there are 100 visible posts for a given viewer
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

The shape is identical to Nearby **minus** `distanceM`. The only location field is `city_name`: a post object SHALL carry no key other than the ones above plus the optional `imageUrl` and `editedAt`, and in particular SHALL NOT carry the post's coordinates under any name, including on the viewer's own self-arm rows. Global MUST NOT include a `distanceM` field at all (neither as `null` nor as a number) — it is a chronological feed with no reference point. (The shape is UNCHANGED by `shadow-ban-feed-self-visibility` — self-arm rows serialize identically to visible-arm rows.)

The `city_name` field MUST be a JSON string and MUST be present on EVERY post in the response (never omitted). It MUST equal `posts.city_name` as populated by the `posts_set_city_tg` trigger (see `region-polygons` capability). If the underlying DB value is NULL (legacy pre-trigger post or polygon-coverage gap), the field MUST serialize as the empty string `""`, never as JSON `null` and never omitted.

The `liked_by_viewer` and `reply_count` fields MUST behave exactly as in the Nearby and Following specs: `liked_by_viewer` is derived from the V7 LEFT JOIN, `reply_count` from the V8 LEFT JOIN LATERAL, both always present and never null.

The `like_count` field (added by `feed-like-count`) MUST be a JSON integer ≥ 0 and MUST be present on EVERY post in the response (never omitted, never null), per `post-likes` § "Post reads carry the public like count".

The `authorUsername` and `authorDisplayName` fields (added by `mobile-timeline-card-redesign`) MUST be JSON strings present on EVERY post in the response (never omitted, never null — the V2 columns are NOT NULL). Their wire names are declared EXPLICITLY as bare camelCase `authorUsername` / `authorDisplayName` (no `@SerialName`), following the shipped identity-field precedent (`authorUserId`; `username`/`displayName` in `UserProfileRoutes.kt`) — NOT snake_case. They MUST equal the post author's `users.username` / `users.display_name` values as projected by the canonical query's per-arm author-identity join (raw `users` on both arms: the visible arm so that a deleted account's post renders as "Akun Dihapus", the self arm because a shadow-banned author has no `visible_users` row).

#### Scenario: A post object carries no coordinates
- **WHEN** the response contains any post, including one of the viewer's own
- **THEN** the post object has no `latitude`, `longitude`, `lat` or `lng` key AND no key outside the shape above

#### Scenario: actual_location not exposed
- **WHEN** searching the response JSON for `actual_location` or any value matching the post's actual coordinates
- **THEN** no match is found

#### Scenario: Distance field absent under either casing
- **WHEN** the response contains any post
- **THEN** no post object contains a `distanceM` key NOR a `distance_m` key (neither as `null` nor as a number)

#### Scenario: city_name present and string-typed on every post
- **WHEN** the response contains any number of posts (including zero, one, or many)
- **THEN** every post object contains the key `city_name` with a JSON string value (never omitted, never `null`)

#### Scenario: city_name empty string when underlying row is NULL
- **WHEN** a post's `posts.city_name` column is NULL (legacy pre-trigger row OR polygon gap)
- **THEN** the response item for that post has `city_name = ""`

#### Scenario: city_name reflects trigger-populated value
- **WHEN** a post was created after the `posts_set_city_tg` trigger was deployed AND its `actual_location` fell inside the polygon named "Jakarta Selatan"
- **THEN** the response item has `city_name = "Jakarta Selatan"`

#### Scenario: authorUsername and authorDisplayName present on every post with exact camelCase keys
- **WHEN** the response contains any number of posts
- **THEN** every post object contains the keys `authorUsername` and `authorDisplayName` with non-null JSON string values AND contains NO `author_username` / `author_display_name` snake_case variants

#### Scenario: Author identity values match the author's row
- **WHEN** a post P in the response was authored by a user with `username = "dewi.kuliner"`, `display_name = "Dewi Lestari"`
- **THEN** the response item for P has `authorUsername = "dewi.kuliner"` AND `authorDisplayName = "Dewi Lestari"`

#### Scenario: Identity fields populated on a shadow-banned author's own rows
- **WHEN** shadow-banned caller A's own post appears in A's Global response
- **THEN** `authorUsername` / `authorDisplayName` carry A's `users` row values (non-null strings — sourced via the self arm's raw `users` join, since A has no `visible_users` row)

#### Scenario: like_count present on every post
- **WHEN** the response contains any number of posts, one of them with no likes
- **THEN** every post object contains the key `like_count` with a JSON integer value, `0` for the post with no likes, AND no post object contains a `likeCount` key

### Requirement: Integration test coverage

`GlobalTimelineServiceTest` (tagged `database`) SHALL cover, at minimum, these scenarios end-to-end against a Postgres+PostGIS test DB:
1. Happy path: three posts by three different authors with different city polygons, ordered by `created_at DESC`, each carrying the expected `city_name`.
2. Cursor pagination: 35 posts, page 1 returns 30 + cursor, page 2 returns 5, no overlap.
3. No follows filter: caller follows nobody; response still contains every visible post whose author is not effectively private.
4. Auto-hidden exclusion.
5. Bidirectional block exclusion (two sub-cases: viewer blocks author; author blocks viewer).
6. Auth required (HTTP 401 without JWT).
7. `liked_by_viewer = true` / `false` / present on every post (three scenarios).
8. LEFT JOIN cardinality invariant with likes.
9. `reply_count = 0` for a post with no replies.
10. `reply_count` excludes shadow-banned repliers.
11. `reply_count` excludes soft-deleted replies.
12. `reply_count` does NOT apply viewer-block exclusion.
13. `city_name` reflects trigger-populated value for a post inserted after V11.
14. `city_name = ""` for a legacy post whose `posts.city_name` column is NULL.
15. `city_name` present on every post (iterate response; assert key presence; assert type is string).
16. `distance_m` absent from every post in every response.
17. Malformed cursor → HTTP 400 `invalid_cursor`.
18. No post object has a key outside the specified shape (no coordinate key), for another author's post and for the caller's own post.

#### Scenario: Test class exists
- **WHEN** running `./gradlew :backend:ktor:test --tests '*GlobalTimelineServiceTest*'`
- **THEN** the class is discovered AND every scenario above corresponds to at least one `@Test` method

### Requirement: Global route delegates read-rate-limit accounting to `timeline-read-rate-limit`

The `GET /api/v1/timeline/global` route handler SHALL delegate read-side rate-limit accounting (rolling 150-posts/hour hard cap + 50-posts/session soft cap, Free-tier only, Premium exempt) to the `timeline-read-rate-limit` capability per its full contract — for AUTHENTICATED callers only. Guest reads do not use this route. They use `GET /api/v1/guest/timeline/global`, whose cap is defined in `timeline-read-rate-limit` § "Guest feed reads are capped per guest token".

The route handler MUST:

- Run the rolling pre-check + session pre-check BEFORE the canonical Global SQL query (per `timeline-read-rate-limit` § "Limiter ordering and pre-execution before DB"). Pre-check key shapes are `{scope:rate_timeline_rolling}:{user:<user_id>}` and `{scope:rate_timeline_session}:{session:<user_id>__<sanitized_session_id>}`.
- On rolling-cap `RateLimited`: return HTTP 200 with `{ "posts": [], "nextCursor": null, "upsell": { "hard": true } }`. Do NOT execute the canonical Global SQL query. The existing Global query (FROM visible_posts, no follows filter, no spatial filter, bidirectional block exclusion, V7 likes LEFT JOIN, V8 reply-count LEFT JOIN LATERAL, V11 `city_name` projection from the trigger-populated column) and response shape requirements remain unchanged for the non-cap-hit path.
- On a successful response (rolling pre-check admitted, query executed, returning `N` posts where `0 ≤ N ≤ 30`): bump both buckets via `(N - 1).coerceAtLeast(0)` additional best-effort `tryAcquire` calls (1 already consumed at pre-check). Build the response per the existing Global response shape PLUS the optional `upsell` object per the `timeline-read-rate-limit` contract.
- Validate the `X-Session-Id` header per `timeline-read-rate-limit` § "X-Session-Id header validation"; substitute with `no-session` on missing or malformed values.
- For Premium callers (`subscription_status IN ('premium_active', 'premium_billing_retry')`): SKIP both pre-checks and post-increment entirely. Run the canonical Global query and respond per the existing shape; never include the `upsell` field.

The existing Global requirements (route + auth, query parameters, canonical query reading FROM visible_posts with bidirectional `user_blocks` NOT-IN exclusion + V7 likes LEFT JOIN + V8 reply-count LEFT JOIN LATERAL + V11 `city_name` projection from the trigger-populated column, keyset pagination, per-page cap of 30, response shape including `city_name` and excluding `distance_m`, and the existing integration test coverage) remain unchanged. The rate-limit gate is a NEW pre-DB short-circuit; it does NOT alter the SQL query, the response post shape, the cursor format, or any of the existing invariants.

#### Scenario: Free Global read at rolling cap returns empty + upsell.hard
- **WHEN** Free-tier caller A's rolling bucket holds 150 entries AND A issues `GET /api/v1/timeline/global`
- **THEN** the response is HTTP 200 with body `{ "posts": [], "nextCursor": null, "upsell": { "hard": true } }` AND zero `posts` SELECTs were issued to Postgres for the request

#### Scenario: Free Global read at session-soft-cap still returns posts with city_name
- **WHEN** Free-tier caller A's session bucket (under `X-Session-Id: SID`) is at 50/50 capacity AND the rolling bucket holds 80/150 entries AND A issues a Global read
- **THEN** the response is HTTP 200 with `posts.length > 0` (DB-permitting) AND `upsell.soft = true` AND every post in the response carries the `city_name` field per V11 invariant

#### Scenario: Premium Global read bypasses rate limit
- **WHEN** Premium caller A (`subscription_status = 'premium_active'`) issues a Global read after having read 500 posts in the last hour
- **THEN** the response is HTTP 200 with the Global content AND no `upsell` field AND zero rate-limit Redis calls were issued for this request (verified via Redis-counter spy)

#### Scenario: Cross-tab accumulation — Global read at cap-after-mixed-reads
- **WHEN** Free-tier caller A has read 60 posts on Nearby (2 pages of 30) + 60 on Following (2 pages of 30) + 30 on Global (1 page of 30) within the current hour AND A issues a 6th request on Global
- **THEN** the 6th Global response is HTTP 200 with `posts = []` AND `upsell.hard = true` (the rolling cap aggregates across all three tabs per the `timeline-read-rate-limit` capability contract)

#### Scenario: Guest reads never touch the signed-in buckets
- **WHEN** a guest reads `GET /api/v1/guest/timeline/global`
- **THEN** no key with scope `rate_timeline_rolling` or `rate_timeline_session` is written, only the guest key

#### Scenario: Global below caps — response shape unchanged
- **WHEN** Free caller A is below both caps AND issues a Global read returning 18 posts
- **THEN** the response body matches the existing Global response shape exactly (the `upsell` key is NOT present, `distance_m` is absent, `city_name` is present per V11) AND all per-post fields are present

#### Scenario: Global per-page cap and post-increment math
- **WHEN** Free-tier caller A is at slot 0/150 rolling AND issues a Global read returning the page-cap of 30 posts
- **THEN** the rolling bucket holds exactly 30 entries after the response (1 from pre-check + `(30-1) = 29` best-effort additional `tryAcquire` calls all admitted) AND every post carries `city_name` per V11 AND no `distance_m` field on any post

#### Scenario: Global empty-result-set on a fresh-region query still consumes 1 rolling slot
- **WHEN** Free-tier caller A is at slot 0/150 rolling AND issues a Global read at a moment when no visible posts exist (an empty test-DB scenario)
- **THEN** the response is HTTP 200 with `posts = []` AND `next_cursor = null` AND no `upsell` field (below caps) AND the rolling bucket holds exactly 1 entry after the response

### Requirement: Integration test coverage extended for self-visibility

`GlobalTimelineServiceTest` SHALL add, at minimum, scenarios covering:
1. A shadow-banned author sees their own post; a second user does not see it; un-shadow-banning restores normal behavior for both viewers.
2. The author sees their own auto-hidden post; other viewers do not.
3. The author does NOT see their own soft-deleted post.
4. Cursor pagination with own-shadow-banned posts interleaved across the page-30 boundary (own posts on both pages; no duplicates, no gaps).
5. Self rows carry `liked_by_viewer` and `reply_count`; `reply_count` stays viewer-independent on self rows.
6. Literal inspection: the visible arm reads `FROM visible_posts`; the only raw `FROM posts` is the self arm's; each arm joins raw `users` once for the author identity; the SQL-holding declaration carries `@AllowRawPostsRead`.

The pre-existing scenario enumerations (global-timeline + `timeline-read-rate-limit`) remain in force unchanged.

#### Scenario: Global test class covers self-visibility
- **WHEN** running `./gradlew :backend:ktor:test --tests '*GlobalTimelineServiceTest*'`
- **THEN** at least one test covers each of the six self-visibility items AND all pre-existing scenarios continue to pass

### Requirement: Global posts carry an editedAt edited indicator from the shared index-served subquery

Every post element in the `GET /api/v1/timeline/global` response (`GlobalPostDto`) SHALL carry an optional bare camelCase `editedAt` field (ISO-8601 string, the same form as `createdAt`). It SHALL be the post's most recent `post_edits.edited_at`, i.e. `MAX(post_edits.edited_at)` for that post, and it SHALL be `null` and omitted from the JSON (the app-wide `explicitNulls = false`) when the post has no `post_edits` rows. It SHALL NOT be derived from `posts.updated_at`.

The value SHALL come from the shared scalar fragment `POST_EDITED_AT_SQL` (`(SELECT MAX(pe.edited_at) FROM post_edits pe WHERE pe.post_id = p.id)`, declared once in `infra/supabase/.../PostsTimelineRepository.kt` and also used by `profile-post-lists` and `single-post-read`), projected as `edited_at` on the query's outer select. It is therefore keyed on rows the visibility arms already resolved, and a post hidden from the viewer yields no edit-existence signal. Adding it SHALL NOT change anything else in the canonical query: the `visible_posts` source, the bidirectional `user_blocks` exclusion, the own-content self arm, the keyset, and the page cap. No migration and no new index are introduced. The fragment SHALL be served by a `post_id`-leading `post_edits` index, never a sequential scan of `post_edits`.

#### Scenario: An edited post carries editedAt

- **GIVEN** a post visible to the viewer on the Global feed has two `post_edits` rows
- **WHEN** the viewer requests `GET /api/v1/timeline/global`
- **THEN** that post's element carries a bare camelCase `editedAt` equal to the later of the two `edited_at` values AND no snake_case `edited_at` key

#### Scenario: A never-edited post omits editedAt

- **GIVEN** a post visible to the viewer on the Global feed has no `post_edits` rows
- **WHEN** the viewer requests `GET /api/v1/timeline/global`
- **THEN** that post's element has no `editedAt` key

#### Scenario: The edited-at fragment is index-served

- **WHEN** the shared `POST_EDITED_AT_SQL` fragment is planned alone for one outer row inside a rolled-back transaction with `enable_seqscan = off`
- **THEN** the plan reads `post_edits` through `post_edits_post_id_idx` or `post_edits_temporal_idx` AND contains no `Seq Scan on post_edits`

### Requirement: Global posts carry the author Premium flag

Every post element in the `GET /api/v1/timeline/global` response (`GlobalPostDto`) SHALL carry a bare camelCase boolean `authorIsPremium`, always present, per `content-author-premium` § "One rule decides the author Premium flag". The canonical query SHALL project it as `author_is_premium` from the author's `users` row it already joins (inside each arm, passed through the outer select). Everything else in the query SHALL stay the same: the `visible_posts` source, the bidirectional `user_blocks` exclusion, the own-content self arm, the private-author gate, the keyset and the page cap.

#### Scenario: The flag follows the author's subscription

- **GIVEN** posts visible to the viewer on the Global feed by a `premium_active` author, a `free` author, an author whose subscription expired and a `premium_billing_retry` author
- **WHEN** the viewer requests `GET /api/v1/timeline/global`
- **THEN** `authorIsPremium` is `true` on the first author's post and `false` on the other three AND no element has a snake_case `author_is_premium` key

#### Scenario: A deleted Premium author's post has no flag

- **GIVEN** a post by a deleted author whose row still says `premium_active` is visible on the Global feed as "Akun Dihapus"
- **WHEN** the viewer requests `GET /api/v1/timeline/global`
- **THEN** that element's `authorIsPremium` is `false`

#### Scenario: The viewer's own post carries the viewer's own flag

- **GIVEN** the viewer is `premium_active` and has a post on the Global feed
- **WHEN** the viewer requests `GET /api/v1/timeline/global`
- **THEN** that element's `authorIsPremium` is `true`

