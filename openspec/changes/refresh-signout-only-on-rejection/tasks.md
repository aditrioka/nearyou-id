## 1. Mobile: which answers end the session

- [x] 1.1 `HttpResponse.isSessionRefusal()` in `TokenRefresher.kt`: `401`/`403` whose body decodes to `BackendErrorBody` with a non-empty `error.code` (design D1). Decode with the shared client's strict JSON, never through a call that turns a number into text; rethrow `CancellationException`
- [x] 1.2 `TokenRefresher.postRefresh`: return the decoded token pair or "refused"; `429` throws `RefreshRateLimitedException` as today; everything else, a `2xx` that is not a token pair included, throws an `IOException` with the HTTP status only and no decoding error as its cause (design D2, D3), so the existing single retry and the existing "keep the pair" path apply
- [x] 1.3 `terminalUnauthorizedGuard` in `HttpClientFactory.kt`: a `401` on the retried request that is not our server's refusal throws an `IOException` instead of ending the session, and `HttpRequestRetry` does not rerun a `GET` on that exception (design D4)
- [x] 1.4 KDoc and comments in both files that say "any other non-success" or "rejected refresh" name the new rule
- [x] 1.5 `TokenRefresher.performRefresh`: drop the answer when the store no longer holds the refresh token that was sent, and read a `null` once more (design D6)
- [x] 1.6 `ChatThreadViewModel`: the pause in the reconnect loop doubles from 3 s up to 60 s and goes back to 3 s when a message arrives (design D5)

## 2. Mobile tests

- [x] 2.1 `TokenRefresherTest`, one test per refusal (they replace `nonSuccessRefresh_invalidates…`, whose name is no longer true): `401 refresh_token_invalid`, `401 token_reuse_detected`, `401 token_revoked`, `403 account_banned` → one `POST`, `null`, one invalidation, empty store
- [x] 2.2 `TokenRefresherTest`: `401` and `403` with our error body and an unknown code → invalidated once
- [x] 2.3 `TokenRefresherTest`, one test per answer that is not a refusal: HTML `403`, HTML `401`, empty `401`, Cloudflare JSON `403` without `error`, `401` with an `error` without `code`, Google JSON `403` with exactly `{"error":{"code":403,"message":"..."}}`, `401` with an empty-string code, `404`, `405`, `408`, `302`, `400 invalid_request`, `413 payload_too_large`, `500 internal_error`, `200` with HTML → two `POST`s, `IOException`, pair kept, no invalidation. The JSON stubs send `Content-Type: application/json`; without it nothing is decoded and the test proves nothing
- [x] 2.4 `TokenRefresherTest`: a JSON `200` with sentinel tokens and `"expires_in":"soon"` (a wrong type, whose decoding error quotes the input) → no message in the failure's cause chain contains a sentinel
- [x] 2.5 `TokenRefresherTest`: two overlapping callers on an HTML `403` → two `POST`s in all, both fail the same way, pair kept; a `403` followed by a `200` on the retry → the new pair is kept; a `403` followed by a refusal on the retry → invalidated once
- [x] 2.6 `AuthApiClientTest` (reactive path, shared client): HTML `403` on the refresh → the request fails as a network error after a bounded number of `POST`s (3 `GET`s, 6 `POST`s) and the pair is kept; when the refresh then answers `200`, the same request on the same client gets its `200`
- [x] 2.7 `AuthApiClientTest`: refresh `200`, then an HTML `401` on the retried request → `IOException`, exactly one refresh `POST` and two `GET`s, no invalidation, refreshed pair kept; the existing #595 tests answer the retried request with our error body and keep their assertions (one invalidation, or none for the superseded token)
- [x] 2.8 `ProactiveTokenRefreshTriggerTest` (proactive path): HTML `403` → pair kept, and the next resume refreshes again; the rejection test answers with the server's error body
- [x] 2.9 `SettingsLogoutViewModelTest`: access token rejected and every refresh an HTML `403` → "Keluar" still clears the store and raises `loggedOut`, with two refresh `POST`s and exactly one clear (today one `POST` and two clears, so the test fails without the change)
- [x] 2.10 Terminal-`401` stubs send our server's error body instead of an empty one, for the refresh and for the retried request: `NearbyTimelineRepositoryTest`, `FollowingTimelineRepositoryTest`, `GlobalTimelineRepositoryTest`, `SearchRepositoryTest` (three tests; the suggestion test also asserts that the store is empty, because `Unavailable` alone is also the network-error outcome), `UsernameRepositoryTest`, `ProfilePostsRepositoryTest`, `AppealRepositoryTest`, `AppealScreenTest`, `FollowingTimelineScreenTest`; grep `androidUnitTest`, `iosTest` and `androidInstrumentedTest` for more
- [x] 2.11 `TokenRefresherTest`: a logout during the `POST`, then a `200` → the store stays empty; a new sign-in during the `POST`, then a refusal → the new pair is kept, no invalidation; a store that answers `null` once, at the start or after the `POST` → the rotated pair is written
- [x] 2.12 `ChatThreadViewModelTest`, in virtual time: with every attempt failing, the pauses are 3, 6, 12, 24, 48, 60, 60 s; the attempt that delivers a message before it fails is followed by 3, 6, 12, 24 s; one history reload per attempt

## 3. Backend: pin the contract

- [x] 3.1 `SignInFlowTest`: each refusal (unknown, revoked and expired token; replay after the overlap; soft-deleted owner; owner gone; banned owner; suspended owner) → its status, `application/json`, and `error.code` as a JSON string (`isString`)
- [x] 3.2 `SignInFlowTest`: an unreadable refresh body → `400 invalid_request`; the raw body `{"refresh_token":"…"}` → `200`
- [x] 3.3 `AuthRoutes.kt`: a comment on the refresh handler that a `401`/`403` with our body ends the session in every installed app, with the name of the requirement
- [x] 3.4 `AuthMiddlewareTest`: the stale `token_version` `401` on an authenticated route is `application/json` with `error.code` as a JSON string (design D4 reads it)

## 4. Docs

- [x] 4.1 docs/05 § Client State Machine for Token Refresh: only our server's refusal forces re-auth, also for the `401` after a successful refresh; which failures are retried once
- [x] 4.2 docs/11 §2.6: the registered refresh-retry exception, and the two kinds of terminal `401` ("a rejected refresh, or a retry rejected after a successful refresh"), both now with our error body
- [x] 4.3 docs/07, next to the Cloudflare origin-secret runbook: a rule for the API host must not replace our `401`/`403` answers or answer with our error body shape

## 5. Verification

- [x] 5.1 Four-lens review of the implementation (general, security and invariants, OpenSpec and code correctness, test coverage), at most two sub-agents at a time
- [ ] 5.2 Full local gate: `ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` on fresh containers, plus `:mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest`
- [ ] 5.3 iOS locally: `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64`
- [x] 5.4 Android end to end against a local backend behind a stub proxy: with a proxy `403` on the refresh, the old build goes to sign-in and the new build stays signed in and recovers when the `403` stops; the proxy's log shows a bounded number of refresh `POST`s; "Keluar" works while the `403` lasts; a real refusal from our server still goes to sign-in. Before and after images are kept outside the repository
