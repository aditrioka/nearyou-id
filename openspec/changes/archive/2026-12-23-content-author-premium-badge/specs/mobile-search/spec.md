## ADDED Requirements

### Requirement: Search hits carry the author Premium flag into post detail

The client `SearchResultDto` SHALL decode `@SerialName("author_is_premium") authorIsPremium: Boolean = false`, so a body from an older backend still decodes. A result tap SHALL pass the flag to post detail in both cases of § "A result tap opens PostDetailRoute hydrated from the by-id post read": from the by-id read when it resolves, and from the hit itself when it does not.

#### Scenario: The flag decodes from the shipped key only

- **GIVEN** a hit carrying `"author_is_premium": true`, a hit without the key, and a hit carrying the camelCase `"authorIsPremium": true`
- **WHEN** the response is parsed
- **THEN** `authorIsPremium` is `true`, `false` and `false` respectively

#### Scenario: Both tap paths keep the flag

- **GIVEN** a loaded hit with `authorIsPremium = true`
- **WHEN** it is tapped once with a by-id read that resolves with `authorIsPremium = true`, and once with a read that is `Unavailable`
- **THEN** the delivered target has `authorIsPremium = true` both times

## MODIFIED Requirements

### Requirement: The search result card renders only API display fields and no PII

`SearchScreen` result cards (a search-specific card composable; the shipped search wire carries NO city, distance, or like/reply state) SHALL render only: the author **display identity** (the letter avatar + `authorDisplayName` + the Premium badge for a hit whose `author_is_premium` is `true` + the `@authorUsername` handle, reusing the `mobile-post-card` avatar/identity sub-treatments so they cannot drift), the post `content`, and the `created_at` time label (the compact relative age per `mobile-design-system` § "Post and notification times render as relative ages", through the same shared `PostIdentityText` as the feed card). The card SHALL render NO engagement action row (no like/reply affordance — the wire returns no such state), NO city label, and NO distance. The `author_id` (a UUID) and the `rank` score MUST NOT be rendered in any UI node. Tokens, the `author_id`, the `rank`, and response bodies MUST NOT be logged: the shipped `HttpClientFactory` `LogLevel.HEADERS` already excludes response bodies, and this capability MUST NOT widen logging. The user-typed `q=<query>` travels in the request line, which `LogLevel.HEADERS` logs in debug builds, so the shared client masks its value there (`mobile-chat` § "The conversation list searches by person").

#### Scenario: author_id and rank are not in the rendered tree while display identity is

- **GIVEN** a search hit with `author_id = "11111111-1111-1111-1111-111111111111"`, `authorUsername = "dewi.kuliner"`, `authorDisplayName = "Dewi Lestari"`, `rank = 0.83`
- **WHEN** the card is rendered
- **THEN** the rendered tree contains NO node whose text contains `"11111111-1111-1111-1111-111111111111"` AND NO node whose text contains `"0.83"` AND contains the "Dewi Lestari" display-name node and the "@dewi.kuliner" handle node AND renders no like/reply action row and no city/distance

#### Scenario: Only a Premium author's result shows the badge

- **GIVEN** a search response with one hit carrying `"author_is_premium": true` and one carrying `false`
- **WHEN** the results render
- **THEN** exactly one result card shows a node with the content description "Akun Premium", the first hit's

### Requirement: Response DTOs mirror the SHIPPED snake_case search wire

`SearchApiClient` SHALL define `@Serializable` response DTOs whose wire field names match the **shipped** backend serialization in `backend/ktor/src/main/kotlin/id/nearyou/app/search/SearchRoutes.kt` (`SearchResponse` / `SearchResultDto`), which is **snake_case** (NOT the timelines' camelCase `nextCursor`). The mobile DTOs MUST be generated from that shipped source, NOT from any spec's JSON example. Specifically:

- `SearchResponse`: bare `results: List<SearchResultDto>`, `@SerialName("next_offset") nextOffset: Int?`.
- `SearchResultDto`: `@SerialName("post_id") postId: String`, `@SerialName("author_id") authorId: String`, `@SerialName("author_username") authorUsername: String`, `@SerialName("author_display_name") authorDisplayName: String`, `@SerialName("author_is_premium") authorIsPremium: Boolean = false` (the default covers an older backend), bare `content: String`, `@SerialName("created_at") createdAt: String`, bare `rank: Float`.

The shared `Json` already sets `ignoreUnknownKeys` + `explicitNulls = false`. The `authorId` UUID and `rank` are parsed but NEVER rendered (PII / internal-ranking discipline per the § "Search result card" requirement).

#### Scenario: Full search hit parses against the shipped snake_case wire

- **GIVEN** a MockEngine returning a 200 body whose result object uses the SHIPPED wire keys (`post_id`, `author_id`, `author_username`, `author_display_name`, `created_at` snake; bare `content`, bare `rank`) plus top-level `next_offset`
- **WHEN** the response is parsed
- **THEN** parsing succeeds AND the parsed hit exposes `postId`, `authorUsername`, `authorDisplayName`, `content`, `createdAt`, `rank` AND `nextOffset` is present

#### Scenario: camelCase-only body would fail — guards against the casing-drift assumption

- **GIVEN** a MockEngine returning a result object using camelCase `postId` / `authorUsername` / `authorDisplayName` / `createdAt` and a top-level `nextOffset` (a stale-spec / timeline-casing shape, NOT the shipped search wire)
- **THEN** those fields do NOT populate the mobile DTO (they are absent under the shipped `@SerialName` snake_case names) — a test fixture MUST use the shipped snake_case keys so this regression cannot slip in
