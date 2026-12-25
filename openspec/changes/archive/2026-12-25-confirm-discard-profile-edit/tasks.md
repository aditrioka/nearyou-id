## 1. The question in Edit Profil (spec `profile-edit`, design D1 to D4)

- [x] 1.1 `EditProfileScreenTest`, one test or more per scenario; `EditProfileUiStateTest` for what counts as a change
- [x] 1.2 `hasUnsavedChange` in `EditProfileUiState`; `leaveAskingFirst` in `EditProfileScreen`; `isTopEntry` in `AppEntryProvider.kt`
- [x] 1.3 The caption of mockup frame 8 and `docs/03-UX-Design.md`

## 2. Gates

- [x] 2.1 `ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` and the three mobile unit test variants
- [x] 2.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` on a Mac

## 3. Verification

- [x] 3.1 Emulator with a local backend and invented accounts: every scenario that a hand can reach, light and dark, text size 200%
- [x] 3.2 Independent review of the diff, findings applied
