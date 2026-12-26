# profile-post-lists Specification

## Purpose
The profile-post-lists capability provides the two backend list reads behind the mobile profile's post tabs (mockup frame 3). `GET /api/v1/users/{user_id}/posts` lists one author's posts, newest first, and the self-only `GET /api/v1/user/liked-posts` lists the caller's liked posts, newest like first. Both are keyset-paginated per docs/05 and return the shipped `GlobalPostDto` wire, which carries no coordinates. Other-author reads go through `visible_posts` with bidirectional block exclusion and the constant 404 for a hidden or blocked target. The caller's own list and liked own posts use the own-content path, so a shadow-banned caller still sees their own posts. An effectively-private author's list answers `403 profile_private` to a non-follower, and that author's posts drop out of a non-follower's liked list (operator decision 2026-12-06). Neither read is charged to the timeline read limiter.
## Requirements
### Requirement: GET /api/v1/users/{user_id}/posts lists one author's posts newest first

A Ktor route SHALL be registered at `GET /api/v1/users/{user_id}/posts` requiring Bearer JWT auth via `AUTH_PROVIDER_USER`. It SHALL accept an optional `cursor` query parameter and respond `200 OK` with:

```json
{ "posts": [ <GlobalPostDto>, … ], "nextCursor": "<opaque>" }
```

- **Post shape.** Each element SHALL use the shipped `GlobalPostDto` wire shape (`global-timeline`), which has no coordinates: `id`, `authorUserId`, `authorUsername`, `authorDisplayName`, `content`, `city_name`, `createdAt`, `liked_by_viewer`, `reply_count`, `like_count`, and `imageUrl` (omitted when absent).
  - The `latitude` and `longitude` keys SHALL be absent: the profile lists show no map and no distance (data minimisation). The SQL SHALL NOT read `display_location` or `actual_location`.
  - A NULL `city_name` SHALL serialize as `""`.
- **`nextCursor`** SHALL be omitted on the last page.
- **Ordering.** Posts SHALL be ordered by `(created_at DESC, id DESC)` and keyset-paginated: a page holds at most 30 posts. The repository reads 31 rows; when the 31st exists, the response carries `nextCursor` encoding the 30th row's `(created_at, id)`. A request carrying that cursor SHALL return only posts strictly older in `(created_at, id)` order.
- **No OFFSET.** The endpoint SHALL NOT use OFFSET pagination.
- **Counters.** `liked_by_viewer` SHALL reflect whether the caller has a `post_likes` row for the post. `reply_count` SHALL use the shipped Global reply counter (non-deleted replies by `visible_users` authors; viewer blocks not applied). `like_count` SHALL be the public like count (`post-likes` § "Post reads carry the public like count"), on this endpoint and on the liked list.

#### Scenario: First page lists the author's posts newest first
- **GIVEN** a public user T with 3 visible posts created at t1 < t2 < t3, and a viewer V who neither blocks nor is blocked by T
- **WHEN** V calls `GET /api/v1/users/{T}/posts`
- **THEN** the response is `200` with posts ordered t3, t2, t1, each carrying `authorUserId = T` AND no `nextCursor` key

#### Scenario: Pagination splits at 30 and the cursor continues strictly older
- **GIVEN** T has 35 visible posts
- **WHEN** V reads page 1, then requests page 2 with the returned `nextCursor`
- **THEN** page 1 has 30 posts and a `nextCursor`; page 2 has the 5 older posts, no overlap with page 1, and no `nextCursor`

#### Scenario: liked_by_viewer reflects the caller's like
- **GIVEN** V has liked one of T's posts
- **WHEN** V reads T's posts
- **THEN** that post has `liked_by_viewer = true` and every other post has `liked_by_viewer = false`

#### Scenario: Profile list posts carry no coordinates
- **WHEN** V reads T's posts, and separately V reads their liked list
- **THEN** no post object in either response has a `latitude` or `longitude` key

#### Scenario: A malformed cursor is rejected
- **WHEN** V calls the endpoint with `cursor=not-a-cursor`
- **THEN** the response is `400` with error code `invalid_cursor`

