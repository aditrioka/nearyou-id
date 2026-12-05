## 1. Shared auth layer

- [x] 1.1 `TokenRefresher.invalidateRejected(rejectedAccessToken)`: under the refresh `Mutex`, await an ACTIVE in-flight refresh (any outcome; rethrow cancellation) and re-check; with none active, call `SessionInvalidator.invalidate()` only when the store still holds that access token (design D3)
- [x] 1.2 `HttpClientFactory.create`: a `TerminalUnauthorized` client plugin installed immediately BEFORE `install(Auth)` (outermost send interceptor). On a final `401` whose request carries `AuthCircuitBreaker` AND an `Authorization: Bearer` header, it calls `tokenRefresher.invalidateRejected(token)`, then returns the call unchanged (design D1/D2)
- [x] 1.3 KDoc: `HttpClientFactory` plugin list, `TokenRefresher` class doc, and the `SessionInvalidator` "single owner" doc name the post-refresh-401 path; the Nearby / Following / Global / Search flow KDocs reword the `401` cause

## 2. Remove the appeal-local workaround (#587)

- [x] 2.1 `AppealRepository.status`: a session-read `401` maps to `SessionExpired(viaSession = true)` with no local invalidation; drop the `sessionInvalidator` constructor parameter and update the `MobileModule` binding + KDoc
- [x] 2.2 `AppealRepositoryTest`: drop the `sessionInvalidator` arguments. The plugin-less "session read 401 that fired no invalidation" case now asserts the repository does NOT invalidate. The shared-client refresh-OK/retry-401 case keeps asserting the store is cleared and the signal is raised, now by the shared guard
- [x] 2.3 `AppealScreenTest.session401AfterASuccessfulRefresh…`: drop the `sessionInvalidator` argument and reword the comment. The test now proves the SHARED path re-routes the appeal screen

## 3. Tests

- [x] 3.1 `AuthApiClientTest` (commonTest, production client config): refresh `200` + retry `401` → caller gets `401`, `invalidate` ran once (store cleared + one `sessionExpired` signal); three concurrent requests rejected after one refresh → one refresh POST, store cleared once, one signal; superseded token (store rotated before the retry `401` lands) → no invalidation, newer pair kept; extend the `401` → refresh → `200` case (no invalidation), the refresh-failure case (exactly one clear) and the concurrent-`200` case (no invalidation)
- [x] 3.2 `TokenRefresherTest`: `invalidateRejected` with a matching token → invalidates; with a different / empty store → no-op; called twice → one invalidation; while a refresh is in flight that rotates → no invalidation; while one fails with a transport error → invalidates
- [x] 3.3 Repository tests (commonTest): Nearby / Following / Global / Search / Username — refresh `200` + retry `401` → `SessionExpired` AND the store is cleared
- [x] 3.4 `FollowingTimelineScreenTest` (Robolectric): screen-level regression. Compose `SessionExpiryEffect` over `[HomeRoute]` + the Following timeline on the REAL repository and a shared MockEngine client (feed `401`, refresh `200`, retry `401`); expect `[SignInRoute]`, store cleared, return destination `HomeRoute`, involuntary sign-in
- [x] 3.5 `SessionInvalidationSourceGuardTest` (androidUnitTest, plain JVM): only `auth/TokenRefresher.kt` calls or references `SessionInvalidator.invalidate()` across the main and flavor source sets (comments stripped)

## 4. Docs

- [x] 4.1 docs/11 §2.6: the shared client is the sole owner of session invalidation; a terminal `401` (failed refresh, or a retry rejected after a successful refresh) invalidates there, and repositories only map it
- [x] 4.2 docs/05 § Session management "Priority on 401": a `401` on the retry after a successful refresh also forces re-auth

## 5. Verification

- [x] 5.1 Gate: `./gradlew ktlintCheck detekt :lint:detekt-rules:test` + `:mobile:app:ktlintCheck` + all-flavor mobile unit tests (`testDevDebugUnitTest testDevReleaseUnitTest` and the staging/prod variants). Backend is untouched, so `:backend:ktor:test` is not required
- [x] 5.2 Android emulator device verify (operator 2026-12-06: Android only) against a stub backend: feed `401`, refresh `200`, retry `401` → the app re-routes to sign-in with the session-expired notice. Evidence: screenshots + stub request log in the PR body
- [x] 5.3 Four-lens review (auth path: general / security-and-invariant / OpenSpec / test-coverage), at most 2 sub-agents in flight; apply findings
