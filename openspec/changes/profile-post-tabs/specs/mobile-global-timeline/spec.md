## MODIFIED Requirements

### Requirement: Response DTOs mirror the SHIPPED Global wire and carry no distance

`GlobalTimelineApiClient` SHALL define `@Serializable` response DTOs whose wire field names match the **shipped** backend serialization in `backend/ktor/src/main/kotlin/id/nearyou/app/timeline/TimelineRoutes.kt` (`GlobalPostDto` / `GlobalResponse`) and `Upsell` — which is **mixed-case, NOT uniformly snake_case**, and which has **NO `distanceM`** (Global has no spatial filter). The mobile DTOs MUST be generated from that shipped source, NOT from any spec's snake_case JSON example. Specifically:
- Per-post bare (camelCase) wire names, no `@SerialName`: `id`, `authorUserId`, `authorUsername` (String), `authorDisplayName` (String), `content`, `latitude` (`Double? = null`), `longitude` (`Double? = null`), `createdAt` (String). There SHALL be NO `distanceM` field.
- `latitude` / `longitude` are nullable-with-default because the profile post lists (`profile-post-lists`) reuse this element type and omit coordinates. Global always sends them, so its parse is unchanged, and an absent key MUST decode to `null`, not throw.
- Per-post `@SerialName` snake_case: `@SerialName("city_name") cityName` (String), `@SerialName("liked_by_viewer") likedByViewer` (Boolean), `@SerialName("reply_count") replyCount` (Int).
- Top-level: `posts: List<…>`, bare `nextCursor: String? = null` (camelCase on the wire), `upsell: UpsellDto? = null` (bare `soft: Boolean = false`, `hard: Boolean = false`).

The `authorUsername` / `authorDisplayName` fields (added by `mobile-timeline-card-redesign`) are required non-null `String`s — the backend sends them on every post (NOT NULL since V2) and mobile + backend land in the same squash-merge. The optional `upsell` object and `nextCursor` MUST tolerate absence/null (the shared `Json` already sets `ignoreUnknownKeys` + `explicitNulls = false`; the backend uses `@EncodeDefault(NEVER)`). `latitude`/`longitude` are NOT rendered as raw coordinates and, since Global has no distance, the card renders no distance string and `:shared:distance` `DistanceRenderer` is NOT invoked on this surface.

#### Scenario: Full Global post shape parses against the shipped mixed-case, distance-less wire

- **GIVEN** a MockEngine returning a 200 body whose post object uses the SHIPPED Global wire keys (`authorUserId`, `authorUsername`, `authorDisplayName`, `createdAt` camelCase; `city_name`, `liked_by_viewer`, `reply_count` snake; NO `distanceM`) plus top-level `nextCursor` and no `upsell`
- **WHEN** the response is parsed
- **THEN** parsing succeeds AND the parsed post exposes `content`, `cityName`, `createdAt`, `likedByViewer`, `replyCount`, `authorUsername`, and `authorDisplayName` AND `nextCursor` is present AND `upsell` is null (absent tolerated)

#### Scenario: snake_case-only body would fail — guards against the stale-spec assumption

- **GIVEN** a MockEngine returning a post object using snake_case `author_user_id` / `author_username` / `author_display_name` / `created_at` / top-level `next_cursor` (a stale-spec JSON shape, NOT the shipped wire)
- **WHEN** the client decodes it
- **THEN** those fields do NOT populate the mobile DTO (they are absent under the shipped wire names) — a test fixture MUST use the shipped mixed-case keys so this regression cannot slip in

#### Scenario: No distance field is defined or rendered

- **WHEN** inspecting the `GlobalPostDto` definition and `GlobalTimelineScreen` card
- **THEN** `GlobalPostDto` declares no `distanceM` field AND the card invokes no `DistanceRenderer` and renders no distance string

#### Scenario: A post without coordinates decodes with null coordinates

- **GIVEN** a post object in the shipped mixed-case wire with no `latitude` / `longitude` keys (the profile post lists' shape)
- **WHEN** it is parsed as a `GlobalPostDto`
- **THEN** parsing succeeds AND `latitude` and `longitude` are `null`
