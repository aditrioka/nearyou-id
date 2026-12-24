# mobile-fcm-token-registration Specification

## Purpose

The mobile FCM push-token acquisition + backend-registration lifecycle in `:mobile:app` — the device-side consumer of the shipped `POST /api/v1/user/fcm-token` endpoint + `user_fcm_tokens` table (`docs/04-Architecture.md` § Push Notification Infrastructure / `docs/05-Implementation.md` § FCM Token Registration). A platform-free commonMain `FcmTokenProvider` interface (Android `firebase-messaging` actual + iOS `FirebaseMessaging` Pod actual — the vendor SDK confined to the platform source sets) acquires the device registration token; a `FcmTokenApiClient` over the shared `Auth`-plugin `HttpClient` registers it via the `{token, platform, app_version}` body, mapping responses to a closed `FcmRegistrationOutcome` vocabulary (`Registered` / `Rejected(code)` / `Unauthorized` / `TransportError` / `NoTokenAvailable`) with client-side guards mirroring the backend validators; and a `FcmTokenRegistrar` orchestrates acquire→register, fired from the authenticated app shell (`AppShellScreen`, where cold-start / sign-in / signup converge), again on a later resume only while there was no token, right after the notification permission is allowed in a chat thread, and on SDK token rotation for the shell's lifetime — so registration is structurally never attempted while unauthenticated. The raw token is never logged (a device-addressed credential). Acquiring a token never asks for the notification permission: iOS has a token only once it is granted, Android needs none for a token. Push message display/handling is implemented by the separate `mobile-push-message-handling` capability (#256); the contextual notification-permission prompt UX is the consuming feature's (#257, shipped with the chat screen); the staging flavor ships its Android Firebase client config (`android-fcm-staging-config`), so Android registration runs live on staging, while flavors without a config (`dev`, `production`) and iOS build, unit-test, and run without one (the providers return `null` when no `FirebaseApp` is configured); the iOS client config + APNs key wait on the apple-paid lane (#258).
## Requirements
### Requirement: FcmTokenProvider is a platform-free commonMain seam with Koin-bound platform actuals

The mobile app SHALL ship a commonMain `interface FcmTokenProvider` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/push/FcmTokenProvider.kt`) that is Compose-free and platform-free — it SHALL reference NO Firebase / platform notification API (`FirebaseMessaging`, `Messaging`, `UNUserNotificationCenter`, `FirebaseMessagingService`). It SHALL expose:

- `suspend fun currentToken(): String?` — acquire the current device FCM registration token, or `null` when none is available (token not yet issued, or platform prerequisites unmet).
- `val tokenRefreshes: Flow<String>` — a stream that emits the new token whenever the platform SDK rotates it.

The Android actual (file under `mobile/app/src/androidMain/.../push/`) SHALL implement `currentToken()` via the `firebase-messaging` SDK and bridge `tokenRefreshes` from the SDK's `onNewToken` callback. The iOS actual (file under `mobile/app/src/iosMain/.../push/`) SHALL implement `currentToken()` via the `FirebaseMessaging` Pod (`Messaging.messaging().token`) and bridge `tokenRefreshes` from the messaging-delegate registration-token callback. The Firebase / platform SDK import SHALL appear ONLY in the platform source sets — never in commonMain (the "no vendor SDK import outside the platform / `:infra:*` boundary" invariant). Each actual SHALL be bound in its Koin platform module (the `LocationProvider` precedent). **Enforcement note:** the global `VendorSdkLeakageScanTest` (`:lint:detekt-rules`) scans only `core/domain`, `core/data`, and `backend/ktor` — NOT `mobile/app/src` — so it does NOT enforce this boundary for the mobile module. Mobile confinement SHALL therefore be test-enforced by a dedicated `androidUnitTest` source-guard (the shipped `LocationSourceGuardTest` / `PostCreationSourceGuardTest` idiom — walk the repo source tree, assert the forbidden token's absence in the disallowed source set), not by review alone.

#### Scenario: The commonMain interface references no platform SDK type

- **WHEN** inspecting `FcmTokenProvider.kt` in commonMain
- **THEN** it declares `currentToken()` and `tokenRefreshes` AND contains no reference to `FirebaseMessaging`, `Messaging`, `UNUserNotificationCenter`, or `FirebaseMessagingService`

#### Scenario: A source-guard test enforces Firebase confinement to the platform source sets

- **WHEN** the dedicated `FcmPushSourceGuardTest` (`androidUnitTest`, the `LocationSourceGuardTest` idiom) runs
- **THEN** it asserts that no `commonMain` push source file references `com.google.firebase` / `FirebaseMessaging` / `Messaging` / `UNUserNotificationCenter` AND that the Firebase SDK imports appear ONLY under `androidMain`/`iosMain` — failing if a future edit leaks the vendor SDK into common code

#### Scenario: A fake provider can drive both acquisition and refresh in tests

- **WHEN** a test substitutes a `FakeFcmTokenProvider` that returns a fixed token from `currentToken()` and emits a new token on `tokenRefreshes`
- **THEN** the registrar consumes both without any platform dependency (the test runs in commonTest with no Android/iOS runtime)

### Requirement: FcmTokenApiClient posts the canonical registration request with Bearer auth attached by the shipped Auth plugin

The mobile app SHALL ship a `FcmTokenApiClient` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/push/FcmTokenApiClient.kt`) that issues `POST /api/v1/user/fcm-token` (the canonical endpoint; the path source of truth is the SHIPPED `backend/ktor/src/main/kotlin/id/nearyou/app/user/FcmTokenRoutes.kt`). The request body SHALL be JSON `{ "token": <string>, "platform": <string>, "app_version": <string|null> }` where:

