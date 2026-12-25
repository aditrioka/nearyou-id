## ADDED Requirements

### Requirement: Leaving the Edit Profil screen asks before unsaved changes are lost

When the name or the bio differs from its loaded value, both trimmed, leaving the screen SHALL first ask. An emptied field and a text that cannot be saved are differences too. The close ✕, the system back button and the back gesture SHALL then open a dialog instead of closing the screen. It is the shared question of the post editor (`mobile-post-editing`): the title `stringResource(Res.string.post_edit_discard_title)` ("Buang perubahan ini?"), the text `stringResource(Res.string.post_edit_discard_body)`, and two buttons below each other:

- `stringResource(Res.string.post_create_discard_confirm)` ("Buang") closes the screen. No save is sent and the profile stays as it was.
- `stringResource(Res.string.post_create_discard_keep)` ("Lanjut menulis") closes the dialog. The changed text stays. A tap outside and system back on the dialog do the same.

Without a difference the screen SHALL close at once, and the back gesture SHALL keep its normal preview. While a save is in flight it SHALL also close at once, because the server may already have the text, and the save SHALL still run to its end. A successful save SHALL never ask. After a failed save, leaving SHALL ask again. The question SHALL be asked, and SHALL take system back, only while `EditProfileRoute` is the last entry of the root back stack.

#### Scenario: Closing with a change asks first

- **GIVEN** the prefilled screen with a changed name, and again with an emptied name, with a changed bio, and with an emptied bio
- **WHEN** the close ✕ is tapped
- **THEN** the dialog is shown AND the screen is still open

#### Scenario: System back with a change asks first

- **GIVEN** the back stack `[HomeRoute, EditProfileRoute]` and a changed bio
- **WHEN** system back is pressed
- **THEN** the dialog is shown AND the back stack is unchanged

#### Scenario: Throwing the change away closes the screen

- **GIVEN** the dialog over a changed text
- **WHEN** "Buang" is tapped
- **THEN** the screen closes once AND no save is sent

#### Scenario: Going on keeps the changed text

- **GIVEN** the dialog over a changed text
- **WHEN** "Lanjut menulis" is tapped, or system back is pressed on the dialog
- **THEN** the dialog is gone AND the field still contains the changed text

#### Scenario: Without a change there is nothing to ask

- **GIVEN** the prefilled screen not touched, and again with the name changed and changed back, and again with only a space added at the end
- **WHEN** the close ✕ is tapped, or system back is pressed
- **THEN** the screen closes without a dialog

#### Scenario: A save in flight does not ask

- **GIVEN** a changed name, "Simpan" tapped, and no answer from the server yet
- **WHEN** the close ✕ is tapped, or system back is pressed
- **THEN** the screen closes without a dialog AND the save is not cancelled

#### Scenario: A saved change does not ask

- **GIVEN** a changed name that the server accepted, and the screen still sliding away
- **WHEN** the close ✕ is tapped
- **THEN** no dialog is shown

#### Scenario: A failed save still asks

- **GIVEN** a changed name and a save that failed
- **WHEN** the close ✕ is tapped
- **THEN** the dialog is shown AND the screen is still open

#### Scenario: A screen that is sliding away does not ask

- **GIVEN** "Buang" was tapped and the screen is still sliding away
- **WHEN** the close ✕ is tapped again
- **THEN** no dialog is shown AND no other screen closes

#### Scenario: Back belongs to the screen over the editor

- **GIVEN** a changed bio and the profile of another account over the editor, opened from a notification
- **WHEN** system back is pressed
- **THEN** only that profile closes AND no dialog is shown AND the field still contains the changed bio

## MODIFIED Requirements

### Requirement: The Edit Profil screen edits display name and bio (mockup frame 8)

