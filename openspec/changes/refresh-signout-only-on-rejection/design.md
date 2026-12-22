## Context

Every authenticated request goes through one shared `HttpClient`. Its bearer plugin (the reactive path, on a `401`) and `ProactiveTokenRefreshTrigger` (the proactive path, on app resume) both call `TokenRefresher.refresh`, which single-flights them: one leader posts, followers reuse its outcome. So the decision "does this answer end the session?" already lives in one place, `TokenRefresher`, and both paths get the same result.

Today that decision is negative: anything that is not a `2xx`, `429` or `5xx` ends the session. Staging and production sit behind Cloudflare and Google's front end, and both can answer a request before it reaches our server.

What those answers look like:
- Our server: every refusal from the refresh route is `ApiError`, `{"error":{"code":"<string>","message":"…"}}`, as `application/json`.
- Cloudflare: HTML by default. The app sends `Accept: application/json`, so a Cloudflare-generated error can also be JSON ([error responses](https://developers.cloudflare.com/fundamentals/reference/error-responses/), checked 2026-12-22). Its fields are top-level (`title`, `status`, `error_code`, …); there is no `error` object.
- Google's front end: an HTML page. Google's JSON APIs use `{"error":{"code":403,…}}`, where `code` is a number.

**Cross-layer scope (docs/12):** mobile (behavior), backend (spec text and tests; the wire is unchanged). Admin is not involved. No layer is deferred.

## Goals / Non-Goals

**Goals:**
- End the session only when our own server refuses it.
- Never leave a user with a dead token in an endless network error.
- The same result on the reactive path, the proactive path, and for every single-flight follower.
- Keep the `429`, `5xx` and in-transit behavior exactly as it is.

**Non-Goals:**
- The `401` on a request retried after a *successful* refresh (#595) stays terminal whatever its body is. Our server has just answered the refresh through the same proxies, so a `401` right after it comes from our server too.
- A server-side grace for a refresh whose answer was lost twice (#676).
- A new message for this state. A failed refresh already surfaces as the screen's network error with its retry.

## Decisions

### D1: A refusal is `401`/`403` plus our error body

`TokenRefresher` treats an answer as our server's refusal when the status is `401` or `403` and the body decodes to the existing `BackendErrorBody` with a non-null `error` (whose `code` is a JSON string). Everything else is not a refusal.

The status says "refused"; the body says "by our server". Neither is enough alone: a proxy can send `401`/`403`, and our server also uses the body for errors that say nothing about the session (`invalid_request`).

*Alternative, a list of the four codes (issue #677, option 1).* It gives the same result for every code that exists today. It differs only for a code this app version does not know. With a list, a code added to the server later would leave older app versions with a dead token and a network error forever, which is the outcome this change must avoid. With D1 they are signed out, and the sign-in screen shows the reason. The cost is that the server must not use `401`/`403` on this route for anything else, so the `auth-session` spec now says that and a test pins it.

*Alternative, status only (`401` ends the session).* Rejected: a `401` from a proxy is exactly the case to survive.

### D2: What every answer does

| Answer to `POST /api/v1/auth/refresh` | Comes from | Ends the session? | Then |
|---|---|---|---|
| `401 refresh_token_invalid` | our server: token unknown, revoked or expired | **Yes** | sign-in |
| `401 token_reuse_detected` | our server: a used token replayed after 30 s | **Yes** | sign-in |
| `401 token_revoked` | our server: account deleted or gone | **Yes** | sign-in |
| `403 account_banned` | our server: banned or suspended | **Yes** | sign-in, which shows the ban |
| `401`/`403` with our body and a code this app does not know | our server, newer than the app | **Yes** | sign-in |
| `400 invalid_request` | our server could not read the request | No | retry once, then throw |
| `413 payload_too_large` | our server's body limit (64 KiB; a refresh body is under 100 bytes) | No | retry once, then throw |
| `404`/`405` with an empty body | our server without the route (a bad deploy) | No | retry once, then throw |
| `500 internal_error`, any other `5xx` | our server or a proxy | No (unchanged) | retry once, then throw |
| `429 rate_limited`, or any `429` | our server or Cloudflare | No (unchanged) | throw, no retry |
| `401`/`403` with an empty body, HTML, JSON without `error`, or a non-string `code` | not our server | No | retry once, then throw |
| Any other `4xx`, or a `3xx` | not our server | No | retry once, then throw |
| No answer (timeout, connection lost) | – | No (unchanged) | retry once, then throw |
| `2xx` with an unreadable body | not our server | No (unchanged) | throw, no retry |
| No refresh token stored | – | **Yes** (unchanged) | sign-in, no `POST` |

**Nobody is stuck with a dead token.** A token is dead when it is unknown, revoked, expired, replayed, or belongs to a deleted or banned account. For each of those our server answers one of the first four rows, as soon as one refresh reaches it. The refresh is tried again on every request that gets a `401` and on every app resume inside the expiry window, so the user leaves the network error at the first refresh that reaches our server: signed in again if the session is alive, at sign-in if it is dead. While nothing reaches our server, sign-in would not work either.

**`invalid_request` keeps the session.** The server did not look at the token, so this is not a rejection of the session. The app always sends the same well-formed body, so this answer means a server bug or an incompatible server. Keeping the session lets every user recover once the server is fixed; ending it would sign everyone out at once. The user can still sign out by hand: logout wipes the device even when the server call fails.

### D3: Every non-refusal takes the existing `5xx` path

`postRefresh` already turns a `5xx` into an `IOException`, and `performRefresh` retries that once. The condition widens from "`5xx`" to "not a success, not a `429`, not a refusal". There is no new outcome type, no new retry and no change to the single-flight: followers get the leader's exception, as they do for a `5xx`.

The immediate retry is also right for these answers, for #673's reason. A proxy may block the *answer* after our server has rotated the token; a retry inside the server's 30 s overlap still gets a new pair, and a later one would be reuse.

*Alternative: throw without a retry, like `429`.* Rejected: it adds a second kind of transient failure and gives up the overlap window.

## Standards conformance

Builds on docs/11 §2.6 (one shared `HttpClient`, single-flight refresh, session invalidation only in `auth/TokenRefresher.kt`). It reuses the existing `BackendErrorBody`. No new pattern. docs/11 §2.6 registers the refresh retry as an exception "in transit or with a `5xx`"; that wording is widened in this change. State holders and navigation are untouched.

## Risks / Trade-offs

- **A future backend change refuses the refresh without the error body, and the app no longer signs out.** → The `auth-session` requirement forbids it, and `SignInFlowTest` checks status, content type and body for each code.
- **A future backend change uses `401`/`403` on this route for something that is not a refusal, and users are signed out.** → Same requirement, same test.
- **A permanent block in front of the refresh route (a wrong Cloudflare rule) shows as a network error, not as a sign-out.** → Intended: signing out would not help, because sign-in goes through the same proxy. Logout still works on the device.
- **More refresh calls while the problem lasts.** A failing `GET` runs three times (`HttpRequestRetry`), each with one refresh round of at most two `POST`s, as for a `5xx` today. → The single-flight shares a round between requests; if they reach our server, its per-minute limit answers `429`, which keeps the session.

## Migration Plan

App-only behavior; ships with the next build. Older builds keep the old behavior. Rollback is a revert.

## Open Questions

None blocking. The two judgement calls (an unknown code on `401`/`403` ends the session; `invalid_request` keeps it) were sent to the coordinating session on 2026-12-22 with these recommendations.
