## MODIFIED Requirements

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

(The example reflects the SHIPPED mixed-case wire of `TimelineRoutes.kt`; `city_name` was added by V11 per § "Response projects city_name on every post as of V11" and is included here for example accuracy.)

The response shape is IDENTICAL to `nearby-timeline` MINUS the `distanceM` field AND inclusive of both the `liked_by_viewer` field (added in V7) and the `reply_count` field (added in V8). The only location field is `city_name`: a post object SHALL carry no key other than the ones above plus the optional `imageUrl` and `editedAt`, and in particular SHALL NOT carry the post's coordinates under any name. The canonical query SHALL NOT read `display_location` or `actual_location`.

The `liked_by_viewer` field MUST be a JSON Boolean and MUST be present on EVERY post in the response (never omitted, never null). It MUST be `true` if and only if a `post_likes` row exists with `(post_id = <that post's id>, user_id = <caller>)`; otherwise `false`. The value is derived from the `LEFT JOIN post_likes` in the canonical query.

The `reply_count` field (added in V8) MUST be a JSON integer ≥ 0 and MUST be present on EVERY post in the response (never omitted, never null). It MUST equal the count of `post_replies` rows for the post where the reply's author is shadow-ban-visible (`JOIN visible_users`) AND the reply is not soft-deleted (`deleted_at IS NULL`). Viewer-block exclusion is DELIBERATELY NOT applied to this counter (privacy tradeoff; per-viewer count would leak block state). The value is derived from the `LEFT JOIN LATERAL` sub-scalar in the canonical query.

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

### Requirement: Existing Following response fields unchanged

V11 MUST NOT remove, rename, or change the type of any Following response field that existed before it. Following does NOT include `distance_m` (correct — Following is chronological, not geographic). The addition of `city_name` is the only response-shape change from V10 to V11 on the Following endpoint. `timeline-display-only-location` later removed `latitude` and `longitude` (see "Response shape (posts minus distance)").

#### Scenario: distance_m still absent
- **WHEN** the Following response contains any post
- **THEN** no post object contains a `distance_m` key (unchanged from V6)

#### Scenario: liked_by_viewer and reply_count still present
- **WHEN** the Following response contains any post
- **THEN** the post object contains `liked_by_viewer` (Boolean) AND `reply_count` (integer), both never omitted and never null (unchanged from V7/V8)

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
