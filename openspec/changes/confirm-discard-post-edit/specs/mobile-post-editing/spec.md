## ADDED Requirements

### Requirement: Leaving the editor asks before unsaved changes are lost

When the text in the editor differs from the text it opened with, leaving the editor SHALL first ask. Spaces and line breaks at the start and the end do not count as a difference; an emptied field does. The close ✕, the system back button and the back gesture SHALL then open a dialog instead of closing the editor: the title `stringResource(Res.string.post_edit_discard_title)` ("Buang perubahan ini?"), the text `stringResource(Res.string.post_edit_discard_body)`, and the two buttons of the composer's question (`mobile-post-creation`), below each other:

- `stringResource(Res.string.post_create_discard_confirm)` ("Buang") closes the editor. No edit is sent and the post stays as it was.
- `stringResource(Res.string.post_create_discard_keep)` ("Lanjut menulis") closes the dialog. The changed text stays. A tap outside and system back on the dialog do the same.

Without a difference the editor SHALL close at once, and the back gesture SHALL keep its normal preview. While a save is in flight it SHALL also close at once, because the server may already have the text, and the save SHALL still run to its end. A successful save SHALL never ask. After a failed save, also the `403 premium_required`, leaving SHALL ask again. The question SHALL be asked, and SHALL take system back, only while `EditPostRoute` is the last entry of the root back stack.

#### Scenario: Closing with a change asks first

- **GIVEN** the editor opened with "isi awal" and changed to "isi baru", and again with the field emptied
- **WHEN** the close ✕ is tapped
- **THEN** the dialog is shown AND the editor is still open

#### Scenario: System back with a change asks first

- **GIVEN** the editor with a changed text on the root back stack
- **WHEN** system back is pressed
- **THEN** the dialog is shown AND the back stack is unchanged

#### Scenario: Throwing the change away closes the editor

- **GIVEN** the dialog over a changed text
- **WHEN** "Buang" is tapped
- **THEN** the editor closes AND no edit is sent

#### Scenario: Going on keeps the changed text

- **GIVEN** the dialog over the changed text "isi baru"
- **WHEN** "Lanjut menulis" is tapped, or system back is pressed on the dialog
- **THEN** the dialog is gone AND the field still contains "isi baru"

#### Scenario: Without a change there is nothing to ask

- **GIVEN** the editor opened with "isi awal" and not touched, and again changed and changed back, and again with only a space added at the end
- **WHEN** the close ✕ is tapped, or system back is pressed
- **THEN** the editor closes without a dialog

#### Scenario: A save in flight does not ask

- **GIVEN** the editor with a changed text, "Simpan" tapped, and no answer from the server yet
- **WHEN** the close ✕ is tapped, or system back is pressed
- **THEN** the editor closes without a dialog AND the save is not cancelled

#### Scenario: A saved change does not ask

- **GIVEN** the editor with a changed text
- **WHEN** it is saved and the server accepts it
- **THEN** the editor closes without a dialog

#### Scenario: A failed save still asks

- **GIVEN** the editor with a changed text, "Simpan" tapped, the backend answered `403 premium_required`, and the upsell dismissed
- **WHEN** the close ✕ is tapped
- **THEN** the dialog is shown AND the editor is still open

#### Scenario: An editor that is sliding away does not ask

- **GIVEN** "Buang" was tapped and the editor is still sliding away
- **WHEN** the close ✕ is tapped again
- **THEN** no dialog is shown AND no other screen closes

#### Scenario: Back belongs to the screen over the editor

- **GIVEN** the editor with a changed text and the paywall over it
- **WHEN** system back is pressed
- **THEN** only the paywall closes AND no dialog is shown
