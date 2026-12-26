## 1. Confirmation (spec `mobile-settings`, design D1 to D4)

- [x] 1.1 `ConsentSettingsViewModelTest`: a shown success is cleared and the next one is visible again; an error is not cleared by it; a refused save is an error. Then `onSuccessShown()` and `save()`.
- [x] 1.2 `ConsentSettingsScreenTest`: success shown, its text a live region; a second save shows it again while the first message is still there; no repeat for a new composition with the same ViewModel; a failed save shows only the error, also right after a success. Then `settings_consent_saved` and `ConsentSettingsScreen.kt`.
- [x] 1.3 Break it on purpose once: with the clearing behind the snackbar the rotation test fails; without the dismiss the repeat and the failed-save tests fail.

## 2. Mockup board

- [x] 2.1 Frame 27: the snackbar and its caption.

## 3. Gates and verification

- [x] 3.1 `ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`, the mobile unit test variants.
- [x] 3.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` on a Mac.
- [x] 3.3 Android emulator on a local backend with made-up users: before and after, a second save, a rotation, a failed save, light and dark, text at 200%, TalkBack.
- [x] 3.4 One general review pass; `openspec validate --strict`; archive with the TBD-Purpose grep empty.
