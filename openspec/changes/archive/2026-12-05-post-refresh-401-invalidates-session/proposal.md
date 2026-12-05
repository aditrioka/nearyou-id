## Why

The Ktor `Auth { bearer }` plugin refreshes once per `401`. When that refresh **succeeds** but the retried request **still** gets `401` (for example, the user was deleted or `token_version` was bumped between the refresh and the retry), the plugin hands the terminal `401` back to the caller. Nothing invalidates the session:

- the store keeps the fresh-but-rejected pair;
- `SessionExpiryEffect` never re-routes;
- every screen that maps a `401` to its passive "session expired" placeholder is stranded with no action. That covers the Nearby / Following / Global timelines, Search, ChatThread, Conversations, the conversation picker, Notifications and Blocked users.

This is GitHub issue [#595](https://github.com/aditrioka/nearyou-id/issues/595). PR #587 patched the appeal screen locally; every other screen is still exposed.

## What Changes

- **Shared client guard (`network/HttpClientFactory.kt`):** a small client plugin wraps the `Auth` plugin's send. When the final response is a `401` on the plugin's retry (the request was re-sent with the just-refreshed access token), it asks `TokenRefresher` to invalidate the session for that rejected access token. The rule is in one place, so it covers every caller of the shared client.
- **Single-flight invalidation (`auth/TokenRefresher.kt`):** a new `invalidateRejected(accessToken)`. Under the refresh `Mutex`, it waits for an in-flight refresh first, then calls `SessionInvalidator.invalidate()` only if the store still holds that access token. Concurrent rejected retries therefore invalidate exactly once. A `401` for a token that a newer refresh or sign-in has superseded never ends the newer session.
- The invalidation is the same path a failed refresh takes: the whole token pair is cleared, the Sentry user is cleared, and the re-route signal fires. `SessionExpiryEffect` then captures the return destination, marks the sign-in involuntary (the session-expired notice) and unbinds the RevenueCat identity.
- **Unchanged:** a failed refresh (still invalidated by `TokenRefresher`), a `429` / transport failure on the refresh (no logout), and a `401` → refresh → `200` (no invalidation).
- **Remove the appeal-local workaround from #587:** `AppealRepository` no longer calls `SessionInvalidator` on a session-read `401`; the shared guard covers it. Its `sessionInvalidator` dependency goes away.
- **Docs:**
  - docs/11 §2.6: the shared client owns terminal-`401` invalidation; repositories never invalidate.
  - docs/05 § Session management, "Priority on 401": a `401` on the retry after a successful refresh also forces re-auth.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-auth-signin`: MODIFY "Ktor HTTP client attaches Bearer token and handles 401 refresh". A `401` on the retry after a successful refresh is terminal and invalidates the session exactly once. The shared client owns this, and repositories MUST NOT invalidate on their own. New scenarios cover:
  - refresh OK, then retry `401`;
  - concurrent rejected retries;
  - a superseded token;
  - a rejected retry while another refresh is in flight;
  - the existing paths staying unchanged.
- `mobile-nearby-timeline`, `mobile-following-timeline`, `mobile-global-timeline`, `mobile-search`: MODIFY "Fetch outcome mapping is HTTP-status-driven with no generic fallthrough". The `401` bullet's cause "survived … because the refresh itself failed" becomes "the refresh failed, or the server rejected the refreshed token on the retry". The mapping itself is unchanged; each adds a scenario for the retry-`401` case.
- `mobile-premium-username`: MODIFY "Change-outcome mapping is HTTP-status-driven, reading the error code only to split same-status pairs", the same `401` cause rewording plus the same retry-`401` scenario.

## Impact

- **Mobile:**
  - `network/HttpClientFactory.kt` (new guard plugin);
  - `auth/TokenRefresher.kt` (`invalidateRejected`);
  - `appeal/AppealRepository.kt` + `di/MobileModule.kt` (drop the local invalidation and its `SessionInvalidator` dependency);
  - KDoc of the Nearby / Following / Global / Search flow outcome types (the `401` cause wording);
  - tests: `AuthApiClientTest`, `TokenRefresherTest`, `AppealRepositoryTest`, `AppealScreenTest`, `FollowingTimelineScreenTest`, the Nearby / Following / Global / Search / Username repository tests, and the new `SessionInvalidationSourceGuardTest`.
- **Backend / admin:** none. The backend already answers `401` for a rejected token, and this is a client-side handling fix. No wire change, migration or new string.
- **Docs:** docs/11 §2.6, docs/05 § Session management.
