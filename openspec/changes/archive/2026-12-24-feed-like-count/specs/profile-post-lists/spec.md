## MODIFIED Requirements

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