- `token` is the value returned by `FcmTokenProvider`, trimmed, non-empty, and ≤ 4096 characters (the client SHALL guard these bounds before issuing the request — mirroring the backend `empty_token` / `token_too_long` validators — so a malformed value never round-trips into a 400 the silent registrar cannot surface).
- `platform` is exactly `"android"` or `"ios"` (matching the backend `CHECK (platform IN ('android','ios'))`), sourced as a compile-time constant in each platform actor — NEVER runtime-detected in commonMain.
- `app_version` is sourced from the existing build-config seam (the same mechanism `mobile-auth-signin` uses for the API base URL); when present it SHALL be ≤ 64 characters (the backend `app_version_too_long` bound).

The Bearer `Authorization` header SHALL be attached by the SHIPPED `HttpClient` `Auth` plugin — this capability MUST NOT reimplement Bearer attachment or token refresh.

#### Scenario: First registration sends the canonical body with the platform constant

- **WHEN** the client registers token `"tok-abc"` with `app_version = "1.4.0"` on Android (via Ktor `MockEngine`)
- **THEN** the captured request is `POST /api/v1/user/fcm-token` with JSON body whose `token` = `"tok-abc"`, `platform` = `"android"`, and `app_version` = `"1.4.0"` AND no Bearer header is set by the client itself (the `Auth` plugin owns it)

#### Scenario: An over-length token is rejected client-side before any request

- **WHEN** the client is asked to register a 4097-character token
- **THEN** no HTTP request is issued AND the outcome is exactly `Rejected(token_too_long)` — the oversize value never reaches the wire

#### Scenario: An empty-after-trim token is rejected client-side before any request

- **WHEN** the client is asked to register a non-null token that is empty or whitespace-only after trimming
- **THEN** no HTTP request is issued AND the outcome is exactly `Rejected(empty_token)` — a blank token never round-trips into the backend `empty_token` 400

#### Scenario: An over-length app_version is rejected client-side before any request

- **WHEN** the client is asked to register with an `app_version` longer than 64 characters
- **THEN** no HTTP request is issued AND the outcome is exactly `Rejected(app_version_too_long)`

#### Scenario: A null app_version is omitted from the canonical body

