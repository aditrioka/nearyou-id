## ADDED Requirements

### Requirement: Following cards show the Premium badge from the decoded flag

`FollowingTimelineApiClient`'s `FollowingPostDto` SHALL decode the bare camelCase `authorIsPremium` key of the shipped `GET /api/v1/timeline/following` wire as `val authorIsPremium: Boolean = false`, so a body from an older backend still decodes. The display projection `FollowingTimelinePost` SHALL carry it, and the `FollowingTimelineScreen` card mapper (`toCardModel()`) SHALL pass it to `PostCardModel.authorIsPremium`. The shared card then shows or omits the badge per `mobile-post-card` § "The card shows the Premium badge next to a Premium author's name". No other Following field, state or request changes.

#### Scenario: A Premium author's Following post shows the badge

- **GIVEN** a Following 200 body with one post carrying `"authorIsPremium": true` and one carrying `"authorIsPremium": false`
- **WHEN** the feed renders them
- **THEN** only the first post's card shows the badge

#### Scenario: An older backend's Following body shows no badge

- **GIVEN** a Following 200 body whose post object has no `authorIsPremium` key
- **WHEN** the response is parsed
- **THEN** parsing succeeds AND the DTO's `authorIsPremium` is `false`
