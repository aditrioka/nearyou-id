## MODIFIED Requirements

### Requirement: FcmTokenRegistrar acquires and registers the token on session-active transitions

The mobile app SHALL ship a Compose-free `FcmTokenRegistrar` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/push/FcmTokenRegistrar.kt`), a stateless Koin singleton with `suspend fun registerCurrentToken(): FcmRegistrationOutcome` that: reads `FcmTokenProvider.currentToken()`; if non-null, registers it via `FcmTokenApiClient` and returns the outcome; if `null`, returns a `NoTokenAvailable` outcome without issuing a request. The registrar SHALL be invoked on every documented session-active transition (`docs/04-Architecture.md` § FCM Token Registration, "Client must re-register when: the app first opens after install; the FCM token-refresh SDK callback fires; the user logs out + re-logs in"):

- **Authenticated app-shell entry** — a single `LaunchedEffect` in the authenticated section shell (`AppShellScreen`, the `HomeRoute` entry) where every authenticated path converges: cold-start-with-token (`RootRoute` → `HomeRoute`), fresh sign-in (`SignInRoute` → `replaceAll(HomeRoute)`), and signup (`AgeGateRoute` → `ConsentRoute` → `OnboardingRoute` → `HomeRoute`). One hook fires once per authenticated entry, covering the doc's "first open after install" / "logs out + re-logs in" / "app is reinstalled" triggers (a reinstall yields a fresh token registered on the first authenticated open, or via the refresh stream below).
- **Token rotation** — the SDK token-refresh callback, handled by the separate token-rotation requirement below.

The single shell hook realizes all four doc triggers (`docs/04-Architecture.md` line 469: install / refresh / re-login / reinstall); the convergence is intentional, not a coverage gap. The registrar SHALL NOT be wired into `AuthRepository` / `RootRouterScreen` internals (no auth↔push coupling).

The invocation SHALL be fire-and-forget on a non-blocking scope so registration NEVER delays navigation. A `TransportError` SHALL be swallowed (logged non-confidentially) and naturally retried on the next trigger — no bespoke backoff machinery. **Concurrency posture:** the registrar does NOT guard against concurrent/overlapping `registerCurrentToken()` invocations (e.g. a cold-start trigger overlapping a token-refresh emission). Concurrent or duplicate registrations of the same token are intentionally permitted and harmless — the backend upserts on `(user_id, platform, token)` (idempotent, just refreshes `last_seen_at`). This is a deliberate decision (relying on backend idempotency) rather than an unconsidered gap; no client-side mutex/dedup is introduced.

#### Scenario: Acquire-then-register happy path

- **GIVEN** a `FakeFcmTokenProvider` returning `"tok-1"` and a `FakeFcmTokenApiClient` returning `Registered`
- **WHEN** `registerCurrentToken()` is invoked
- **THEN** the api client received `"tok-1"` exactly once AND the returned outcome is `Registered`

#### Scenario: Null token short-circuits without a request

- **GIVEN** a provider whose `currentToken()` returns `null`
- **WHEN** `registerCurrentToken()` is invoked
- **THEN** no registration request is issued AND the outcome is `NoTokenAvailable`

#### Scenario: iOS denied-authorization yields the NoTokenAvailable outcome end-to-end

- **GIVEN** a provider modelling iOS denied notification authorization (`currentToken()` returns `null` per the iOS-authorization requirement)
- **WHEN** `registerCurrentToken()` is invoked
- **THEN** the outcome is `NoTokenAvailable` AND no registration request is issued — tying the iOS denied-auth → null-token → `NoTokenAvailable` chain together at the registrar level (not only at the provider level)

#### Scenario: Concurrent registrations of the same token are permitted (no client-side dedup)

- **GIVEN** a provider returning `"tok-1"` and an api client recording each call
- **WHEN** `registerCurrentToken()` is invoked while a prior `registerCurrentToken()` / token-refresh registration for the same token is still in flight
- **THEN** both registrations are allowed to proceed (no exception, no client-side mutex) — duplicate POSTs are tolerated because the backend upsert is idempotent

#### Scenario: TransportError is swallowed and re-attempted on the next trigger

- **GIVEN** the api client returns `TransportError` on the first call and `Registered` on the second
- **WHEN** `registerCurrentToken()` is invoked, then invoked again (simulating a later session-active trigger)
- **THEN** the first invocation does not throw (the failure is swallowed) AND the second invocation returns `Registered`
