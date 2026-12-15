## 1. Backend (design D1–D4)

- [x] 1.1 `core/data` `SearchRepository.suggestUsernames(viewerId, prefix)` + `UsernameSuggestion(userId, username, displayName, isPremium)` + `SUGGEST_LIMIT = 5`
- [x] 1.2 `JdbcSearchRepository.suggestUsernames`: one transaction, `SET LOCAL pg_trgm.similarity_threshold = 0.3`, the D3 query over `visible_users` (escaped `LIKE` prefix OR `%`, bidirectional blocks, effective-private gate with follower exemption, prefix-first order, `LIMIT 5`)
- [x] 1.3 `SearchRateLimiter`: key-function parameter (default = the shipped `rate_search` key) + `usernameSuggest(rateLimiter)` factory (cap 300, 1 h, `{scope:rate_search_suggest}:{user:<uuid>}`)
- [x] 1.4 `SearchService.suggestUsernames` + `SuggestResult` + `normalizeUsernamePrefix` (D2 guard) + shared kill-switch helper; order guard → kill switch → Premium → limiter → repository, on the DB dispatcher
- [x] 1.5 `SearchRoutes`: `GET /api/v1/search/usernames` → `200 { users }` / `400 invalid_query` / `401` / `403` / `429` + `Retry-After` / `503`; `UsernameSuggestionsResponse` + `UsernameSuggestionDto` (snake_case)
- [x] 1.6 `Application.kt`: wire the Redis-backed suggestion limiter into `SearchService`
- [x] 1.7 docs/05 § Search Implementation (suggestion query) + Layer-2 rate-limit table row; docs/03 § Search UX autocomplete line; docs/02 § Search note

## 2. Backend tests (database-tagged, one test per spec scenario)

- [x] 2.1 `UsernameSuggestEndpointsTest`: prefix-first ranking + entry fields; fuzzy `%` match; limit 5; literal `_`; `is_premium` = `premium_active` only; guest 401
- [x] 2.2 Same spec: own row never returned (normal and shadow-banned viewer); shadow-banned + deleted excluded; block both directions; private shown to followers only (opt-in Premium and 72 h grace); stale Free opt-in shown
- [x] 2.3 Same spec: normalization (`  @AdI ` → `adi`); invalid queries → 400 with no slot + no DB query; kill switch 503 no slot/DB; Free 403 no slot/DB; `premium_billing_retry` 200
- [x] 2.4 Same spec: key form; 300 OK then 301st 429 + `Retry-After`; buckets independent both ways
- [x] 2.5 Same spec: threshold pin — a pool whose session default is 0.9 still gets the ~0.5-similarity match (control `%` false outside the transaction); `EXPLAIN` of the match predicate (seq scans off, rolled back) uses `users_username_trgm_idx`
- [x] 2.6 `SearchService` unit coverage of `normalizeUsernamePrefix` edge cases (NFKC full-width, `@` only once, 60/61 boundary)

## 3. Mobile data layer (design D5)

- [x] 3.1 `SearchApiClient.suggestUsernames(prefix)` + `UsernameSuggestionsResponseDto` / `UsernameSuggestionDto` + `UsernameSuggestApiResult`
- [x] 3.2 `SearchFlow.suggestUsernames` + `UsernameSuggestOutcome` (Suggestions / Unavailable); `SearchRepository` mapping with status/type-only diagnostics
- [x] 3.3 `SearchQueryGuard.usernamePrefix`
- [x] 3.4 `FakeSearchFlow` + the inline test `SearchFlow` implement `suggestUsernames` (programmable outcome, gates, recorded prefixes)

## 4. Mobile UI (design D6–D7)

- [x] 4.1 `SearchViewModel`: `suggestJob` (cancel-first, 300 ms debounce, `ensureActive` commit, keep previous list), skip when known Free, rate limited or no prefix; untouched by submit/retry/loadMore/tap except a first-page `Results` after a gate-skipped keystroke and a confirmed purchase (both fetch for the current query)
- [x] 4.2 `SearchUiState`: `UsernameSuggestion` projection + `SearchScreenUiState.suggestions` via the pure `visibleSuggestions(surface, suggestions)`
- [x] 4.3 Extract `ui/components/UserRow.kt` from `FollowListRow` (trailing slot); `FollowListScreen` uses it
- [x] 4.4 `SearchScreen`: suggestion block (label, rows, divider, `animateContentSize`) above the surface, capped at half the content height with the rows scrolling inside; `onOpenProfile`; test tags; string `search_suggestions_header` ("Pengguna") in `:shared:resources`
- [x] 4.5 `AppEntryProvider`: `onOpenProfile = { backStack.add(ProfileRoute(it)) }`
- [x] 4.6 `mobile-ui-foundation` checklist pass (tokens, strings, a11y, ≥ 48 dp rows, light + dark)

## 5. Mobile tests

- [x] 5.1 `SearchApiClientTest` / `SearchRepositoryTest`: request shape + wire parse; every non-200 + transport → `Unavailable`
- [x] 5.2 `SearchQueryGuardTest`: `usernamePrefix` cases
- [x] 5.3 `SearchViewModelTest`: one request after rapid typing; stale answer discarded; previous list kept until replaced; clear empties; non-username query → no request; known Free → no request; known Free then `Results` → one request and no more on later submit / retry / loadMore; rate limited → no request until `Results`; confirmed purchase → one request; clearing during the debounce cancels the pending request; submit/loadMore issue no suggestion call
- [x] 5.4 `SearchUiStateTest`: `visibleSuggestions` per surface
- [x] 5.5 `SearchScreenTest`: rows render (name, handle, no id), tap → `onOpenProfile(userId)`, a tap under the real host pushes `ProfileRoute`, hidden on gate/rate limit/disabled/session redirect, shown beside empty results, `Unavailable` renders no block, five rows on a short screen stay within half the height with the retry displayed
- [x] 5.6 `SearchFlowIosTest`: `Suggestions` + `Unavailable` from the fake
- [x] 5.7 `FollowListScreenTest` still green after the `UserRow` extraction

## 6. Verification

- [x] 6.1 Gate: `ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` (`!network`), `:mobile:app:ktlintCheck :mobile:app:testStagingDebugUnitTest :mobile:app:testDevReleaseUnitTest`, `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64`
- [x] 6.2 Local E2E (slot A: Ktor 8181, PG 54331, Redis 63791) on an emulator: SEBELUM/SESUDAH light + dark + an mp4 of typing
- [x] 6.3 Staging branch deploy + smoke of `GET /api/v1/search/usernames` (via the hub's staging slot)
- [x] 6.4 Four-lens review (general / security-and-invariant / OpenSpec / test-coverage), one sub-agent at a time