### Requirement: Other-author lists are shadow-ban-safe and block-aware with the constant not-found

When `{user_id}` is not the caller, the service SHALL first resolve the target through `visible_users` with a bidirectional `user_blocks` predicate:

- An unknown UUID, a soft-deleted user, a shadow-banned user, or a user blocked in either direction SHALL produce `404` with the body `{"error":{"code":"user_not_found"}}`. The body SHALL be emitted byte-identically to the `user-profile-read` constant body, with no cause or direction hint. The route SHALL use the one shared constant that the profile read and the follow routes also use.
- The block check SHALL precede the private gate. A blocked pair SHALL get the constant 404 even when the target is effectively private, never `403 profile_private`, so a blocked user cannot learn the target's private state.
- When the target resolves, the posts SHALL be read from `visible_posts`, which excludes auto-hidden posts, soft-deleted posts and shadow-banned authors.
- The SQL SHALL carry the bidirectional `author_id NOT IN (… user_blocks …)` exclusion (`BlockExclusionJoinRule`), so a block created between the access check and the list read still excludes the rows.

A non-UUID `user_id` SHALL produce `400 invalid_request`. A missing or invalid JWT SHALL produce `401`.

#### Scenario: Blocked in either direction is the constant 404
- **WHEN** V has blocked T, and separately T has blocked V, and V calls `GET /api/v1/users/{T}/posts`
- **THEN** both responses are `404` with a body byte-identical to `{"error":{"code":"user_not_found"}}`

#### Scenario: A block beats the private gate
- **GIVEN** T is effectively private
- **WHEN** T has blocked V, and separately V has blocked T, and V calls `GET /api/v1/users/{T}/posts`
- **THEN** both responses are the constant `404 user_not_found` body, not `403 profile_private`

#### Scenario: Shadow-banned, deleted and unknown targets are the constant 404
- **WHEN** V lists the posts of a shadow-banned user, of a soft-deleted user, and of a random unknown UUID
- **THEN** each response is `404` with the identical constant body

#### Scenario: Auto-hidden and deleted posts are excluded for other viewers
- **GIVEN** T has one visible post, one `is_auto_hidden = TRUE` post and one soft-deleted post
- **WHEN** V lists T's posts
- **THEN** only the visible post is returned

#### Scenario: Malformed id and missing auth
- **WHEN** V calls `GET /api/v1/users/not-a-uuid/posts`, and separately the endpoint is called without a JWT
- **THEN** the first is `400` with code `invalid_request` AND the second is `401`

### Requirement: The caller's own list uses the own-content path

When `{user_id}` equals the caller, the list SHALL be read on the own-content path: raw `posts` scoped to `author_id = caller AND deleted_at IS NULL`, with no `is_auto_hidden`, shadow-ban or `user_blocks` filter. It SHALL be allowlisted via `@AllowRawPostsRead` / `@AllowMissingBlockJoin` with a reason, exactly as the shipped Global self arm. A shadow-banned caller and a caller with an auto-hidden post therefore see their own list unchanged, which keeps ban state undetectable. The private gate never applies to the caller's own list.

#### Scenario: A shadow-banned author sees their own posts
- **GIVEN** caller A has `is_shadow_banned = TRUE` and 2 non-deleted posts
- **WHEN** A calls `GET /api/v1/users/{A}/posts`
- **THEN** the response is `200` with both posts

#### Scenario: An auto-hidden own post stays visible to its author, a deleted one does not
- **GIVEN** A has one `is_auto_hidden = TRUE` post and one soft-deleted post
- **WHEN** A lists their own posts
- **THEN** the auto-hidden post is returned AND the soft-deleted post is not

#### Scenario: An effectively-private caller sees their own list
- **GIVEN** A is effectively private
- **WHEN** A lists their own posts
- **THEN** the response is `200` with A's posts, not `403`

### Requirement: An effectively-private author's list is follower-gated

When the resolved other-user target is **effectively private** and the caller has no `follows` edge to the target, the endpoint SHALL respond `403` with `{"error":{"code":"profile_private"}}` and no posts.

