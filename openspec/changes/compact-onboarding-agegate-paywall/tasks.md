Order within a section: the test first, seen failing, then the code. "Screen tests" are Robolectric tests in `mobile/app/src/androidUnitTest`.

## 1. Onboarding (spec `mobile-onboarding`, design D2)

- [ ] 1.1 `OnboardingScreenTest`: titles of the three slides start at the same height; the picture shrinks, then goes; landscape and large text need no scrolling. Then `OnboardingScreen.kt` and `OnboardingArt.kt`.

## 2. Shared layout (design D1)

- [ ] 2.1 `ScrollWithFooter`, covered through the screen tests of sections 3 and 4: block in view at 200% text, block scrolls along in a short window.

## 3. Age check (spec `mobile-age-gate`, design D3, D4)

- [ ] 3.1 `AgeGateScreenTest`: bar with logo and back, "17 Agustus 1998", message and button in view after a refusal at font scale 2, year list first, no year marked, under-18 years offered, the wire date unchanged. Then `AgeGateScreen.kt` and the strings.
- [ ] 3.2 `RootRouterScreenTest`: arrow and system back end in the same place and drop the token; neither leaves while the sign-up runs. Then `AppEntryProvider.kt`.

## 4. Premium page (spec `mobile-paywall`, design D5, D6, D7)

- [ ] 4.1 `OfferingsFailureResultTest` and `PaywallViewModelTest`: failed differs from unavailable; retry loads again. Then `PurchaseController.kt`, `RevenueCatPurchaseController.kt`, `PaywallViewModel.kt`.
- [ ] 4.2 `PaywallPricingTest`: rounding of the price per day, large and small units.
- [ ] 4.3 `PaywallScreenTest`: renewal sentence per period, the failed state with "Coba lagi", plan rows with whole names at font scale 2, block in view at 200% and scrolling along in a short window. Then `PaywallScreen.kt` and the strings.
- [ ] 4.4 `PaywallFlowIosTest`: the sentence names the App Store; the failed state.

## 5. Docs and mockup board

- [ ] 5.1 `docs/03-UX-Design.md`: age check, onboarding, Premium page.
- [ ] 5.2 `dev/mockups/nearyou-screens-mockup.html`: frames 10, 11, 12, 14, 17 and 23.

## 6. Gates and verification

- [ ] 6.1 `ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`, `:infra:revenuecat` tests, the mobile unit test variants.
- [ ] 6.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` on a Mac.
- [ ] 6.3 Android emulator: before and after, light and dark, text at 100% and 200%, loading and failed, keyboard open. The live store purchase stays a manual check of the operator, as before.
- [ ] 6.4 Review; `openspec validate --strict`; archive with the TBD-Purpose grep empty.
