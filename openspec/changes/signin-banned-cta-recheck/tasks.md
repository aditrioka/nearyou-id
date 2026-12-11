## 1. Mobile — re-check CTA

- [x] 1.1 `SignInUiState.kt` `signInUiState()`: `Banned` → `ctaEnabled = true` (both sub-states); refresh the KDoc
- [x] 1.2 `SignInViewModel.kt`: `showAppealEntry = outcome is Banned && !inFlight` and `onAppealOpened()` refuses in flight (D2); `applyOutcome(Cancelled)` keeps a held `Banned` outcome (D3); refresh the KDoc that says the back keeps a "disabled" banned state
- [x] 1.3 `SignInScreen.kt`: refresh the comments that describe a disabled banned CTA (`enabled` and the tap guard both read `ctaEnabled`); open the appeal only when `onAppealOpened()` allows it
- [x] 1.4 `AuthRepository.kt` (D6): `403` is a ban only with `account_banned`, `404` is no-account only with `user_not_found`, any other `403`/`404` → `NetworkError`; a `user_not_found` re-check clears the held appeal token; refresh the `AppealSession` KDoc

## 2. Mobile — tests

- [x] 2.1 `FakeAuthFlow`: make the sign-in outcome settable between taps
- [x] 2.2 `SignInUiStateTest`: both banned sub-states map to `ctaEnabled = true`; in flight → LOADING, disabled, no banner
- [x] 2.3 `SignInViewModelTest`: flip `aBackFromTheAppeal_keepsTheSpecdDisabledBannedState` to the re-check behavior; the banned-state tests assert an enabled CTA; add: in-flight re-check hides banner + entry; still banned → refreshed copy (suspension → permanent) + new token kept; suspension expired → Home; admin unban → Home; cancelled → same banned state; rate-limited → RATE_LIMITED
- [x] 2.4 `SignInScreenTest`: replace `bannedOutcome_disablesCtaAndRejectsSecondTap` with an enabled CTA whose second tap re-enters sign-in; add a banned → unban → tap → `onSignedIn` case
- [x] 2.5 `AuthRepositoryTest`: a re-check `403` replaces the held token and re-derives the sub-state both ways; a `user_not_found` `404` drops it; a non-ban `403` (HTML and JSON) and a non-`user_not_found` `404` map to `NetworkError`
- [x] 2.6 `AppealScreenTest`: the real-NavHost back-from-appeal case re-checks the account instead of asserting a disabled CTA

## 3. Backend — limiter coverage (test only)

- [x] 3.1 `AuthEndpointRateLimitTest`: a banned user's repeated signins → `403` + `appeal_token` within the cap, `429` + `Retry-After` past it, no verification past the cap

## 4. Docs

- [x] 4.1 `docs/03-UX-Design.md` § Suspension UX: the banned sign-in screen keeps "Masuk dengan Google" enabled as an in-app re-check

## 5. Verification

- [x] 5.1 Gate: `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`
- [x] 5.2 Mobile gate: `:mobile:app:ktlintCheck :mobile:app:testStagingDebugUnitTest :mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest`
- [x] 5.3 iOS: `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64`
- [x] 5.4 Local E2E (verify-loop, Android, slot B): suspended user → banned screen → open appeal → back → tap CTA. Before: nothing happens. After: re-check, then escalate → permanent copy, then unban → Home. SEBELUM/SESUDAH evidence kept out of the repo
- [x] 5.6 `verify-loop` skill: record the local real-Google sign-in recipe and the account-picker masking
- [ ] 5.5 Review per CLAUDE.md lens rules (auth path → four lenses, two waves of two)

## 6. Archive

- [ ] 6.1 `/opsx:archive`; grep `openspec/specs` for "TBD - created by archiving"
