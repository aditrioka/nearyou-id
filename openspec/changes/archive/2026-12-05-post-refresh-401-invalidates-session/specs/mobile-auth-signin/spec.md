## MODIFIED Requirements

### Requirement: Ktor HTTP client attaches Bearer token and handles 401 refresh

The mobile app SHALL construct a single `HttpClient` in `:mobile:app` commonMain (registered in the Koin `mobileModule`) configured with:

- The platform engine (`OkHttp` engine in `androidMain`, `Darwin` engine in `iosMain`).
- `ContentNegotiation` plugin with `Json { ignoreUnknownKeys = true }`.
- `DefaultRequest` plugin setting `url(apiBaseUrl)` from the `expect val apiBaseUrl: String` per Requirement: Environment-aware API base URL.
- `Auth` plugin with a `bearer { ... }` provider whose `loadTokens { ... }` reads from `SecureTokenStore` and whose `refreshTokens { ... }` invokes `POST /api/v1/auth/refresh` to obtain a new `BearerTokens(accessToken, refreshToken)` pair from the backend; on refresh failure (network error OR `401` response from the refresh endpoint), `refreshTokens` MUST return `null` so the Ktor `Auth` plugin surfaces a terminal `401` to the caller.
- `Logging` plugin — debug-build-gated (never installed in production builds) with `LogLevel.HEADERS` (NEVER `LogLevel.ALL`, which would log request bodies including the raw refresh-token body of `POST /api/v1/auth/refresh`) AND mandatory `sanitizeHeader { it.equals(HttpHeaders.Authorization, ignoreCase = true) }` per Decision 4. If the build is a release build, the Logging plugin is NOT installed at all (the spec scenario asserts behavior conditional on the plugin being installed).

The Ktor `Auth { bearer { ... } }` plugin's built-in request-queuing-during-refresh behavior is the canonical mechanism — handlers MUST NOT reimplement custom 401-retry logic.

A `401` on the plugin's retry of a request (the retry carries the just-refreshed access token, so the refresh succeeded but the server still rejects the new token — e.g. the user was deleted or `token_version` was bumped between the refresh and the retry) is ALSO terminal. The shared `HttpClient` SHALL then invalidate the session through the same `SessionInvalidator.invalidate()` path a failed refresh takes: the whole `TokenPair` is cleared, the crash-reporter user is cleared, and the re-route signal fires (so `SessionExpiryEffect` captures the return destination, shows the session-expired notice and unbinds the billing identity). This rule SHALL live once, in the shared client (a client plugin wrapping the `Auth` plugin's send), so it covers every caller; it SHALL go through `TokenRefresher`'s single-flight (`invalidateRejected(accessToken)`), which waits for an in-flight refresh and invalidates only if the token store still holds the rejected access token. Concurrent rejected retries therefore invalidate exactly once, and a rejected retry for an access token that a newer refresh or sign-in has already superseded never ends the newer session. A `401` that the plugin returns without a retry (a failed refresh, already invalidated by `TokenRefresher`; or a request that carried no access token) is not re-invalidated by this rule. Repositories and screens MUST NOT call `SessionInvalidator.invalidate()` on a `401` themselves; they only map the terminal `401` to their session-redirect state.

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

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-stale", "rt-revoked", <past-epoch>)` AND the MockEngine responds 401 to the first request AND responds 401 to the subsequent refresh call (simulating `token_reuse_detected` per `auth-session` spec)
- **WHEN** the request is issued via the shared `HttpClient`
- **THEN** the caller receives the terminal 401, AND `TokenRefresher` has invoked `SessionInvalidator.invalidate()`, which clears the store (BOTH access token AND refresh token AND expiration timestamp — not just the access token) AND signals `SessionExpiryEffect` to re-route to `SignInScreen`; the invalidation runs exactly once (the post-refresh guard adds no second invalidation for the same `401`)

#### Scenario: Concurrent 401s during in-flight refresh queue and retry once

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-stale", "rt-Y", <past-epoch>)`; three concurrent requests in-flight (`GET /api/v1/posts`, `GET /api/v1/timeline`, `GET /api/v1/profile`); the MockEngine responds 401 to all three on first attempt AND responds 200 to `POST /api/v1/auth/refresh` (returning fresh tokens) AND responds 200 to each retry
- **WHEN** the three requests are issued in parallel via the `HttpClient`
- **THEN** exactly ONE `POST /api/v1/auth/refresh` call is observed (NOT three) AND all three original requests retry with the new access token AND all three final responses are 200 AND the session is not invalidated

#### Scenario: A 401 on the retry after a successful refresh invalidates the session

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-stale", "rt-Y", <past-epoch>)` AND the MockEngine responds 401 to `GET /api/v1/posts` carrying `at-stale`, responds 200 to `POST /api/v1/auth/refresh` with `TokenPair("at-new", "rt-new", …)`, AND responds 401 again to the retried `GET /api/v1/posts` carrying `at-new`
- **WHEN** the request is issued via the shared `HttpClient`
- **THEN** the caller receives the terminal 401 AND `SessionInvalidator.invalidate()` runs exactly once: the token store is cleared (both tokens and the expiry) AND exactly one re-route signal is emitted on `sessionExpired`

#### Scenario: Concurrent requests rejected after one successful refresh invalidate the session once

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-stale", "rt-Y", <past-epoch>)`; three concurrent requests are in flight; the MockEngine responds 401 to every request on its first attempt, 200 to `POST /api/v1/auth/refresh`, AND 401 to every retry carrying the fresh access token
- **WHEN** the three requests are issued in parallel via the `HttpClient`
- **THEN** exactly ONE `POST /api/v1/auth/refresh` call is observed AND all three callers receive 401 AND the token store is cleared exactly once AND exactly one re-route signal is emitted

#### Scenario: A rejected retry for a superseded access token does not end the newer session

- **GIVEN** a request's retry carrying `at-new` is rejected with 401 AND, by the time the 401 arrives, the token store already holds a different pair (a newer refresh or a new sign-in replaced `at-new`)
- **WHEN** the shared client handles the rejected retry
- **THEN** `SessionInvalidator.invalidate()` is not called AND the token store still holds the newer pair

#### Scenario: A rejected retry while another refresh is in flight defers to that refresh

- **GIVEN** a request's retry carrying `at-new` is rejected with 401 while another `TokenRefresher.refresh` is in flight
- **WHEN** the shared client asks `TokenRefresher` to invalidate for `at-new`
- **THEN** it first awaits the in-flight refresh; if that refresh rotates the pair, the session is NOT invalidated (the new token supersedes `at-new`); if that refresh fails with a transport error and the store still holds `at-new`, the session IS invalidated

#### Scenario: A screen whose read is rejected after a successful refresh re-routes to SignInScreen

- **GIVEN** `SessionExpiryEffect` composed over a back stack whose top is `HomeRoute` hosting the Following timeline, AND the real Following repository on a shared `HttpClient` whose MockEngine answers the feed 401, the refresh 200, and the retried feed 401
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
