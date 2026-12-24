## RENAMED Requirements

- FROM: `### Requirement: iOS requests only the minimal notification authorization that token acquisition structurally requires`
- TO: `### Requirement: iOS acquires a token only with notification permission, and never asks for it`

## MODIFIED Requirements

### Requirement: FcmTokenRegistrar acquires and registers the token on session-active transitions

The mobile app SHALL ship a Compose-free `FcmTokenRegistrar` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/push/FcmTokenRegistrar.kt`), a stateless Koin singleton with `suspend fun registerCurrentToken(): FcmRegistrationOutcome` that: reads `FcmTokenProvider.currentToken()`; if non-null, registers it via `FcmTokenApiClient` and returns the outcome; if `null`, returns a `NoTokenAvailable` outcome without issuing a request. The registrar SHALL be invoked on every documented session-active transition (`docs/04-Architecture.md` § FCM Token Registration, "Client must re-register when: the app first opens after install; the FCM token-refresh SDK callback fires; the user logs out + re-logs in"):

- **Authenticated app-shell entry** — a single hook in the authenticated section shell (`AppShellScreen`, the `HomeRoute` entry) where every authenticated path converges: cold-start-with-token (`RootRoute` → `HomeRoute`), fresh sign-in (`SignInRoute` → `replaceAll(HomeRoute)`), and signup (`AgeGateRoute` → `ConsentRoute` → `OnboardingRoute` → `HomeRoute`). One hook fires once per authenticated entry, covering the doc's "first open after install" / "logs out + re-logs in" / "app is reinstalled" triggers (a reinstall yields a fresh token registered on the first authenticated open, or via the refresh stream below).
- **Token rotation** — the SDK token-refresh callback, handled by the separate token-rotation requirement below.
- **Notification permission appears** — iOS has no token without it. The chat thread calls the registrar right after the user allows notifications (`mobile-chat` § "First-message notification-permission prompt"). The shell calls it again on `ON_RESUME` while the last outcome was `NoTokenAvailable`, which covers a permission given in the system Settings. After any other outcome a resume SHALL NOT register again.

The shell hook realizes all four doc triggers (`docs/04-Architecture.md` line 469: install / refresh / re-login / reinstall); the convergence is intentional, not a coverage gap. The registrar SHALL NOT be wired into `AuthRepository` / `RootRouterScreen` internals (no auth↔push coupling).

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

#### Scenario: A permission given in Settings registers on return

- **GIVEN** the shell is on screen and the last registration outcome was `NoTokenAvailable`
- **WHEN** the app returns to the foreground and the provider now yields a token
- **THEN** the token is registered

#### Scenario: A resume after a registration sends nothing

- **GIVEN** the shell is on screen and the token is registered
- **WHEN** the app goes to the background and returns
- **THEN** no further registration request is issued

### Requirement: No registration is attempted while unauthenticated

The registrar SHALL NOT issue a registration request when there is no active session. The `/api/v1/user/fcm-token` endpoint is JWT-gated; without a session there is no Bearer token to attach and the call would 401. **Mechanism (structural):** the acquisition triggers and the token-refresh collector run from the composition scope of the authenticated shell (`AppShellScreen`) and of the chat thread, which are composed ONLY behind the auth gate — so while signed out there is neither, hence no registration coroutine running at all (no explicit session-presence check is needed because no code path runs). On sign-out the shell leaves composition and the refresh collector is cancelled; on the next sign-in the shell re-composes and acquisition + the collector restart.

#### Scenario: A token refresh while signed out does not POST

- **GIVEN** no active session (the app is on the unauthenticated surface), so the authenticated shell — and therefore the refresh collector — is not composed
- **WHEN** the provider rotates the token
- **THEN** no registration request is issued (no collector is running to observe it) — the token is registered on the next authenticated shell entry instead

### Requirement: iOS acquires a token only with notification permission, and never asks for it

On iOS, `Messaging.messaging().token` resolves only after APNs registration, which needs the user's notification permission. The iOS `FcmTokenProvider` actual SHALL read the current permission through `NotificationPermissionController.status()`. When it is granted, it SHALL call `registerForRemoteNotifications()` and return the token. Otherwise `currentToken()` SHALL return `null`, and the registrar SHALL short-circuit per the `NoTokenAvailable` path. The provider SHALL NOT call `UNUserNotificationCenter.requestAuthorization`: the prompt belongs to the chat thread (`mobile-chat` § "First-message notification-permission prompt").

#### Scenario: Signing in shows no permission prompt

- **GIVEN** a fresh install on an iPhone
- **WHEN** the user signs in and the app shell opens
- **THEN** no notification permission prompt appears AND `currentToken()` returns `null` AND no registration request is issued

#### Scenario: Denied iOS authorization yields no token, no crash

- **WHEN** iOS notification authorization is denied
- **THEN** `currentToken()` returns `null` AND the registrar issues no request AND the app does not crash

#### Scenario: Permission without a Firebase app yields no token, no crash

- **GIVEN** the notification permission is granted and no `FirebaseApp` is configured (the state until the apple-paid lane lands)
- **WHEN** `currentToken()` runs
- **THEN** it returns `null` AND the app does not crash

#### Scenario: The provider cannot prompt (source guard)

- **WHEN** `FcmPushSourceGuardTest` reads `IosFcmTokenProvider.kt`
- **THEN** the file contains no `requestAuthorization` call

### Requirement: The contextual notification-permission prompt UX is deferred to the consuming feature

The product-level notification-permission rationale + prompt timing (e.g. the chat screen's "on first send" prompt) is OUT OF SCOPE. This capability SHALL NOT ask for the notification permission on Android or iOS and SHALL NOT add an in-app permission-rationale screen. The prompt ships in the chat thread (`mobile-chat` § "First-message notification-permission prompt").

#### Scenario: No contextual permission UX ships in this change

- **WHEN** inspecting this change's diff
- **THEN** no in-app notification-permission rationale screen and no Android `POST_NOTIFICATIONS` runtime-prompt flow are added AND the deferral is tracked by a `follow-up` GitHub issue referencing the chat surface ([#257](https://github.com/aditrioka/nearyou-id/issues/257))