- **Effectively private** uses the canonical formula in `private-profile` § When an account is effectively private, through the shared SQL fragment. A deleted target never reaches this check: it answers `404`.
- A caller who follows the target SHALL get the normal `200` list.
- A Free target with a stale opt-in (and no grace) is not effectively private, so the list is returned.

#### Scenario: A non-follower of a private author is refused
- **GIVEN** T has `private_profile_opt_in = TRUE` AND `subscription_status = 'premium_active'`, and V does not follow T
- **WHEN** V calls `GET /api/v1/users/{T}/posts`
- **THEN** the response is `403` with code `profile_private` AND the body carries no posts

#### Scenario: A follower of a private author gets the list
- **GIVEN** the same private T, and V follows T
- **WHEN** V lists T's posts
- **THEN** the response is `200` with T's visible posts

#### Scenario: The grace window keeps the gate; a stale Free opt-in does not
- **WHEN** T is Free with a future `privacy_flip_scheduled_at`, and separately T is Free with `private_profile_opt_in = TRUE` and no grace, and a non-follower V lists T's posts each time
- **THEN** the first is `403 profile_private` AND the second is `200`

### Requirement: GET /api/v1/user/liked-posts lists the caller's liked posts, self-only

A Ktor route SHALL be registered at `GET /api/v1/user/liked-posts` (Bearer JWT via `AUTH_PROVIDER_USER`, optional `cursor`). It SHALL respond `200` with the same `{ "posts": [GlobalPostDto…], "nextCursor" }` envelope, listing the posts the **caller** has liked.

- **Post shape.** Each element SHALL be the same coordinate-free `GlobalPostDto` as the author list: no `latitude` / `longitude` keys, and the SQL SHALL NOT read `display_location` or `actual_location`.
- **Ordering.** Posts SHALL be ordered by like time descending: `(post_likes.created_at DESC, post id DESC)`, page 30 with a 31-row probe. When the 31st row exists, the cursor SHALL encode the 30th row's **like** time and post id, never the post's creation time.
- **`liked_by_viewer`** SHALL be `true` on every row.
- **Self-only.** There SHALL be no endpoint that lists another user's liked posts. The route takes no user id, so the caller's likes are the only ones reachable.
- **Visibility.** The read SHALL use the viewer-aware two-arm shape:
  - a visible arm for posts authored by others: `visible_posts`, the bidirectional `user_blocks` exclusion against the author, and the private gate below;
  - an own-content self arm for the caller's likes on their own non-deleted posts (raw `posts`, allowlisted). A shadow-banned caller keeps seeing a liked own post.
- **Private gate (visible arm).** A post whose author is effectively private (the canonical formula, including the 72 h grace term) SHALL be listed only when the caller follows that author.

#### Scenario: Liked posts are listed most recently liked first
- **GIVEN** V liked post P1 at l1 and then post P2 at l2 > l1, where P2 is older than P1 by creation time
- **WHEN** V calls `GET /api/v1/user/liked-posts`
- **THEN** the response lists P2 before P1, both with `liked_by_viewer = true`

#### Scenario: Liked-list pagination by like time
- **GIVEN** V has liked 32 visible posts, liking them in the reverse of their creation order (the newest post liked first)
- **WHEN** V reads page 1 and then page 2 with its `nextCursor`
- **THEN** page 1 has the 30 most recently liked posts with a `nextCursor`, and page 2 has the 2 earliest-liked posts with no overlap and no `nextCursor`

#### Scenario: Blocked, hidden, deleted and gated posts drop out of the liked list
- **GIVEN** V liked posts by: an author V blocked, an author who blocked V, a shadow-banned author, an auto-hidden post, a soft-deleted post, an effectively-private author V does not follow, and an effectively-private author V follows
- **WHEN** V reads the liked list
- **THEN** only the post by the followed private author is returned

#### Scenario: The grace window gates the liked list
- **GIVEN** V liked a post by a Free author A whose `privacy_flip_scheduled_at` is in the future, and a post by a Free author B with a stale `private_profile_opt_in = TRUE` and no grace, and V follows neither
- **WHEN** V reads the liked list
- **THEN** B's post is returned AND A's post is not

