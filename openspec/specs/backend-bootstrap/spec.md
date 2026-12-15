# Backend Bootstrap

## Purpose

Defines the Ktor application skeleton on `:backend:ktor` — which plugins must be installed at startup, the StatusPages 5xx envelope contract, the Koin DI mounting point, the content-length guard registry, the global request-body size limit (one `RequestBodyLimit` resolver: 64 KiB default plus path overrides, response-only compression), and the health-check endpoints. Feature work plugs into the module function defined here.

See `docs/04-Architecture.md § Health Check Endpoints` for the ultimate `/health/ready` design (real dependency probes are added when each dependency is wired).
## Requirements
### Requirement: Application entry point with mandatory plugins

The Ktor `Application` module in `:backend:ktor` SHALL install the following plugins at startup: `ContentNegotiation` (with kotlinx.serialization JSON), `StatusPages`, `CallLogging`, and Koin DI.

The `CallLogging` per-request line SHALL name the request by its matched route template (e.g. `/api/v1/users/{user_id}`), with the status, method and duration. It MUST NOT carry the raw request path, the query string or a redirect `Location`: path parameters carry raw user UUIDs, and queries carry search terms and Nearby coordinates. A request that matched no route is logged by its path without the query string, with UUID-shaped segments masked. This is the log-side twin of the raw-URL span rule in [`observability-otel-foundation/spec.md`](/openspec/specs/observability-otel-foundation/spec.md) § "Forbidden span attributes" (added by issue #522).

#### Scenario: Plugins installed
- **WHEN** the Ktor server starts via `./gradlew :backend:ktor:run`
- **THEN** the startup log shows installation of `ContentNegotiation`, `StatusPages`, `CallLogging`, and Koin (no exception)

#### Scenario: Request log line carries the route template only
- **GIVEN** requests `GET /api/v1/search?q=<sentinel>`, `GET /api/v1/timeline/nearby?lat=<lat>&lng=<lng>`, `GET /api/v1/users/<uuid>`, an unrouted `GET /api/v1/users/<uuid>/unrouted?q=<sentinel>`, and a route that redirects to a URL whose query carries `<sentinel>`
- **WHEN** `CallLogging` writes the per-request lines
- **THEN** the lines name `/api/v1/search`, `/api/v1/timeline/nearby`, `/api/v1/users/{user_id}`, `/api/v1/users/{uuid}/unrouted` and the redirecting route, AND no line contains `<sentinel>`, `<uuid>`, `<lat>` or `<lng>`

#### Scenario: JSON content negotiation works
- **WHEN** a route returns a `@Serializable` Kotlin data class
- **THEN** the response `Content-Type` is `application/json` and the body is valid JSON

### Requirement: StatusPages 5xx envelope

The `StatusPages` plugin SHALL convert any uncaught exception into an HTTP 500 with a JSON body of shape `{ "error": { "code": "<string>", "message": "<string>" } }`. 4xx responses MUST pass through unchanged (Ktor defaults).

#### Scenario: Uncaught exception
- **WHEN** a route throws an exception not handled by per-route logic and a request hits it
- **THEN** the response is HTTP 500 with body `{ "error": { "code": "...", "message": "..." } }` (`code` non-empty, `message` non-empty)

### Requirement: Koin module installed

A Koin module SHALL be installed at startup. Subsequent feature changes register their bindings into it. The module MUST register at least a `javax.sql.DataSource` (HikariCP) singleton: the main API pool, connected as the `main_app` role through the `main-app-db-connection-string` secret (`MAIN_APP_DB_CONNECTION_STRING`; `database-role-separation`). In the local `test` / `dev` / `development` environments, when that secret is unset, the pool falls back to environment variables `DB_URL` / `DB_USER` / `DB_PASSWORD`. Its max pool size is 10 by default, env-tunable via `DB_MAX_POOL_SIZE` (the docs/11 §3.2 small-per-instance-pool rule; the original 20 predates the Supavisor connection-budget sizing).

#### Scenario: Koin available for injection
- **WHEN** the application has started and `application.koin` is referenced
- **THEN** a non-null `Koin` instance is returned

#### Scenario: DataSource resolvable
- **WHEN** the application has started and `org.koin.ktor.ext.inject<DataSource>()` is called
- **THEN** a non-null `HikariDataSource` is returned

### Requirement: Liveness endpoint

`GET /health/live` SHALL return HTTP 200 unconditionally with a stable, parseable body. It MUST NOT perform any I/O.

#### Scenario: Always 200
- **WHEN** any client (authenticated or not) sends `GET /health/live`
- **THEN** the response is HTTP 200

#### Scenario: No I/O
- **WHEN** all configured downstream dependencies (Postgres, Redis, etc.) are unreachable
- **THEN** `/health/live` still returns HTTP 200

### Requirement: Readiness endpoint

`GET /health/ready` SHALL run a real Postgres probe: `SELECT 1` via the application's HikariCP pool with a 500 ms timeout. On success it returns HTTP 200 with `{ "status": "ready", ... }`; on timeout or dependency failure it returns HTTP 503 with `{ "status": "degraded", ... }` (the canonical body shape — incl. the per-dependency `checks[]` — is owned by the `health-check` capability, which superseded this bootstrap stub). The endpoint MUST remain public (no auth) and is documented as subject to a 60 req/min/IP rate limit (rate-limiter installation deferred). Future deps (Redis, Supabase Realtime HTTP probe) are added by their respective changes via parallel `async { ... }` checks per `docs/04-Architecture.md § Health Check Endpoints`.

#### Scenario: Postgres reachable
- **WHEN** the local Postgres pool returns within 500 ms
- **THEN** the response is HTTP 200 with `status = "ready"` (body shape per the `health-check` capability)

#### Scenario: Postgres unreachable
- **WHEN** the Postgres pool query exceeds 500 ms or raises an exception
- **THEN** the response is HTTP 503 with body `{ "status": "degraded" }`

#### Scenario: No auth required
- **WHEN** the request carries no Authorization header
- **THEN** the request is not rejected with 401/403

### Requirement: Application.module function exists

`Application.kt` MUST contain a `fun Application.module()` that wires all required plugins above. The wizard-generated empty stub is not acceptable.

#### Scenario: Module function defined
- **WHEN** searching `backend/ktor/src/main/kotlin/` for `fun Application.module(`
- **THEN** at least one definition is found

### Requirement: Auth plugin installed

`Application.module()` SHALL install Ktor's `Authentication` plugin and register at least one JWT verifier configured for RS256 against the public key matching the configured `kid`. Routes that require auth MUST be wrapped in `authenticate { ... }` and MUST set a `UserPrincipal(userId, tokenVersion)` on the call when verification + token-version check succeed.

#### Scenario: Plugin installed
- **WHEN** the server starts
- **THEN** the startup log shows installation of `Authentication` (or equivalent log line) without exception

#### Scenario: Authenticated route gets principal
- **WHEN** a request with a valid access token reaches a route inside `authenticate { ... }`
- **THEN** `call.principal<UserPrincipal>()` returns a non-null principal whose `userId` matches the token's `sub`

### Requirement: ContentLengthGuard middleware with per-route limits registry

`Application.module()` SHALL install a `ContentLengthGuard` Ktor plugin that consults a registry mapping a route key (e.g., `"post.content"`) to a maximum code-point length. This change MUST register exactly one entry — `"post.content" → 280` — and wire the guard to the `POST /api/v1/posts` route. Future content-bearing endpoints register their own entries without modifying the plugin.

The guard MUST:
1. Remove every U+0000 NULL character (Postgres `text` cannot store it, so a kept NUL would fail the insert), then NFKC-normalize the string (NFKC never outputs U+0000).
2. Trim leading/trailing whitespace.
3. Reject with HTTP 400 code `content_empty` a string that is blank after `visibleText` (`:core:domain`, `VisibleText.kt`): empty, or made only of whitespace, U+2800 BRAILLE PATTERN BLANK and the characters `visibleText` removes (every Unicode format character `\p{Cf}`, every other `Default_Ignorable_Code_Point` and every non-whitespace control character). `visibleText` turns U+2800 into a space because it is drawn as an empty cell; the trim in step 2 keeps it, so it is stored when it sits next to visible text. Every other braille pattern (U+2801–U+28FF) is visible text. `visibleText` is the one definition of "invisible", shared with `KeywordMatcher`; the guard SHALL NOT define its own. The rule holds for every registered key.
4. Reject code-point length > the registered limit with HTTP 400 code `content_too_long`.

Step 3 runs before step 4: a string with no visible character is `content_empty` whatever its length, and the limit applies only to content with a visible character.

The returned (stored) string is the NUL-free, NFKC-normalized, trimmed input. It keeps any invisible characters next to visible text, so the zero-width joiner of an emoji sequence survives.

#### Scenario: Plugin installed at startup
- **WHEN** the server starts
- **THEN** the startup log shows installation of `ContentLengthGuard` (or equivalent log line) without exception

#### Scenario: post.content limit registered
- **WHEN** inspecting the registry after startup
- **THEN** the registry contains an entry `("post.content", 280)`

#### Scenario: Content with no visible character is empty
- **WHEN** the guard receives a string made only of whitespace and invisible characters, for example `"\u200B\u2060 \u3164\u200D"` (zero-width space, word joiner, space, Hangul filler, zero-width joiner)
- **THEN** it rejects with `content_empty`, whatever the registered key

#### Scenario: Braille pattern blank alone is empty, other braille patterns are visible
- **WHEN** the guard receives `"\u2800 \u2800"` (braille pattern blanks and a space)
- **THEN** it rejects with `content_empty`
- **AND WHEN** it receives `"\u2813\u280A"` (braille letters)
- **THEN** it accepts the string unchanged

#### Scenario: Content with no visible character is empty whatever its length
- **WHEN** the guard receives 281 Hangul fillers (U+3164) under `post.content` (limit 280)
- **THEN** it rejects with `content_empty`, not `content_too_long`

#### Scenario: Invisible characters next to visible text are kept
- **WHEN** the guard receives `"👩\u200D💻"` (an emoji ZWJ sequence)
- **THEN** it returns the string with the zero-width joiner intact

#### Scenario: A NULL character is removed, not stored
- **WHEN** the guard receives `"a\u0000b"`
- **THEN** it returns `"ab"`
- **AND WHEN** it receives `"\u0000\u0000"`
- **THEN** it rejects with `content_empty`

#### Scenario: Registry-driven enforcement on post creation
- **WHEN** a `POST /api/v1/posts` request carries a 281-code-point `content`
- **THEN** the guard rejects with HTTP 400 `content_too_long` before the route handler runs

### Requirement: Post creation route wired in Application.module()

`Application.module()` SHALL register the `POST /api/v1/posts` route inside `authenticate { ... }` so the Ktor `Authentication` plugin runs before the route handler.

#### Scenario: Route is authenticated
- **WHEN** `POST /api/v1/posts` is hit without an `Authorization` header
- **THEN** the response is HTTP 401 (from the `Authentication` plugin, not the route handler)

### Requirement: Global request body size limit

`Application.module()` SHALL install Ktor's `RequestBodyLimit` plugin (`io.ktor:ktor-server-body-limit`, at the pinned Ktor version) application-wide, so that no route buffers an unbounded request body. The limit SHALL be resolved per request from the request path by ONE resolver function:

- `/api/v1/images` → the 5 MiB image cap (`MAX_IMAGE_BYTES`) plus 64 KiB of multipart-envelope headroom, so the route's own streamed `413 image_too_large` guard stays authoritative for the file part;
- `/admin/reserved-usernames/bulk` → 1 MiB, above the form-encoded size of that route's 256 KB CSV guard, so its in-band `400` stays authoritative;
- every path under `/admin/feature-flags/wordlists/` → 4 MiB (the editor re-posts the full staged list, bounded by the 10 000-entry × 100-character wordlist caps);
- every other path → 64 KiB.

A request whose declared `Content-Length` exceeds the resolved limit SHALL be rejected `413 Payload Too Large` with the StatusPages envelope `{"error": {"code": "payload_too_large", "message": "Payload too large"}}` BEFORE authentication, route handlers, or deserialisation run.

A request without a `Content-Length` (chunked transfer) SHALL be cut off as soon as the bytes read exceed the resolved limit — the body is never buffered beyond the limit — and SHALL be answered with a `4xx`, never a `5xx`: `413 payload_too_large` where the limiter's `PayloadTooLargeException` reaches StatusPages (raw byte/text reads), otherwise `400` — the `invalid_request` envelope when the JSON deserialiser drops the cause (ContentNegotiation reports it as `CannotTransformContentToTypeException`, which StatusPages maps to `400`), or the route's own malformed-body response when the route handles receive failures itself.

Request-body decompression SHALL be disabled (`Compression` installed in response-only mode): the limiter counts the raw bytes on the wire, so inflating a `Content-Encoding: gzip` body after it would let a small compressed body expand far past the cap. A compressed request body reaches the route as its raw bytes.

Existing route-level guards (the 4 KiB `contentLength()` checks on the user-settings `PATCH` routes and `POST /api/v1/user/fcm-token`, the 64 KiB guards on the RevenueCat and CSAM webhooks — equal to the default, kept as belt-and-braces — the image route's streamed cap, the reserved-usernames 256 KB guard) remain in place and stay authoritative for bodies within the path's transport limit; a body above the transport limit is rejected by this plugin regardless of the route's own oversize status.

A path that needs MORE than the 64 KiB default SHALL get its override in the single resolver function, never by a second `RequestBodyLimit` installation (the application-level `Content-Length` pre-check runs before routing, so a route-level install cannot raise it). A route that needs LESS keeps its own tighter guard.

#### Scenario: Oversize JSON body with Content-Length is rejected before authentication and deserialisation
- **WHEN** an unauthenticated `POST /api/v1/posts` declares `Content-Length: 1048576` (1 MiB)
- **THEN** the response status is `413` with error code `payload_too_large` AND no `401` authentication challenge is returned AND the route handler and its JSON deserialiser never run

#### Scenario: Oversize chunked JSON body is cut off with a 4xx, never a 5xx
- **WHEN** a `POST` to a JSON route that lets receive failures propagate streams 1 MiB with no `Content-Length` header (chunked)
- **THEN** the response status is `400` with error code `invalid_request` (never `5xx`) AND deserialisation never completes AND the body is not buffered beyond 64 KiB

#### Scenario: Oversize chunked raw body surfaces the limiter's 413
- **WHEN** a raw-byte route reads a chunked body that crosses its resolved limit
- **THEN** the response status is `413` with error code `payload_too_large` AND the handler never completes

#### Scenario: A gzip request body is not inflated past the cap
- **WHEN** a `POST` declares `Content-Encoding: gzip` with a small compressed body that would expand to 4 MiB
- **THEN** the route receives the raw compressed bytes (no server-side request decompression), so nothing beyond the path's limit is ever buffered

#### Scenario: Body at the default limit is accepted
- **WHEN** a `POST` to a default-limit path carries a body of exactly 64 KiB
- **THEN** the plugin does not reject it and the route handler runs

#### Scenario: Image upload path admits a full-size image upload
- **WHEN** a `POST /api/v1/images` carries a multipart body of 5 MiB of image bytes plus its envelope (total ≤ 5 MiB + 64 KiB)
- **THEN** the plugin does not reject it and the route's own guards decide the outcome

#### Scenario: Image upload path rejects bodies beyond its cap
- **WHEN** a `POST /api/v1/images` declares a `Content-Length` above 5 MiB + 64 KiB
- **THEN** the response status is `413` with error code `payload_too_large` before the route handler runs

#### Scenario: Admin bulk paths admit bodies above the default limit
- **WHEN** a `POST /admin/reserved-usernames/bulk` carries 512 KiB OR a `POST /admin/feature-flags/wordlists/profanity` carries 2 MiB
- **THEN** the plugin does not reject either request and the routes' own guards decide the outcome

#### Scenario: Path overrides do not leak to sibling paths
- **WHEN** a request to `/api/v1/images-x`, `/admin/reserved-usernames`, or `/admin/feature-flags` declares a `Content-Length` of 1 MiB
- **THEN** each is rejected `413 payload_too_large` (the 64 KiB default applies)

