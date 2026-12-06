## MODIFIED Requirements

### Requirement: Change-outcome mapping is HTTP-status-driven, reading the error code only to split same-status pairs

`UsernameRepository` SHALL map each `PATCH` result to exactly one member of a sealed `UsernameChangeOutcome`, keyed primarily on the HTTP **status code** and transport-failure type, with no generic "load failed" fallthrough. Two statuses carry two distinct UX outcomes each, distinguished ONLY by the shipped body `error` code — for these two the mapping SHALL read the `error` discriminator (the sole use of the parsed error code):

- **HTTP 200** → `Success(username)`.
- **HTTP 403** (`premium_required`) → `PremiumGate` (the Free-tier gate; the screen renders the upsell per the § "Premium gate" requirement).
- **HTTP 409** (`username_unavailable`) → `Unavailable` (reserved / on release hold / taken / lost race — the shipped envelope does NOT distinguish these; the screen shows one generic message per the § "Screen state mapping" requirement).
- **HTTP 422 with `error = "invalid_username"`** → `InvalidFormat` (defensive — the live local guard should pre-empt this).
- **HTTP 422 with `error = "username_rejected"`** → `Moderated` (the profanity / UU-ITE soft flag).
- **HTTP 429 with `error = "cooldown_active"`** → `CooldownActive(retryAfterSeconds)` (the 30-day one-change cooldown; `retryAfterSeconds` from the `Retry-After` header).
- **HTTP 429 with `error = "rate_limited"`** → `RateLimited(retryAfterSeconds)` (the failed-attempt throttle; `retryAfterSeconds` from `Retry-After`).
- **HTTP 503** (`feature_disabled`) → `Disabled` (the kill switch).
- **HTTP 400** (`invalid_request`) → a retryable `Error` (diagnostic to logs — NOT a silent no-op, NOT a crash).
- **HTTP 401** (terminal — survived the shipped `Auth` `refreshTokens` because the refresh failed, or because the server still rejected the refreshed token on the plugin's retry) → `SessionExpired`. It MUST NOT map to `NetworkError` or `Error`.
- **HTTP 5xx or network/IO failure** → `NetworkError` (retryable).
- **Any other unenumerated non-2xx** → the defined `NetworkError` fallback (the "no generic fallthrough" rule bans a generic "load failed" *copy*, not a `when` `else` branch). An absent/unparseable `Retry-After` on either 429 SHALL floor to `0` seconds (the screen floors a non-positive value to one minute / one day respectively).

#### Scenario: Each status maps to exactly one outcome
- **WHEN** inspecting the repository result mapping and the `UsernameChangeOutcome` sealed type
- **THEN** each of HTTP 200, 403, 409, 422·invalid_username, 422·username_rejected, 429·cooldown_active, 429·rate_limited, 503, 400, terminal 401, 5xx, and network/IO failure maps to exactly one `UsernameChangeOutcome` member AND any other unenumerated non-2xx falls to the defined `NetworkError` fallback AND there is NO branch emitting a generic "load failed" copy

#### Scenario: 429 is split by the error discriminator into CooldownActive vs RateLimited
- **GIVEN** a MockEngine returning `429 {"error":"cooldown_active"}` with `Retry-After: 1209600` and, separately, `429 {"error":"rate_limited"}` with `Retry-After: 1800`
- **WHEN** the repository processes each response
- **THEN** the first maps to `CooldownActive(retryAfterSeconds = 1209600)` and the second to `RateLimited(retryAfterSeconds = 1800)` — the body `error` code, not the status alone, selects the outcome

#### Scenario: An absent or unparseable Retry-After floors to 0 seconds
- **GIVEN** a MockEngine returning `429 {"error":"cooldown_active"}` with NO `Retry-After` header, and separately `429 {"error":"rate_limited"}` with an unparseable (HTTP-date) `Retry-After`
- **WHEN** the repository processes each response
- **THEN** the outcomes are `CooldownActive(retryAfterSeconds = 0)` and `RateLimited(retryAfterSeconds = 0)` respectively AND no crash occurs (the screen later floors a non-positive value to one day / one minute)

#### Scenario: 422 is split by the error discriminator into InvalidFormat vs Moderated
- **GIVEN** a MockEngine returning `422 {"error":"invalid_username"}` and, separately, `422 {"error":"username_rejected"}`
- **WHEN** the repository processes each response
- **THEN** the first maps to `InvalidFormat` and the second to `Moderated`

#### Scenario: Terminal 401 maps to SessionExpired, never NetworkError
- **GIVEN** a MockEngine that responds 401 to the `PATCH` AND 401 to the subsequent `POST /api/v1/auth/refresh` (a terminal 401 surfaced by the `Auth` plugin)
- **WHEN** the repository processes the result
- **THEN** the outcome is `SessionExpired` AND it is NOT `NetworkError` AND NOT `Error`

#### Scenario: A 401 on the retry after a successful refresh maps to SessionExpired

- **GIVEN** a token is stored AND a MockEngine that responds 401 to the `PATCH`, `200` with a fresh pair to `POST /api/v1/auth/refresh`, AND 401 again to the retried `PATCH` carrying the fresh access token
- **WHEN** the repository processes the result
- **THEN** the outcome is `SessionExpired` AND the shared client has invalidated the session (the token store is cleared), so `SessionExpiryEffect` re-routes instead of leaving the screen on its redirect state
