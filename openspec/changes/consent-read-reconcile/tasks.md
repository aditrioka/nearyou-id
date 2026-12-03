## 1. Backend — GET /api/v1/user/consent

- [ ] 1.1 `ConsentRepository.readConsent(userId)`: own-row `SELECT` with per-key `COALESCE` to the V2 default, `@AllowMissingBlockJoin` own-row annotation, pool-bounded dispatcher; a missing row throws (→ `500`)
- [ ] 1.2 `ConsentRoutes`: `get("/api/v1/user/consent")` in the existing `authenticate` block → `200 ConsentResponse`; read failure → `500` + content-free `event=analytics_consent_read_failed error_class=…` log
- [ ] 1.3 `ConsentRoutesTest`: fresh account → V2 default; PATCH-then-GET round-trip; own-row only (A vs B); partial stored object → per-key defaults; missing token → 401; invalid token → 401; a failing read → 500; `readConsent` of a missing row throws; the existing source log-discipline scan still covers the GET handler

## 2. Mobile — consent read seam

- [ ] 2.1 `ConsentApiClient.fetchConsent()`: `GET /api/v1/user/consent`, `ConsentResponse` DTO (snake_case), sealed `ConsentReadResult` (`Success` / `HttpError` / `NetworkError`), never swallow cancellation
- [ ] 2.2 `ConsentFlow.fetchConsent(): ConsentSnapshot?` + `ConsentRepository` mapping (type/status-only diagnostics; `null` = unavailable)
- [ ] 2.3 `FakeConsentFlow`: configurable read result (default `null`), optional read gate, read counter
- [ ] 2.4 commonTest (`ConsentRepositoryTest`): GET 200 parses the triple; non-200 → `null` + diagnostic; transport error → `null` + type-only diagnostic; unknown keys ignored

## 3. Mobile — reconciler + sign-in reconcile

- [ ] 3.1 `consent/ConsentReconciler` (flow, store, onCrashConsentChanged): `reconcile(isStillWanted)` reads, re-checks the guard after the suspension, writes the snapshot (never a V2-default triple into an empty mirror), applies `crash`; `clear()` drops the mirror
- [ ] 3.2 `AuthRepository`: optional `consentReconciler`; every new session (sign-in + sign-up) clears the mirror right after persisting the tokens; on sign-in success run the reconcile bounded by `CONSENT_RECONCILE_TIMEOUT` (3 s) concurrently with the billing identity bind, before returning `Success`; `crashReporter.setUser` moves after it; sign-up does not reconcile
- [ ] 3.3 `MobileModule`: bind `ConsentReconciler` (crash callback → `CrashReportingController::applyConsent`) and pass it to `AuthRepository`
- [ ] 3.4 commonTest: `ConsentReconcilerTest` (success writes + applies; null → no-op; guard false after read → no write/apply; V2 default into empty → not written but applied; V2 default over a non-empty mirror → written; `clear()`); `AuthRepository` scenarios (writes + applies crash decline; replaces a foreign snapshot; V2-default account left re-gate-pending; unavailable read still `Success` with no foreign snapshot; hung read + hung bind → `Success` at 3 s virtual, not 6 s; crash apply before `setUser`; sign-up clears the mirror and issues zero reads)

## 4. Mobile — consent Settings

- [ ] 4.1 `ConsentSettingsViewModel`: consolidate to ONE `StateFlow<ConsentSettingsUiState>` (private `VmState` + `stateIn(WhileSubscribed(5_000))`); track `touched` (any toggle change or save); on init `reconciler.reconcile { !touched }` and apply the result to the toggles
- [ ] 4.2 `ConsentSettingsScreen`: collect the single `uiState` (no visual change, no new strings)
- [ ] 4.3 commonTest `ConsentSettingsViewModelTest`: update the existing cases to the single `uiState`; add server-read-replaces-seed (+ snapshot write + crash callback), V2-default read does not fill an empty snapshot, late-read-after-toggle discarded, late-read-after-save discarded (success and failure), unavailable read keeps the seed
- [ ] 4.4 Robolectric `ConsentSettingsScreenTest`: toggles reflect the server read when the fake returns one

## 5. Mobile — onboarding / re-gate ConsentScreen

- [ ] 5.1 `ConsentViewModel`: on init read via `consentFlow.fetchConsent()`; apply to the toggles only while untouched (sticky: no toggle change, no continue); never write the snapshot from the read; a `crash = false` read applies the decline at once
- [ ] 5.2 commonTest `ConsentViewModelTest`: read shown before acting and NOT persisted; read after toggle discarded (no crash callback); read after a failed continue discarded; crash decline applied at once; unavailable read keeps defaults
- [ ] 5.3 Keep `ConsentScreenTest` / iOS `ConsentFlowIosTest` MockEngine handlers correct now that entry issues a GET (route the GET explicitly; assert the canonical PATCH body unchanged)

## 6. Mobile — snapshot `clear()`

- [ ] 6.1 `ConsentSnapshotStore.clear()`: interface + Android (`SharedPreferences`) + iOS (`NSUserDefaults`) actuals + `InMemoryConsentSnapshotStore` + the commonTest fake stores
- [ ] 6.2 Tests: Android `DurableConsentSnapshotStoreTest` + iOS `DurableConsentSnapshotStoreIosTest` clear-then-fresh-instance reads `null`

## 7. Mobile — found-while: drop the cached bearer on a new session

- [ ] 7.1 `HttpClient.clearCachedBearerTokens()` extension in `network/HttpClientFactory.kt` (clears every `BearerAuthProvider` on the shared client), wrapped by `AuthApiClient.clearCachedBearerTokens()`; `ProactiveTokenRefreshTrigger` reuses the extension
- [ ] 7.2 `AuthRepository`: call it right after `tokenStore.write(...)` on sign-in success and sign-up success
- [ ] 7.3 commonTest over the production `HttpClientFactory` config + MockEngine: cached `at-A` → clear store → write `at-B` → `clearCachedBearerTokens()` → next request carries `Bearer at-B` (and a control showing the stale `at-A` without the clear); `AuthRepository` sign-in and sign-up invoke the clear

## 8. Docs

- [ ] 8.1 docs/06 § Analytics & Tracking Consent: the server value is authoritative across devices (a new session clears the device mirror; reconciled on sign-in and Settings entry)
- [ ] 8.2 At archive: refresh the `analytics-consent-update`, `mobile-settings` and `mobile-analytics-consent` Purpose lines (PATCH-only / "no GET endpoint" / "no GET round-trip" wording); also drop the stale mobile-analytics-consent Purpose clause saying persist hardening and the returning-user re-gate are deferred (#198 and #199 shipped)

## 9. Verification

- [ ] 9.1 Backend gate on a throwaway PostGIS container: `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`
- [ ] 9.2 Mobile gate: `:mobile:app:ktlintCheck :mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest`
- [ ] 9.3 iOS: `:mobile:app:iosSimulatorArm64Test`
- [ ] 9.4 Manual verify (verify-loop): consent Settings reflects a server-side change on Android emulator + iOS simulator; screenshots in the PR body
- [ ] 9.5 Staging branch deploy + smoke: unauth `GET /api/v1/user/consent` → 401; authed GET matches the stored triple
