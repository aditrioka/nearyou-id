## MODIFIED Requirements

### Requirement: Fetch outcome mapping is HTTP-status-driven with no generic fallthrough

`SearchRepository` SHALL map each fetch result to exactly one member of a sealed `SearchOutcome`, keyed on the HTTP **status code** and transport-failure type (NOT on a parsed `error.code`), with no generic "load failed" fallthrough:

- **HTTP 200** → `Results(hits, nextOffset)`.
- **HTTP 403** (`premium_required`) → a dedicated `PremiumGate` outcome (the Free-tier gate; the screen renders the upsell panel per the § "Premium gate" requirement).
- **HTTP 429** (`rate_limited`) → `RateLimited(retryAfterSeconds)` where `retryAfterSeconds` is parsed from the `Retry-After` response header (seconds). An absent, stripped, or unparseable `Retry-After` (e.g. proxy-rewritten to an HTTP-date) SHALL map to `RateLimited(0)` (the screen floors a non-positive value to one minute).
- **HTTP 503** (`search_disabled`) → a dedicated `Disabled` outcome (the kill switch).
- **HTTP 400** (`invalid_query_length` / `invalid_offset` — not expected given the client-side guard) → a retryable `Error` outcome with a diagnostic emitted to logs (NOT a silent no-op, NOT a crash).
- **HTTP 401** (terminal — survived the shipped Ktor `Auth` `refreshTokens` because the refresh failed, or because the server still rejected the refreshed token on the plugin's retry) → a dedicated `SessionExpired` outcome. It MUST NOT map to `NetworkError` or `Error`. The shipped `Auth` plugin still owns the refresh attempt and `SessionInvalidator` still owns the re-route to `SignInScreen`; this mapping only guarantees the brief pre-re-route render is a neutral redirect, never the connectivity copy.
- **HTTP 5xx or network/IO failure** → `NetworkError` (retryable).
- **Any other unenumerated non-2xx status** → the defined `NetworkError` fallback (retryable). Because the mapping is over an `Int` status, a defined fallback MUST remain — the "no generic fallthrough" rule bans a generic "load failed" *copy*, NOT a `when` `else`/fallback branch. Terminal `401` branches to `SessionExpired` ahead of this fallback.

#### Scenario: Each status maps to exactly one outcome

- **WHEN** inspecting the repository result mapping and the `SearchOutcome` sealed type
- **THEN** each of HTTP 200, 403, 429, 503, 400, terminal 401, 5xx, and network/IO failure maps to exactly one `SearchOutcome` member (`Results` / `PremiumGate` / `RateLimited` / `Disabled` / `Error` / `SessionExpired` / `NetworkError`) AND any other unenumerated non-2xx falls to the defined `NetworkError` fallback AND there is NO branch emitting a generic "load failed" copy

#### Scenario: 403 maps to PremiumGate, not Error

- **GIVEN** a MockEngine returning `403 {"error":"premium_required","upsell":true}`
- **WHEN** the repository processes the response
- **THEN** the outcome is `PremiumGate` AND it is NOT `Error` AND NOT `NetworkError`

#### Scenario: 429 maps to RateLimited carrying the Retry-After seconds

- **GIVEN** a MockEngine returning `429 {"error":"rate_limited"}` with a `Retry-After: 1740` header
- **WHEN** the repository processes the response
- **THEN** the outcome is `RateLimited(retryAfterSeconds = 1740)`

#### Scenario: 429 with an absent/unparseable Retry-After floors to RateLimited(0)

- **GIVEN** a MockEngine returning `429 {"error":"rate_limited"}` with no `Retry-After` header (or an HTTP-date value)
- **WHEN** the repository processes the response
- **THEN** the outcome is `RateLimited(0)` (the screen later floors it to one minute) AND no crash occurs

#### Scenario: 503 maps to Disabled

- **GIVEN** a MockEngine returning `503 {"error":"search_disabled"}`
- **WHEN** the repository processes the response
- **THEN** the outcome is `Disabled`

#### Scenario: Terminal 401 maps to SessionExpired, never NetworkError

- **GIVEN** a MockEngine that responds 401 to the search fetch AND responds 401 to the subsequent `POST /api/v1/auth/refresh` (a terminal 401 surfaced by the `Auth` plugin)
- **WHEN** the repository processes the result
- **THEN** the outcome is `SessionExpired` AND it is NOT `NetworkError` AND NOT `Error`

#### Scenario: A 401 on the retry after a successful refresh maps to SessionExpired

- **GIVEN** a token is stored AND a MockEngine that responds 401 to the search fetch, `200` with a fresh pair to `POST /api/v1/auth/refresh`, AND 401 again to the retried search fetch carrying the fresh access token
- **WHEN** the repository processes the result
- **THEN** the outcome is `SessionExpired` AND the shared client has invalidated the session (the token store is cleared), so `SessionExpiryEffect` re-routes instead of leaving the redirect placeholder stranded

#### Scenario: 5xx / network-IO maps to NetworkError

- **GIVEN** a MockEngine returning bare HTTP 500 (or throwing `IOException`)
- **WHEN** the repository processes the result
- **THEN** the outcome is `NetworkError` AND no crash occurs AND the outcome is NOT `SessionExpired`
