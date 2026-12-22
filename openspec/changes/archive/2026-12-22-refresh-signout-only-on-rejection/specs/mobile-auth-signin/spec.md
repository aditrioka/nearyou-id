## MODIFIED Requirements

### Requirement: Ktor HTTP client attaches Bearer token and handles 401 refresh

The mobile app SHALL construct a single `HttpClient` in `:mobile:app` commonMain (registered in the Koin `mobileModule`) configured with:

- The platform engine (`OkHttp` engine in `androidMain`, `Darwin` engine in `iosMain`).
- `ContentNegotiation` plugin with `Json { ignoreUnknownKeys = true }`.
- `DefaultRequest` plugin setting `url(apiBaseUrl)` from the `expect val apiBaseUrl: String` per Requirement: Environment-aware API base URL.
- `Auth` plugin with a `bearer { ... }` provider whose `loadTokens { ... }` reads from `SecureTokenStore` and whose `refreshTokens { ... }` invokes `POST /api/v1/auth/refresh` to obtain a new `BearerTokens(accessToken, refreshToken)` pair from the backend, through `TokenRefresher`'s single-flight. Only our own server's refusal ends the session (#677). A refusal is a `401` or `403` whose body is the server's JSON error body with an `error.code` that is a non-empty JSON string (a number is never read as text): today `refresh_token_invalid`, `token_reuse_detected`, `token_revoked` or `account_banned`, and also a code this app version does not know. Where this or another capability says that the refresh fails or answers `401`, or that a retried request answers `401` after a successful refresh, and the session ends, it means an answer with this error body. A refusal, or a missing stored refresh token, invalidates the session, and then `refreshTokens` MUST return `null` so the Ktor `Auth` plugin surfaces a terminal `401` to the caller. A `429` throws without a retry and keeps the stored `TokenPair`. Every other failure SHALL be retried once, immediately, with the same refresh token: a failure in transit (an I/O failure, including the request timeout), a `5xx`, a `3xx`, any other `4xx` (`400 invalid_request` included), and a `401` or `403` without that error body (an empty body, HTML, JSON without `error.code`, or a `code` that is not a non-empty string), which comes from a proxy in front of our server; and a `2xx` whose body is not a token pair. The retry is immediate because the server may already have rotated the token (#673): it accepts that replay only inside its 30 s overlap window, while a later replay is reuse detection, which revokes the whole token family. If the retry also fails that way, the refresh throws and the stored `TokenPair` is kept, so a later request or app resume refreshes again. A logout or a new sign-in does not wait for a refresh in flight, so the refresh SHALL drop its answer, and return `null` without writing or invalidating, when the store no longer holds the refresh token that it sent. The thrown failure SHALL carry the HTTP status only, never the response body or a decoding error that quotes it.
- `Logging` plugin — debug-build-gated (never installed in production builds) with `LogLevel.HEADERS` (NEVER `LogLevel.ALL`, which would log request bodies including the raw refresh-token body of `POST /api/v1/auth/refresh`) AND mandatory `sanitizeHeader { it.equals(HttpHeaders.Authorization, ignoreCase = true) }` per Decision 4. If the build is a release build, the Logging plugin is NOT installed at all (the spec scenario asserts behavior conditional on the plugin being installed).

The Ktor `Auth { bearer { ... } }` plugin's built-in request-queuing-during-refresh behavior is the canonical mechanism — handlers MUST NOT reimplement custom 401-retry logic.

A `401` on the plugin's retry of a request (the retry carries the just-refreshed access token, so the refresh succeeded but the server still rejects the new token — e.g. the user was deleted or `token_version` was bumped between the refresh and the retry) is ALSO terminal when it carries the server's error body, by the same test as a refused refresh. Without that body it comes from a proxy: the shared `HttpClient` SHALL then keep the session and fail the request with an I/O failure, and SHALL NOT hand the caller the `401`, which repositories read as a terminal one (#677). `HttpRequestRetry` SHALL NOT rerun that request: each rerun would be one more successful refresh, which rotates the token on our server. On a terminal one, the shared `HttpClient` SHALL invalidate the session through the same `SessionInvalidator.invalidate()` path a failed refresh takes: the whole `TokenPair` is cleared, the crash-reporter user is cleared, and the re-route signal fires (so `SessionExpiryEffect` captures the return destination, shows the session-expired notice and unbinds the billing identity). This rule SHALL live once, in the shared client (a client plugin wrapping the `Auth` plugin's send), so it covers every caller; it SHALL go through `TokenRefresher`'s single-flight (`invalidateRejected(accessToken)`), which waits for an in-flight refresh and invalidates only if the token store still holds the rejected access token. Concurrent rejected retries therefore invalidate exactly once, and a rejected retry for an access token that a newer refresh or sign-in has already superseded never ends the newer session. A `401` that the plugin returns without a retry (a refused refresh, already invalidated by `TokenRefresher`; a refresh whose answer it dropped because the session was replaced meanwhile; or a request that carried no access token) is not re-invalidated by this rule. Repositories and screens MUST NOT call `SessionInvalidator.invalidate()` on a `401` themselves; they only map the terminal `401` to their session-redirect state.

#### Scenario: HttpClient is constructed in commonMain Koin module

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/di/MobileModule.kt` (or equivalent commonMain DI registration file)
- **THEN** the Koin module's bindings include a `single<HttpClient> { ... }` registration; the construction uses an `HttpClient(engine) { ... }` invocation where `engine` is resolved per platform via expect/actual or factory injection

#### Scenario: Auth bearer plugin is configured with loadTokens + refreshTokens

- **WHEN** inspecting the `HttpClient` construction code
- **THEN** the configuration block contains an `install(Auth) { bearer { ... } }` invocation; the `bearer` block declares both `loadTokens { ... }` (returning a `BearerTokens?` derived from `SecureTokenStore.read()`) AND `refreshTokens { ... }` (invoking `POST /api/v1/auth/refresh` and returning a fresh `BearerTokens?`)

#### Scenario: Successful request attaches Bearer token from store

- **GIVEN** a `SecureTokenStore` containing `TokenPair("at-X", "rt-Y", <future-epoch>)` AND a Ktor MockEngine-backed `HttpClient` matching the production configuration
- **WHEN** a request is issued via `client.get("/api/v1/posts")`
- **THEN** the captured outbound request's `Authorization` header equals `"Bearer at-X"`

#### Scenario: 401 response triggers refresh and retry with new token

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-stale", "rt-Y", <past-epoch>)` AND the MockEngine responds 401 to the first request and 200 to the retried request
- **WHEN** a request is issued via `client.get("/api/v1/posts")`
- **THEN** the engine first observes a request with `Authorization: Bearer at-stale` (the stale token) AND then observes a `POST /api/v1/auth/refresh` call carrying `rt-Y` AND finally observes the retried `GET /api/v1/posts` with the freshly-issued access token; the final response status returned to the caller is 200 AND `SessionInvalidator.invalidate()` is not called (the session stays signed in)

#### Scenario: Refresh failure produces terminal 401 + store cleared by AuthRepository

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-stale", "rt-revoked", <past-epoch>)` AND the MockEngine responds 401 to the first request AND responds 401 with the server's error body, code `token_reuse_detected` (per the `auth-session` spec), to the subsequent refresh call
- **WHEN** the request is issued via the shared `HttpClient`
- **THEN** the caller receives the terminal 401, AND `TokenRefresher` has invoked `SessionInvalidator.invalidate()`, which clears the store (BOTH access token AND refresh token AND expiration timestamp — not just the access token) AND signals `SessionExpiryEffect` to re-route to `SignInScreen`; the invalidation runs exactly once (the post-refresh guard adds no second invalidation for the same `401`)

#### Scenario: A refresh lost in transit is retried once inside the overlap window

- **GIVEN** `SecureTokenStore` contains a `TokenPair` whose refresh token is `rt-1` AND the server rotates `rt-1` but answers after the client's 15 s request timeout (a Cloud Run cold start)
- **WHEN** two overlapping callers refresh AND a third refresh runs 22 minutes later
- **THEN** the single-flight retries the `POST /api/v1/auth/refresh` once with `rt-1`, the moment the timeout fires (two POSTs in all, not one per caller), inside the server's 30 s overlap window, AND both callers receive the retried pair AND the refresh 22 minutes later is accepted AND the token family is never revoked AND `SessionInvalidator.invalidate()` is not called

#### Scenario: A refresh that fails twice keeps the session

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-stale", "rt-Y", <past-epoch>)` AND every `POST /api/v1/auth/refresh` fails in transit (or answers a `5xx`)
- **WHEN** a refresh runs
- **THEN** exactly two `POST /api/v1/auth/refresh` calls are observed (one retry, no retry loop) AND the refresh throws AND the store still holds `TokenPair("at-stale", "rt-Y", <past-epoch>)` AND `SessionInvalidator.invalidate()` is not called

#### Scenario: A 5xx on the refresh is retried, not a sign-out

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-stale", "rt-Y", <past-epoch>)` AND the first `POST /api/v1/auth/refresh` answers `503` AND the second answers 200 with a fresh pair
- **WHEN** a refresh runs
- **THEN** the fresh pair is returned and written to the store AND `SessionInvalidator.invalidate()` is not called

#### Scenario: Each refusal code from our server ends the session

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-stale", "rt-Y", <past-epoch>)`
- **WHEN** a refresh runs and `POST /api/v1/auth/refresh` answers with the server's error body and one of: `401 refresh_token_invalid`, `401 token_reuse_detected`, `401 token_revoked`, `403 account_banned`
- **THEN** exactly one `POST /api/v1/auth/refresh` call is observed AND the refresh returns `null` AND `SessionInvalidator.invalidate()` runs exactly once AND the store is empty

#### Scenario: A refusal with a code the app does not know ends the session

- **GIVEN** `SecureTokenStore` contains a `TokenPair`
- **WHEN** a refresh runs and `POST /api/v1/auth/refresh` answers `401` or `403` with the server's error body and a code this app version does not know
- **THEN** `SessionInvalidator.invalidate()` runs exactly once AND the store is empty (the user is not left with a dead token and a permanent network error)

#### Scenario: An answer that is not our server's refusal keeps the session

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-stale", "rt-Y", <past-epoch>)`
- **WHEN** a refresh runs and every `POST /api/v1/auth/refresh` answers with one of: a `403` or `401` with an HTML body; a `401` with an empty body; a `403` whose JSON has no `error` object (Cloudflare's format); a `401` whose `error` object has no `code`; a `403` with exactly `{"error":{"code":403,"message":"..."}}` (Google's format, a numeric code); a `401` whose `error.code` is an empty string; a `404`; a `405`; a `408`; a `302`; `400 invalid_request`, `413 payload_too_large` or `500 internal_error` with the server's error body; a `200` with an HTML body
- **THEN** exactly two `POST /api/v1/auth/refresh` calls are observed (one retry, no retry loop) AND the refresh throws an I/O failure AND the store still holds `TokenPair("at-stale", "rt-Y", <past-epoch>)` AND `SessionInvalidator.invalidate()` is not called

#### Scenario: Every caller of one refresh keeps the session on a proxy's 403

- **GIVEN** `SecureTokenStore` contains a `TokenPair` AND every `POST /api/v1/auth/refresh` answers `403` with an HTML body
- **WHEN** two callers of `TokenRefresher.refresh` overlap
- **THEN** both observe the same failure AND exactly two `POST /api/v1/auth/refresh` calls are observed in all AND the store still holds the pair

#### Scenario: The app recovers after a proxy's 403 on the refresh

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-stale", "rt-Y", <past-epoch>)`, every request carrying `at-stale` gets `401`, and `POST /api/v1/auth/refresh` first answers `403` with an HTML body, later `200` with a fresh pair
- **WHEN** a request is issued through the shared `HttpClient` while the `403` lasts, and the same request is issued again after it stops
- **THEN** the first request fails as a network error and the session is kept AND the second request refreshes with `rt-Y` and gets its `200`

#### Scenario: A proxy's 401 on the retry after a successful refresh keeps the session

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-stale", "rt-Y", <past-epoch>)` AND the MockEngine responds 401 to every `GET /api/v1/posts`, with an HTML body once the request carries a refreshed token, AND responds 200 with a fresh pair to `POST /api/v1/auth/refresh`
- **WHEN** the request is issued via the shared `HttpClient`
- **THEN** the request fails with an I/O failure (never a `401` handed to the caller) AND exactly one `POST /api/v1/auth/refresh` call is observed AND `SessionInvalidator.invalidate()` is not called AND the store holds the refreshed pair

#### Scenario: A failed refresh does not quote the response body

- **GIVEN** `POST /api/v1/auth/refresh` answers `200` with JSON that holds token values but does not decode to a token pair
- **WHEN** a refresh runs
- **THEN** neither the message of the thrown failure nor that of any of its causes contains a token value

#### Scenario: Logout works while the refresh keeps failing

- **GIVEN** `SecureTokenStore` contains a `TokenPair` whose access token gets `401`, AND every `POST /api/v1/auth/refresh` answers `403` with an HTML body
- **WHEN** the user confirms "Keluar" in the settings
- **THEN** the token store is cleared and the logged-out state is raised, although the server's logout call never succeeded

#### Scenario: A refresh answer after a logout does not sign the user back in

- **GIVEN** a refresh is in flight
- **WHEN** the user logs out and the refresh then answers `200` with a new pair
- **THEN** the token store stays empty

#### Scenario: A refusal of an old token does not end a new session

- **GIVEN** a refresh is in flight
- **WHEN** the user logs out, signs in again, and the refresh of the old token is then refused
- **THEN** the new `TokenPair` is kept AND the session is not invalidated

#### Scenario: Concurrent 401s during in-flight refresh queue and retry once

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-stale", "rt-Y", <past-epoch>)`; three concurrent requests in-flight (`GET /api/v1/posts`, `GET /api/v1/timeline`, `GET /api/v1/profile`); the MockEngine responds 401 to all three on first attempt AND responds 200 to `POST /api/v1/auth/refresh` (returning fresh tokens) AND responds 200 to each retry
- **WHEN** the three requests are issued in parallel via the `HttpClient`
- **THEN** exactly ONE `POST /api/v1/auth/refresh` call is observed (NOT three) AND all three original requests retry with the new access token AND all three final responses are 200 AND the session is not invalidated

#### Scenario: A 401 on the retry after a successful refresh invalidates the session

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-stale", "rt-Y", <past-epoch>)` AND the MockEngine responds 401 to `GET /api/v1/posts` carrying `at-stale`, responds 200 to `POST /api/v1/auth/refresh` with `TokenPair("at-new", "rt-new", …)`, AND responds 401 with the server's error body to the retried `GET /api/v1/posts` carrying `at-new`
- **WHEN** the request is issued via the shared `HttpClient`
- **THEN** the caller receives the terminal 401 AND `SessionInvalidator.invalidate()` runs exactly once: the token store is cleared (both tokens and the expiry) AND exactly one re-route signal is emitted on `sessionExpired`

#### Scenario: Concurrent requests rejected after one successful refresh invalidate the session once

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-stale", "rt-Y", <past-epoch>)`; three concurrent requests are in flight; the MockEngine responds 401 to every request on its first attempt, 200 to `POST /api/v1/auth/refresh`, AND 401 with the server's error body to every retry carrying the fresh access token
- **WHEN** the three requests are issued in parallel via the `HttpClient`
- **THEN** exactly ONE `POST /api/v1/auth/refresh` call is observed AND all three callers receive 401 AND the token store is cleared exactly once AND exactly one re-route signal is emitted

#### Scenario: A rejected retry for a superseded access token does not end the newer session

- **GIVEN** a request's retry carrying `at-new` is rejected with 401 and the server's error body AND, by the time the 401 arrives, the token store already holds a different pair (a newer refresh or a new sign-in replaced `at-new`)
- **WHEN** the shared client handles the rejected retry
- **THEN** `SessionInvalidator.invalidate()` is not called AND the token store still holds the newer pair

#### Scenario: A rejected retry while another refresh is in flight defers to that refresh

- **GIVEN** a request's retry carrying `at-new` is rejected with 401 and the server's error body while another `TokenRefresher.refresh` is in flight
- **WHEN** the shared client asks `TokenRefresher` to invalidate for `at-new`
- **THEN** it first awaits the in-flight refresh; if that refresh rotates the pair, the session is NOT invalidated (the new token supersedes `at-new`); if that refresh fails with a transport error and the store still holds `at-new`, the session IS invalidated

#### Scenario: A screen whose read is rejected after a successful refresh re-routes to SignInScreen

- **GIVEN** `SessionExpiryEffect` composed over a back stack whose top is `HomeRoute` hosting the Following timeline, AND the real Following repository on a shared `HttpClient` whose MockEngine answers the feed 401, the refresh 200, and the retried feed 401 with the server's error body
- **WHEN** the Following timeline loads
- **THEN** the back stack becomes `[SignInRoute]` AND the token store is cleared AND the captured return destination is `HomeRoute` AND the sign-in is marked involuntary (the session-expired notice) — the screen does not stay on its redirect placeholder

#### Scenario: Only the shared auth layer invalidates the session

- **WHEN** scanning every `:mobile:app` main source set, flavor source sets included (comments stripped)
- **THEN** `SessionInvalidator.invalidate()` is called or referenced only from `auth/TokenRefresher.kt` — no repository, ViewModel, screen or debug activity invalidates the session on its own

#### Scenario: Authorization header is sanitized in Ktor Logging plugin output

- **WHEN** inspecting the `HttpClient` construction code in `HttpClientFactory.kt`
- **THEN** the `install(Logging) { ... }` block (if present) sets `level = LogLevel.HEADERS` (NOT `LogLevel.ALL`, which would log request bodies including the raw refresh-token body of `POST /api/v1/auth/refresh`) AND configures `sanitizeHeader { header -> header.equals(HttpHeaders.Authorization, ignoreCase = true) }` (per Ktor 3's `sanitizeHeader` API) so that emitted log lines display `Authorization: ***` rather than `Authorization: Bearer <token>`; the Logging plugin install MUST be gated by a debug-build check so production builds do not install it at all

#### Scenario: App-backgrounded during in-flight /signin produces NetworkError on resumption

- **GIVEN** `AuthRepository.signInWithGoogle()` is in-flight after a successful `GoogleSignInClient.signIn()` AND the `POST /api/v1/auth/signin` call has been dispatched but no response has arrived
- **WHEN** the host app is backgrounded (Android process death or iOS scene phase change suspending the coroutine scope) AND subsequently resumed
- **THEN** the `AuthRepository.signInWithGoogle()` flow either (a) was cancelled by structured-concurrency on background-out and emits `SignInOutcome.Cancelled` on resumption (re-render to initial CTA-visible state, NO error banner), OR (b) on iOS where URLSession may complete in the background, the call resumes and emits the appropriate outcome per the actual backend response; in BOTH cases the user is never left on a permanent "Sedang masuk…" splash without a path forward

### Requirement: Proactive preemptive token refresh on app resume within the expiry window

The mobile app SHALL, on each app-root `Lifecycle.Event.ON_RESUME` (which covers both the cold-start first resume and every foreground return), read the stored `TokenPair.accessExpiresAtEpochMillis` and, when the access token is within **5 minutes** of expiry (or already expired) AND a token pair exists, trigger a single proactive refresh **asynchronously and non-blocking** — it MUST NOT block composition or the first frame. The proactive refresh SHALL share the **single-flight** refresh path with the reactive (Ktor `Auth` bearer) refresh, so that concurrent proactive + reactive attempts perform **exactly ONE** refresh: one network `POST /api/v1/auth/refresh`, plus at most one immediate retry of it when it fails without a refusal from our server or a `429` (#673, #677) (preserving the existing "Concurrent 401s … retry once" guarantee). Reactive 401-triggered refresh remains the fallback and is otherwise unchanged. A proactive refresh SHALL follow the same rule as the reactive one for which answers end the session ("Ktor HTTP client attaches Bearer token and handles 401 refresh"): our server's refusal SHALL invoke the same `SessionInvalidator` path (→ the reliable re-route above), and any other failure SHALL keep the session, show nothing, and leave the next request or resume to refresh again. This realizes the preemptive-refresh behavior prescribed by `docs/05-Implementation.md` § Session management (line 38), which the client previously stored the expiry for but never acted on. The lifecycle hook SHALL be implemented in commonMain via the already-present `lifecycle-runtime-compose` (no new dependency, no vendor SDK import outside `:infra:*`).

#### Scenario: resume within the expiry window refreshes once, non-blocking
- **GIVEN** a stored `TokenPair` whose access token expires in less than 5 minutes
- **WHEN** the app-root `ON_RESUME` fires
- **THEN** exactly one `POST /api/v1/auth/refresh` is issued off the UI/composition path AND subsequent requests carry the refreshed access token (no user-visible 401→refresh round-trip)

#### Scenario: resume outside the expiry window does not refresh
- **GIVEN** a stored `TokenPair` whose access token expires in more than 5 minutes
- **WHEN** the app-root `ON_RESUME` fires
- **THEN** no proactive `POST /api/v1/auth/refresh` is issued

#### Scenario: single-flight across proactive and reactive refresh
- **GIVEN** a proactive refresh is in flight
- **WHEN** a concurrent authenticated request receives a 401 and triggers the reactive refresh
- **THEN** exactly ONE network `POST /api/v1/auth/refresh` occurs (the second path awaits the in-flight refresh and reuses its result), or two when the first fails without a refusal from our server or a `429` and is retried once inside the same single-flight

#### Scenario: proactive refresh with a rejected refresh token re-routes
- **GIVEN** the app-root `ON_RESUME` triggers a proactive refresh
- **WHEN** the refresh endpoint returns 401 with the server's error body, code `refresh_token_invalid`
- **THEN** `SessionInvalidator.invalidate()` runs AND the app reliably re-routes to `SignInScreen` (with the session-expired notice)

#### Scenario: proactive refresh answered by a proxy keeps the session
- **GIVEN** the app-root `ON_RESUME` triggers a proactive refresh
- **WHEN** the refresh endpoint answers `403` with an HTML body
- **THEN** `SessionInvalidator.invalidate()` is not called AND the stored `TokenPair` is unchanged AND the next `ON_RESUME` inside the expiry window refreshes again
