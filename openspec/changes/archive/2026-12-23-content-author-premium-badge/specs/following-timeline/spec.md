## ADDED Requirements

### Requirement: Following posts carry the author Premium flag

Every post element in the `GET /api/v1/timeline/following` response (`FollowingPostDto`) SHALL carry a bare camelCase boolean `authorIsPremium`, always present, per `content-author-premium` § "One rule decides the author Premium flag". The canonical query SHALL project it as `author_is_premium` from the author's `users` row it already joins. Everything else in the query SHALL stay the same: the `visible_posts` source, the bidirectional `user_blocks` exclusion, the follows filter (and the deliberate absence of a self arm), the keyset and the page cap.

#### Scenario: The flag follows the author's subscription

- **GIVEN** posts visible to the viewer on the Following feed by a `premium_active` author, a `free` author, an author whose subscription expired and a `premium_billing_retry` author
- **WHEN** the viewer requests `GET /api/v1/timeline/following`
- **THEN** `authorIsPremium` is `true` on the first author's post and `false` on the other three AND no element has a snake_case `author_is_premium` key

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
      "authorIsPremium": <Boolean>,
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
