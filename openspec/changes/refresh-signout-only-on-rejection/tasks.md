## 1. Mobile: which answers end the session

- [ ] 1.1 `TokenRefresher.postRefresh`: return the response only for a success, a `429` or our server's refusal (`401`/`403` whose body decodes to `BackendErrorBody` with a non-null `error`); throw `IOException` for everything else, so the existing single retry and the existing "keep the pair" path apply (design D1, D3). Rethrow `CancellationException` while decoding the body
- [ ] 1.2 KDoc and comments in `TokenRefresher` and `HttpClientFactory` that say "any other non-success" or "rejected refresh" name the new rule

## 2. Mobile tests

- [ ] 2.1 `TokenRefresherTest`, one test per refusal: `401 refresh_token_invalid`, `401 token_reuse_detected`, `401 token_revoked`, `403 account_banned` → one `POST`, `null`, one invalidation, empty store
- [ ] 2.2 `TokenRefresherTest`: `401` and `403` with our error body and an unknown code → invalidated once
- [ ] 2.3 `TokenRefresherTest`, one test per answer that is not a refusal: HTML `403`, HTML `401`, empty `401`, Cloudflare JSON `403` without `error`, Google JSON `403` with a numeric `code`, `404`, `408`, `302`, `400 invalid_request` → two `POST`s, `IOException`, pair kept, no invalidation
- [ ] 2.4 `TokenRefresherTest`: two overlapping callers on an HTML `403` → two `POST`s in all, both fail the same way, pair kept; a `403` followed by a `200` on the retry → the new pair is kept; a `403` followed by a refusal on the retry → invalidated once
- [ ] 2.5 `AuthApiClientTest` (reactive path, shared client): HTML `403` on the refresh → the request fails as a network error and the pair is kept; when the refresh then answers `200`, the same request on the same client gets its `200`
- [ ] 2.6 `ProactiveTokenRefreshTriggerTest` (proactive path): HTML `403` → pair kept, and the next resume refreshes again; the rejection test answers with the server's error body
- [ ] 2.7 `SearchRepositoryTest` terminal-`401` stub answers the refresh with the server's error body; grep the other test source sets for refresh stubs with an empty `401`

## 3. Backend: pin the contract (tests only)

- [ ] 3.1 `SignInFlowTest`: each refusal (unknown, revoked and expired token; replay after the overlap; soft-deleted owner; owner gone; banned owner; suspended owner) → its status, `application/json`, and `error.code` as a JSON string
- [ ] 3.2 `SignInFlowTest`: an unreadable refresh body → `400 invalid_request`

## 4. Docs

- [ ] 4.1 docs/05 § Client State Machine for Token Refresh: only our server's refusal forces re-auth; which failures are retried once
- [ ] 4.2 docs/11 §2.6: the registered refresh-retry exception and the "rejected refresh" wording match the new rule

## 5. Verification

- [ ] 5.1 Four-lens review of the implementation (general, security and invariants, OpenSpec and code correctness, test coverage), at most two sub-agents at a time
- [ ] 5.2 Full local gate: `ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` on fresh containers, plus `:mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest`
- [ ] 5.3 iOS locally: `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64`
- [ ] 5.4 Android end to end against a local backend behind a stub proxy: with a proxy `403` on the refresh, the old build goes to sign-in and the new build stays signed in and recovers when the `403` stops; a real refusal from our server still goes to sign-in. Before and after images are kept outside the repository
