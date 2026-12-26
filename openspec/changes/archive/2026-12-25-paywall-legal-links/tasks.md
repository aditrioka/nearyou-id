Order within a section: the test first, seen failing, then the code. "Screen tests" are Robolectric tests in `mobile/app/src/androidUnitTest`.

## 1. The Premium page (spec `mobile-paywall`, design D1 to D4)

- [x] 1.1 `PaywallScreenTest`: each link opens its own address and the page stays; a handler that throws does not close the app; both stay while a payment is pending; none in the restored, not-on-sale and failed states; 48 dp high and wholly in view after scrolling at font scale 2 on a 360 dp phone; reachable in a low window and on a 360 × 640 dp phone with a pending message. Then `openOrIgnore`, `SettingsScreen.kt`, `PaywallScreen.kt` and the content height in `ScrollWithFooter.kt` (design D5).
- [x] 1.2 `PaywallFlowIosTest`: both links open their addresses on the iOS simulator; none without a RevenueCat key.

## 2. Docs and mockup board

- [x] 2.1 `docs/03-UX-Design.md` § Paywall, `docs/08-Roadmap-Risk.md`, `docs/10-Setup-Checklist.md` § 7.
- [x] 2.2 `dev/mockups/nearyou-screens-mockup.html`: frame 17.

## 3. Gates and verification

- [x] 3.1 `ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` and the mobile unit test variants.
- [x] 3.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` on a Mac.
- [x] 3.3 Android emulator: before and after, light and dark, text at 100% and 200%; both links open the live pages and back returns to the Premium page.
- [x] 3.4 Review; `openspec validate --strict`; archive with the TBD-Purpose grep empty.
