## Context

Every authenticated mobile request goes through the one shared `HttpClient` from `HttpClientFactory.create`. Its `Auth { bearer }` provider delegates `refreshTokens` to the single-flight `TokenRefresher`. When a refresh is **rejected**, `TokenRefresher` calls `SessionInvalidator.invalidate()`, which:

- clears the store;
- clears the Sentry user;
- signals the app-root `SessionExpiryEffect`, which re-routes to sign-in, captures the return destination and unbinds the RevenueCat identity.

Ktor 3.4.3's `Auth` send hook (`io.ktor.client.plugins.auth.Auth`, read from the 3.4.3 sources) runs one loop per provider:

1. On a `401`, it calls `refreshTokenIfNeeded`. When another request already rotated the token, it skips the refresh.
2. It re-sends the request through `executeWithNewToken`, which re-adds the provider's current token and tags the retry with the `AuthCircuitBreaker` attribute.
3. It removes the provider from the candidates. With one bearer provider, a second `401` exits the loop and returns that call to the caller.

So when the refresh **succeeds** and the retry still `401`s, the caller gets a plain `401`. Nobody invalidates, and #595 strands the screens. The backend answers a rejected access token with `401` (`AuthPlugin.respondAuthChallenge`; banned and suspended accounts get `403`). The refresh endpoint 401s a deleted account and 403s a banned one. A retry `401` therefore means a race or server-side state change between the refresh and the retry, such as a deletion, a `token_version` bump or a stale token-version cache. In every such case the session is unusable.

PR #587 closed the appeal screen's own case locally: `AppealRepository` invalidates on a session-read `401`. That is a second invalidation path, the patchwork docs/11 § Pattern Registry forbids.

**Cross-layer scope (docs/12):** mobile only.
- Backend: no change. It already returns the `401` this fix reacts to; no wire, migration or string change.
- Admin: not involved, since the change is client-side session handling.
- No layer is deferred.

## Goals / Non-Goals

**Goals:**
- A `401` on the retry after a successful refresh invalidates the session through the canonical `SessionInvalidator` path, for every caller, from one place.
- Exactly one invalidation for a burst of concurrent rejected retries.
- Never end a newer session because of a stale request's rejection.
- Leave the existing paths byte-for-byte in behavior:
  - a failed refresh still invalidates once, in `TokenRefresher`;
  - a `429` or transport failure on the refresh does not log out;
  - `401` → refresh → `200` does not invalidate.
- Remove the appeal-local workaround.

**Non-Goals:**
- Changing how screens map a terminal `401`; they keep their redirect placeholder for the brief pre-re-route frame.
- Requests that 401 **after** an invalidation are out of scope. They hit the existing `TokenRefresher` "no refresh token → invalidate" path. This is pre-existing behavior shared with the failed-refresh path, and this change does not alter it.
- The bearer plugin's cached tokens after invalidation. The next session already drops them ("A new session drops the shared client's cached bearer tokens").

## Decisions

### D1 — One client plugin wrapping the `Auth` send hook, installed before `Auth`

A tiny `createClientPlugin("TerminalUnauthorized") { on(Send) { … } }` in `HttpClientFactory.create` proceeds the request, inspects the **final** call, and returns it unchanged. `HttpSend` builds its interceptor chain from `interceptors.reversed()`, so the **first-installed** send interceptor is outermost. The guard is installed immediately before `install(Auth)`, which means it sees what `Auth` returns after its refresh/retry loop. The order is a readability choice, not a correctness one: D2's `AuthCircuitBreaker` condition is what skips the pre-retry `401`, so the guard would behave the same nested inside `Auth`. The tests pin the behavior: the guard fires on a retry `401` and stays silent on `401` → refresh → `200`.

