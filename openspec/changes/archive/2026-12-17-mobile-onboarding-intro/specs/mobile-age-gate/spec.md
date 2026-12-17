## MODIFIED Requirements

### Requirement: AgeGateScreen reuses the verified Google identity from the sign-in no-account path

`AgeGateScreen` SHALL obtain the verified Google identity (the `id_token` from the `GoogleSignInResult.Success` that produced the backend `404 user_not_found`) from an **in-memory `PendingSignupIdentity` holder** so the signup call reuses it — the sign-in no-account path sets the holder (`pendingSignupIdentity.set(idToken)`) immediately before appending `AgeGateRoute` to the back stack. The identity SHALL NOT be carried as a property on the `AgeGateRoute` `NavKey` (which would write it into the serialized back stack on iOS — see § The verified id_token is never written to the serialized back stack). `AgeGateScreen` (and the flow reaching it) SHALL NOT trigger a fresh `GoogleSignInClient.signIn()` ceremony on entry — the user MUST NOT see a second Google account sheet for one continuous registration. The held `id_token` MUST NOT be logged and MUST NOT be rendered into any UI string. The holder SHALL be read with a **non-clearing** accessor (so an in-screen retryable error can resubmit with the same identity) AND SHALL be cleared (`clear()`) on every **terminal** transition OUT of the age-gate flow — `Success`, `AccountExists`, and the absent-identity re-route to `SignInRoute` — so the verified `id_token` does not linger in process memory past the flow. It SHALL NOT be cleared on a retryable in-screen error (network/5xx) where the user may resubmit.

#### Scenario: Entering AgeGateScreen does not re-invoke the Google ceremony

- **GIVEN** a stub `GoogleSignInClient` that records each `signIn()` invocation, AND a sign-in flow that has just received `404 user_not_found` for a `GoogleSignInResult.Success(idToken="g-id", ...)` and has set `PendingSignupIdentity` to that identity
- **WHEN** the flow appends `AgeGateRoute` to the back stack and the `AgeGateScreen` composable is composed
- **THEN** `GoogleSignInClient.signIn()` has NOT been invoked a second time as part of reaching or composing `AgeGateScreen` (the `id_token` read from the `PendingSignupIdentity` holder is reused)

#### Scenario: The pending identity is cleared on every terminal exit but survives a retryable error

- **GIVEN** `AgeGateScreen` entered with `PendingSignupIdentity` holding `id_token = "g-id"`
- **WHEN** the flow reaches a terminal outcome — `Success` (route to `ConsentRoute`), `AccountExists` (route to `SignInRoute`), or the absent-identity re-route (route to `SignInRoute`)
- **THEN** `PendingSignupIdentity` is cleared (a subsequent non-clearing read returns `null`); AND, separately, when the flow instead hits a retryable in-screen error (network/5xx) the holder is NOT cleared (a resubmit re-reads the same `"g-id"` identity)

### Requirement: Signup call uses the canonical endpoint, snake_case body, no fingerprint

