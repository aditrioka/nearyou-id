## MODIFIED Requirements

### Requirement: search_enabled Remote Config flag acts as kill switch

The handler MUST consult the `search_enabled` Firebase Remote Config boolean flag (declared in `docs/05-Implementation.md:1413`, default `TRUE`) before executing the FTS query. When the flag is `FALSE`, the response MUST be `503 { error: "search_disabled" }` with no DB query executed AND no rate-limit slot consumed (the kill-switch path short-circuits before the rate-limit gate to prevent probe-polling from burning user quota during incidents). The flag value is read through the shared 30-second Redis cache (`remote-config-flag-reads`), so a flip takes effect within 30 seconds. While Remote Config cannot be read, a search that was last read as `FALSE` SHALL stay off. A flag that is not set, or that cannot be read and was not last read as `FALSE`, uses the default `TRUE`.

#### Scenario: Kill switch returns 503 without DB or rate-limit hit
- **WHEN** `search_enabled` is `FALSE` AND a Premium user calls the endpoint
- **THEN** the response is `503` with body `{ error: "search_disabled" }` AND no Postgres query is issued AND no Redis rate-limit increment is performed

#### Scenario: Default TRUE permits queries
- **WHEN** `search_enabled` is `TRUE` (default per Remote Config declaration)
- **THEN** the handler proceeds to authentication + Premium gate + rate limit + DB query

#### Scenario: Search stays off while Remote Config gives no answer
- **GIVEN** the last value read from Remote Config is `search_enabled = FALSE` AND the cached value has expired
- **WHEN** Remote Config cannot be read AND a Premium user calls the endpoint
- **THEN** the response is `503` with body `{ error: "search_disabled" }`
