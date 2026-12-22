## Why

When a token refresh fails, the mobile app signs the user out on every non-success answer except a `429` or a `5xx`. That includes answers that say nothing about the session: a Cloudflare `403`, a proxy `408`, a `404` from a misroute, a redirect. Each one clears the token pair and shows "Sesi kamu berakhir" to a user whose session is fine. This is GitHub issue [#677](https://github.com/aditrioka/nearyou-id/issues/677), the same flaw #673 fixed for `5xx`.

Operator decision (2026-12-18): sign out only when our own server rejects the session. Any other error is retried and the session is kept.

## What Changes

- **`TokenRefresher` (mobile):** a refresh answer ends the session only when it is a `401` or `403` that carries our server's error body (`{"error":{"code":"…"}}`, with a non-empty string code). That covers the four codes the server sends today (`refresh_token_invalid`, `token_reuse_detected`, `token_revoked`, `account_banned`) and any code added later.
- Every other answer that is not a token pair (a `3xx`, any other `4xx`, a `401`/`403` without that body, or a `2xx` with something else in it) is treated like a `5xx` is today: the refresh `POST` is retried once, immediately; if that fails too, the refresh throws, the token pair is kept, and the next request or app resume tries again.
- **Unchanged:** a `5xx`, a failure in transit and a `429`; and a missing refresh token (still a sign-out).
- **The `401` on a request retried after a successful refresh (#595)** follows the same rule: with our error body it still signs out; without it the request fails as a network error, is not rerun, and the session is kept.
- **An open chat (`ChatThreadViewModel`)** reconnects with a growing pause: 3 s, doubling up to 60 s, back to 3 s once a message arrives. With a kept session, its fixed 3 s pause would send refreshes to our server for as long as the fault lasts, up to the limit of 60 a minute per IP.
- **Backend: no behavior change.** The `auth-session` spec gains a requirement that writes down what the app now relies on: `POST /api/v1/auth/refresh` refuses a session only with a `401`/`403` that carries the error body, and uses no `401`/`403` for anything else. It also binds the Cloudflare rules in front of the route. A backend test pins each code, and a comment on the handler points to the requirement.
- **Docs:** docs/05 § Client State Machine for Token Refresh and docs/11 §2.6 state the new rule; docs/07 names it as a limit on Cloudflare rules.

The full table of answers is in `design.md` D2.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-auth-signin`: MODIFY "Ktor HTTP client attaches Bearer token and handles 401 refresh" and "Proactive preemptive token refresh on app resume within the expiry window": which refresh answers end the session, and which are retried and keep it.
- `mobile-chat`: MODIFY "Reconnect resyncs via REST and realtime failure degrades to REST-only": the pause between reconnects grows and resets.
- `auth-session`: ADD "A refused refresh is recognisable as the server's own answer": the status and body contract the app keys on.

## Impact

- **Mobile:** `auth/TokenRefresher.kt`, the retry guard in `network/HttpClientFactory.kt` and the reconnect loop in `screens/chat/ChatThreadViewModel.kt`. New tests in `TokenRefresherTest`, `AuthApiClientTest`, `ProactiveTokenRefreshTriggerTest`, `SettingsLogoutViewModelTest` and `ChatThreadViewModelTest`.
- **Mobile test stubs:** the terminal-`401` tests of the Nearby, Following, Global, search, username, profile-posts and appeal layers stub our server with an empty `401`. Our server never sends that, so the stubs get its real body; what the tests assert does not change.
- **Other specs:** five mobile specs have scenarios where the refresh, or the request retried after it, "responds 401" and the session ends. They stay as they are: `mobile-auth-signin` now says that such an answer carries our error body.
- **Backend:** tests (`SignInFlowTest`) and one comment (`AuthRoutes.kt`).
- **Admin:** none.
- **Docs:** docs/05, docs/07, docs/11.
- No migration, wire change, new string, dependency or UI change.
