## ADDED Requirements

### Requirement: Profile list cards show the Diedit label through the shared Global model

The profile post tabs (Postingan and Disukai) SHALL surface the `profile-post-lists` `editedAt` field without a tab-specific mapping. They decode each element as the shared mobile `GlobalPostDto` (which carries `editedAt: String? = null`), project it through `GlobalPostDto.toUi()` into `GlobalTimelinePost.editedAt`, and render it through `GlobalTimelinePost.toCardModel()`. The shared card renders or omits the "Diedit {relative time}" label per `mobile-post-card`. No profile list state, request, pagination or kebab behavior changes.

#### Scenario: An edited post in a profile tab shows the label

- **GIVEN** the profile posts read returns one post with `editedAt` and one without
- **WHEN** the Postingan tab renders them
- **THEN** exactly one card shows the "Diedit" label, the edited post's
