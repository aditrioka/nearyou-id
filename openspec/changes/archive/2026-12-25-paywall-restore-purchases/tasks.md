Order within a section: the test first, seen failing, then the code. "Screen tests" are Robolectric tests in `mobile/app/src/androidUnitTest`.

## 1. The store call (spec `mobile-paywall`, design D1)

- [x] 1.1 `RestoreResultTest` in `:infra:revenuecat`: entitlement active or not; both other-account errors, cancellation, any other error. Then `PurchaseController.kt` and `RevenueCatPurchaseController.kt`.

## 2. The Premium page (specs `mobile-paywall`, `mobile-premium-entitlement`, design D2, D3, D4)

- [x] 2.1 `PaywallViewModelTest`: each result; identity bound first and its failure; signal only when restored; no second call while one runs; blocked by and blocking a purchase; messages cleared. Then `PaywallUiState.kt` and `PaywallViewModel.kt`.
- [x] 2.2 `PaywallScreenTest`: the button and each result; "Lanjut" returns and nothing to buy is left; hidden while pending and when Premium is not on sale; within reach at font scale 2 and in a low window; the answer in view in a low window; no link to terms or privacy policy. Then `PaywallScreen.kt`, `ListMessageContent(announced)` and the strings.
- [x] 2.3 `PaywallFlowIosTest`: restored returns and publishes the signal; the "nothing" text names the App Store; no button without a RevenueCat key.

- [x] 2.4 `PaywallScreenTest` under the real host: a second tap on "Lanjut" closes only the Premium page. Then the guarded pop in `AppEntryProvider.kt`.

## 3. The server's side of a move between accounts (spec `subscription-billing-webhook`, design D5)

- [x] 3.1 `RevenueCatWebhookRoutesTest`: a `TRANSFER` event is answered with `200`, changes no status and writes no row. Then the branch in `RevenueCatWebhookRoutes.kt`.

## 4. Docs and mockup board

- [x] 4.1 `docs/03-UX-Design.md` § Paywall, `docs/08-Roadmap-Risk.md` (where the button is), `docs/10-Setup-Checklist.md` § 3.4 (the setting to make) and § 7 (the links waiting for the pages).
- [x] 4.2 `dev/mockups/nearyou-screens-mockup.html`: frame 17.

## 5. Gates and verification

- [x] 5.1 `ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`, `:infra:revenuecat` tests, the mobile unit test variants.
- [x] 5.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` on a Mac.
- [x] 5.3 Android emulator: before and after, light and dark, text at 100% and 200%, every result, while restoring, the answer in landscape; TalkBack reads each answer out. With canned answers. A restore against Google Play or the App Store is a manual check of the operator once those accounts exist.
- [x] 5.4 Review; `openspec validate --strict`; archive with the TBD-Purpose grep empty.
