Order: the tests first, seen failing, then the code.

## 1. The question in the editor (spec `mobile-post-editing`, design D1 to D4)

- [ ] 1.1 `EditPostScreenTest`, one test or more per scenario: the ✕ and system back with a change and with an emptied field; both answers; back on the dialog; no change, changed back, a space at the end; a save in flight; a saved change; a failed save; the paywall over the editor.
- [ ] 1.2 The shared question in `PostWriting.kt`, used by `PostCreationScreen` (its tests unchanged) and `EditPostScreen`; `isTopEntry` in `AppEntryProvider.kt`; the strings `post_edit_discard_title` and `post_edit_discard_body`.
- [ ] 1.3 The caption of mockup frame 6.

## 2. Gates

- [ ] 2.1 `ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` and the three mobile unit test variants.
- [ ] 2.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` on a Mac.

## 3. Verification

- [ ] 3.1 Emulator with a local backend and invented accounts: every scenario that a hand can reach, in the editor and once in the composer; light and dark; text size 200%.
- [ ] 3.2 Independent review of the diff, findings applied.
