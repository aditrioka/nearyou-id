Order: the tests first, seen failing, then the code.

## 1. The question in the editor (spec `mobile-post-editing`, design D1 to D4)

- [ ] 1.1 `EditPostScreenTest`, one test or more per scenario: the ✕ and system back with a change and with an emptied field; both answers; back on the dialog; no change, changed back, a space at the end; a save in flight; a saved change; a failed save; the editor sliding away; the paywall over the editor.
- [ ] 1.2 The shared question in `PostWriting.kt`, used by `PostCreationScreen` (its tests unchanged) and `EditPostScreen`; `isTopEntry` in `AppEntryProvider.kt`; the strings `post_edit_discard_title` and `post_edit_discard_body`.
- [ ] 1.3 `EditPostViewModelTest`: a save in flight completes after the editor is closed; then `NonCancellable` in `EditPostViewModel`.
- [ ] 1.4 The caption of mockup frame 6 and the composer paragraph of `docs/03-UX-Design.md`.

## 2. Gates

- [ ] 2.1 `ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` and the three mobile unit test variants.
- [ ] 2.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` on a Mac.

## 3. Verification

- [ ] 3.1 Emulator with a local backend and invented accounts: every scenario that a hand can reach, in the editor and once in the composer; light and dark; text size 200%. The question and its two answers also on the iPhone simulator. Once beside the side bar of a tablet (600 dp): a tap on it does not throw the change away.
- [ ] 3.2 Independent review of the diff, findings applied.
