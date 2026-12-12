## MODIFIED Requirements

### Requirement: The search result card renders only API display fields and no PII

`SearchScreen` result cards (a search-specific card composable; the shipped search wire carries NO city, distance, or like/reply state) SHALL render only: the author **display identity** (the letter avatar + `authorDisplayName` + the `@authorUsername` handle, reusing the `mobile-post-card` avatar/identity sub-treatments so they cannot drift), the post `content`, and the `created_at` time label (the compact relative age per `mobile-design-system` § "Post and notification times render as relative ages", through the same shared `PostIdentityText` as the feed card). The card SHALL render NO engagement action row (no like/reply affordance — the wire returns no such state), NO city label, and NO distance. The `author_id` (a UUID) and the `rank` score MUST NOT be rendered in any UI node. Tokens, the `author_id`, the `rank`, and response bodies MUST NOT be logged: the shipped `HttpClientFactory` `LogLevel.HEADERS` already excludes response bodies, and this capability MUST NOT widen logging. (Precision note: `LogLevel.HEADERS` logs the request line, so the user-typed `q=<query>` term travels in the logged URL in debug builds — this is the documented `LogLevel.HEADERS` posture inherited from `mobile-global-timeline`, NOT a regression this change introduces; the query term is user-typed content, not a token/`author_id`/`rank`/coordinate, and the existing coordinate-masking is unaffected. No `q`-masking is added here.)

#### Scenario: author_id and rank are not in the rendered tree while display identity is

- **GIVEN** a search hit with `author_id = "11111111-1111-1111-1111-111111111111"`, `authorUsername = "dewi.kuliner"`, `authorDisplayName = "Dewi Lestari"`, `rank = 0.83`
- **WHEN** the card is rendered
- **THEN** the rendered tree contains NO node whose text contains `"11111111-1111-1111-1111-111111111111"` AND NO node whose text contains `"0.83"` AND contains the "Dewi Lestari" display-name node and the "@dewi.kuliner" handle node AND renders no like/reply action row and no city/distance
