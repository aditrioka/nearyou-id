## ADDED Requirements

### Requirement: Every snackbar is announced by TalkBack and VoiceOver

Every snackbar in `:mobile:app` SHALL be shown by the shared `NearYouSnackbarHost` (`ui/components/NearYouSnackbarHost.kt`). The host SHALL wrap the Material 3 `SnackbarHost` and draw the Material 3 `Snackbar` in its default look. The message text itself SHALL be a polite live region, because Compose for iOS announces a live region only when the node has a label of its own, and the box on which Material sets one has none. A message SHALL be spoken once each time it is shown.

When the shown snackbar has an action label or a close button, the host SHALL draw them, and a tap SHALL perform the action or dismiss the snackbar.

No other file of `:mobile:app` SHALL use the Material 3 `SnackbarHost` or `Snackbar` directly, nor `BottomSheetScaffold`, which brings that host by default.

#### Scenario: The message text is the live region

- **WHEN** a snackbar with "Pilihan tersimpan" is shown by the shared host
- **THEN** the text node "Pilihan tersimpan" is visible AND is itself a polite live region, not only a box around it

#### Scenario: The look is Material's

- **WHEN** the same message with an action and a close button is shown once by the shared host and once by the Material host with its default snackbar
- **THEN** both draw the same pixels

#### Scenario: An action and a close button still work

- **GIVEN** a snackbar with the action "Coba lagi" and a close button
- **WHEN** the user taps "Coba lagi", or on a second showing the close button
- **THEN** `showSnackbar` returns `ActionPerformed`, and `Dismissed` for the second

#### Scenario: No screen uses the Material host

- **WHEN** the main source sets of `:mobile:app` are scanned without their comments
- **THEN** only `NearYouSnackbarHost.kt` names the Material 3 `SnackbarHost`, `Snackbar` or `BottomSheetScaffold`

#### Scenario: TalkBack speaks a message once

- **GIVEN** TalkBack is on
- **WHEN** a snackbar is shown, and then another one
- **THEN** TalkBack speaks each message once