On create-account submission with a well-formed DOB, `AuthRepository.signUpWithGoogle(...)` SHALL issue `POST /api/v1/auth/signup` with a JSON body containing `provider = "google"`, `id_token = <carried google id token>`, `date_of_birth = "YYYY-MM-DD"` (ISO-8601 calendar date), and — when the user entered a non-blank invite code — an OPTIONAL `invite_code = <entered code, trimmed>`, serialized in snake_case (`id_token`, `date_of_birth`, `invite_code`) per the `auth-signup` spec wire contract (which already accepts the optional `invite_code`). When the invite-code field is empty or blank, the `invite_code` key SHALL be omitted from the body entirely (matching the backend's `inviteCode?.trim()?.takeIf { it.isNotEmpty() }` treatment). The invite code is non-secret user-entered data carried in the age-gate ViewModel UI state — it SHALL NOT be placed in the `PendingSignupIdentity` credential holder. The body MUST NOT include a `device_fingerprint_hash` key (attestation deferred, consistent with Mobile #3 Decision 9). On HTTP `201`, the returned `username` SHALL be remembered as a pending onboarding (`mobile-onboarding`; a body without it is still a success), the returned `{access_token, refresh_token, expires_in}` SHALL then be persisted via `SecureTokenStore.write(...)`, and a navigation event routing to **`ConsentScreen`** (via the age-gate signup-success navigation callback — the `AgeGateScreen` `onSignedUp` handler wired in `AppEntryProvider`, NOT `RootRouterScreen` which only does cold-start token routing) SHALL be emitted. `ConsentScreen` is the first-run analytics-consent step (per the `mobile-analytics-consent` capability) and routes onward to `OnboardingScreen` on consent submit; signup-success therefore terminates at `ConsentScreen`, not `HomeScreen` directly. (Prior to the `mobile-analytics-consent-screen` change the `201` terminus was `HomeScreen`; the returning-user sign-in terminus remains `HomeScreen` and is unaffected.)

#### Scenario: Valid 18+ DOB submits canonical signup request and routes to ConsentScreen on 201

- **GIVEN** a Ktor MockEngine capturing outbound requests that responds `201 {access_token:"at-X", refresh_token:"rt-Y", expires_in:900, username:"kopi_senja"}`, AND `signUpWithGoogle` carrying `id_token = "g-id"` with no invite code entered, AND a clean `SecureTokenStore`
- **WHEN** an 18+ DOB (e.g., `"1995-03-14"`) is submitted
- **THEN** the captured outbound request is `POST /api/v1/auth/signup` whose JSON body parses as `{provider:"google", id_token:"g-id", date_of_birth:"1995-03-14"}` with NO `device_fingerprint_hash` key AND NO `invite_code` key AND `SecureTokenStore.write(TokenPair("at-X","rt-Y", <epoch-now + 900_000>))` is called exactly once AND `OnboardingStore` holds `"kopi_senja"` AND a navigation event routing to `ConsentScreen` (NOT `HomeScreen`) is emitted

#### Scenario: Entered invite code is forwarded as snake_case invite_code

- **GIVEN** a Ktor MockEngine capturing outbound requests that responds `201 {...}`, AND `signUpWithGoogle` carrying `id_token = "g-id"` AND an entered invite code `"a3f7k2mq"`
- **WHEN** an 18+ DOB is submitted
- **THEN** the captured outbound `POST /api/v1/auth/signup` JSON body parses as `{provider:"google", id_token:"g-id", date_of_birth:"<dob>", invite_code:"a3f7k2mq"}` (the `invite_code` key present and equal to the entered code)

#### Scenario: Blank invite code omits the invite_code key

- **GIVEN** `signUpWithGoogle` carrying `id_token = "g-id"` AND an invite-code field that is empty or whitespace-only
- **WHEN** an 18+ DOB is submitted
- **THEN** the captured outbound `POST /api/v1/auth/signup` JSON body contains NO `invite_code` key (verifiable via a parsed-JSON assertion)

#### Scenario: Signup request body carries no device_fingerprint_hash

- **WHEN** `signUpWithGoogle(...)` makes the `/signup` API call
- **THEN** the captured outbound JSON body contains no `device_fingerprint_hash` key (verifiable via `body.toString().contains("device_fingerprint_hash") == false` OR a parsed-JSON assertion)

### Requirement: invalid_id_token refreshes the Google token once then surfaces a terminal state

On HTTP `401` with `error = "invalid_id_token"` from `/signup` (the carried Google ID token staled between sign-in and submission), `AuthRepository` SHALL re-invoke `GoogleSignInClient.signIn()` exactly once to obtain a fresh ID token and retry `POST /api/v1/auth/signup` once with the same DOB. A second consecutive `401 invalid_id_token` SHALL surface a terminal outcome whose user-facing copy is `stringResource(Res.string.signin_error_token_invalid)` ("*Sesi Google bermasalah. Coba lagi.*"); the flow SHALL NOT invoke `GoogleSignInClient.signIn()` a third time within the same submission.

#### Scenario: First 401 refreshes the token and retries signup

- **GIVEN** a MockEngine responding `401 {error:{code:"invalid_id_token"}}` on the first signup call and `201 {...}` on the retried call, AND a `GoogleSignInClient` stub returning `Success("g-id-fresh", ...)` on its (single) re-invocation
- **WHEN** a valid DOB is submitted
- **THEN** `GoogleSignInClient.signIn()` is invoked exactly once during the submission AND a second `POST /api/v1/auth/signup` is issued carrying `id_token = "g-id-fresh"` AND on its `201` the token-persist + route-to-`ConsentScreen` path runs

#### Scenario: Second consecutive 401 is terminal

- **GIVEN** a MockEngine responding `401 invalid_id_token` to both the first signup call and the retried call
- **WHEN** a valid DOB is submitted
- **THEN** the emitted outcome's message equals `Res.string.signin_error_token_invalid` AND `GoogleSignInClient.signIn()` is NOT invoked a third time within the submission