Alternatives considered:
- *Per repository / per screen* (the #587 shape). Rejected: nine call sites, and each new feature would have to remember it. This is the patchwork the issue exists to remove.
- *Inside `refreshTokens`*. Rejected: Ktor never calls it for the second `401`, because the provider has already left the candidate set.
- *`client.plugin(HttpSend).intercept { }` after construction*. Rejected: it is wired after construction, away from the `Auth` block it pairs with, and as the innermost interceptor it sees every intermediate call. A named plugin installed next to `Auth` keeps the pairing visible.
- *`HttpResponseValidator`*. Rejected: it also runs on intermediate calls, and its order relative to `Auth` is an internal detail.

### D2 — "Post-refresh retry" = final `401` + `AuthCircuitBreaker` + an `Authorization` bearer

The guard acts only when all three hold on the final call:
1. the status is `401`;
2. `call.request.attributes` contains `AuthCircuitBreaker`;
3. the request carried an `Authorization: Bearer <token>` header.

Ktor sets condition 2 on every retry made by `executeWithNewToken`. It also sets it on the refresh POST that `TokenRefresher` tags. The bearer provider suppresses the header on that tagged POST, so condition 3 excludes the refresh POST, which `TokenRefresher` already handles. The `401` that `Auth` returns **without** a retry is always a failed refresh: `refreshTokenIfNeeded` returned `false`, and `TokenRefresher` has already invalidated. That call carries no circuit-breaker tag, so the guard never double-invalidates it. A request sent with no token (signed out, sign-in POST) carries no bearer header, so the guard ignores it.

*Alternative:* compare the bearer with the store without the circuit-breaker condition. Rejected: if a future Ktor returned a `401` without attempting a refresh, the app would log the user out without trying. Requiring the retry tag keeps "never log out without a refresh attempt".

### D3 — `TokenRefresher.invalidateRejected(accessToken)`: single-flight and current-token-only

The new member `invalidateRejected(rejectedAccessToken)` runs under the same `Mutex` that guards `inFlight`:
1. If a refresh is **active**, release the lock, await that refresh's deferred (any outcome), and re-check.
2. Otherwise, call `SessionInvalidator.invalidate()` only if `tokenStore.read()?.accessToken == rejectedAccessToken`. The check-then-invalidate holds the mutex, and a refresh leader must take the mutex to start. So no refresh can interleave between the check and the clear.

Consequences:
- **Exactly once.** The first rejected retry clears the store. Each concurrent one then reads `null` and does nothing.
- **Superseded token.** When a newer refresh or a new sign-in has rotated the pair, the store no longer matches, and the newer session survives.
- **In-flight refresh.** Its outcome decides first:
  - it rotates → no match → no invalidation;
  - it is rejected → it invalidated already → no match;
  - it hits a transport failure or `429` → the store is unchanged → the retry `401` stands → invalidate.
- A completed-but-not-yet-cleared deferred (between the leader's `complete` and its `finally`) counts as not in flight (`isActive == false`). That avoids a lost invalidation.
- Cancellation of the caller rethrows; a failed refresh outcome is swallowed and re-checked. A caller cancelled while it waits (screen popped) drops that one rejection; the store keeps the rejected token until the next authed request `401`s, whose refresh the server then rejects, which invalidates. Holding a cancelled caller for up to the refresh timeout is not worth closing that window.

*Alternatives:*
- *Call `SessionInvalidator.invalidate()` straight from the guard.* Rejected: N invalidations for N concurrent requests, and it can clear a session the user signed into meanwhile.
- *A separate de-dupe flag.* Rejected: a second piece of state next to the store that would need resetting on every sign-in. The store **is** the session, so comparing against it needs no reset.

### D4 — Remove the appeal-local invalidation

`AppealRepository.status` keeps mapping the session-read `401` to `SessionExpired(viaSession = true)`, but no longer invalidates, and its `sessionInvalidator` constructor dependency is dropped. The production session client is always the shared one, so the D1 guard (retry `401`) or `TokenRefresher` (failed refresh) has already invalidated by the time the `401` reaches the repository. The repository-level test that drove a bare, plugin-less `401` and asserted the repository cleared the store is replaced: the same input now asserts the repository does **not** invalidate. The shared-client tests keep asserting the end-to-end invalidation.

A source guard (`SessionInvalidationSourceGuardTest`) pins the rule that only `auth/TokenRefresher.kt` calls `SessionInvalidator.invalidate()`, so a per-feature path cannot creep back.

## Standards conformance

Builds on docs/11 §2.6 "Data layer (mobile)": one shared `HttpClient` from `HttpClientFactory` (Auth bearer plugin + single-flight refresh via `TokenRefresher`), with repositories delegating token and session concerns to the auth layer. The change consolidates terminal-`401` invalidation into that shared layer, and removes the one per-feature deviation (#587's `AppealRepository` path). docs/11 §2.6 gains one clause naming the shared client as the sole owner of session invalidation. That is an amendment of the existing pattern, not a new one. State holder (§2.2) and navigation (§2.3) are untouched: `SessionExpiryEffect` already re-routes on the signal.

## Risks / Trade-offs

- **The circuit-breaker tag on the retry is a Ktor implementation detail.** → Commented, `ponytail:`-marked, and pinned by tests (refresh `200` + retry `401` → invalidated; refresh `200` + retry `200` → not). A Ktor bump that changes it fails those tests rather than silently regressing.
- **The guard holds the refresh mutex while it clears the store.** → `invalidate()` does local I/O only: a store clear, the crash-reporter clear and a `trySend`. It makes no network call, so a refresh leader waits at most for one local write. The RevenueCat unbind stays in `SessionExpiryEffect`, outside the critical section.
- **A retry rejected for a token that a concurrent rotation superseded leaves that one caller on its redirect placeholder.** → The next request uses the new token. This is the correct trade-off: it is the price of never ending a live session on a stale signal.
- **A transport failure on an in-flight refresh is followed by a logout of a session the server already rejected.** → Correct: the retry `401` was definitive for the stored token.

## Migration Plan

Client-only, with no data or wire change. It ships with the next app build. Rollback is a revert of the PR.

## Open Questions

None.
