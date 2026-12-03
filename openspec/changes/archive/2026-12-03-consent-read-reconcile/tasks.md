## 1. Backend — GET /api/v1/user/consent

- [x] 1.1 `ConsentRepository.readConsent(userId)`: own-row `SELECT` with per-key `COALESCE` to the V2 default, `@AllowMissingBlockJoin` own-row annotation, pool-bounded dispatcher; a missing row throws (→ `500`)
- [x] 1.2 `ConsentRoutes`: `get("/api/v1/user/consent")` in the existing `authenticate` block → `200 ConsentResponse`; read failure → `500` + content-free `event=analytics_consent_read_failed error_class=…` log
- [x] 1.3 `ConsentRoutesTest`: fresh account → V2 default; PATCH-then-GET round-trip; own-row only (A vs B); partial stored object → per-key defaults; missing token → 401; invalid token → 401; a failing read → 500; `readConsent` of a missing row throws; the existing source log-discipline scan still covers the GET handler

## 2. Mobile — consent read seam

- [x] 2.1 `ConsentApiClient.fetchConsent()`: `GET /api/v1/user/consent`, `ConsentResponse` DTO (snake_case), sealed `ConsentReadResult` (`Success` / `HttpError` / `NetworkError`), never swallow cancellation
- [x] 2.2 `ConsentFlow.fetchConsent(): ConsentSnapshot?` + `ConsentRepository` mapping (type/status-only diagnostics; `null` = unavailable)
- [x] 2.3 `FakeConsentFlow`: configurable read result (default `null`), optional read gate, read counter
- [x] 2.4 commonTest (`ConsentRepositoryTest`): GET 200 parses the triple; non-200 → `null` + diagnostic; transport error → `null` + type-only diagnostic; unknown keys ignored

## 3. Mobile — reconciler + sign-in reconcile

- [x] 3.1 `consent/ConsentReconciler` (flow, store, onCrashConsentChanged): `reconcile(isStillWanted)` reads, re-checks the guard after the suspension, writes the snapshot (never a V2-default triple into an empty mirror), applies `crash`; `clear()` drops the mirror
- [x] 3.2 `AuthRepository`: optional `consentReconciler`; every new session (sign-in + sign-up) clears the mirror BEFORE persisting the tokens (Android `clear()` commits); on sign-in success run the reconcile bounded by `CONSENT_RECONCILE_TIMEOUT` (3 s) concurrently with the billing identity bind, before returning `Success`; `crashReporter.setUser` moves after it; sign-up does not reconcile
- [x] 3.3 `MobileModule`: bind `ConsentReconciler` (crash callback → `CrashReportingController::applyConsent`) and pass it to `AuthRepository`
- [x] 3.4 commonTest: `ConsentReconcilerTest` (success writes + applies; null → no-op; guard false after read → no write/apply; V2 default into empty → not written but applied; V2 default over a non-empty mirror → written; `clear()`); `AuthRepository` scenarios (writes + applies crash decline; replaces a foreign snapshot; V2-default account left re-gate-pending; unavailable read still `Success` with no foreign snapshot; hung read + hung bind → `Success` at 3 s virtual, not 6 s; crash apply before `setUser`; sign-up clears the mirror and issues zero reads)

## 4. Mobile — consent Settings

- [x] 4.1 `ConsentSettingsViewModel`: consolidate to ONE `StateFlow<ConsentSettingsUiState>` (private `VmState` + `stateIn(WhileSubscribed(5_000))`); track `touched` (any toggle change or save); on init `reconciler.reconcile { !touched }` and apply the result to the toggles
- [x] 4.2 `ConsentSettingsScreen`: collect the single `uiState` (no visual change, no new strings)
- [x] 4.3 commonTest `ConsentSettingsViewModelTest`: update the existing cases to the single `uiState`; add server-read-replaces-seed (+ snapshot write + crash callback), V2-default read does not fill an empty snapshot, late-read-after-toggle discarded, late-read-after-save discarded (success and failure), unavailable read keeps the seed
- [x] 4.4 Robolectric `ConsentSettingsScreenTest`: toggles reflect the server read when the fake returns one
- [x] 4.5 Review fix: `save()` runs the PATCH and its snapshot + crash mirroring under `withContext(NonCancellable)` (docs/11 §2.2 must-complete write); cancel-safety VM test (pop mid-PATCH → still mirrored)

## 5. Mobile — onboarding / re-gate ConsentScreen

