Order within a section: the test first, seen failing, then the code. "Screen tests" are Robolectric tests in `mobile/app/src/androidUnitTest`.

## 1. Age check (spec `mobile-age-gate`, design D1, D4, D5)

- [x] 1.1 `AgeGateScreenTest`: the sentence is shown before anything is filled in, below the rows and above the button; each link opens its address; the message stands above the sentence and moves neither rows nor sentence; sentence whole at font scale 2 after a refusal and in a low window; still directly above the button after a failed attempt ("Coba lagi"); exact copy. Then `strings.xml`, the file with the two addresses, and `AgeGateScreen.kt`.
- [x] 1.2 `AgeGateFlowIosTest`: the sentence is shown and its links open the two addresses on the iOS simulator.

## 2. Pengaturan (spec `mobile-settings`, design D6)

- [x] 2.1 `SettingsScreenTest`: "Ketentuan Layanan" and "Kebijakan Privasi" each open their own address without a backend request; the old row is gone; a handler that throws does not close the app. Then `SettingsScreen.kt`.

## 3. Docs and mockup board

- [x] 3.1 `docs/03-UX-Design.md` § Age Gate Screen, `docs/06-Security-Privacy.md` § Consent Flow (including why nothing extra is stored), `docs/08-Roadmap-Risk.md` § Pre-Launch, `docs/10-Setup-Checklist.md` § 7.
- [x] 3.2 `dev/mockups/nearyou-screens-mockup.html`: frames 14 and 16.

## 4. Gates and verification

- [ ] 4.1 `ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` and the mobile unit test variants.
- [ ] 4.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` on a Mac.
- [ ] 4.3 Android: a new user signs up against a local backend, sees the sentence, opens both links, creates the account and writes a first post; Pengaturan opens both pages; light and dark, text at 100% and 200%; what TalkBack is given for the links.
- [ ] 4.4 Review; `openspec validate --strict`; archive with the TBD-Purpose grep empty.
