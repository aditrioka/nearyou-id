Order within a section: the test first, seen failing, then the code. "Screen tests" are Robolectric tests in `mobile/app/src/androidUnitTest`.

## 1. Texts (specs `mobile-settings`, `shared-resources`)

- [x] 1.1 `ConsentScreenTest`: the new analytics description. `SettingsScreenTest`: the body of the export dialog and of the delete dialog. Then `strings.xml` and `SettingsScreen.kt`.

## 2. "Kelola langganan" (spec `mobile-settings`, design D1, D2)

- [x] 2.1 `SettingsScreenTest`: the row names Google Play and opens its subscription page once; "Perjalanan Premium" is the deferred row. `DataExportFlowIosTest`: the row names the App Store and opens its page; the delete dialog names the App Store. Then `SettingsScreen.kt`.

## 3. Docs and mockup board

- [x] 3.1 The documents listed in `proposal.md` § Impact.
- [x] 3.2 `dev/mockups/nearyou-screens-mockup.html`: frames 15, 16 and 27. `nearyou-admin-mockup.html`: the log retention.

## 4. Gates and verification

- [ ] 4.1 `ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` and the mobile unit test variants.
- [ ] 4.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` on a Mac.
- [ ] 4.3 Android emulator, before and after: the four texts, at 100% and at 200% text size for the two dialogs; the tap on "Kelola langganan" leaves the app with the right address.
- [ ] 4.4 Review; `openspec validate --strict`; archive with the TBD-Purpose grep empty and the Purposes of `mobile-settings` and `account-data-export` updated.
