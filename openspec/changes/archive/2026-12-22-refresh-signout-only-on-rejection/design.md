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
- A server-side grace for a refresh whose answer was lost twice (#676).
- A new message for this state. A failed refresh already surfaces as the screen's network error with its retry.

## Decisions

### D1: A refusal is `401`/`403` plus our error body

`TokenRefresher` treats an answer as our server's refusal when the status is `401` or `403` and the body decodes to the existing `BackendErrorBody` with an `error.code` that is a non-empty JSON string. Everything else is not a refusal.

The code is read by decoding into `ErrorEnvelope(val code: String)` with the shared client's strict JSON. It is never read through a call that turns a number into text (such as `jsonPrimitive.content`), because Google's front end answers `{"error":{"code":403,"message":"…"}}`. A test uses exactly that body.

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
| `401`/`403` with an empty body, HTML, JSON without `error.code`, or a `code` that is a number or an empty string | not our server | No | retry once, then throw |
| Any other `4xx`, or a `3xx` | not our server | No | retry once, then throw |
| No answer (timeout, connection lost) | – | No (unchanged) | retry once, then throw |
| `2xx` whose body is not a token pair | not our server | No (unchanged) | retry once, then throw (today: throw without a retry) |
| No refresh token stored | – | **Yes** (unchanged) | sign-in, no `POST` |

And the `401` on a request that is retried after a *successful* refresh (D4):

| Answer to the retried request | Ends the session? | Then |
|---|---|---|
| `401` with our body | **Yes** (unchanged, #595) | sign-in |
| `401` without our body | No | the request fails as a network error |

**Nobody is stuck with a dead token.** A token is dead when it is unknown, revoked, expired, replayed, or belongs to a deleted or banned account. For each of those our server answers one of the first four rows, as soon as one refresh reaches it. The refresh is tried again on every request that gets a `401` and on every app resume inside the expiry window, so the user leaves the network error at the first refresh that reaches our server: signed in again if the session is alive, at sign-in if it is dead.

In three cases our server can be reachable and still never judge the token: the route is missing (`404`), the server cannot read the request (`400`), or a proxy rule blocks only the refresh path. Then a dead token shows a network error until the cause is fixed, or until the user taps "Keluar" and signs in again. Logout wipes the device even when the server call fails, so it is always a way out. A refresh still in flight cannot undo it (D6). All three are faults on our side. The `auth-session` spec forbids the second one for as long as installed apps send today's body; the other two are deploy or configuration mistakes.

**`invalid_request` keeps the session.** The server did not look at the token, so this is not a rejection of the session. The app always sends the same well-formed body, so this answer means a server bug or an incompatible server. Keeping the session lets every user recover once the server is fixed; ending it would sign everyone out at once.

### D3: Every non-refusal takes the existing `5xx` path

`postRefresh` already turns a `5xx` into an `IOException`, and `performRefresh` retries that once. `postRefresh` now returns only a decoded token pair or "refused"; a `429` throws as today, and everything else is an `IOException`. There is no new outcome type, no new retry and no change to the single-flight: followers get the leader's exception, as they do for a `5xx`.

A `2xx` that is not a token pair joins the retried failures, because a proxy page in place of our `200` also means that the token was rotated and the answer lost.

The `IOException` carries only the HTTP status. A decoding error is not its cause, because kotlinx quotes the body in the message, and a refresh body holds tokens.

The immediate retry is also right for these answers, for #673's reason. A proxy may block the *answer* after our server has rotated the token; a retry inside the server's 30 s overlap still gets a new pair, and a later one would be reuse.

*Alternative: throw without a retry, like `429`.* Rejected: it adds a second kind of transient failure and gives up the overlap window.

### D4: The `401` after a successful refresh follows the same rule

The shared client's guard (#595) ends the session when a request still gets `401` with a token that was just refreshed. Today it looks at the status only. A proxy rule can match the request's path and not the refresh path: proxy `401`, refresh `200`, proxy `401`, signed out. That breaks the decided rule, so the guard uses the same test as D1.

Without our body, the guard throws an `IOException` instead of returning the `401`. Every repository maps a returned `401` to its "session expired" placeholder, and without an invalidation nothing would move the user off it (the #595 bug). As an exception it becomes the normal network error with a "Coba lagi" button.

`HttpRequestRetry` wraps the guard and reruns a `GET` on any exception, so the guard's exception is left out of that retry. A rerun would refresh again, successfully: each one rotates the token and writes a `refresh_tokens` row and a login event on our server. A fault in the network must not create that work. One failing `GET` gives one refresh, as today.

Every `401` that our server sends to a bearer token carries the body: all three auth providers answer through `respondAuthChallenge` (`AuthPlugin.kt`), which always sets `error.code`. A search also finds many empty `call.respond(HttpStatusCode.Unauthorized)` in the route files. They do not contradict this: each is the fallback for a missing principal inside an `authenticate` block, and the challenge answers before the handler can run. If one ever did run, the app would keep the session and show a network error, which the decided rule accepts.

*Alternative: leave the guard alone.* Rejected: it would be the one exception to the decided rule, for the price of one condition.

### D5: No tight retry

This change adds no loop. The bounds are the ones a `5xx` has today:
- One refresh round sends at most two `POST`s.
- A `GET` whose refresh fails runs three times with exponential delay (`HttpRequestRetry`), so at most three rounds; other methods run once.
- A `GET` that gets a proxy's `401` after a successful refresh (D4) runs once: one round, one `POST`.
- Parallel requests do not share a *failed* round: Ktor's bearer plugin queues them, and each waiting request then starts its own. A screen with N parallel `GET`s sends at most 6 × N `POST`s, then stops until the user acts or the app resumes.
- The only screen that keeps trying by itself is an open chat.

**An open chat.** `ChatThreadViewModel` loops while its realtime connection is down: reload the first page, reconnect (which asks for a realtime token), pause. A chat whose connection is up does not loop. The pause was a fixed 3 s. Two cases reach our server, and with a fixed pause they cost:
- A proxy answers `401` to both the history and the realtime token but lets the refresh through: two refreshes per turn, so at most about 40 a minute, under the limit of 60 a minute per IP.
- The refresh reaches our server but its answer is useless to the app (a `400`, or a rule that rewrites our `401`): both `GET`s run three rounds of two `POST`s, so 12 per turn of about 9 to 13 s, 55 to 80 a minute. That can use up the limit for everyone behind the same IP: they keep their sessions but cannot refresh until the fault is fixed. A `5xx` already does this today.

Until now the first such answer signed the user out, which ended the loop, so both repeats are new. The pause therefore doubles after every turn, from 3 s up to 60 s. In the first case the loop then costs at most 10 refreshes in the first minute and 2 a minute after that. In the second it costs at most 60 `POST`s in the first minute (48 when a turn takes 6 s or more, as it does with the retries) and about 11 a minute after that. Opening the chat also reads the partner once, which adds one refresh in the first case and 6 `POST`s in the second.

A realtime message sets the pause back to 3 s. It is the only proof of a working connection that the loop can see: `subscribe` returns before the server confirms the join, and supabase-kt repairs a dropped socket itself without ending the flow. A quiet connection that works never comes back to the pause. If its first message in a long time cannot be read, the reconnect after it can still wait the grown pause; the history reload then brings that message.

The price: after a long fault an open chat can take up to 60 s to go live again. Sending and pull-to-refresh work during that time, and opening the chat again starts at 3 s.

If these `POST`s reach our server, its per-minute limit answers `429`, which keeps the session.

### D6: A late answer never touches a newer session

A logout and a sign-in write the token store without waiting for a refresh in flight. Until now the late answer won: a `200` wrote the rotated pair after "Keluar" and signed the user back in at the next start, and a refusal of the old token cleared the session of the account that had signed in meanwhile. The retry now applies to more answers, so a refresh is in flight for longer. `performRefresh` therefore reads the store again after the answer, and drops the answer when the refresh token it sent is no longer there. `invalidateRejected` already does the same for the access token (#595).

A small gap stays between that read and the write. Closing it needs the logout and the sign-in to take the refresher's lock, which is a larger change for a window of milliseconds.

The platform stores answer `null` both for "no pair" and for "cannot be read just now". Taking the second for a logout would drop a rotated pair, and the next refresh would replay a used token. So a `null` is read once more, here and at the start of a refresh.

One rare case stays, and it was worse before: the user logs out during a slow refresh, signs in again before it ends, and the first request of the new session still carries the old access token that Ktor cached. Ktor gives that request its original `401`, so the screen shows the "session expired" placeholder although the new session is valid. The new pair is kept, and a restart of the app shows the feed. Until now the old answer ended or replaced the new session.

## Standards conformance

Builds on docs/11 §2.6 (one shared `HttpClient`, single-flight refresh, session invalidation only in `auth/TokenRefresher.kt`). It reuses the existing `BackendErrorBody`. No new pattern. docs/11 §2.6 registers the refresh retry as an exception "in transit or with a `5xx`"; that wording is widened in this change. The one state holder it touches, `ChatThreadViewModel`, keeps its shape: only the pause in its reconnect loop changes. Navigation is untouched.

## Risks / Trade-offs

- **A future backend change refuses the refresh without the error body, and the app no longer signs out.** → The `auth-session` requirement forbids it, and `SignInFlowTest` checks status, content type and body for each code.
- **A future backend change uses `401`/`403` on this route for something that is not a refusal, and every installed app signs out.** → No test can catch a code that does not exist yet. The requirement forbids it, and a comment on the refresh handler says so where the change would be made.
- **A Cloudflare rule rewrites our `401`/`403` answers, so a dead session never ends, or answers with our body shape, so everyone is signed out.** → The `auth-session` requirement and docs/07 forbid both.
- **A block in front of the refresh route shows as a network error, not as a sign-out.** → Intended. Logout still works on the device.
- **Reuse detection can come later in one more case.** If the first `POST` rotates the token and its answer is lost, and the retry is blocked by a proxy, the old token is kept and replayed later. The server then sees reuse: it revokes the token family and logs a false `security.token_reuse_detected`. Today the user is signed out at once instead. → The user ends at sign-in either way. This is the known limit of #676, now reachable through a proxy `4xx` as well as a `5xx`.

## Migration Plan

App-only behavior; ships with the next build. Older builds keep the old behavior. Rollback is a revert.

## Open Questions

None. The coordinating session agreed on 2026-12-22 that an unknown code on `401`/`403` ends the session, that `invalid_request` keeps it, and that `error.code` must be a non-empty string. D4 applies the operator's rule as decided and is reported to it with the proposal review.
