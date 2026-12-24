## MODIFIED Requirements

### Requirement: The Edit Profil screen edits display name and bio (mockup frame 8)

`:mobile:app` SHALL ship `screens/profileedit/EditProfileScreen` with a route-scoped `EditProfileViewModel` exposing one `StateFlow<EditProfileUiState>`. On entry it SHALL resolve the self id via `SelfUserIdProvider` and prefill both fields from `ProfileFlow.loadProfile(selfId)`; while that read is in flight it shows a loading state, and a failed read shows an error with a retry control (no editor); retry SHALL be a no-op unless the read failed (a double tap loads once). The screen SHALL render, under `NearYouTheme` light/dark, per frame 8: a 48 dp `NearYouTopBar` with a close (✕) icon button, the title "Edit Profil" and a filled "Simpan" `PillButton`, with a 1 dp line below it; the 68 dp letter avatar of the current name on the left (no camera badge — avatar upload is out of scope); a single-line "Nama tampilan" field with a live `n/50` counter; a multi-line "Bio" field with a live `n/160` counter that shows the hint "Ceritakan dirimu singkat" inside it while it is empty; and the location privacy note. Both fields are flat: the label on the left and the counter on the right above the text, no outline, and a 1 dp line below, which is `primary` while the field has the focus and `error` while it is in its error state. The label is part of the field for a screen reader, and a tap anywhere on the field's block SHALL give it the focus. A label and its counter SHALL NOT overlap or be cut at any text size. It SHALL NOT render a username field. Counters SHALL count the Unicode code points of the trimmed text (what the server measures), so edge whitespace never counts toward a limit. "Simpan" SHALL be enabled only when the display name is non-blank and ≤ 50 code points, the bio is ≤ 160 code points, at least one field differs from the loaded values once both are trimmed (the server trims, so an edge-whitespace-only edit is a no-op), and no save is in flight. A save SHALL claim the in-flight flag synchronously (a double tap issues one PATCH) and run its network leg under `withContext(NonCancellable)`. `Saved` SHALL invoke the hoisted `onSaved` (the host pops the route); `Moderated`, `NameReserved`, `Invalid`, `RateLimited`, and `NetworkError` SHALL each show one inline Bahasa message while keeping the typed text. `NameReserved` SHALL also put the name field in its error state until the text is edited. Close SHALL invoke `onBack` without a request. All copy SHALL come from `:shared:resources`.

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
