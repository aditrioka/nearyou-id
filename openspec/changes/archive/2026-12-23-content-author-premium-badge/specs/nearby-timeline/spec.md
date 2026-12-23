## ADDED Requirements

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

## MODIFIED Requirements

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
      "reply_count": <integer>
    }
  ],
  "nextCursor": "<string or null>"
}
```

(The example reflects the SHIPPED mixed-case wire of `TimelineRoutes.kt` — bare camelCase `authorUserId`/`authorUsername`/`authorDisplayName`/`distanceM`/`createdAt`/`nextCursor`; `@SerialName` snake_case `city_name`/`liked_by_viewer`/`reply_count`. `city_name` was added by V11 per § "Response projects city_name on every post as of V11" and is included here for example accuracy. The shape is UNCHANGED by `shadow-ban-feed-self-visibility` — self-arm rows serialize identically to visible-arm rows.)

**Location fields.** The app shows a city name and a rounded distance, so a post object SHALL carry only `city_name` and `distanceM` about where a post is.

- A post object SHALL carry no key other than the ones above plus the optional `imageUrl` and `editedAt`. In particular it SHALL NOT carry the post's coordinates under any name. This also holds for the viewer's own self-arm rows.
- The `distanceM` field, WHEN PRESENT, MUST be the distance the app shows, in meters: the distance from the caller to the post's approximate position (§ "Nearby uses a post's approximate position"), computed by `ST_Distance` in the SQL query and passed through `DistanceRenderer.roundMeters` (`distance-rendering`). It is therefore always a whole number of kilometres and never below `5000.0`.

**Hidden distance.** As of the `hide-distance` capability, `distanceM` is **conditionally present**: it MUST be OMITTED from a post's response object (via the app-wide `explicitNulls = false`; neither a number nor `null` on the wire) when the symmetric hide-distance rule applies to that (author, viewer) pair — i.e. when the post author's hide-distance preference is effective OR the requesting viewer's preference is effective (effectiveness = `hide_distance_opt_in = TRUE AND subscription_status IN ('premium_active','premium_billing_retry')`, per the `hide-distance` capability). Suppressing `distanceM` MUST NOT change which posts are returned, their order, the radius filter, or the `city_name` value — only the presence of the distance number. The canonical query is extended to project the **author's** effective-hide input from the existing per-arm author join (no new JOIN); the **viewer's** effective-hide is read from the auth principal (no per-request `users` SELECT in the timeline handler — preserving the `timeline-read-rate-limit` invariant), not from the query.

The `liked_by_viewer` field MUST be a JSON Boolean and MUST be present on EVERY post in the response (never omitted, never null). It MUST be `true` if and only if a `post_likes` row exists with `(post_id = <that post's id>, user_id = <caller>)`; otherwise `false`. The value is derived from the `LEFT JOIN post_likes` in the canonical query.

The `reply_count` field (added in V8) MUST be a JSON integer ≥ 0 and MUST be present on EVERY post in the response (never omitted, never null). It MUST equal the count of `post_replies` rows for the post where the reply's author is shadow-ban-visible (`JOIN visible_users`) AND the reply is not soft-deleted (`deleted_at IS NULL`). Viewer-block exclusion is DELIBERATELY NOT applied to this counter (privacy tradeoff; per-viewer count would leak block state). The value is derived from the `LEFT JOIN LATERAL` sub-scalar in the canonical query.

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
