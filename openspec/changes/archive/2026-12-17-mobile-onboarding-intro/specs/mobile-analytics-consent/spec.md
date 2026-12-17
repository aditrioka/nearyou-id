## MODIFIED Requirements

### Requirement: Continue submits the current toggle triple via PATCH and routes Home on 200

On continue-CTA tap, `ConsentRepository.submitConsent(analytics, crash, adsPersonalization)` SHALL issue `PATCH /api/v1/user/consent` (via the existing `Auth { bearer }`-interceptor `HttpClient`) with body `{"analytics": <toggle>, "crash": <toggle>, "ads_personalization": <toggle>}` (snake_case `@SerialName`). On HTTP `200`, the `ConsentScreen` `onDone` callback SHALL be invoked. `AppEntryProvider` wires it to `replaceAll(OnboardingRoute)` while an onboarding is pending on the device (`mobile-onboarding`) and to `replaceAll(HomeRoute)` otherwise; NOT to `RootRouterScreen`; no token write occurs (the screen does not touch `SecureTokenStore`).

#### Scenario: Submit issues the canonical PATCH with the toggle triple and routes Home on 200

- **GIVEN** a Ktor MockEngine capturing outbound requests that responds `200 {"analytics": true, "crash": false, "ads_personalization": true}`, AND `ConsentScreen` with Analytics toggled ON, Crash toggled OFF, Ads toggled ON
- **WHEN** the continue CTA is tapped
- **THEN** the captured outbound request is `PATCH /api/v1/user/consent` whose JSON body parses as `{"analytics": true, "crash": false, "ads_personalization": true}` AND, with no onboarding pending, a navigation event routing to `HomeScreen` is emitted

#### Scenario: Toggling a switch changes the submitted value

- **GIVEN** `ConsentScreen` at default state (analytics OFF) with a capturing MockEngine responding `200`
- **WHEN** the Analytics switch is toggled ON and continue is tapped
- **THEN** the captured PATCH body has `"analytics": true` (the submitted value reflects the toggle, not the default)

#### Scenario: A pending onboarding follows the consent screen

- **GIVEN** a pending onboarding on the device AND a MockEngine that responds `200`
- **WHEN** the continue CTA is tapped
- **THEN** the back stack is replaced with `OnboardingRoute`, not `HomeRoute`

### Requirement: Submit outcome mapping is status-driven with no generic fallthrough

`ConsentRepository` SHALL map every submit result to exactly one `ConsentOutcome` keyed on the HTTP **status** and transport-failure type, NOT on a parsed `error.code`: `200`→`Success` (invoke `onDone`); `401`→`TokenInvalid` terminal (render `stringResource(Res.string.signin_error_token_invalid)`, no route); `5xx`/`503`/IO failure→`Retryable` (render `consent_error_retryable` + `cta_retry`, stay on screen, no route); `400`→`Retryable` with a logged diagnostic (a `400` is a client bug here, never expected, but is surfaced as retryable rather than crashing). There SHALL be no generic else-branch that silently leaves the screen.

#### Scenario: 5xx maps to a retryable in-screen error, no navigation

- **GIVEN** a MockEngine responding `503`
- **WHEN** continue is tapped
- **THEN** the screen shows the `consent_error_retryable` copy with a `cta_retry` affordance AND NO navigation to `HomeScreen` is emitted

#### Scenario: 401 maps to a terminal token-invalid state, no navigation

- **GIVEN** a MockEngine responding `401`
- **WHEN** continue is tapped
- **THEN** the screen shows the `signin_error_token_invalid` copy AND NO navigation to `HomeScreen` is emitted

#### Scenario: IO transport failure maps to retryable

- **GIVEN** a MockEngine that throws an IO exception
- **WHEN** continue is tapped
- **THEN** the outcome is `Retryable` (the `consent_error_retryable` copy is shown) AND no unhandled exception escapes

### Requirement: A failed persist offers a non-trapping proceed-to-Home; the happy path shows no skip

