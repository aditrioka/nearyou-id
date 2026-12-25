## MODIFIED Requirements

### Requirement: Selecting Edit opens a prefilled editor that submits a content edit

Selecting the Edit affordance SHALL open a dedicated edit destination prefilled with the post's current content, reusing the post-creation content editor (the 280-character limit and the same empty/over-length client validation). The editor SHALL submit the new content to `PATCH /api/v1/posts/{post_id}`. On a `200` response the flow SHALL return to post-detail rendering the updated content and the "Diedit" label, without requiring a manual refresh. The edit SHALL change content only — the editor SHALL NOT expose a location or any other post field.

The editor SHALL look like the composer (mockup frame 6, `mobile-post-creation`): the shared 48 dp top bar with the close ✕, the title `stringResource(Res.string.post_edit_title)` and "Simpan" as a filled pill; the text without a box in 18/26; and the counter with its ring in a bar directly above the keyboard. An error SHALL stand below the text.

Like the composer, the field SHALL take the focus once, when the editor opens, so the keyboard opens by itself. The cursor SHALL stand behind the text. Coming back from the paywall does not take the focus again. Screen readers SHALL hear the title as the name of the screen. With a screen reader on, the field SHALL take the focus one second after the screen opens, so the name of the screen is said first.

#### Scenario: Successful edit updates the post in place

- **WHEN** the viewer edits their fresh post to new valid content and submits, and the backend returns `200`
- **THEN** the flow returns to post-detail showing the new content
- **AND** the "Diedit" label is shown

#### Scenario: Client validation mirrors post creation

- **WHEN** the viewer clears the editor or types past 280 characters
- **THEN** the submit action is blocked by the same client-side validation post creation uses (no network call is made)

#### Scenario: The text field has the cursor when the editor opens

- **GIVEN** a post with the text "isi awal"
- **WHEN** its editor opens AND the viewer types " baru" without tapping the field
- **THEN** the field contains "isi awal baru"

#### Scenario: A screen reader says the name of the editor first

- **GIVEN** a screen reader is on
- **WHEN** the editor opens
- **THEN** the field has no focus after 0.9 seconds AND has it after 1.2 seconds

#### Scenario: The counter stands in the bar at the bottom

- **WHEN** the editor opens with a text of 8 characters
- **THEN** it shows the title "Edit postingan" AND the counter "8/280" below the text field

#### Scenario: The editor exposes content only

- **WHEN** the edit destination is shown
- **THEN** it presents only the text content field (no location control or other post field)
