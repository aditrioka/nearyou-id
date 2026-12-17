## MODIFIED Requirements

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
      "content": "<string>",
      "city_name": "<string>",
      "createdAt": "<ISO-8601 UTC>",
      "liked_by_viewer": <boolean>,
      "reply_count": <integer>
    }
  ],
  "nextCursor": "<string or null>"
}
```

The shape is identical to Nearby **minus** `distanceM`. The only location field is `city_name`: a post object SHALL carry no key other than the ones above plus the optional `imageUrl` and `editedAt`, and in particular SHALL NOT carry the post's coordinates under any name, including on the viewer's own self-arm rows. Global MUST NOT include a `distanceM` field at all (neither as `null` nor as a number) — it is a chronological feed with no reference point. (The shape is UNCHANGED by `shadow-ban-feed-self-visibility` — self-arm rows serialize identically to visible-arm rows.)

The `city_name` field MUST be a JSON string and MUST be present on EVERY post in the response (never omitted). It MUST equal `posts.city_name` as populated by the `posts_set_city_tg` trigger (see `region-polygons` capability). If the underlying DB value is NULL (legacy pre-trigger post or polygon-coverage gap), the field MUST serialize as the empty string `""`, never as JSON `null` and never omitted.

The `liked_by_viewer` and `reply_count` fields MUST behave exactly as in the Nearby and Following specs: `liked_by_viewer` is derived from the V7 LEFT JOIN, `reply_count` from the V8 LEFT JOIN LATERAL, both always present and never null.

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
