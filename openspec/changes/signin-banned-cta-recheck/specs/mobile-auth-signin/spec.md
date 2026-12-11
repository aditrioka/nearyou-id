## MODIFIED Requirements

### Requirement: Backend error codes are mapped to user-facing copy with no fallthrough

The `AuthRepository` SHALL map each result from the sign-in flow to a specific UI state per Decision 7's table:

- **HTTP 200 (backend `/signin` success)**: persist `TokenPair` via `SecureTokenStore.write(...)` AND emit a navigation event routing to `HomeRoute` (the authenticated `HomeScreen`) via `backStack.replaceAll(HomeRoute)`.
- **HTTP 404 with `error = "user_not_found"`**: this is NOT an error — it is the "no account exists yet for this verified Google identity" signal. Set the in-memory `PendingSignupIdentity` holder to the verified Google identity (the `id_token` from the `GoogleSignInResult.Success` that produced this `404`) AND emit a navigation event appending `AgeGateRoute` to the back stack — the identity is read from the holder by the signup flow (per the `mobile-age-gate` capability), NOT carried as a route parameter (which would write it into the serialized back stack on iOS — see `mobile-age-gate` § "The verified id_token is never written to the serialized back stack"), so the signup flow reuses it without a second Google ceremony. Do NOT emit an on-`SignInScreen` error banner for `404`. A `404` SHALL also clear any appeal token held from an earlier banned attempt (a re-check from a banned sub-state can find the account deleted meanwhile). The `signin_error_no_account` string is no longer rendered on this path (retired in place; its removal/repurpose for a narrow network-edge fallback is an implementation-time decision per design Open Questions). This replaces the temporary Mobile #3 behavior ("show `signin_error_no_account` banner, remain on `SignInScreen`") and resolves the earlier follow-up `mobile-auth-signin-404-route-to-age-gate`.
- **HTTP 403 with `error = "account_banned"`**: the 403 body carries a `suspended_until` field (per `auth-signin`: an ISO-8601 timestamp for a suspension, `null` for a permanent ban) that the `AuthRepository` SHALL parse and branch on, emitting one of two banned sub-states. The discriminator is **null-ness** (non-null ⇒ suspension, including a non-null value already in the past; `null` ⇒ permanent); if the field is absent or unparseable (e.g. an older backend), the client SHALL default to the **permanent** sub-state (the safe degrade — permanent-ban copy plus the appeal entry; eligibility is re-derived server-side on submit, so a caller who is no longer banned gets the appeal form's inline not-eligible error, never a misrouted action). The limited `appeal_token` is captured into the in-memory appeal-session holder **before** the sub-state branch, so capture is independent of which sub-state is emitted. Both sub-states remain on `SignInScreen` with the "Masuk dengan Google" CTA **enabled** (label `cta_signin_google`): a tap re-runs the full sign-in flow, which re-checks the account against the backend (per the dedicated re-check scenarios below). A fresh `403` re-captures the new `appeal_token` and re-derives the sub-state and its copy from the new `suspended_until`; a `200` (the ban was lifted by an admin, by an approved appeal, or by the suspension-expiry worker) takes the standard success path to `HomeRoute`; any other result of a re-check maps exactly as listed in this requirement, except a cancelled re-check (the user dismissed the Google account picker), which keeps the banned sub-state shown before the tap because nothing was re-checked. While a re-check is in flight, the CTA shows `signin_loading` disabled and the banner and the appeal entry are hidden. Repeated re-check taps are bounded server-side by the `/signin` per-IP limiter (`rate-limit-infrastructure` § "Application-level rate limits on the unauthenticated auth endpoints"; a `429` maps to `SignInOutcome.RateLimited`). This replaces the earlier retry-prevention rule (the CTA disabled and tap-rejected while banned, from `appeal-sign-in-ban-distinction` #418, carried by `mobile-permanent-ban-appeal` #503 and #587), by operator decision 2026-12-11 (#648): a disabled CTA left a banned user with no in-app way to see a lifted or escalated ban until the app was force-stopped. The sub-states are:
  - **`suspended_until` non-null (7-day suspension)** → emit the *suspension* banned sub-state whose user-facing copy is `stringResource(Res.string.signin_error_suspended)` (a net-new suspension-specific message, e.g. "Akun kamu sedang ditangguhkan sementara. Kamu bisa mengajukan banding."). The suspension sub-state surfaces the "Ajukan banding" appeal entry (per `mobile-appeal`).
  - **`suspended_until` null (permanent ban)** → emit the *permanent* banned sub-state whose user-facing copy is `stringResource(Res.string.signin_error_banned)` ("Akun kamu telah dinonaktifkan secara permanen. Kamu bisa mengajukan banding jika menurutmu ini keliru."). The permanent sub-state ALSO surfaces the "Ajukan banding" appeal entry (per `mobile-appeal`); the copy stays distinct from the suspension copy so the user knows the action has no end date.

  This resolves issue #187 (`mobile-auth-signin-suspended-user-copy-split`) and the appeal-routing half of #391. The backend differentiation is the `suspended_until` field on the existing `account_banned` 403 — NOT a separate `account_suspended` code (an earlier revision of this requirement hinted at `account_suspended`; that mechanism is superseded — see this change's `design.md` for the rationale). The mobile copy split is keyed on that field; the appeal entry is shown for BOTH sub-states (the permanent-ban support-only routing was retired by `mobile-permanent-ban-appeal`, issue #503). The previous "uniform permanent-ban copy for suspended users" Mobile #3 behavior is removed.
- **HTTP 401 with `error = "invalid_id_token"`**: emit an error state whose user-facing copy is `stringResource(Res.string.signin_error_token_invalid)` ("Sesi Google bermasalah. Coba lagi."); automatically re-invoke `GoogleSignInClient.signIn()` ONCE; if the re-invocation also produces a 401, remain on the error state and require a manual retry tap. The retry counter SHALL be **screen-state-local** (held in the `SignInScreen`'s composition state) — re-entering `SignInScreen` (e.g., after a process death + relaunch) SHALL reset the counter to zero.
- **HTTP 5xx, a `403` whose `error` is NOT `"account_banned"` or a `404` whose `error` is NOT `"user_not_found"` (an edge/WAF response in front of the origin), OR network/IO failure**: emit an error state whose user-facing copy is `stringResource(Res.string.signin_error_network)` ("Tidak bisa terhubung. Periksa koneksi internet kamu."); CTA changes label to "Coba lagi" and re-invokes the full flow on tap.
- **`GoogleSignInResult.UserCancelled`**: emit no error state (cancellation is not a failure); `SignInScreen` returns to the initial CTA-visible state, or, for a re-check started from a banned sub-state, to that banned sub-state (see the 403 bullet).
- **`GoogleSignInResult.Failed(message)`**: emit the same `NetworkError` UI state as the HTTP 5xx / network-IO path (user-facing copy `signin_error_network`); the Google ceremony failing pre-backend is operationally indistinguishable from a network failure from the user's perspective; the `message` payload SHOULD be emitted to Sentry / OTel logs (NOT to the user-facing UI) for diagnosis.

There SHALL NOT be a generic "Sign-in failed" fallthrough — every observed result from the flow maps to exactly one explicit outcome (a navigation event OR an error state) among those listed above. Error states SHALL NOT render the Google account `email` or `displayName` from `GoogleSignInResult.Success` in any user-facing UI (no "Hi, foo@example.com — try again?" pattern); the `displayName` MAY be surfaced ONLY post-authentication, on screens behind the auth gate.

#### Scenario: 200 success persists tokens and navigates to Home

- **GIVEN** a successful Google ID-token exchange producing backend response `200 { access_token: "at-X", refresh_token: "rt-Y", expires_in: 900 }`
- **WHEN** the `AuthRepository.signInWithGoogle(...)` flow processes the response
- **THEN** `SecureTokenStore.write(TokenPair("at-X", "rt-Y", <epoch-millis-now + 900_000>))` is called exactly once AND a navigation event routing to `HomeRoute` (via `backStack.replaceAll(HomeRoute)`) is emitted

#### Scenario: 404 sets the pending identity and navigates to AgeGateRoute

- **GIVEN** backend response `404 { error: { code: "user_not_found" } }` for a `GoogleSignInResult.Success(idToken="g-id", ...)`
- **WHEN** the `AuthRepository.signInWithGoogle(...)` flow processes the response
- **THEN** the `PendingSignupIdentity` holder is set to `idToken = "g-id"` AND a navigation event appending `AgeGateRoute` to the back stack is emitted (the identity is read from the holder, NOT carried as a route parameter) AND NO on-`SignInScreen` error banner is emitted (the `signin_error_no_account` copy is NOT shown) AND no token write is performed

#### Scenario: 403 suspension emits suspension copy and surfaces the appeal entry

- **GIVEN** backend response `403 { error: { code: "account_banned" }, suspended_until: "2026-07-03T00:00:00Z", appeal_token: "<jwt>" }` (a non-null future `suspended_until`)
- **WHEN** the `AuthRepository.signInWithGoogle(...)` flow processes the response
- **THEN** the emitted UI state's error message text equals the runtime value of `Res.string.signin_error_suspended` AND the UI state's `ctaEnabled` field is `true` (a tap re-checks the account) AND the suspension banned sub-state surfaces the "Ajukan banding" appeal entry AND the `appeal_token` is captured into the appeal-session holder

#### Scenario: 403 permanent ban emits permanent-ban copy and surfaces the appeal entry

- **GIVEN** backend response `403 { error: { code: "account_banned" }, suspended_until: null, appeal_token: "<jwt>" }` (a null `suspended_until`)
- **WHEN** the `AuthRepository.signInWithGoogle(...)` flow processes the response
- **THEN** the emitted UI state's error message text equals the runtime value of `Res.string.signin_error_banned` AND the UI state's `ctaEnabled` field is `true` (a tap re-checks the account) AND the permanent banned sub-state surfaces the "Ajukan banding" appeal entry AND the `appeal_token` is captured into the appeal-session holder

#### Scenario: 403 with an absent suspended_until safe-degrades to the permanent sub-state with the appeal entry

- **GIVEN** backend response `403 { error: { code: "account_banned" }, appeal_token: "<jwt>" }` with NO `suspended_until` key (or an unparseable value)
- **WHEN** the `AuthRepository.signInWithGoogle(...)` flow processes the response
- **THEN** the permanent banned sub-state is emitted (copy `Res.string.signin_error_banned`, `ctaEnabled = true`) AND the "Ajukan banding" appeal entry is surfaced AND the flow never throws

#### Scenario: 401 invalid_id_token auto-retries once

- **GIVEN** backend responds `401 { error: { code: "invalid_id_token" } }` on the first call AND responds `200 { ... }` on a subsequent call
- **WHEN** the `AuthRepository.signInWithGoogle(...)` flow processes the first 401
- **THEN** `GoogleSignInClient.signIn()` is invoked a second time within the same flow AND the second call's resulting ID token is submitted via a second `POST /api/v1/auth/signin` AND on the second success the standard token-persist + navigation path runs (per the 200 scenario)

#### Scenario: Network failure emits network error with retry CTA

- **GIVEN** the Ktor MockEngine throws `IOException("connection refused")` on the request
- **WHEN** the `AuthRepository.signInWithGoogle(...)` flow processes the exception
- **THEN** the emitted UI state's error message text equals the runtime value of `Res.string.signin_error_network` AND the UI state's CTA label equals the runtime value of `Res.string.cta_retry` (NOT `Res.string.cta_signin_google` in this state)

#### Scenario: User cancellation produces no error state

- **GIVEN** the screen is in its initial state (no banned sub-state held) AND `GoogleSignInClient.signIn()` returns `GoogleSignInResult.UserCancelled`
- **WHEN** the `AuthRepository.signInWithGoogle(...)` flow processes the cancellation
- **THEN** no error message is emitted; the UI state remains in the initial CTA-visible state (no banner, no disabled CTA, no navigation)

#### Scenario: 401 invalid_id_token second attempt also failing emits terminal InvalidIdToken state

- **GIVEN** backend responds `401 { error: { code: "invalid_id_token" } }` on the first call AND `401 { error: { code: "invalid_id_token" } }` on the auto-retry second call
- **WHEN** the `AuthRepository.signInWithGoogle(...)` flow processes the second 401
- **THEN** the emitted UI state's error message equals `Res.string.signin_error_token_invalid` AND `GoogleSignInClient.signIn()` is NOT invoked a third time (the retry budget is exhausted at one) AND the CTA returns to its initial label ("Masuk dengan Google") with `ctaEnabled = true` so the user can manually tap to start a fresh flow

#### Scenario: 401 invalid_id_token retry counter is screen-state-local and resets across SignInScreen re-entries

- **GIVEN** the user just exhausted the auto-retry budget (two consecutive 401s within one flow) AND has navigated AWAY from `SignInScreen` (e.g., closed the app, was routed to `HomeRoute` by an unrelated path then back to `SignInRoute` via 401-clear, OR the process died and relaunched)
- **WHEN** `SignInScreen` is re-composed AND the user taps the CTA again
- **THEN** the auto-retry counter starts fresh at zero — the next 401 (if any) triggers ONE auto-retry per the canonical mapping, NOT zero (the counter is NOT persisted to disk, NOT persisted across back-stack pops)

#### Scenario: GoogleSignInResult.Failed maps to NetworkError state

- **GIVEN** `GoogleSignInClient.signIn()` returns `GoogleSignInResult.Failed("Credential Manager failed to reach Google's servers")`
- **WHEN** the `AuthRepository.signInWithGoogle(...)` flow processes the result
- **THEN** the emitted `SignInOutcome` is `NetworkError` (NOT a silent no-op, NOT a separate `UnexpectedFailure` state — the user-perceived experience is "the Google sign-in didn't work because of a connectivity issue") AND the UI banner copy equals `Res.string.signin_error_network` AND the `message` payload IS emitted to Sentry / OTel logs (for diagnosis) but is NOT rendered to user-facing UI

#### Scenario: Tapping the CTA in a banned sub-state re-checks the account

- **GIVEN** UI state is in a banned sign-in sub-state (suspension OR permanent) with `ctaEnabled = true`, the banned banner and the "Ajukan banding" entry shown
- **WHEN** the user taps the "Masuk dengan Google" CTA, including after a plain back from the appeal screen while the appeal token is still held
- **THEN** `AuthRepository.signInWithGoogle()` is entered again (a fresh Google ceremony and `POST /api/v1/auth/signin`) AND while it is in flight the CTA shows the `signin_loading` label disabled AND neither the banned banner nor the "Ajukan banding" entry is shown AND an appeal-entry click that still lands (same frame, accessibility) does not open the appeal

#### Scenario: A re-check while still banned refreshes the banned copy

- **GIVEN** UI state is in the suspension sub-state (from a `403` with `suspended_until: "2026-07-03T00:00:00Z"`) AND the account has since been escalated to a permanent ban, so `POST /api/v1/auth/signin` now returns `403 { error: { code: "account_banned" }, appeal_token: "<new-jwt>" }` with no `suspended_until`
- **WHEN** the user taps the CTA and the re-check resolves
- **THEN** the UI state shows the permanent sub-state (copy `Res.string.signin_error_banned`, NOT the stale `signin_error_suspended`) AND the "Ajukan banding" entry AND `ctaEnabled = true` AND no navigation event is emitted AND the appeal-session holder now holds `<new-jwt>`; a fresh `403` carrying a new non-null `suspended_until` likewise re-derives the suspension sub-state from it

#### Scenario: A re-check after the suspension expired signs the user in

- **GIVEN** UI state is in the suspension sub-state AND the suspension-expiry worker has since lifted it (`is_banned = FALSE`), so `POST /api/v1/auth/signin` now returns `200 { access_token, refresh_token, expires_in }`
- **WHEN** the user taps the CTA and the re-check resolves
- **THEN** the standard 200 path runs (tokens persisted, the held appeal token dropped) AND a navigation event routing to `HomeRoute` is emitted

#### Scenario: A re-check after an admin unban signs the user in

- **GIVEN** UI state is in the permanent sub-state AND an admin has since unbanned the account, so `POST /api/v1/auth/signin` now returns `200 { access_token, refresh_token, expires_in }`
- **WHEN** the user taps the CTA and the re-check resolves
- **THEN** the standard 200 path runs (tokens persisted, the held appeal token dropped) AND a navigation event routing to `HomeRoute` is emitted

#### Scenario: A cancelled re-check keeps the banned state

- **GIVEN** UI state is in a banned sub-state (suspension OR permanent)
- **WHEN** the user taps the CTA and then dismisses the Google account picker (`GoogleSignInResult.UserCancelled`)
- **THEN** the UI state returns to the same banned sub-state (the same banned banner, the "Ajukan banding" entry, `ctaEnabled = true`) AND no navigation event is emitted

#### Scenario: A rate-limited re-check shows the rate-limited state

- **GIVEN** UI state is in a banned sub-state AND the caller's IP has exhausted the `/signin` cap, so `POST /api/v1/auth/signin` returns `429` with `Retry-After`
- **WHEN** the user taps the CTA and the re-check resolves
- **THEN** the UI state is the `RATE_LIMITED` banner with the `cta_retry` label (per `rate-limit-infrastructure` § "Mobile maps a signin 429 to a rate-limited outcome") AND no navigation event is emitted

#### Scenario: A 403 without account_banned is the network state, not a ban

- **GIVEN** a `403` from in front of the origin whose body carries no `error.code = "account_banned"` (for example an HTML edge-block page) for a `GoogleSignInResult.Success`
- **WHEN** the `AuthRepository.signInWithGoogle(...)` flow processes the response
- **THEN** the outcome is `NetworkError` (copy `signin_error_network`), NOT a banned sub-state, AND no appeal token is stashed

#### Scenario: A 404 without user_not_found is the network state, not a signup

- **GIVEN** a `404` from in front of the origin whose body carries no `error.code = "user_not_found"` for a `GoogleSignInResult.Success`, while an appeal token is held
- **WHEN** the `AuthRepository.signInWithGoogle(...)` flow processes the response
- **THEN** the outcome is `NetworkError` (copy `signin_error_network`), NOT `NoAccount`, AND no navigation to `AgeGateRoute` is emitted AND the held appeal token is kept

#### Scenario: No error-state UI renders Google email or displayName

- **GIVEN** the in-flight `GoogleSignInResult.Success(idToken="g-id", displayName="Test User", email="test@example.com")` followed by ANY non-200 backend response that produces a `SignInScreen` error state (403 suspension, 403 permanent, 401, 5xx — note `404` no longer produces a `SignInScreen` error state; it sets `PendingSignupIdentity` and navigates to `AgeGateRoute`, whose PII discipline is covered by the `mobile-age-gate` capability)
- **WHEN** the resulting error-state UI is rendered
- **THEN** the rendered tree contains NO node whose text contains the substring `"test@example.com"` AND NO node whose text contains the substring `"Test User"` (the PII payload from `GoogleSignInResult.Success` is consumed only for the backend API call body; it is NOT plumbed into any error-state banner / disclaimer / debug text)

#### Scenario: Double-tap on CTA rejects the second concurrent invocation

- **GIVEN** `AuthRepository.signInWithGoogle()` is currently in-flight (first invocation suspended on the Google ceremony or the backend call)
- **WHEN** the user taps the CTA a second time within the same in-flight window
- **THEN** the second invocation either (a) is silently rejected via an `isInFlight` guard in `AuthRepository` (the first call completes normally; the second call returns immediately without re-invoking `GoogleSignInClient.signIn()`), OR (b) the CTA is visibly transitioned to a disabled / `signin_loading` state for the duration of the in-flight window (preventing a second tap). The implementation MAY choose either pattern; both prevent the race-condition outcome where TWO concurrent token writes hit `SecureTokenStore`
