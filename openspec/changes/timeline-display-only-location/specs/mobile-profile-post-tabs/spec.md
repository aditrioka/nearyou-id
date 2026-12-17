## MODIFIED Requirements

### Requirement: A profile-posts data seam maps both list reads to one sealed outcome

`:mobile:app` SHALL have a `data/profile/ProfilePostsApiClient` and a `ProfilePostsRepository`, bound as Koin singletons with `single<ProfilePostsFlow> { get<ProfilePostsRepository>() }` on the shared bearer-authed `HttpClient`.

**Calls.**

- `loadUserPosts(userId, cursor)` issues `GET /api/v1/users/{userId}/posts`.
- `loadLikedPosts(cursor)` issues `GET /api/v1/user/liked-posts`.
- The optional `cursor` is a query parameter. Neither call sends an `X-Session-Id` header.

**Body.** The body SHALL be decoded with the existing `GlobalPostDto` element type (the shipped mixed-case wire), not a re-declared post DTO. That type declares no coordinate field, and neither the profile lists nor Global send coordinates.

**Outcome.** Each read SHALL map to exactly one member of a sealed `ProfilePostsOutcome`, keyed on the HTTP status:

| Response | Outcome |
|---|---|
| `200` | `Loaded(posts, nextCursor)` |
| `404` | `NotFound` |
| `403` whose `error.code` is `profile_private` | `Private` |
| `400` | `Error` |
| a terminal `401` (one that survived the `Auth` refresh) | `SessionExpired` |
| `5xx`, transport failure, an unparseable `200`, and any other status (including an auth-boundary `403 account_*`) | `NetworkError` |

- The `403` code is read only to tell the private gate apart from the auth-boundary `403` that every authed route can return.
- There SHALL be no generic wildcard into a success member.
- `CancellationException` SHALL be rethrown.
- The client SHALL NOT reimplement token attachment or refresh, and SHALL NOT log bodies.

#### Scenario: A 200 page decodes with the Global post wire
- **GIVEN** a MockEngine answering `GET /api/v1/users/u1/posts` with `200` and one post in the shipped `GlobalPostDto` shape, plus `"nextCursor": "c2"`
- **WHEN** `loadUserPosts("u1", null)` runs
- **THEN** the outcome is `Loaded` with that post AND `nextCursor = "c2"`

#### Scenario: The private gate and the constant not-found map to their own members
- **WHEN** the posts read answers `403 {"error":{"code":"profile_private"}}`, and separately `404 {"error":{"code":"user_not_found"}}`
- **THEN** the outcomes are `Private` and `NotFound` respectively

#### Scenario: An auth-boundary 403 is not the private state
- **WHEN** the posts read answers `403 {"error":{"code":"account_banned"}}`
- **THEN** the outcome is `NetworkError`, not `Private`

#### Scenario: The liked read hits the self-only path with the cursor
- **WHEN** `loadLikedPosts("c9")` runs
- **THEN** exactly one `GET /api/v1/user/liked-posts?cursor=c9` is issued AND no `X-Session-Id` header is sent

#### Scenario: Failures map to typed members and cancellation propagates
- **WHEN** the read answers `500`, then `400`, then a terminal `401`, then the transport throws, then the caller is cancelled
- **THEN** the outcomes are `NetworkError`, `Error`, `SessionExpired`, `NetworkError`, and the `CancellationException` is rethrown
