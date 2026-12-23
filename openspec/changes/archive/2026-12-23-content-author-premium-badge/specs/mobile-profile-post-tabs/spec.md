## ADDED Requirements

### Requirement: Profile list cards show the Premium badge through the shared Global model

The profile post tabs (Postingan and Disukai) SHALL show the `profile-post-lists` `authorIsPremium` flag without a mapping of their own: they decode each element as the shared `GlobalPostDto`, project it through `GlobalPostDto.toUi()` and render it through `GlobalTimelinePost.toCardModel()`. The shared card shows or omits the badge per `mobile-post-card`. No profile list state, request, pagination or kebab behavior changes.

#### Scenario: The badge follows the author in a profile tab

- **GIVEN** a profile posts read that returns one post with `authorIsPremium = true` and one with `false`
- **WHEN** the tab renders them
- **THEN** exactly one card shows the badge, the first post's