`:mobile:app` SHALL ship `screens/profileedit/EditProfileScreen` with a route-scoped `EditProfileViewModel` exposing one `StateFlow<EditProfileUiState>`. On entry it SHALL resolve the self id via `SelfUserIdProvider` and prefill both fields from `ProfileFlow.loadProfile(selfId)`; while that read is in flight it shows a loading state, and a failed read shows an error with a retry control (no editor); retry SHALL be a no-op unless the read failed (a double tap loads once). The screen SHALL render, under `NearYouTheme` light/dark, per frame 8: a 48 dp `NearYouTopBar` with a close (✕) icon button, the title "Edit Profil" and a filled "Simpan" `PillButton`, with a 1 dp line below it; the 68 dp letter avatar of the current name on the left (no camera badge — avatar upload is out of scope); a single-line "Nama tampilan" field with a live `n/50` counter; a multi-line "Bio" field with a live `n/160` counter that shows the hint "Ceritakan dirimu singkat" inside it while it is empty; and the location privacy note. Both fields are flat: the label on the left and the counter on the right above the text, no outline, and a 1 dp line below, which is `primary` while the field has the focus and `error` while it is in its error state. The label is part of the field for a screen reader, and a tap anywhere on the field's block SHALL give it the focus. A label and its counter SHALL NOT overlap or be cut at any text size. It SHALL NOT render a username field. Counters SHALL count the Unicode code points of the trimmed text (what the server measures), so edge whitespace never counts toward a limit. "Simpan" SHALL be enabled only when the display name is non-blank and ≤ 50 code points, the bio is ≤ 160 code points, at least one field differs from the loaded values once both are trimmed (the server trims, so an edge-whitespace-only edit is a no-op), and no save is in flight. A save SHALL claim the in-flight flag synchronously (a double tap issues one PATCH) and run its network leg under `withContext(NonCancellable)`. `Saved` SHALL invoke the hoisted `onSaved` (the host pops the route); `Moderated`, `NameReserved`, `Invalid`, `RateLimited`, and `NetworkError` SHALL each show one inline Bahasa message while keeping the typed text. `NameReserved` SHALL also put the name field in its error state until the text is edited. Close SHALL never send a request: it invokes `onBack`, with an unsaved change only after the question below ("Leaving the Edit Profil screen asks before unsaved changes are lost"). All copy SHALL come from `:shared:resources`.

#### Scenario: The fields prefill from the self profile

- **GIVEN** a self profile with `displayName = "Raka Pratama"` and `bio = "Penyuka kopi"`
- **WHEN** the screen opens
- **THEN** the name field shows "Raka Pratama" with counter "12/50" AND the bio field shows "Penyuka kopi" with counter "12/160" AND "Simpan" is disabled (nothing changed)

#### Scenario: Save is gated on blank, over-limit, and unchanged input

- **GIVEN** the prefilled screen
- **WHEN** the name is cleared, then set to 51 code points, then set back to the loaded value, then set to the loaded value plus trailing spaces, then changed to "Raka P"
- **THEN** "Simpan" is disabled for the first four AND enabled for the last

#### Scenario: A successful save closes the screen

- **GIVEN** a fake flow answering `Saved`
- **WHEN** the name is edited and "Simpan" is tapped twice quickly
- **THEN** exactly one save is issued AND `onSaved` is invoked once

#### Scenario: A moderated save keeps the text and shows the moderation message

- **GIVEN** a fake flow answering `Moderated`
- **WHEN** "Simpan" is tapped
- **THEN** the canonical moderation message is shown AND both fields keep the typed text AND `onSaved` is not invoked

#### Scenario: Invalid, rate-limited and network failures show their own messages

- **GIVEN** a fake flow answering `Invalid`, separately `RateLimited`, and separately `NetworkError`
- **WHEN** "Simpan" is tapped
- **THEN** the invalid-input message, the too-many-attempts message, respectively the connection message, is shown with the text kept

#### Scenario: A failed prefill read offers retry

- **GIVEN** a self read answering `NetworkError` then `Loaded`
- **WHEN** the screen opens and retry is tapped (twice, quickly)
- **THEN** the error with a retry control shows first AND the prefilled editor shows after retry AND the retry read runs once

#### Scenario: No username field and no avatar upload control

- **WHEN** the screen is rendered
- **THEN** it contains no username input AND no camera / change-photo control

#### Scenario: A reserved name shows its own message and marks the name field

- **GIVEN** a fake flow answering `NameReserved`
- **WHEN** the name is set to "NearYou Official" and "Simpan" is tapped
- **THEN** the reserved-name message is shown AND the name field is in its error state AND both fields keep the typed text AND `onSaved` is not invoked
- **AND WHEN** the name is edited
- **THEN** the message and the error state are gone

#### Scenario: The bio hint shows only while the bio is empty

- **GIVEN** a self profile without a bio
- **WHEN** the screen opens, and then "Suka kopi" is typed in the bio field
- **THEN** "Ceritakan dirimu singkat" is shown at first AND not after typing

#### Scenario: The editor fits large text

- **WHEN** the editor is shown at font scale 2.0 on a screen 320 dp wide
- **THEN** "Simpan", both labels and both counters are shown in full AND every part of the form can be scrolled into view
