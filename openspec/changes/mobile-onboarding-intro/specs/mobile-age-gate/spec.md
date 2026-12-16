## MODIFIED Requirements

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
