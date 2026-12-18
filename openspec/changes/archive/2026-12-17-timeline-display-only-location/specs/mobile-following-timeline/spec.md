## MODIFIED Requirements

### Requirement: Response DTOs mirror the SHIPPED Following wire and carry no distance

`FollowingTimelineApiClient` SHALL define `@Serializable` response DTOs whose wire field names match the **shipped** backend serialization in `backend/ktor/src/main/kotlin/id/nearyou/app/timeline/TimelineRoutes.kt` (the Following handler's `FollowingPostDto` / `FollowingResponse`) and `Upsell` — which is **mixed-case, NOT uniformly snake_case**, and which has **NO `distanceM`** (Following has no spatial filter). The mobile DTOs MUST be generated from that shipped source, NOT from any spec's snake_case JSON example. Specifically:
- Per-post bare (camelCase) wire names, no `@SerialName`: `id`, `authorUserId`, `authorUsername` (String), `authorDisplayName` (String), `content`, `createdAt` (String). There SHALL be NO `distanceM` field.
- Per-post `@SerialName` snake_case: `@SerialName("city_name") cityName` (String), `@SerialName("liked_by_viewer") likedByViewer` (Boolean), `@SerialName("reply_count") replyCount` (Int).
- Top-level: `posts: List<…>`, bare `nextCursor: String? = null` (camelCase on the wire), `upsell: UpsellDto? = null` (bare `soft: Boolean = false`, `hard: Boolean = false`).

The `authorUsername` / `authorDisplayName` fields are required non-null `String`s — the backend sends them on every post (NOT NULL since V2, added to this endpoint by `mobile-timeline-card-redesign`). The optional `upsell` object and `nextCursor` MUST tolerate absence/null (the shared `Json` already sets `ignoreUnknownKeys` + `explicitNulls = false`; the backend uses `@EncodeDefault(NEVER)`). Since Following has no distance, the card renders no distance string and `:shared:distance` `DistanceRenderer` is NOT invoked on this surface.

The DTO SHALL declare no coordinate field. The server sends none; a body from an older server that still carries `latitude` / `longitude` parses too, because unknown keys are ignored.

#### Scenario: Full Following post shape parses against the shipped mixed-case, distance-less wire

- **GIVEN** a MockEngine returning a 200 body whose post object uses the SHIPPED Following wire keys (`authorUserId`, `authorUsername`, `authorDisplayName`, `createdAt` camelCase; `city_name`, `liked_by_viewer`, `reply_count` snake; NO `distanceM`) plus top-level `nextCursor` and no `upsell`
- **WHEN** the response is parsed
- **THEN** parsing succeeds AND the parsed post exposes `content`, `cityName`, `createdAt`, `likedByViewer`, `replyCount`, `authorUsername`, and `authorDisplayName` AND `nextCursor` is present AND `upsell` is null (absent tolerated)

#### Scenario: A body that still carries coordinate keys parses

- **GIVEN** a post object in the shipped wire plus the extra keys `latitude` and `longitude` (an older server)
- **WHEN** the response is parsed
- **THEN** parsing succeeds AND the DTO exposes no coordinate

#### Scenario: snake_case-only body would fail — guards against the stale-spec assumption

- **GIVEN** a MockEngine returning a post object using snake_case `author_user_id` / `author_username` / `author_display_name` / `created_at` / top-level `next_cursor` (a stale-spec JSON shape, NOT the shipped wire)
- **THEN** those fields do NOT populate the mobile DTO (they are absent under the shipped wire names) — a test fixture MUST use the shipped mixed-case keys so this regression cannot slip in

#### Scenario: No distance field is defined or rendered

- **WHEN** inspecting the `FollowingPostDto` definition and the `FollowingTimelineScreen` card
- **THEN** `FollowingPostDto` declares no `distanceM` field AND the card invokes no `DistanceRenderer` and renders no distance string

### Requirement: Fetch outcome mapping is HTTP-status-driven with no generic fallthrough

`FollowingTimelineRepository` SHALL map each fetch result to exactly one member of a sealed `FollowingTimelineOutcome`, keyed on the HTTP **status code** and transport-failure type (NOT on a parsed `error.code`), with no generic "load failed" fallthrough:
- **HTTP 200** → `Loaded(posts, nextCursor, upsell)`. Because the rate-limit hard cap is also a 200 (empty `posts` + `upsell.hard = true`), the hard/soft presentation is derived from the parsed `upsell` flags, NOT from a distinct status.
- **HTTP 401** (terminal — survived the shipped Ktor `Auth` `refreshTokens` because the refresh failed, or because the server still rejected the refreshed token on the plugin's retry) → a dedicated `SessionExpired` outcome. It MUST NOT map to `NetworkError` or `Error`. The shipped `Auth` plugin still owns the refresh attempt, and `SessionInvalidator` still owns the re-route to `SignInScreen`; this mapping only guarantees the brief pre-re-route render is a neutral redirect placeholder, never the connectivity copy. The repository MUST NOT reimplement 401 refresh/retry.
- **HTTP 400** (`invalid_cursor` — not expected on the always-valid first page) → a retryable `Error` outcome with a diagnostic emitted to logs (NOT a silent no-op, NOT a crash). The diagnostic MUST log the **status + exception-type only** (e.g. `status=400` / `cause::class.simpleName`) and MUST NOT interpolate `cause.message`, or any response-body field. The shipped `LogLevel.HEADERS` already keeps bodies out of the logs, so the diagnostic sink is the one remaining place a body value (post text, an author id) could leak. Mirror the shipped `GlobalTimelineRepository` diagnostic.
- **HTTP 5xx or network/IO failure** → `NetworkError` (retryable). A genuine transport failure (caught `IOException` / timeout / host-unreachable) keeps mapping here — distinct from the terminal-401 `SessionExpired`.
- **Any other unenumerated non-2xx status** → the defined `NetworkError` fallback (retryable). Because the mapping is over an `Int` status, a defined fallback MUST remain — the "no generic fallthrough" rule bans a generic "load failed" *copy*, NOT a `when` `else`/fallback branch. The fix is to branch `401` explicitly to `SessionExpired` ahead of this fallback.

#### Scenario: 200 maps to Loaded carrying posts, cursor, and upsell

- **GIVEN** a MockEngine returning 200 with 3 posts, top-level `nextCursor = "tok"`, and `upsell.soft = true`
- **WHEN** the repository processes the response
- **THEN** the outcome is `Loaded` with 3 posts AND `nextCursor = "tok"` AND the parsed `upsell.soft = true`

#### Scenario: Hard-cap 200 (empty + upsell.hard) maps to Loaded, not Error

- **GIVEN** a MockEngine returning 200 with `{ posts: [], nextCursor: null, upsell: { hard: true } }`
- **WHEN** the repository processes the response
- **THEN** the outcome is `Loaded` with empty posts AND `upsell.hard = true` (the screen renders the hard-limit state; this is NOT mapped to `Error`/`NetworkError`)

#### Scenario: Terminal 401 maps to SessionExpired, never NetworkError

- **GIVEN** a MockEngine that responds 401 to the Following fetch AND responds 401 to the subsequent `POST /api/v1/auth/refresh` (a terminal 401 surfaced by the `Auth` plugin)
- **WHEN** the repository processes the result
- **THEN** the outcome is `SessionExpired` AND it is NOT `NetworkError` AND NOT the retryable `Error` AND the `signin_error_network` (connectivity) copy is not the selected state

#### Scenario: A 401 on the retry after a successful refresh maps to SessionExpired

- **GIVEN** a token is stored AND a MockEngine that responds 401 to the Following fetch, `200` with a fresh pair to `POST /api/v1/auth/refresh`, AND 401 again to the retried Following fetch carrying the fresh access token
- **WHEN** the repository processes the result
- **THEN** the outcome is `SessionExpired` AND the shared client has invalidated the session (the token store is cleared), so `SessionExpiryEffect` re-routes instead of leaving the redirect placeholder stranded

#### Scenario: 5xx / network-IO maps to NetworkError

- **GIVEN** a MockEngine returning bare HTTP 500 (or throwing `IOException`)
- **WHEN** the repository processes the result
- **THEN** the outcome is `NetworkError` AND no crash occurs AND the outcome is NOT `SessionExpired`

#### Scenario: 400 invalid_cursor maps to retryable Error with a coord-safe diagnostic

- **GIVEN** a MockEngine returning HTTP 400 with `error.code = "invalid_cursor"`
- **WHEN** the repository processes the result
- **THEN** the outcome is the retryable `Error` AND a diagnostic is emitted AND the diagnostic contains the status and/or exception type only — it contains NO post-body field, NO `cause.message` interpolation, and NO coordinate value

#### Scenario: Every fetch result maps to exactly one outcome

- **WHEN** inspecting the repository result mapping and the `FollowingTimelineOutcome` sealed type
- **THEN** each of HTTP 200, terminal 401, 400, 5xx, and network/IO failure maps to exactly one `FollowingTimelineOutcome` member (`Loaded` / `SessionExpired` / `Error` / `NetworkError`); terminal 401 maps to `SessionExpired` AND any other unenumerated non-2xx falls to the defined `NetworkError` fallback. There is NO branch emitting a generic "load failed" copy — but the `NetworkError` fallback itself is a DEFINED branch (required because the match is over an `Int`), not a generic-copy fallthrough

### Requirement: Post card renders only API-returned display fields, no distance, no PII

`FollowingTimelineScreen` and its cards (the shared `mobile-post-card` composable) SHALL render only display fields returned by the API: the author **display identity** (`authorDisplayName`, the `authorUsername` handle), `content`, `city_name`, the `created_at` value, and the `liked_by_viewer` + `reply_count` engagement state (interactive — the like affordance and reply shortcut). No distance is rendered (Following has no spatial filter — the shared card receives `distanceM = null` on this surface). The `author_user_id` (a UUID) MUST NOT be rendered in any UI node, and no post coordinate can be rendered, because the response and the DTO carry none. Tokens, raw coordinates, and response bodies MUST NOT be logged (the shipped `HttpClientFactory` `LogLevel.HEADERS` + `Authorization` sanitization already exclude bodies; this capability MUST NOT widen logging — the inline-like path inherits the same discipline). An empty `city_name = ""` SHALL render without the city label (no crash, no literal `""`).

#### Scenario: author_user_id and raw coordinates are not in the rendered tree while display identity is

- **GIVEN** a loaded post with `author_user_id = "11111111-1111-1111-1111-111111111111"`, `authorUsername = "dewi.kuliner"`, `authorDisplayName = "Dewi Lestari"`
- **WHEN** the card is rendered
- **THEN** the rendered tree contains NO node whose text contains `"11111111-1111-1111-1111-111111111111"` AND the post DTO declares no `latitude` / `longitude` AND NO distance string AND contains the "Dewi Lestari" display-name node and the "@dewi.kuliner" handle node

#### Scenario: Empty city_name tolerated

- **WHEN** a post has `city_name = ""`
- **THEN** parsing succeeds AND the card renders without the city label (no crash, no literal `""`)
