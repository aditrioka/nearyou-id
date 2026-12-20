## MODIFIED Requirements

### Requirement: The availability probe targets GET /api/v1/username/check and is budget-aware

`UsernameApiClient` SHALL issue `GET /api/v1/username/check` with a `candidate` query parameter, parsing the `200` body as `UsernameCheckResponse { available: Boolean }` (the shipped wire). Because the shipped probe is **rate-limited to 3 per user per day**, the screen SHALL NOT probe per keystroke: a probe SHALL be issued only for a candidate that passes the local format guard, is different from the last probed candidate, and after the 500 ms debounce — and the screen SHALL degrade gracefully when the daily budget is exhausted (a `429 rate_limited` maps to a non-blocking "availability checked at save" state, NOT an error), since the authoritative availability check happens under the row lock at `PATCH` time (a `409` there is the backstop). The probe is a UX nicety; it carries no reservation. (Logging posture: the shipped `HttpClientFactory` `LogLevel.HEADERS` logs the request line, so the probe's `?candidate=<handle>` term travels in the logged URL in debug builds; the candidate is a handle the user wants to show publicly, not a token/UUID/coordinate, so no `candidate`-masking is added. `mobile-search`'s `q=` is masked: what someone searches for is private.)

#### Scenario: Probe request shape
- **GIVEN** a MockEngine capturing outbound requests
- **WHEN** `UsernameApiClient.check(candidate = "dewi.kuliner")` runs
- **THEN** the captured request is `GET` with path `/api/v1/username/check` AND carries `candidate=dewi.kuliner`

#### Scenario: Probe parses availability both ways
- **GIVEN** a MockEngine returning `200 {"available":true}` and, separately, `200 {"available":false}`
- **WHEN** each response is parsed
- **THEN** the parsed results are `UsernameCheckOutcome.Available(true)` and `UsernameCheckOutcome.Available(false)` respectively

#### Scenario: Probe is not issued per keystroke and degrades on budget exhaustion
- **GIVEN** `UsernameCustomizationScreen` over a counting `FakeUsernameFlow` whose probe returns `ProbeExhausted` after the 3rd call
- **WHEN** the user types a long format-valid candidate character-by-character and pauses once
- **THEN** at most one probe is issued for the settled candidate (NOT one per keystroke) AND once `ProbeExhausted` is returned the screen shows the non-blocking "availability checked at save" state, not an error, and still permits submit
