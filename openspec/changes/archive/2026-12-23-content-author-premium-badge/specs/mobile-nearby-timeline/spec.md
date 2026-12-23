## ADDED Requirements

### Requirement: Nearby cards show the Premium badge from the decoded flag

`NearbyTimelineApiClient`'s `NearbyPostDto` SHALL decode the bare camelCase `authorIsPremium` key of the shipped `GET /api/v1/timeline/nearby` wire as `val authorIsPremium: Boolean = false`, so a body from an older backend still decodes. The display projection `NearbyTimelinePost` SHALL carry it, and the `NearbyTimelineScreen` card mapper (`toCardModel()`) SHALL pass it to `PostCardModel.authorIsPremium`. The shared card then shows or omits the badge per `mobile-post-card` § "The card shows the Premium badge next to a Premium author's name". No other Nearby field, state or request changes.

#### Scenario: A Premium author's Nearby post shows the badge

- **GIVEN** a Nearby 200 body with one post carrying `"authorIsPremium": true` and one carrying `"authorIsPremium": false`
- **WHEN** the feed renders them
- **THEN** only the first post's card shows the badge

#### Scenario: An older backend's Nearby body shows no badge

- **GIVEN** a Nearby 200 body whose post object has no `authorIsPremium` key
- **WHEN** the response is parsed
- **THEN** parsing succeeds AND the DTO's `authorIsPremium` is `false`

## MODIFIED Requirements

### Requirement: No author identifier or coordinate is rendered or logged

`NearbyTimelineScreen` and its cards SHALL render only display fields returned by the API: the author **display identity** (`authorDisplayName`, the Premium badge when `authorIsPremium` is `true`, the `authorUsername` handle — rendered via the shared `mobile-post-card` component as of `mobile-timeline-card-redesign`, per the canonical mockup frames 1/19 (docs/11 § 2.8); `docs/02-Product.md:159` specifies the username treatment on the Global card and the shared card keeps Nearby/Global identical), `content`, `city_name`, the `DistanceRenderer` string, the `created_at` treatment, and the `liked_by_viewer` + `reply_count` engagement state (interactive as of `mobile-inline-post-actions` — the like affordance and reply shortcut per § "Inline like on Nearby cards is optimistic, status-driven, and reuses the shipped like seam"; previously read-only). The `author_user_id` (a UUID) MUST NOT be rendered in any UI node, and no post coordinate can be rendered, because the response and the DTO carry none. Tokens, raw coordinates, and response bodies MUST NOT be logged (the shipped `HttpClientFactory` `LogLevel.HEADERS` + `Authorization` sanitization already exclude bodies; this capability MUST NOT widen logging — the inline-like path inherits the same discipline: no post field, coordinate, or token is logged on any like outcome).

#### Scenario: author_user_id and raw coordinates are not in the rendered tree while display identity is

- **GIVEN** a loaded post with `author_user_id = "11111111-1111-1111-1111-111111111111"`, `authorUsername = "raka.jkt"`, `authorDisplayName = "Raka Pratama"`
- **WHEN** the card is rendered
- **THEN** the rendered tree contains NO node whose text contains the substring `"11111111-1111-1111-1111-111111111111"` AND the post DTO declares no `latitude` / `longitude` AND contains the "Raka Pratama" display-name node and the "@raka.jkt" handle node (only the `DistanceRenderer` string + `city_name` represent location)