- **WHEN** the client registers a valid token whose `app_version` resolves to `null` from the build-config seam
- **THEN** the request is issued with the canonical body, and `app_version` is **omitted** from the JSON (the shared `HttpClient` `Json` uses `explicitNulls = false`, so a null field is serialized as absent — the backend's nullable `app_version` column accepts the absence; behaviorally equivalent to a JSON `null`)

### Requirement: Registration responses map to a closed FcmRegistrationOutcome vocabulary

`FcmTokenApiClient` SHALL map every backend response to exactly one sealed `FcmRegistrationOutcome` value, with NO generic fallthrough:

- **HTTP 204** → `Registered`.
- **HTTP 400** → `Rejected(code)` where `code` is the backend's closed error vocabulary parsed from the JSON `{"error": …}` body: `malformed_body` / `invalid_platform` / `empty_token` / `token_too_long` / `app_version_too_long`. An unrecognized 400 error string maps to a single explicit `Rejected(unknown)` — not a crash and not silently dropped.
- **HTTP 401** → `Unauthorized`. Because the shipped `HttpClient` `Auth` plugin already owns one refresh-and-retry on a 401 (and invalidates the session on refresh failure), a 401 surfacing to this client means the plugin's refresh has ALREADY failed (the session is being torn down) — so the client SHALL NOT itself retry-loop; the next session-active trigger re-attempts after re-authentication.
- **Any transport/IO failure or other non-2xx** → `TransportError`.

#### Scenario: 204 maps to Registered

- **WHEN** the backend responds `204 No Content`
- **THEN** the outcome is `Registered`

#### Scenario: Each documented 400 code maps to its Rejected variant

- **WHEN** the backend responds `400` with body `{"error":"invalid_platform"}` (and, in separate cases, each of `malformed_body` / `empty_token` / `token_too_long` / `app_version_too_long`)
- **THEN** the outcome is `Rejected(invalid_platform)` (respectively the matching `Rejected(code)` for each) AND no other outcome is produced

#### Scenario: An unrecognized 400 error code maps to Rejected(unknown)

- **WHEN** the backend responds `400` with a body whose `error` value is not in the documented vocabulary (e.g. `{"error":"some_future_code"}`) or has no parseable `error` field
- **THEN** the outcome is exactly `Rejected(unknown)` — no crash, no silent drop, no other variant

#### Scenario: 401 maps to Unauthorized without a retry loop

- **WHEN** the backend responds `401` (the `Auth` plugin's refresh has already failed)
- **THEN** the outcome is `Unauthorized` AND the client issues no immediate re-request (re-attempt is deferred to the next session-active trigger)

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

### Requirement: Token rotation re-registers the new token

The `FcmTokenRegistrar` SHALL collect `FcmTokenProvider.tokenRefreshes` for the app's lifetime (started once at app scope) and register each emitted token via `FcmTokenApiClient`. Re-registration is idempotent at the backend (upsert on `(user_id, platform, token)` refreshes `last_seen_at`), so a repeated token is a cheap refresh, not an error.

#### Scenario: A refreshed token is registered

- **GIVEN** the registrar is observing `tokenRefreshes` and the user is authenticated
- **WHEN** the provider emits a new token `"tok-2"`
- **THEN** the api client receives `"tok-2"` for registration

### Requirement: No registration is attempted while unauthenticated

The registrar SHALL NOT issue a registration request when there is no active session. The `/api/v1/user/fcm-token` endpoint is JWT-gated; without a session there is no Bearer token to attach and the call would 401. **Mechanism (structural):** the acquisition triggers and the token-refresh collector run from the composition scope of the authenticated shell (`AppShellScreen`) and of the chat thread, which are composed ONLY behind the auth gate — so while signed out there is neither, hence no registration coroutine running at all (no explicit session-presence check is needed because no code path runs). On sign-out the shell leaves composition and the refresh collector is cancelled; on the next sign-in the shell re-composes and acquisition + the collector restart.

#### Scenario: A token refresh while signed out does not POST

- **GIVEN** no active session (the app is on the unauthenticated surface), so the authenticated shell — and therefore the refresh collector — is not composed
- **WHEN** the provider rotates the token
- **THEN** no registration request is issued (no collector is running to observe it) — the token is registered on the next authenticated shell entry instead

### Requirement: Android requests no notification permission for token acquisition

On Android, FCM token issuance does NOT require the `POST_NOTIFICATIONS` runtime permission (the permission gates notification *display*, not token issuance). The Android `FcmTokenProvider` actual SHALL acquire and register the token WITHOUT requesting `POST_NOTIFICATIONS`; the runtime-permission prompt timing is left entirely to the consuming feature (the chat screen). This change SHALL NOT add a `POST_NOTIFICATIONS` request flow.

#### Scenario: Android registers the token without a permission prompt

- **WHEN** the Android provider acquires a token on a device where `POST_NOTIFICATIONS` has not been granted
- **THEN** a non-null token is obtainable and registered AND no `POST_NOTIFICATIONS` runtime prompt is shown by this capability

### Requirement: The raw FCM token is never written to a log sink

No code path in this capability SHALL log the raw FCM token value (or a substring/prefix/hash of it) — the token is a device-addressed credential (mirroring backend D11). Diagnostic logging SHALL use a token-free shape (e.g. `event=fcm_token_registered platform={} outcome={}`). The guard SHALL cover the full log-sink set across ALL push source files — `FcmTokenRegistrar.kt`, `FcmTokenApiClient.kt`, and both platform actuals — for the sink vocabulary the shipped `LocationSourceGuardTest` already enumerates (`Log.`, `println`, `print(`, `NSLog`, `os_log`, `Napier`, `Timber`), NOT just the registrar. Additionally, the shared `HttpClient` `Logging` plugin level SHALL NOT be `LogLevel.BODY` / `LogLevel.ALL` on the path that carries the registration request (those levels would log the request body — hence the token — to the log sink); the guard SHALL assert this.

#### Scenario: No push source file logs the token through any sink

- **WHEN** the no-token-in-logs guard runs across `FcmTokenRegistrar.kt`, `FcmTokenApiClient.kt`, and both platform actuals
- **THEN** no enumerated log sink (`Log.` / `println` / `print(` / `NSLog` / `os_log` / `Napier` / `Timber`) receives the token value AND the `HttpClient` `Logging` level on the registration path is not `BODY`/`ALL` AND the emitted diagnostic line contains the platform + outcome but not the token

### Requirement: Koin resolves the FCM registration graph

The new types SHALL be registered in Koin: `FcmTokenProvider` (platform actual in each platform module), `FcmTokenApiClient` and `FcmTokenRegistrar` (common module singletons). The registrar SHALL resolve with its provider + api-client dependencies satisfied.

#### Scenario: The registrar resolves from the Koin graph

- **WHEN** a Koin-resolution test requests `FcmTokenRegistrar` with the platform module providing a fake `FcmTokenProvider`
- **THEN** the registrar resolves with its `FcmTokenProvider` and `FcmTokenApiClient` dependencies bound (no missing-definition error)

### Requirement: Push message display and handling are implemented by mobile-push-message-handling

This capability stops at token registration; incoming-push **display/handling** SHALL be provided by the separate `mobile-push-message-handling` capability (Android `onMessageReceived` local-notification rendering with the content-privacy preference check, and the iOS Notification Service Extension body rewrite — `docs/04-Architecture.md` §461–509), NOT by this token-registration capability. Within THIS capability's own change, no incoming-message handler was added beyond the token-refresh bridge; the display/handling lives entirely in `mobile-push-message-handling` (follow-up issue [#256](https://github.com/aditrioka/nearyou-id/issues/256)), which MUST extend the shipped `NearYouFirebaseMessagingService` rather than duplicating it.

#### Scenario: Display/handling lives in mobile-push-message-handling, not the token-registration change

- **WHEN** inspecting the `mobile-fcm-token-registration` change's diff
- **THEN** that change added no incoming-push display/handling code (no local-notification builder, no NSE) beyond the token-refresh bridge — the local-notification rendering and the iOS NSE ship in the `mobile-push-message-handling` capability (issue [#256](https://github.com/aditrioka/nearyou-id/issues/256)), which owns the `onMessageReceived` override on the shared service

### Requirement: The contextual notification-permission prompt UX is deferred to the consuming feature

The product-level notification-permission rationale + prompt timing (e.g. the chat screen's "on first send" prompt) is OUT OF SCOPE. This capability SHALL NOT ask for the notification permission on Android or iOS and SHALL NOT add an in-app permission-rationale screen. The prompt ships in the chat thread (`mobile-chat` § "First-message notification-permission prompt").

#### Scenario: No contextual permission UX ships in this change

- **WHEN** inspecting this change's diff
- **THEN** no in-app notification-permission rationale screen and no Android `POST_NOTIFICATIONS` runtime-prompt flow are added AND the deferral is tracked by a `follow-up` GitHub issue referencing the chat surface ([#257](https://github.com/aditrioka/nearyou-id/issues/257))

### Requirement: Test coverage for the registration lifecycle

The change SHALL include: a Compose-free `FcmTokenRegistrarTest` (acquire→register happy path; `NoTokenAvailable` on null token; the iOS-denied→`NoTokenAvailable` chain; token-refresh re-registration; `TransportError` swallowed + re-attempt; no-register-while-unauthenticated with the session-presence check; concurrent-registration tolerance); a `FcmTokenApiClientTest` over Ktor `MockEngine` (canonical body shape incl. platform constant + present/null `app_version`; the 204→`Registered`, each documented 400→`Rejected(code)`, unknown-400→`Rejected(unknown)`, 401→`Unauthorized`, transport→`TransportError` mappings; the client-side guards: over-length token→`Rejected(token_too_long)`, empty-after-trim→`Rejected(empty_token)`, over-length app_version→`Rejected(app_version_too_long)`, each issuing NO request); a Koin-resolution test for the new bindings; the `FcmPushSourceGuardTest` (commonMain Firebase-confinement); and the no-token-in-logs guard across all push files.

#### Scenario: The registrar and api-client test suites cover the outcome matrix

- **WHEN** the test suite runs
- **THEN** every `FcmRegistrationOutcome` variant (`Registered`, each `Rejected(code)` including `Rejected(unknown)`, `Unauthorized`, `TransportError`, `NoTokenAvailable`) is asserted by at least one scenario AND the `FcmPushSourceGuardTest` and the no-token-in-logs guard pass

### Requirement: The staging flavor ships the Firebase client config; config-less flavors still build and unit-test

The registrar, provider interface, api client, and their fakes SHALL build and pass unit tests without depending on any Firebase client config. The commonTest surface uses `FakeFcmTokenProvider` and a Ktor `MockEngine`-backed api client and depends on no live Firebase initialization, whether or not the variant's `google-services.json` is present.

The `:mobile:app` module SHALL apply the `com.google.gms.google-services` Gradle plugin with `missingGoogleServicesStrategy = WARN`. A flavor with no `google-services.json` therefore builds and runs with no `FirebaseApp` (`currentToken()` returns `null`, which maps to `NoTokenAvailable`) instead of failing the build, and the build log names the missing file.

The **staging** flavor SHALL ship its Firebase Android client config in the repository at `mobile/app/src/staging/google-services.json`, so every staging build (local, CI, Test Lab) carries the `FirebaseApp` resources. The config is the `nearyou-staging` Firebase project's `id.nearyou.app.staging` app (the separate per-environment Firebase project, `docs/04-Architecture.md` § staging) and holds client identifiers only: no service-account key or other secret. Its API key is restricted to that package plus its registered signing SHA-1s, and to the token-issuance APIs (`firebaseinstallations.googleapis.com`, `fcmregistrations.googleapis.com`). The `dev` flavor (local backend, no Firebase project) and the `production` flavor (Firebase project not yet provisioned) ship no config.

Android live end-to-end verification SHALL be recorded as manual-verification evidence, not a blocking automated gate. The chain is: a real staging sign-in produces a device token, the registration returns `204`, a `user_fcm_tokens` row appears, and a backend-dispatched push is rendered and tapped through.

#### Scenario: The unit-test surface needs no Firebase config

- **WHEN** the mobile unit tests run, for a variant with or without a `google-services.json`
- **THEN** the `FcmTokenRegistrar` / `FcmTokenApiClient` tests pass (they exercise fakes + `MockEngine`, never live Firebase)

#### Scenario: A flavor without a config still builds and has no FirebaseApp resources

- **WHEN** `:mobile:app:assembleDevDebug` runs (no `google-services.json` exists for `dev`)
- **THEN** the build succeeds AND the build log carries the plugin's "google-services.json is missing" warning AND the `dev` variant has no generated `google_app_id` or `gcm_defaultSenderId` string resource

#### Scenario: The staging build carries the staging Firebase app

- **WHEN** the `stagingDebug` variant is built and its resources are inspected
- **THEN** the generated `google_app_id` string resource equals `1:27815942904:android:fafa5745e229068c42790d` (the `nearyou-staging` app for `id.nearyou.app.staging`) AND `gcm_defaultSenderId` equals `27815942904` AND the build succeeding shows the config's `client` entry matches `id.nearyou.app.staging` (the plugin rejects a config with no client for the variant's package)

#### Scenario: The committed API key is restricted (manual evidence)

- **WHEN** the operator reads the restrictions of the key in `mobile/app/src/staging/google-services.json` (`gcloud services api-keys describe` on `nearyou-staging`)
- **THEN** its Android application restriction lists only `id.nearyou.app.staging` with the two registered SHA-1s AND its API targets are only `firebaseinstallations.googleapis.com` and `fcmregistrations.googleapis.com` AND a fresh `stagingDebug` install signed with a registered key still registers its Firebase installation and obtains an FCM token under that restriction

#### Scenario: Live Android registration and delivery on staging (manual evidence)

- **GIVEN** a `stagingDebug` build, signed with a registered key, on a Google-Play-services device
- **WHEN** the user signs in with Google against `api-staging.nearyou.id`, and a second account then likes that user's post
- **THEN** `POST /api/v1/user/fcm-token` returns `204` AND a `user_fcm_tokens` row with `platform = 'android'` exists for that user AND the backend logs `fcm_dispatched` AND the device renders the like notification AND tapping it opens that post's detail

### Requirement: iOS FCM client config is deferred to the apple-paid lane

Only the Android staging Firebase client config ships. The iOS layer is deferred under `docs/12-Integration-Contracts.md` §3.1, blocker category (d) `apple-paid`: iOS token acquisition needs an APNs device token, which needs the paid Apple Developer Program (the APNs `.p8` auth key plus the push entitlement). Until that lane lands, no `GoogleService-Info.plist` SHALL be committed to the repository (the `iosApp/**/GoogleService-Info.plist` path stays git-ignored; an operator may still place one locally for iOS Google Sign-In per `dev/docs/google-cloud-oauth-clients.md`), and with no configured `FirebaseApp` and no APNs entitlement `IosFcmTokenProvider` yields no token, so the registrar issues no iOS registration. When the apple-paid lane lands, its change SHALL MODIFY this requirement: the iOS app target bundles a `GoogleService-Info.plist` for each scheme and carries the APNs entitlement, so `IosFcmTokenProvider.currentToken()` returns a real token that registers with `platform = "ios"`; its live end-to-end verification is recorded as manual-verification evidence, as for Android. The remainder is tracked by [#258](https://github.com/aditrioka/nearyou-id/issues/258), narrowed to iOS and labelled `follow-up` + `apple-paid` + `deferred`.

#### Scenario: Android ships its config while iOS stays config-free (current state)

- **WHEN** the repository is inspected
- **THEN** `mobile/app/src/staging/google-services.json` is tracked AND no `GoogleService-Info.plist` is tracked under `iosApp/` (only the `.template` placeholder)

#### Scenario: The iOS config path stays git-ignored and the iOS token stays null (negative guard)

- **WHEN** the push source guard test (`FcmPushSourceGuardTest`) and the registrar tests run
- **THEN** `git ls-files` lists no `GoogleService-Info.plist` under `iosApp/` AND `.gitignore` still carries the `iosApp/**/GoogleService-Info.plist` rule AND a provider yielding `null` maps to `NoTokenAvailable` without issuing a registration request (the existing iOS-denied chain scenario)

#### Scenario: The deferral is tracked

- **WHEN** looking up the iOS remainder
- **THEN** GitHub issue #258 is open, scoped to the iOS layer, and labelled `follow-up` + `apple-paid` + `deferred`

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

