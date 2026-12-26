The test first, seen failing, then the fix.

## 1. Pengaturan (spec `mobile-settings`)

- [x] 1.1 `SettingsScreenTest` and `SettingsAccountDeletionViewModelTest`: a confirmed deletion brings the banner into view, once; a deletion that was already pending moves nothing. Then `SettingsAccountDeletionViewModel` (one-shot signal, as the errors have) and `SettingsScreen` (scroll).
- [x] 1.2 `ProfileScreenTest`: the counts have a click label and no content description (spec `mobile-profile`). Then `ProfileHeader`.

## 2. Gates and verification

- [x] 2.1 `ktlintCheck detekt :lint:detekt-rules:test`, the mobile unit tests, and the iOS tests on this Mac. The backend tests run on GitHub: no backend file changes.
- [x] 2.2 The real app on an emulator, before and after.
- [x] 2.3 Review; `openspec validate --strict`; archive.
