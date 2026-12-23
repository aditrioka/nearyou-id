## ADDED Requirements

### Requirement: Global cards show the Premium badge from the decoded flag

`GlobalTimelineApiClient`'s `GlobalPostDto` SHALL decode the bare camelCase `authorIsPremium` key of the shipped `GET /api/v1/timeline/global` wire as `val authorIsPremium: Boolean = false`, so a body from an older backend still decodes. The display projection `GlobalTimelinePost` SHALL carry it, and the `GlobalTimelineScreen` card mapper (`toCardModel()`) SHALL pass it to `PostCardModel.authorIsPremium`. The shared card then shows or omits the badge per `mobile-post-card` § "The card shows the Premium badge next to a Premium author's name". No other Global field, state or request changes.

#### Scenario: A Premium author's Global post shows the badge

- **GIVEN** a Global 200 body with one post carrying `"authorIsPremium": true` and one carrying `"authorIsPremium": false`
- **WHEN** the feed renders them
- **THEN** only the first post's card shows the badge

#### Scenario: An older backend's Global body shows no badge

- **GIVEN** a Global 200 body whose post object has no `authorIsPremium` key
- **WHEN** the response is parsed
- **THEN** parsing succeeds AND the DTO's `authorIsPremium` is `false`

## MODIFIED Requirements

### Requirement: Post card renders only API-returned display fields, no distance, no PII

`GlobalTimelineScreen` and its cards (the shared `mobile-post-card` composable as of `mobile-timeline-card-redesign`) SHALL render only display fields returned by the API: the author **display identity** (`authorDisplayName`, the Premium badge when `authorIsPremium` is `true`, the `authorUsername` handle — per `docs/02-Product.md` § Global Timeline, the city name shows under the author), `content`, `city_name`, the `created_at` value, and the `liked_by_viewer` + `reply_count` engagement state (interactive as of `mobile-inline-post-actions` — the like affordance and reply shortcut per § "Inline like on Global cards reuses the shared controller and like seam"; previously read-only). No distance is rendered (Global has no spatial filter — the shared card receives `distanceM = null` on this surface). The `author_user_id` (a UUID) MUST NOT be rendered in any UI node, and no post coordinate can be rendered, because the response and the DTO carry none. Tokens, raw coordinates, and response bodies MUST NOT be logged (the shipped `HttpClientFactory` `LogLevel.HEADERS` + `Authorization` sanitization already exclude bodies; this capability MUST NOT widen logging — the inline-like path inherits the same discipline: no post field, coordinate, or token is logged on any like outcome). An empty `city_name = ""` (the backend's never-null empty-string convention) SHALL render without the city label (no crash, no literal `""`).

#### Scenario: author_user_id and raw coordinates are not in the rendered tree while display identity is

- **GIVEN** a loaded post with `author_user_id = "11111111-1111-1111-1111-111111111111"`, `authorUsername = "dewi.kuliner"`, `authorDisplayName = "Dewi Lestari"`
- **WHEN** the card is rendered
- **THEN** the rendered tree contains NO node whose text contains `"11111111-1111-1111-1111-111111111111"` AND the post DTO declares no `latitude` / `longitude` AND NO distance string AND contains the "Dewi Lestari" display-name node and the "@dewi.kuliner" handle node

#### Scenario: Empty city_name tolerated

- **WHEN** a post has `city_name = ""`
- **THEN** parsing succeeds AND the card renders without the city label (no crash, no literal `""`)
