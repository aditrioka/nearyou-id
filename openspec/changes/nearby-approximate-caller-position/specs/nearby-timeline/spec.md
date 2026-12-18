## ADDED Requirements

### Requirement: The caller's position is rounded to a grid

The endpoint SHALL use an approximate caller position. After the envelope check and the radius checks, the server SHALL round `lat` and `lng` each to the nearest `0.01` degree. Inside the envelope such a cell is about 1.1 km in both directions.

- The rounded position SHALL be the only caller position the canonical query receives. It is the `:lat` and `:lng` of both `ST_DWithin` (the radius filter, in both arms) and `ST_Distance` (the distance).
- The rounding SHALL happen in one place, `NearbyTimelineService`.
- The request, the response shape and the error codes do not change. The server SHALL NOT return the rounded position.
- `POST /api/v1/posts` SHALL keep the position as sent (`post-creation`).

#### Scenario: Two positions in one cell give the same response
- **GIVEN** a post 19.9 km north of `(-6.20, 106.80)` and a post 7.4 km north of it
- **WHEN** the same viewer requests Nearby with `radius_m=20000` from `(-6.2049, 106.8049)` and from `(-6.1951, 106.7951)`
- **THEN** both responses are identical AND both contain the two posts AND the nearer post has `distanceM = 7000.0`

#### Scenario: Positions on both sides of a cell border
- **GIVEN** a post 19.9 km north of `(-6.20, 106.80)`
- **WHEN** a viewer requests Nearby with `radius_m=20000` from `(-6.2049, 106.80)` and from `(-6.2051, 106.80)`
- **THEN** the first response equals the one for `(-6.20, 106.80)` and contains the post AND the second equals the one for `(-6.21, 106.80)` and does not

#### Scenario: The query receives only the rounded position
- **WHEN** `NearbyTimelineService.nearby` is called with `(-6.2049, 106.8049)`
- **THEN** the repository is called with `(-6.2, 106.8)`

#### Scenario: A corner of the envelope stays inside it
- **WHEN** the position is `(-11.0, 94.0)` or `(6.5, 142.0)`, or within half a cell of either and inside the envelope
- **THEN** the rounded position is inside the envelope

#### Scenario: Later pages stay consistent inside a cell
- **GIVEN** 35 posts within the radius of a cell's rounded position
- **WHEN** a viewer reads page 1 from one position in the cell and page 2, with its cursor, from another position in the same cell
- **THEN** page 1 has 30 posts, page 2 has the other 5, in the same overall order, AND no post is skipped or repeated

## MODIFIED Requirements

### Requirement: Coordinate envelope check (reuses post-creation guard)

The endpoint SHALL reject requests where `lat` is outside `[-11.0, 6.5]` or `lng` is outside `[94.0, 142.0]` with HTTP 400 code `location_out_of_bounds`. This MUST use the same envelope and error code as `post-creation`'s envelope check. The check SHALL run on `lat` and `lng` as sent, before they are rounded (§ "The caller's position is rounded to a grid").

#### Scenario: Out-of-envelope rejected
- **WHEN** the request has `lat=10.0, lng=120.0`
- **THEN** the response is HTTP 400 with `error.code = "location_out_of_bounds"` AND no DB query executes

#### Scenario: A position just outside the envelope is rejected, not rounded into it
- **WHEN** the request has `lat=6.504, lng=106.8`
- **THEN** the response is HTTP 400 with `error.code = "location_out_of_bounds"` AND no DB query executes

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
20. `distanceM` is the rounded distance, for a post nearer than 5 km and for one farther away.
21. Two positions in one grid cell give the same response, for a post at the edge of the radius and for the shown distance.
22. Two positions on different sides of a cell border each give the response of their own cell.
23. A position just outside the envelope is rejected, although its rounded value would be inside.
24. Page 2 requested with another position from the same cell continues page 1 without a gap or a repeat.

#### Scenario: Test class exists
- **WHEN** running `./gradlew :backend:ktor:test --tests '*NearbyTimelineServiceTest*'`
- **THEN** the class is discovered AND every scenario above corresponds to at least one `@Test` method