#### Scenario: A liked own post stays listed for a shadow-banned liker
- **GIVEN** V is shadow-banned and has liked their own non-deleted post
- **WHEN** V reads the liked list
- **THEN** the own post is returned

#### Scenario: Unliking removes the post
- **GIVEN** V liked post P and then removed the like
- **WHEN** V reads the liked list
- **THEN** P is not returned

### Requirement: The profile post lists are not charged to the timeline read limiter

Neither `GET /api/v1/users/{user_id}/posts` nor `GET /api/v1/user/liked-posts` SHALL consult `TimelineReadRateLimiter` or any other read-side rate limiter (operator decision 2026-12-06). They SHALL NOT read or write the `{scope:rate_timeline_rolling}` / `{scope:rate_timeline_session}` buckets, and their responses SHALL carry no `upsell` key. This matches the other non-timeline list reads (replies, followers, following).

#### Scenario: A hard-capped Free user can still read a profile list
- **GIVEN** a Free caller whose timeline rolling bucket is at its 150-post hard cap
- **WHEN** the caller lists a public user's posts and their own liked posts
- **THEN** both responses are `200` with posts AND no `upsell` key, AND the caller's timeline buckets are unchanged

### Requirement: Profile list posts carry the editedAt edited indicator

Every `GlobalPostDto` element returned by `GET /api/v1/users/{user_id}/posts` (both the other-author path and the caller's own-content path) and by `GET /api/v1/user/liked-posts` SHALL carry the optional bare camelCase `editedAt` field with the same contract as the Global timeline: the post's most recent `post_edits.edited_at` (ISO-8601), omitted when the post has no `post_edits` rows, never derived from `posts.updated_at`. Each of the three list queries SHALL project it through the shared `POST_EDITED_AT_SQL` fragment keyed on the resolved row (`$POST_EDITED_AT_SQL AS edited_at`), so it adds no edit-existence signal for a post the list does not return. Access resolution, the constant 404, the `403 profile_private` gate, block exclusion, the own-content path, the keysets and the absence of coordinates SHALL be unchanged.

#### Scenario: An edited post in an author's list carries editedAt

- **GIVEN** author A's visible post has one `post_edits` row
- **WHEN** another viewer requests `GET /api/v1/users/{A}/posts`
- **THEN** that post's element carries `editedAt` equal to that row's `edited_at`

#### Scenario: The caller's own list and liked list carry editedAt for edited posts only

- **GIVEN** the caller has an edited own post and an unedited own post, and has liked another author's edited post
- **WHEN** the caller requests `GET /api/v1/users/{self}/posts` and `GET /api/v1/user/liked-posts`
- **THEN** the edited own post and the liked edited post carry `editedAt` AND the unedited own post has no `editedAt` key

### Requirement: Profile list posts carry the author Premium flag

Every element returned by `GET /api/v1/users/{user_id}/posts` (the other-author path and the caller's own-content path) and by `GET /api/v1/user/liked-posts` SHALL carry the bare camelCase boolean `authorIsPremium`, always present, with the same contract as the Global timeline (`content-author-premium` § "One rule decides the author Premium flag"). Access resolution, the constant 404, the `403 profile_private` gate, block exclusion, the own-content path, the keysets and the absence of coordinates SHALL be unchanged.

#### Scenario: Another user's list carries their flag

- **GIVEN** a `premium_active` author and a `free` author, each with a visible post
- **WHEN** a viewer requests `GET /api/v1/users/{user_id}/posts` for each
- **THEN** every element of the first list has `authorIsPremium = true` AND every element of the second has `false`

#### Scenario: The own list and the liked list carry it too

- **GIVEN** a `premium_active` caller with an own post, who has liked their own post, a `free` author's post and a `premium_billing_retry` author's post
- **WHEN** the caller requests their own posts and `GET /api/v1/user/liked-posts`
- **THEN** the caller's own post has `authorIsPremium = true` in both lists AND the two liked posts by others have `false`

#### Scenario: A liked post by a deleted Premium author has no flag

- **GIVEN** the caller liked a post whose author was deleted while `premium_active`
- **WHEN** the caller requests `GET /api/v1/user/liked-posts`
- **THEN** that element's `authorIsPremium` is `false`

