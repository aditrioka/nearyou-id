## 1. Failing tests first

- [x] 1.1 `ReferralScreenTest` (Robolectric) with a `FakeTextSharer` that records its texts: "One tap shares the invitation once" (exact text, one call), "Nothing can be shared before the code is loaded" (loading, and error), "The shared text promises no reward and has no link"
- [x] 1.2 `ReferralSourceGuardTest`: pin `stringResource(Res.string.referral_share_action)` and that `referral_share_message` is read through `stringResource`; the existing pins stay
- [x] 1.3 `AndroidTextSharerTest` (Robolectric): "Android opens the system chooser with plain text", "Android without a foreground Activity does nothing"
- [x] 1.4 `IosTextSharerIosTest`: "The iOS popover is anchored to the presenting view"; a pin in `ReferralSourceGuardTest`: "The iOS sharer anchors before it presents"
- [x] 1.5 Binding: "The sharer resolves from the app's own Koin graph" (one case in the commonTest `KoinInitTest`, which starts the real graph on Android and on iOS)
- [x] 1.6 iOS render: `ReferralFlowIosTest` taps "Bagikan" on the loaded screen with the fake sharer, so the shared composable runs on Kotlin/Native too

## 2. Implementation (design D1, D2, D4)

- [x] 2.1 `share/TextSharer.kt` in `commonMain`
- [x] 2.2 `share/AndroidTextSharer.kt` over `CurrentActivityHolder`; bind it in the Android `platformModule`
- [x] 2.3 One `internal fun topViewController()` in `iosMain`, replacing the private copies in `GoogleSignInClient` and `IosImagePicker`
- [x] 2.4 `share/IosTextSharer.kt` with the popover anchor; bind it in the iOS `platformModule`
- [x] 2.5 Strings `referral_share_action` and `referral_share_message`, in the `mobile-referral` block of `strings.xml`
- [x] 2.6 `ReferralScreen`: "Salin kode" (outlined) and "Bagikan" (filled) in a `FlowRow` with equal weights; update the screen's KDoc
- [x] 2.7 Large text on a narrow screen: `ReferralFlowIosTest` at 320 dp and 1.8x (real text widths, which Robolectric lacks), then wrap on the whole label with a gap between the stacked buttons

## 3. Mockup

- [x] 3.1 Mockup board frame 20: both buttons, and the caption's copy list and tag

## 4. Gates and verification

- [x] 4.1 `./gradlew ktlintCheck :mobile:app:ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test :mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest :mobile:app:testStagingDebugUnitTest :mobile:app:compileProductionReleaseKotlinAndroid` on fresh containers with the docs/13 § 5 environment
- [x] 4.2 `./gradlew :mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64`
- [x] 4.3 Device check on the Android emulator and the iOS simulator: the screen and the open share menu, light and dark, plus text at 1.5x and at the largest size, also with the largest display size, and a fast double tap; Back or closing the menu returns to the screen. Nothing is sent to a contact or service
- [ ] 4.4 iPad simulator (allowed by the operator, 2026-12-22): one throwaway simulator on an installed runtime; in portrait and in landscape the share menu is fully visible, closing it leaves the app running and sharing a second time works; the simulator is deleted afterwards
- [ ] 4.5 Before/after evidence for the operator, never committed
- [ ] 4.6 Archive: sync the delta; refresh the `mobile-referral` Purpose line, which still calls the share menu deferred
