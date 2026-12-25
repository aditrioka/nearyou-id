# Auth — Session

## Purpose

Defines the refresh-token storage shape, rotation logic with a 30-second overlap window, family revocation on reuse detection, and the logout / logout-all behaviors.

See `docs/05-Implementation.md § Session Management` for background, including the revocation-latency table.
## Requirements
### Requirement: Refresh-token storage shape

Refresh tokens SHALL be persisted in the `refresh_tokens` table with one row per issuance. Each row MUST hold `id`, `family_id`, `user_id`, `token_hash` (SHA-256 of the raw token bytes), `created_at`, `expires_at`, and nullable `used_at` / `last_used_at` / `revoked_at`. The raw token MUST NOT be persisted.

#### Scenario: Token hashed at rest
- **WHEN** a refresh token is issued and inserted
- **THEN** the row's `token_hash` equals SHA-256(raw token bytes) and the raw token does not appear in any other column

#### Scenario: TTL is 30 days
- **WHEN** a refresh token is issued at time `t`
- **THEN** the row's `expires_at` equals `t + 30 days` (with second-level tolerance)

### Requirement: Rotation with 30-second overlap

`POST /api/v1/auth/refresh` SHALL accept a refresh token, mark it `used_at = NOW()`, and issue a new refresh token with the same `family_id` plus a new access token. A token that has already been used MAY be presented again within a 30-second overlap window without triggering reuse detection.

#### Scenario: First rotation succeeds
- **WHEN** a valid unused refresh token is presented
- **THEN** the response is HTTP 200 with new `access_token` and `refresh_token`, and the old row's `used_at` is set

#### Scenario: Re-presented within overlap
- **WHEN** the same refresh token is presented again ≤ 30 seconds after first use
- **THEN** rotation succeeds (idempotent for the overlap window)

### Requirement: Reuse detection revokes the family