To avoid trapping a user in onboarding on a transient persist failure, AFTER a `Retryable` outcome `ConsentScreen` SHALL present a skip affordance via `stringResource(Res.string.consent_skip)` that leaves the screen through the same `onDone` callback as a successful submit: to `OnboardingScreen` while an onboarding is pending (`mobile-onboarding`), to `HomeScreen` otherwise (the account retains the server's safe defaults). On the happy path — before any failed submit — the screen SHALL NOT present the skip affordance (the consent step reads as a required action, not an optional one). This best-effort posture is sound because the V2 defaults are privacy-safe and the analytics tracker gates on the durable consent snapshot: a failed (unacknowledged) submit leaves the last server-acknowledged value in place — or, for a first-run user with no snapshot, the absent snapshot suppresses tracking (see the durable-persistence requirement).

#### Scenario: Skip appears only after a failed submit and routes Home

- **GIVEN** `ConsentScreen` freshly composed (no prior submit) AND no onboarding pending
- **THEN** no `consent_skip` affordance is present
- **WHEN** continue is tapped against a MockEngine responding `503` (producing a `Retryable` outcome)
- **THEN** a `consent_skip` affordance becomes present AND tapping it emits a navigation event routing to `HomeScreen`

### Requirement: RootRouter re-gates token-bearing users who never completed consent

Because consent lives only in the signup→Home transition, a user who force-quits at `ConsentScreen` (or uses the post-failure skip) holds a valid token and would otherwise reach `HomeScreen` on the next launch with consent bypassed. That bypass was deferred as benign while nothing consumed consent; the consent-gated wrappers (analytics tracker, crash gate, ads gate) have since landed, so `RootRouterScreen` SHALL now re-gate.

On launch, after the token read resolves authenticated, `RootRouterScreen` SHALL read `ConsentSnapshotStore.read()` once. When the snapshot is `null`, it SHALL route via an `onConsentPending` lambda, wired in `appEntryProvider` to `backStack.replaceAll(ConsentRoute)`, instead of `HomeRoute`. A `null` snapshot means no server-acknowledged consent is mirrored on this device. The snapshot is written only by:

- a consent submit `200` (the onboarding `ConsentViewModel` and consent settings);
- the sign-in / settings reconcile, which mirrors the account's server consent. A V2-default read is never written into an EMPTY snapshot: the server cannot tell never-confirmed defaults from confirmed ones, so a never-confirmed account stays re-gated.

Every new session (sign-in or sign-up) first clears the snapshot.

Snapshot presence is the completion flag — no separate `consent_completed_at` field SHALL be introduced. The router itself does not read the server (it has no `ConsentFlow` dependency): the server cannot distinguish never-confirmed defaults from confirmed defaults, so filling the snapshot here would silently satisfy the gate for a same-device skipper.

The rest of the routing contract:

- The re-gated `ConsentRoute` entry is the existing one (`onDone` → `OnboardingRoute` while an onboarding is pending, `HomeRoute` otherwise), so the stack holds `[ConsentRoute]` alone and back-press cannot bypass the gate.
- An authenticated user WITH a snapshot routes to `HomeRoute`, or to `OnboardingRoute` while an onboarding is pending (`mobile-onboarding`).
- The unauthenticated branch (`GuestHomeRoute` or `SignInRoute`, `mobile-auth-signin`) never runs the consent check, and the splash/no-decision-before-read contract is unchanged.
- A post-failure skipper never wrote a snapshot and SHALL therefore be re-gated on the next launch — the skip is a non-trapping session affordance, not a durable consent waiver.

This resolves GitHub issue [#199](https://github.com/aditrioka/nearyou-id/issues/199) `mobile-analytics-consent-rootrouter-regate`.

#### Scenario: A token-bearing user without a consent snapshot is re-gated to ConsentRoute

- **GIVEN** an `AuthFlow` resolving `isAuthenticated() == true` AND a `ConsentSnapshotStore` whose `read()` returns `null` AND no onboarding pending
- **WHEN** the app launches and `RootRouterScreen` resolves the start destination
- **THEN** `backStack.replaceAll(ConsentRoute)` is invoked (not `HomeRoute`); the visible entry post-route is `ConsentRoute` (the `ConsentScreen` composable), from which `onDone` (a submit `200` or the post-failure skip) routes to `HomeRoute`

#### Scenario: A token-bearing user with a consent snapshot routes to Home unchanged

- **GIVEN** an `AuthFlow` resolving `isAuthenticated() == true` AND a `ConsentSnapshotStore` whose `read()` returns a persisted `ConsentSnapshot` AND no onboarding pending
- **WHEN** the app launches and `RootRouterScreen` resolves the start destination
- **THEN** `backStack.replaceAll(HomeRoute)` is invoked; no `ConsentRoute` is interposed

#### Scenario: An unauthenticated user is not consent-gated

- **GIVEN** an `AuthFlow` resolving `isAuthenticated() == false` (regardless of snapshot state)
- **WHEN** the app launches and `RootRouterScreen` resolves the start destination
- **THEN** `backStack.replaceAll(GuestHomeRoute)` is invoked — the consent check never runs on the unauthenticated branch
