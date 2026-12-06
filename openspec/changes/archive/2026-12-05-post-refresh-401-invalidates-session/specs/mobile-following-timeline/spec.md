## MODIFIED Requirements

### Requirement: Fetch outcome mapping is HTTP-status-driven with no generic fallthrough

`FollowingTimelineRepository` SHALL map each fetch result to exactly one member of a sealed `FollowingTimelineOutcome`, keyed on the HTTP **status code** and transport-failure type (NOT on a parsed `error.code`), with no generic "load failed" fallthrough:
- **HTTP 200** → `Loaded(posts, nextCursor, upsell)`. Because the rate-limit hard cap is also a 200 (empty `posts` + `upsell.hard = true`), the hard/soft presentation is derived from the parsed `upsell` flags, NOT from a distinct status.
- **HTTP 401** (terminal — survived the shipped Ktor `Auth` `refreshTokens` because the refresh failed, or because the server still rejected the refreshed token on the plugin's retry) → a dedicated `SessionExpired` outcome. It MUST NOT map to `NetworkError` or `Error`. The shipped `Auth` plugin still owns the refresh attempt, and `SessionInvalidator` still owns the re-route to `SignInScreen`; this mapping only guarantees the brief pre-re-route render is a neutral redirect placeholder, never the connectivity copy. The repository MUST NOT reimplement 401 refresh/retry.
- **HTTP 400** (`invalid_cursor` — not expected on the always-valid first page) → a retryable `Error` outcome with a diagnostic emitted to logs (NOT a silent no-op, NOT a crash). The diagnostic MUST log the **status + exception-type only** (e.g. `status=400` / `cause::class.simpleName`) and MUST NOT interpolate `cause.message`, any response-body field, or a coordinate. This is load-bearing on this surface specifically: Following's `latitude`/`longitude` arrive in the **response body** (not the URL), which the shipped `LogLevel.HEADERS` already excludes — so the diagnostic sink is the one remaining place a body value could leak. Mirror the coord-safe shipped `GlobalTimelineRepository` diagnostic.
- **HTTP 5xx or network/IO failure** → `NetworkError` (retryable). A genuine transport failure (caught `IOException` / timeout / host-unreachable) keeps mapping here — distinct from the terminal-401 `SessionExpired`.
- **Any other unenumerated non-2xx status** → the defined `NetworkError` fallback (retryable). Because the mapping is over an `Int` status, a defined fallback MUST remain — the "no generic fallthrough" rule bans a generic "load failed" *copy*, NOT a `when` `else`/fallback branch. The fix is to branch `401` explicitly to `SessionExpired` ahead of this fallback.

#### Scenario: 200 maps to Loaded carrying posts, cursor, and upsell

- **GIVEN** a MockEngine returning 200 with 3 posts, top-level `nextCursor = "tok"`, and `upsell.soft = true`
- **WHEN** the repository processes the response
- **THEN** the outcome is `Loaded` with 3 posts AND `nextCursor = "tok"` AND the parsed `upsell.soft = true`

#### Scenario: Hard-cap 200 (empty + upsell.hard) maps to Loaded, not Error

- **GIVEN** a MockEngine returning 200 with `{ posts: [], nextCursor: null, upsell: { hard: true } }`
- **WHEN** the repository processes the response
- **THEN** the outcome is `Loaded` with empty posts AND `upsell.hard = true` (the screen renders the hard-limit state; this is NOT mapped to `Error`/`NetworkError`)

#### Scenario: Terminal 401 maps to SessionExpired, never NetworkError

- **GIVEN** a MockEngine that responds 401 to the Following fetch AND responds 401 to the subsequent `POST /api/v1/auth/refresh` (a terminal 401 surfaced by the `Auth` plugin)
- **WHEN** the repository processes the result
- **THEN** the outcome is `SessionExpired` AND it is NOT `NetworkError` AND NOT the retryable `Error` AND the `signin_error_network` (connectivity) copy is not the selected state

#### Scenario: A 401 on the retry after a successful refresh maps to SessionExpired

- **GIVEN** a token is stored AND a MockEngine that responds 401 to the Following fetch, `200` with a fresh pair to `POST /api/v1/auth/refresh`, AND 401 again to the retried Following fetch carrying the fresh access token
- **WHEN** the repository processes the result
- **THEN** the outcome is `SessionExpired` AND the shared client has invalidated the session (the token store is cleared), so `SessionExpiryEffect` re-routes instead of leaving the redirect placeholder stranded

#### Scenario: 5xx / network-IO maps to NetworkError

- **GIVEN** a MockEngine returning bare HTTP 500 (or throwing `IOException`)
- **WHEN** the repository processes the result
- **THEN** the outcome is `NetworkError` AND no crash occurs AND the outcome is NOT `SessionExpired`

#### Scenario: 400 invalid_cursor maps to retryable Error with a coord-safe diagnostic

- **GIVEN** a MockEngine returning HTTP 400 with `error.code = "invalid_cursor"`
- **WHEN** the repository processes the result
- **THEN** the outcome is the retryable `Error` AND a diagnostic is emitted AND the diagnostic contains the status and/or exception type only — it contains NO post-body field, NO `cause.message` interpolation, and NO coordinate value

#### Scenario: Every fetch result maps to exactly one outcome

- **WHEN** inspecting the repository result mapping and the `FollowingTimelineOutcome` sealed type
- **THEN** each of HTTP 200, terminal 401, 400, 5xx, and network/IO failure maps to exactly one `FollowingTimelineOutcome` member (`Loaded` / `SessionExpired` / `Error` / `NetworkError`); terminal 401 maps to `SessionExpired` AND any other unenumerated non-2xx falls to the defined `NetworkError` fallback. There is NO branch emitting a generic "load failed" copy — but the `NetworkError` fallback itself is a DEFINED branch (required because the match is over an `Int`), not a generic-copy fallthrough
