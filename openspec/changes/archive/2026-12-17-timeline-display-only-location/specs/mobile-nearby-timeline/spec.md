## MODIFIED Requirements

### Requirement: Response DTOs mirror the SHIPPED wire casing and render distance via DistanceRenderer

`NearbyTimelineApiClient` SHALL define `@Serializable` response DTOs whose wire field names match the **shipped** backend serialization in `backend/ktor/src/main/kotlin/id/nearyou/app/timeline/TimelineRoutes.kt` (`NearbyPostDto` / `NearbyResponse`) and `Upsell.kt` — which is **mixed-case, NOT uniformly snake_case**. The mobile DTOs MUST be generated from that shipped source, NOT from any stale snake_case JSON example. Specifically:
- Per-post bare (camelCase) wire names, no `@SerialName`: `id`, `authorUserId`, `authorUsername` (String), `authorDisplayName` (String), `content`, `distanceM` (**nullable `Double? = null`** — see below), `createdAt` (String).
- Per-post `@SerialName` snake_case: `@SerialName("city_name") cityName` (String), `@SerialName("liked_by_viewer") likedByViewer` (Boolean), `@SerialName("reply_count") replyCount` (Int).
- Top-level: `posts: List<…>`, bare `nextCursor: String? = null` (camelCase on the wire), `upsell: UpsellDto? = null`.
- `UpsellDto`: bare `soft: Boolean = false`, `hard: Boolean = false`.

`distanceM` MUST be declared **nullable with a default (`Double? = null`)** so that an OMITTED `distanceM` parses successfully. As of the `hide-distance` capability the backend conditionally omits `distanceM` when the symmetric hide-distance rule applies (the prior shipped wire always sent it); a non-null declaration would now throw `MissingFieldException` for an effectively-hidden viewer/author. A present `distanceM` is the shown distance in meters, already rounded by the server (`nearby-timeline`); an absent one means "distance hidden" and the card renders city-only.

The `authorUsername` / `authorDisplayName` fields (added by `mobile-timeline-card-redesign`) are required non-null `String`s — the backend sends them on every post (NOT NULL since V2) and mobile + backend land in the same squash-merge. The optional `upsell` object, `nextCursor`, and (as of `hide-distance`) `distanceM` MUST tolerate absence/null (the shared `Json` already sets `ignoreUnknownKeys` + `explicitNulls = false`; the backend uses `@EncodeDefault(NEVER)` so absent → default). The user-facing distance string SHALL be produced by `DistanceRenderer.render(distanceM)` from `:shared:distance` (NOT reimplemented locally) **only when `distanceM` is non-null**. The DTO SHALL declare no coordinate field. The server sends none; a body from an older server that still carries `latitude` / `longitude` parses too, because unknown keys are ignored. The already-null-tolerant `mobile-post-card` (which omits the location distance segment when `distanceM` is null) requires no change to consume an omitted distance.

#### Scenario: Full post shape parses against the shipped mixed-case wire

- **GIVEN** a MockEngine returning a 200 body whose post object uses the SHIPPED wire keys (`authorUserId`, `authorUsername`, `authorDisplayName`, `distanceM`, `createdAt` camelCase; `city_name`, `liked_by_viewer`, `reply_count` snake) plus top-level `nextCursor` and no `upsell`
- **WHEN** the response is parsed
- **THEN** parsing succeeds AND the parsed post exposes `content`, `cityName`, `distanceM`, `createdAt`, `likedByViewer`, `replyCount`, `authorUsername`, and `authorDisplayName` AND `nextCursor` is present AND `upsell` is null (absent tolerated)

#### Scenario: A body that still carries coordinate keys parses

- **GIVEN** a post object in the shipped wire plus the extra keys `latitude` and `longitude` (an older server)
- **WHEN** the response is parsed
- **THEN** parsing succeeds AND the DTO exposes no coordinate

#### Scenario: A post with an omitted distanceM parses (hide-distance) and renders city-only

- **GIVEN** a MockEngine returning a 200 body whose post object uses the shipped wire keys but OMITS `distanceM` entirely (the backend suppressed it under the hide-distance rule)
- **WHEN** the response is parsed AND the post card is rendered
- **THEN** parsing succeeds with `distanceM = null` (no `MissingFieldException`) AND the rendered card shows the `city_name` and NO distance string

#### Scenario: snake_case-only body would fail — guards against the stale-spec assumption

- **GIVEN** a MockEngine returning a post object using snake_case `author_user_id` / `author_username` / `author_display_name` / `distance_m` / `created_at` / top-level `next_cursor` (a stale-spec JSON shape, NOT the shipped wire)
- **THEN** those fields do NOT populate the mobile DTO (they are absent under the shipped wire names) — a test fixture MUST use the shipped mixed-case keys so this regression cannot slip in

#### Scenario: Distance is rendered through the shared renderer at the card level

