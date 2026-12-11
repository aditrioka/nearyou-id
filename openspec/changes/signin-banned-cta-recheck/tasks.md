## 1. Mobile — re-check CTA

- [ ] 1.1 `SignInUiState.kt` `signInUiState()`: `Banned` → `ctaEnabled = true` (both sub-states); refresh the KDoc
- [ ] 1.2 `SignInViewModel.kt`: `showAppealEntry = outcome is Banned && !inFlight` (D2); `applyOutcome(Cancelled)` keeps a held `Banned` outcome (D3); refresh the KDoc that says the back keeps a "disabled" banned state
- [ ] 1.3 `SignInScreen.kt`: refresh the comments that describe a disabled banned CTA (no behavior change: `enabled` and the tap guard both read `ctaEnabled`)

## 2. Mobile — tests

- [ ] 2.1 `FakeAuthFlow`: make the sign-in outcome settable between taps
- [ ] 2.2 `SignInUiStateTest`: both banned sub-states map to `ctaEnabled = true`; in flight → LOADING, disabled, no banner
- [ ] 2.3 `SignInViewModelTest`: flip `aBackFromTheAppeal_keepsTheSpecdDisabledBannedState` to the re-check behavior; the banned-state tests assert an enabled CTA; add: in-flight re-check hides banner + entry; still banned → refreshed copy (suspension → permanent) + new token kept; suspension expired → Home; admin unban → Home; cancelled → same banned state; rate-limited → RATE_LIMITED
- [ ] 2.4 `SignInScreenTest`: replace `bannedOutcome_disablesCtaAndRejectsSecondTap` with an enabled CTA whose second tap re-enters sign-in; add a banned → unban → tap → `onSignedIn` case

## 3. Backend — limiter coverage (test only)

- [ ] 3.1 `AuthEndpointRateLimitTest`: a banned user's repeated signins → `403` + `appeal_token` within the cap, `429` + `Retry-After` past it, no verification past the cap

## 4. Docs

- [ ] 4.1 `docs/03-UX-Design.md` § Suspension UX: the banned sign-in screen keeps "Masuk dengan Google" enabled as an in-app re-check

## 5. Verification

- [ ] 5.1 Gate: `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`
- [ ] 5.2 Mobile gate: `:mobile:app:ktlintCheck :mobile:app:testStagingDebugUnitTest :mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest`
- [ ] 5.3 iOS: `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64`
- [ ] 5.4 Local E2E (verify-loop, Android, slot B): suspended user → banned screen → open appeal → back → tap CTA. Before: nothing happens. After: re-check, then escalate → permanent copy, then unban → Home. SEBELUM/SESUDAH evidence kept out of the repo
- [ ] 5.5 Review per CLAUDE.md lens rules (auth path → four lenses, two waves of two)

## 6. Archive

- [ ] 6.1 `/opsx:archive`; grep `openspec/specs` for "TBD - created by archiving"
