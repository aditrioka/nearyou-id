## MODIFIED Requirements

### Requirement: Selecting Edit opens a prefilled editor that submits a content edit

Selecting the Edit affordance SHALL open a dedicated edit destination prefilled with the post's current content, reusing the post-creation content editor (the 280-character limit and the same empty/over-length client validation). The editor SHALL submit the new content to `PATCH /api/v1/posts/{post_id}`. On a `200` response the flow SHALL return to post-detail rendering the updated content and the "Diedit" label, without requiring a manual refresh. The edit SHALL change content only — the editor SHALL NOT expose a location or any other post field.

The editor SHALL look like the composer (mockup frame 6, `mobile-post-creation`): the shared 48 dp top bar with the close ✕, the title `stringResource(Res.string.post_edit_title)` and "Simpan" as a filled pill; the text without a box in 18/26; and the counter with its ring in a bar directly above the keyboard. An error SHALL stand below the text.

#### Scenario: Successful edit updates the post in place

- **WHEN** the viewer edits their fresh post to new valid content and submits, and the backend returns `200`
- **THEN** the flow returns to post-detail showing the new content
- **AND** the "Diedit" label is shown

#### Scenario: Client validation mirrors post creation

- **WHEN** the viewer clears the editor or types past 280 characters
- **THEN** the submit action is blocked by the same client-side validation post creation uses (no network call is made)

#### Scenario: The counter stands in the bar at the bottom

- **WHEN** the editor opens with a text of 8 characters
- **THEN** it shows the title "Edit postingan" AND the counter "8/280" below the text field

#### Scenario: The editor exposes content only

- **WHEN** the edit destination is shown
- **THEN** it presents only the text content field (no location control or other post field)

### Requirement: Tapping the Diedit label opens the "Riwayat edit" history modal

Tapping the "Diedit" label SHALL open a screen-local "Riwayat edit" modal, the shared bottom sheet (`mobile-design-system` § "Sheets open in 250 ms and close in 200 ms"), that loads `GET /api/v1/posts/{post_id}/edits` and lists the content versions in chronological order, each labelled "Versi ke-N" (1-based, as returned by the endpoint). The modal SHALL render content, version label, and edit time only — never a location field (matching the endpoint's no-location contract). Each version SHALL be a flat row with a 1 dp line below it: the label in bold and the edit time on one line, then the content. System back, a drag down and a tap outside SHALL close the modal and leave post detail open. The modal SHALL present, with the shared list states, a loading state while fetching, an empty state for a post with no recorded versions, and an error state (with a retry affordance) on a failed load.

The client history DTO MUST bind the endpoint's actual wire keys, which are **snake_case** — `version_label`, `content`, `edited_at` — as emitted by `PostEditRoutes.kt` (a hand-built JSON object, NOT the stale spec JSON example). A client DTO derived from camelCase would silently fail to parse (the PR #128 casing-drift precedent); a negative-guard test SHOULD assert the snake_case binding.

#### Scenario: History versions bind the snake_case wire keys

- **WHEN** the history modal deserializes a `GET /api/v1/posts/{post_id}/edits` response
- **THEN** each version binds from the snake_case keys `version_label`, `content`, and `edited_at` (a camelCase `editedAt`/`versionLabel` body does NOT populate the version)

#### Scenario: History modal lists versions in order

- **WHEN** the viewer taps the Diedit label for a post edited twice and the history loads
- **THEN** the modal lists the two snapshots in chronological order labelled "Versi ke-1" and "Versi ke-2"

#### Scenario: History modal renders no location

- **WHEN** the history modal renders a version
- **THEN** it shows the content snapshot, its "Versi ke-N" label, and the edit time, and shows no location/coordinate value

#### Scenario: History load failure shows a retry state

- **WHEN** the `GET /api/v1/posts/{post_id}/edits` call fails
- **THEN** the modal shows an error state with a retry affordance (not a crash or blank modal)

#### Scenario: System back closes the history only

- **GIVEN** the history modal open over post-detail
- **WHEN** the viewer presses system back
- **THEN** the modal closes AND post-detail is still shown
