## Why

When a token refresh fails, the mobile app signs the user out on every non-success answer except a `429` or a `5xx`. That includes answers that say nothing about the session: a Cloudflare `403`, a proxy `408`, a `404` from a misroute, a redirect. Each one clears the token pair and shows "Sesi kamu berakhir" to a user whose session is fine. This is GitHub issue [#677](https://github.com/aditrioka/nearyou-id/issues/677), the same flaw #673 fixed for `5xx`.

Operator decision (2026-12-18): sign out only when our own server rejects the session. Any other error is retried and the session is kept.

## What Changes

- **`TokenRefresher` (mobile):** a refresh answer ends the session only when it is a `401` or `403` that carries our server's error body (`{"error":{"code":"…"}}`). That covers the four codes the server sends today (`refresh_token_invalid`, `token_reuse_detected`, `token_revoked`, `account_banned`) and any code added later.
- Every other non-success answer (a `3xx`, any other `4xx`, or a `401`/`403` without that body) is treated like a `5xx` is today: the refresh `POST` is retried once, immediately; if that fails too, the refresh throws, the token pair is kept, and the next request or app resume tries again.
- **Unchanged:** a `5xx`, a failure in transit and a `429`; a missing refresh token (still a sign-out); and a `401` on a request retried after a successful refresh (still a sign-out, #595).
- **Backend: no code change.** The `auth-session` spec gains a requirement that writes down what the app now relies on: `POST /api/v1/auth/refresh` refuses a session only with a `401`/`403` that carries the error body, and uses no `401`/`403` for anything else. A backend test pins each code.
- **Docs:** docs/05 § Client State Machine for Token Refresh and docs/11 §2.6 state the new rule.

The full table of answers is in `design.md` D2.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-auth-signin`: MODIFY "Ktor HTTP client attaches Bearer token and handles 401 refresh" and "Proactive preemptive token refresh on app resume within the expiry window": which refresh answers end the session, and which are retried and keep it.
- `auth-session`: ADD "A refused refresh is recognisable as the server's own answer": the status and body contract the app keys on.

## Impact

- **Mobile:** `auth/TokenRefresher.kt`. Tests: `TokenRefresherTest`, `AuthApiClientTest`, `ProactiveTokenRefreshTriggerTest`, `SearchRepositoryTest` (its refresh stub answered an empty `401`, which is no longer a refusal).
- **Backend:** tests only (`SignInFlowTest`).
- **Admin:** none.
- **Docs:** docs/05, docs/11.
- No migration, wire change, new string, dependency or UI change.
