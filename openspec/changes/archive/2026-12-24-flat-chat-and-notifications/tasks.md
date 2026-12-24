Order within a section: the test first, seen failing, then the code. "Screen tests" are Robolectric tests in `mobile/app/src/androidUnitTest`; a new test file with a Compose host goes into the Release exclude list.

## 1. Shared pill field (spec `mobile-chat`, design D1)

- [x] 1.1 `PillTextFieldTest`: at least 48 dp high at text scales 1.0 and 2.0, a 40 dp background in the search field, buttons inside with full targets, placeholder and clear button. Then `PillTextField.kt` and `SearchField.kt`.

## 2. Conversation list, "Pesan baru", picker (spec `mobile-chat`, design D7)

- [x] 2.1 `ConversationListScreenTest`: top bar, time on the name line in `primary` and not bold while unread, semibold preview, badge on the preview line, 44 dp avatar, first avatar position, the empty state's button. Then `ConversationListScreen.kt`.
- [x] 2.2 `NewMessageScreenTest`, `ConversationPickerScreenTest`: top bar, first row directly below the line, icons in the empty states. Then both screens.

## 3. Thread (spec `mobile-chat`, design D2 to D4)

- [x] 3.1 `ChatThreadUiStateTest`: the group rule with each of its five causes. Then the function.
- [x] 3.2 `ChatThreadScreenTest`: one time per group, the tick under the last read message, bubble width; the newest message visible in a lower viewport, a reader further up keeps the lower edge, a short thread stands still in every frame; the four #565 tests against message texts. Then `ChatMessageList.kt`.
- [x] 3.3 `ChatThreadScreenTest`: header 48 dp high with both lines whole at 1.0 and 2.0, the send button inside the pill. Then `ChatThreadBars.kt` and the lines above and below the list.
- [x] 3.4 `ChatThreadScreenTest`: quick presses on the back arrow leave only the thread (found on the emulator: they emptied the back stack and closed the app). Then the guard in `AppEntryProvider.kt`.

## 4. Notifikasi (spec `mobile-notifications-list`, design D5, D6)

- [x] 4.1 `NotificationsUiStateTest`: `actorUsername` in the projection, null for a masked actor. Then `NotificationsUiState.kt`.
- [x] 4.2 `NotificationsScreenTest`: avatar only with an actor, unread background, resolving in place of the icon, no divider of its own between the groups; the icon button's name, that it is absent without rows, title and button on one line at 2.0. Then the two screen files.

## 5. Docs and mockup board

- [x] 5.1 `docs/03-UX-Design.md` (chat list, thread, receipts, notifications), `docs/11-Engineering-Standards.md` § 2.1.
- [x] 5.2 `dev/mockups/nearyou-screens-mockup.html` frames 2, 4 and 5; README inventory.

## 6. Verification

- [x] 6.1 Android emulator on a local backend with made-up users, before and after: light and dark, text at 100% and 200%, loading, empty and failed; the keyboard open in a long and in a short thread; first avatar at 155 dp.
- [x] 6.2 The notification prompt of the first chat and the slanted scroll still work.

## 7. Gates

- [x] 7.1 `ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`, the mobile unit test variants.
- [x] 7.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` on a Mac.
- [x] 7.3 One general review pass; `openspec validate --strict`; Purpose texts of both specs; archive with the TBD-Purpose grep empty.
