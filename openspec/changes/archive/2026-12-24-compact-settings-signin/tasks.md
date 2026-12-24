Order within a section: the test first, seen failing, then the code. "Screen tests" are Robolectric tests in `mobile/app/src/androidUnitTest`; a new test file with a Compose host goes into the Release exclude list.

## 1. Shared pieces (design D1, D2, D4, D5)

- [x] 1.1 `UserRowTest`: a row without an action has no click and keeps its control. Then `UserRow.kt`.
- [x] 1.2 `SettingsComponents.kt`: `SettingsTopBar` on `NearYouTopBar` with actions and the line; `SettingsSectionHeader`, `SettingsRow` and the line in the new measures; the pill button. `SettingsCenteredMessage` goes.
- [x] 1.3 FAQ, username and appeal use the bar; the private copies and the three duplicate back strings go.

## 2. Pengaturan and its pages (spec `mobile-settings`)

- [x] 2.1 `SettingsScreenTest`: section names, header style, row height and whole-row switch, the line before "Keluar", twelve whole rows at 411x914 dp. Then `SettingsScreen.kt` and the strings.
- [x] 2.2 `ConsentSettingsScreenTest`: "Simpan" in the bar and visible after scrolling at font scale 2, disabled in flight, error visible, whole-row switch. Then `ConsentSettingsScreen.kt`.
- [x] 2.3 `BlockedUsersScreenTest`: shared row, the pill, loading, empty and failed states. Then `BlockedUsersScreen.kt`.

## 3. Undang teman (spec `mobile-referral`)

- [x] 3.1 `ReferralScreenTest`: code and button on one line, wrapped and whole at 320 dp and font scale 2, "Bagikan" below the progress, states from the kit. Then `ReferralScreen.kt`.

## 4. Sign-in and consent (specs `mobile-auth-signin`, `mobile-analytics-consent`, design D7)

- [x] 4.1 `SignInScreenTest`: logo in the bar, headline, button block at the bottom, the existing small-screen and back-arrow cases. Then `SignInScreen.kt` and the text style.
- [x] 4.2 `ConsentScreenTest`: logo, title, whole-row switch, button at the bottom and reachable at font scale 2, defaults unchanged. Then `ConsentScreen.kt`.

## 5. Docs and mockup board

- [x] 5.1 `docs/03-UX-Design.md`: settings rows, sign-in, consent, list states.
- [x] 5.2 `dev/mockups/nearyou-screens-mockup.html`: frames 13, 15, 16, 20 and the bar of 24; new frames 27 (Privasi & data) and 28 (Pengguna diblokir); README inventory.

## 6. Gates and verification

- [x] 6.1 `ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`, the three mobile unit test variants.
- [x] 6.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` on a Mac.
- [x] 6.3 Android emulator on a local backend with made-up users: before and after, light and dark, text at 100% and 200%, loading, empty and failed.
- [x] 6.4 One general review pass; `openspec validate --strict`; Purpose texts of the changed specs; archive with the TBD-Purpose grep empty.