- **WHEN** a post card with `distanceM = 1234.5` is rendered AND a post card with `distanceM = 7600.0` is rendered
- **THEN** the rendered card tree contains a node whose text is `DistanceRenderer.render(1234.5)` = "5km" AND a node whose text is `DistanceRenderer.render(7600.0)` = "8km" respectively (asserted at the rendered-card level, NOT only via the `:shared:distance` module's own unit test — confirming the card consumes the shared renderer rather than a locally-reimplemented format)

#### Scenario: Empty city_name tolerated

- **WHEN** a post has `city_name = ""` (the backend's never-null empty-string convention)
- **THEN** parsing succeeds AND the card renders without the city label (no crash, no literal `""`)

### Requirement: No author identifier or coordinate is rendered or logged

`NearbyTimelineScreen` and its cards SHALL render only display fields returned by the API: the author **display identity** (`authorDisplayName`, the `authorUsername` handle — rendered via the shared `mobile-post-card` component as of `mobile-timeline-card-redesign`, per the canonical mockup frames 1/19 (docs/11 § 2.8); `docs/02-Product.md:159` specifies the username treatment on the Global card and the shared card keeps Nearby/Global identical), `content`, `city_name`, the `DistanceRenderer` string, the `created_at` treatment, and the `liked_by_viewer` + `reply_count` engagement state (interactive as of `mobile-inline-post-actions` — the like affordance and reply shortcut per § "Inline like on Nearby cards is optimistic, status-driven, and reuses the shipped like seam"; previously read-only). The `author_user_id` (a UUID) MUST NOT be rendered in any UI node, and no post coordinate can be rendered, because the response and the DTO carry none. Tokens, raw coordinates, and response bodies MUST NOT be logged (the shipped `HttpClientFactory` `LogLevel.HEADERS` + `Authorization` sanitization already exclude bodies; this capability MUST NOT widen logging — the inline-like path inherits the same discipline: no post field, coordinate, or token is logged on any like outcome).

#### Scenario: author_user_id and raw coordinates are not in the rendered tree while display identity is

- **GIVEN** a loaded post with `author_user_id = "11111111-1111-1111-1111-111111111111"`, `authorUsername = "raka.jkt"`, `authorDisplayName = "Raka Pratama"`
- **WHEN** the card is rendered
- **THEN** the rendered tree contains NO node whose text contains the substring `"11111111-1111-1111-1111-111111111111"` AND the post DTO declares no `latitude` / `longitude` AND contains the "Raka Pratama" display-name node and the "@raka.jkt" handle node (only the `DistanceRenderer` string + `city_name` represent location)

### Requirement: Nearby feed wires cursor load-more reusing the first-page anchor

`NearbyTimelineViewModel` SHALL append subsequent Nearby pages via the shared load-more controller following `mobile-design-system` § "Canonical list load-more (infinite-scroll) pattern": scrolling near the end issues a follow-up `GET /api/v1/timeline/nearby` carrying the retained `cursor`, appends the page's posts below the existing list, advances the cursor, stops at a null cursor (end-reached), and shows the load-more footer / non-destructive retry-on-error per the canonical pattern. Because `GET /api/v1/timeline/nearby` requires `lat`/`lng`/`radius_m` on every request, the load-more request SHALL reuse the **first-page anchor coordinate** (the `lat`/`lng` used for page 1) for every subsequent page rather than acquiring a fresh device fix — the backend cursor is chronological (`createdAt`, `id`), so ordering is anchor-independent and reuse gives a stable radius across pages while avoiding redundant location acquisition. The retained anchor SHALL be held in the ViewModel and SHALL NEVER be rendered or logged (it is the viewer's own position). Load-more pages SHALL NOT re-evaluate `upsell` (the soft/hard rate-limit state is a first-page concern); a load-more page returning empty posts is treated as end-reached. The per-feed `HomeRoute`-scoped ViewModel scoping, the inline-like seam, and the PII discipline are otherwise unchanged.

#### Scenario: Scrolling near the end issues a cursor-bearing follow-up reusing the page-1 anchor

- **GIVEN** the Nearby feed loaded with a first page (anchor `lat=-6.2,lng=106.8`, `radius_m=20000`) whose `Loaded.nextCursor = "c1"` AND a MockEngine/fake capturing requests
- **WHEN** the user scrolls near the end of the list
- **THEN** exactly one follow-up `GET /api/v1/timeline/nearby` is issued carrying `cursor=c1` AND `lat=-6.2`, `lng=106.8`, `radius_m=20000` (the page-1 anchor reused, NOT a re-acquired fix)

#### Scenario: The second page appends below the first and advances the cursor

- **GIVEN** a fake returning a second page of posts with `nextCursor = "c2"` for `cursor = "c1"`
- **WHEN** load-more completes
- **THEN** the second page's posts are appended below the first page (page-1 posts retained) AND the feed's current cursor is `"c2"` AND the inline-like / open-detail affordances work on appended cards exactly as on first-page cards

#### Scenario: A null cursor stops further load-more

- **GIVEN** the Nearby feed whose latest page returned `nextCursor = null`
- **WHEN** the user scrolls to the end again
- **THEN** no further `GET /api/v1/timeline/nearby` request is issued AND no load-more footer spinner is shown (end-reached)

#### Scenario: The retained anchor is never rendered or logged

- **GIVEN** the Nearby feed paginating with a retained anchor coordinate
- **WHEN** inspecting the rendered tree and the diagnostic sink during load-more
- **THEN** no node renders the anchor `latitude`/`longitude` AND no coordinate is passed to the diagnostic log (the anchor is VM-held request state only)

#### Scenario: A load-more error logs exception type only, never the coordinate-bearing message

- **GIVEN** a Nearby load-more request that fails with a timeout whose exception message embeds the request URL (which carries `?lat=&lng=`)
- **THEN** the diagnostic sink logs the exception **type** / status only (e.g. `nearby_loadmore_error: <ExceptionClass>`) AND does NOT log `cause.message`, the response body, or any coordinate (mirroring the shipped first-page `NearbyTimelineRepository` discipline + its `DiagnosticSinkWiringTest` source-scan guard)

#### Scenario: A load-more failure keeps the loaded posts and offers retry

- **GIVEN** the Nearby feed with a loaded first page AND a load-more fetch that fails (network/5xx)
- **THEN** the first-page posts remain rendered AND a non-destructive load-more error footer with a retry control is shown AND retry re-issues the `cursor`-bearing follow-up for the same cursor