- [x] 5.1 `ConsentViewModel`: on init read via `consentFlow.fetchConsent()`; apply to the toggles only while untouched (sticky: no toggle change, no continue); never write the snapshot from the read; a `crash = false` read applies the decline at once
- [x] 5.2 commonTest `ConsentViewModelTest`: read shown before acting and NOT persisted; read after toggle discarded (no crash callback); read after a failed continue discarded; crash decline applied at once; unavailable read keeps defaults
- [x] 5.3 N/A as worded: `ConsentScreenTest` / iOS `ConsentFlowIosTest` drive a `FakeConsentFlow` (no MockEngine), whose read returns `null` by default, so entry's GET needs no handler; the PATCH-body assertions are unchanged

## 6. Mobile — snapshot `clear()`

- [x] 6.1 `ConsentSnapshotStore.clear()`: interface + Android (`SharedPreferences`) + iOS (`NSUserDefaults`) actuals + `InMemoryConsentSnapshotStore` + the commonTest fake stores
- [x] 6.2 Tests: Android `DurableConsentSnapshotStoreTest` + iOS `DurableConsentSnapshotStoreIosTest` clear-then-fresh-instance reads `null`

## 7. Mobile — found-while: drop the cached bearer on a new session

- [x] 7.1 `HttpClient.clearCachedBearerTokens()` extension in `network/HttpClientFactory.kt` (clears every `BearerAuthProvider` on the shared client), wrapped by `AuthApiClient.clearCachedBearerTokens()`; `ProactiveTokenRefreshTrigger` reuses the extension
- [x] 7.2 `AuthRepository`: call it right after `tokenStore.write(...)` on sign-in success and sign-up success
- [x] 7.3 commonTest over the production `HttpClientFactory` config + MockEngine: cached `at-A` → clear store → write `at-B` → `clearCachedBearerTokens()` → next request carries `Bearer at-B` (and a control showing the stale `at-A` without the clear); `AuthRepository` sign-in and sign-up invoke the clear
- [x] 7.4 Review fix: `AuthFlow.clearCachedBearerTokens()`; `SettingsViewModel.confirmLogout` calls it right after the store wipe; `SettingsLogoutViewModelTest` pins that the next request carries no signed-out bearer
- [x] 7.5 Review fix: the mirror clear moves before the token write; `AuthRepositorySessionStartTest` pins the order and that the sign-in consent GET (real `ConsentRepository`) carries the new account's bearer
- [x] 7.6 Review fix: the debug `DevTestLoginActivity` / `StagingTestLoginActivity` start a session like a real sign-in (mirror clear → token write → bearer clear → bounded reconcile)
- [x] 7.7 Review fix (round 2): the sign-in reconcile contains a local throw (snapshot store, crash-SDK init/close) — sign-in still returns `Success` and the billing bind is not cancelled
- [x] 7.8 Review fix (round 2): `ConsentReconciler` keeps a generation (bumped by `clear()` and by a mirrored save); a read or a Settings save that began under an older generation is discarded, so a save outliving its screen never lands on the next account's mirror and a stale read never overwrites a newer save. `ConsentSettingsViewModel` uses the shared Koin reconciler

## 8. Docs

- [x] 8.1 docs/06 § Analytics & Tracking Consent: the server value is authoritative across devices (a new session clears the device mirror; reconciled on sign-in and Settings entry)
- [x] 8.2 At archive: refresh the `analytics-consent-update`, `mobile-settings` and `mobile-analytics-consent` Purpose lines (PATCH-only / "no GET endpoint" / "no GET round-trip" wording); also drop the stale mobile-analytics-consent Purpose clause saying persist hardening and the returning-user re-gate are deferred (#198 and #199 shipped)

## 9. Verification

- [x] 9.1 Backend gate on a throwaway PostGIS container: `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` (fresh `-603` containers: 2777 tests, 0 failures)
- [x] 9.2 Mobile gate: `:mobile:app:ktlintCheck :mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest` (1950 + 1429 tests, 0 failures)
- [x] 9.3 iOS: `:mobile:app:iosSimulatorArm64Test` (1409 tests, 0 failures)
- [x] 9.4 Manual verify (verify-loop): consent Settings reflects a server-side change on Android emulator + iOS simulator; screenshots in the PR body (orphan branch `evidence/consent-read-reconcile`)
- [x] 9.5 Staging branch deploy + smoke: unauth `GET /api/v1/user/consent` → 401; authed GET matches the stored triple (deploy run 47172654324 at 85617acb; `dev/scripts/smoke-consent-read-reconcile.sh` passed, original triple restored)
