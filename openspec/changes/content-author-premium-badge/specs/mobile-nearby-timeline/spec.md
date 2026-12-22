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