When a refresh token is presented after the 30-second overlap has elapsed AND the row's `used_at` is non-null, the server SHALL: (a) mark every row sharing the same `family_id` as `revoked_at = NOW()`, (b) increment `users.token_version` for the owning user, (c) respond HTTP 401 with code `token_reuse_detected`, and (d) log one WARN line `event=security.token_reuse_detected` with `user_id` (the token's owner), `family_id`, `ip_hash` (the client IP as its rate-limit hash `rateLimitIpHash`, never the raw IP) and `user_agent` (quoted; control characters, quotes and backslashes stripped; at most 200 characters), and never any token material (#673, per `docs/05-Implementation.md` § Rotation Logic).

#### Scenario: Reuse outside overlap
- **WHEN** a refresh token is re-presented > 30 seconds after first use
- **THEN** the response is HTTP 401 code `token_reuse_detected`, every row in the same `family_id` has `revoked_at` set, and `users.token_version` has incremented by 1

#### Scenario: Reuse is logged without token material
- **GIVEN** a refresh token re-presented > 30 seconds after first use, with a `User-Agent` carrying a tab, a quote, a backslash and more than 200 characters
- **WHEN** the server detects the reuse
- **THEN** exactly one WARN line `event=security.token_reuse_detected` is logged, carrying the owner's `user_id`, the `family_id`, a 16-hex `ip_hash` and the sanitised, truncated `user_agent` as its last field, AND the line contains neither the refresh token nor its hash

#### Scenario: A replay inside the overlap is not logged as reuse
- **WHEN** a refresh token is re-presented within 30 seconds of first use
- **THEN** the response is HTTP 200 AND no `event=security.token_reuse_detected` line is logged

### Requirement: Logout endpoints

`POST /api/v1/auth/logout` (authenticated, accepts a refresh token in the body) SHALL revoke that single refresh token. A refresh token whose `used_at` is more than the 30-second overlap window in the past SHALL be left unrevoked: it can no longer rotate, and leaving it unrevoked keeps reuse detection armed, so a later replay still revokes the family and increments `users.token_version`. It also keeps the admin dashboard's token-reuse count exact, because only reuse detection then revokes a used row. The request body MAY additionally carry an optional `fcm_token` field; when present, the endpoint SHALL delete the caller's `user_fcm_tokens` row(s) matching `(user_id, token)` — regardless of whether the supplied refresh token was found or still valid (an already-rotated refresh token MUST still stop pushes to the device). `POST /api/v1/auth/logout-all` (authenticated) SHALL, in a single database transaction: delete every refresh token for the calling user, increment `users.token_version`, AND delete every `user_fcm_tokens` row for the calling user.

#### Scenario: Single-device logout
- **WHEN** a user calls `POST /api/v1/auth/logout` with a valid refresh token
- **THEN** that token's row is `revoked_at`-stamped, but other tokens for the same user remain active

#### Scenario: Single-device logout deletes the supplied FCM token row
- **GIVEN** a user with a `user_fcm_tokens` row for token `T` (and another row for token `U`)
- **WHEN** the user calls `POST /api/v1/auth/logout` with a valid refresh token and `fcm_token = T`
- **THEN** the row for `T` is deleted AND the row for `U` remains

#### Scenario: FCM row deleted even when the refresh token is stale
- **GIVEN** a user whose supplied refresh token has already been rotated away (not found by hash)
- **WHEN** the user calls `POST /api/v1/auth/logout` with that stale refresh token and `fcm_token = T`
- **THEN** the response is HTTP 204 AND the caller's `user_fcm_tokens` row for `T` is deleted

#### Scenario: Logout without fcm_token deletes no FCM rows
- **WHEN** a user calls `POST /api/v1/auth/logout` with a valid refresh token and no `fcm_token` field
- **THEN** the refresh token is revoked AND the user's `user_fcm_tokens` rows are unchanged

#### Scenario: Global logout
- **WHEN** a user calls `POST /api/v1/auth/logout-all`
- **THEN** every `refresh_tokens` row for that user is deleted AND `users.token_version` increments by 1 AND every `user_fcm_tokens` row for that user is deleted

#### Scenario: Single-device logout does not bump token_version (deliberate deferral)
- **WHEN** a user calls `POST /api/v1/auth/logout` (with or without `fcm_token`)
- **THEN** `users.token_version` is unchanged — the device's unexpired access token lives until natural expiry (≤ access-token TTL); immediate all-session invalidation remains `logout-all`'s job

#### Scenario: Logout revokes a token used inside the overlap window
- **GIVEN** a refresh token that was rotated less than 30 seconds ago
- **WHEN** the user calls `POST /api/v1/auth/logout` with that token
- **THEN** that token's row is `revoked_at`-stamped AND `users.token_version` is unchanged

#### Scenario: Logout leaves a token used past the overlap window, and a replay still trips reuse detection
- **GIVEN** a refresh token that was rotated more than 30 seconds ago
- **WHEN** the user calls `POST /api/v1/auth/logout` with that token
- **THEN** the response is HTTP 204 AND no `refresh_tokens` row of that family is revoked AND the admin dashboard's token-reuse count is unchanged
- **WHEN** that token is later presented to `POST /api/v1/auth/refresh`
- **THEN** the response is HTTP 401 `token_reuse_detected`, every row of the family is revoked, and `users.token_version` increments by 1

### Requirement: Token-version increment kicks all sessions

Any operation that increments `users.token_version` SHALL invalidate every previously-issued access token for that user no later than the next request (because the access-token middleware checks the version against the DB on every call).

#### Scenario: Version bump invalidates outstanding access token
- **WHEN** a user with an unexpired access token is the subject of a `token_version` increment
- **THEN** the next request bearing that access token receives HTTP 401 code `token_revoked`

### Requirement: Refresh denies a banned or soft-deleted account

`POST /api/v1/auth/refresh` SHALL re-load the token owner's current account state and SHALL NOT issue a new access token when that account is in a session-terminating state — mirroring the per-request `AuthPlugin` account-state gate so a refresh cannot mint a fresh access token for an account that every authenticated route would already 403. Specifically, after the presented refresh token is validated, when the owning user is:
- soft-deleted (`deleted_at IS NOT NULL`) → the response SHALL be HTTP 401 with code `token_revoked` and no new access token;
- banned (`is_banned = TRUE`, covering both a permanent ban with `suspended_until IS NULL` and an active time-bound suspension) → the response SHALL be HTTP 403 with code `account_banned` and no new access token. The body SHALL be the one the banned sign-in returns (`auth-signin` § "Banned user blocked at sign-in"): the error envelope, a limited-scope `appeal_token`, and `suspended_until` for a suspension. The mobile app shows the reason and the appeal entry from it (`mobile-auth-signin`).

This closes the gap whereby a permanently-banned user — whose ban (mirroring the shipped suspend / report-queue ban) bumps no `token_version` and deletes no refresh token — could otherwise rotate a fresh ~15-minute access token repeatedly until the 30-day refresh-token TTL elapsed. The implementation SHALL ensure a denied refresh leaves the caller no usable new access token (and SHOULD avoid handing back a usable rotated refresh token to a denied caller). A not-found owner continues to return HTTP 401 `token_revoked` as today.

#### Scenario: A permanently-banned owner cannot refresh

- **GIVEN** a user with a valid unused refresh token whose account has since been permanently banned (`is_banned = TRUE`, `suspended_until IS NULL`)
- **WHEN** the user calls `POST /api/v1/auth/refresh` with that refresh token
- **THEN** the response SHALL be HTTP 403 with code `account_banned` AND no new access token SHALL be issued AND the body SHALL carry an `appeal_token` with `scope = "appeal"` and no `suspended_until` value

#### Scenario: A suspended owner cannot refresh

- **GIVEN** a user with a valid unused refresh token whose account is under an active 7-day suspension (`is_banned = TRUE`, `suspended_until` in the future)
- **WHEN** the user calls `POST /api/v1/auth/refresh` with that refresh token
- **THEN** the response SHALL be HTTP 403 with code `account_banned` AND no new access token SHALL be issued AND the body SHALL carry an `appeal_token` with `scope = "appeal"` and the suspension's expiry in `suspended_until`

#### Scenario: A soft-deleted owner cannot refresh

- **GIVEN** a user with a valid unused refresh token whose account has been soft-deleted (`deleted_at IS NOT NULL`)
- **WHEN** the user calls `POST /api/v1/auth/refresh` with that refresh token
- **THEN** the response SHALL be HTTP 401 with code `token_revoked` AND no new access token SHALL be issued

#### Scenario: An active account still refreshes successfully

- **GIVEN** a user with a valid unused refresh token whose account is active (`is_banned = FALSE`, `deleted_at IS NULL`)
- **WHEN** the user calls `POST /api/v1/auth/refresh` with that refresh token
- **THEN** the response SHALL be HTTP 200 with a new `access_token` and `refresh_token` (the rotation behavior is unchanged for healthy accounts)

### Requirement: A refused refresh is recognisable as the server's own answer

`POST /api/v1/auth/refresh` SHALL refuse a session only with HTTP 401 or 403 and a JSON body (`Content-Type: application/json`) that carries a non-empty string `error.code`: `401 refresh_token_invalid` (the token is unknown, revoked or expired), `401 token_reuse_detected`, `401 token_revoked` (the owner is deleted or gone) or `403 account_banned`. The mobile app ends the session on a 401 or 403 that carries this body, and keeps it on one that does not, because Cloudflare or Google's front end can send one before the request reaches the server (`mobile-auth-signin`, #677). The route SHALL therefore NOT use 401 or 403 for anything other than a refused session, and SHALL NOT refuse a session with any other status or without that body. A request the server cannot read is not a refusal and gets HTTP 400 `invalid_request`. The route SHALL keep accepting a body that holds only `refresh_token` for as long as installed apps send one, because an app whose request is not accepted keeps a dead session.

The edge in front of the server is bound by the same contract: a Cloudflare rule for the API host SHALL NOT replace the server's 401 and 403 answers, and SHALL NOT answer with a body of this shape.

A new refusal code MAY be added with status 401 or 403 and the same body: installed apps end the session on a code they do not know.

#### Scenario: Every refusal carries the status and the error body
- **WHEN** a refresh is refused because the token is unknown, revoked or expired; because it was replayed outside the overlap; because the owner is soft-deleted or no longer exists; or because the owner is banned
- **THEN** the response is respectively 401 `refresh_token_invalid`, 401 `token_reuse_detected`, 401 `token_revoked`, 403 `account_banned` AND its `Content-Type` is `application/json` AND `error.code` is a JSON string with that code

#### Scenario: An unreadable request is not a refusal
- **WHEN** `POST /api/v1/auth/refresh` receives a body without a readable `refresh_token`
- **THEN** the response is HTTP 400 with code `invalid_request`, not 401 or 403

#### Scenario: A body with only the refresh token is accepted
- **WHEN** `POST /api/v1/auth/refresh` receives exactly `{"refresh_token":"<active token>"}`
- **THEN** the response is HTTP 200 with a new token pair

