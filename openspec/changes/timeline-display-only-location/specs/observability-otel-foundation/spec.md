## MODIFIED Requirements

### Requirement: Forbidden span attributes — defense-in-depth for PII

NO span produced by `:backend:ktor` SHALL ever carry these attribute keys or values:
- **Raw `user_id` UUID** — in any attribute, including custom names like `user_uuid`, `principal`, `actor`, etc. Use `UserIdHasher.hash(...)` instead.
  - The keys `user_id`, `user_uuid` and `user.uuid` are forbidden outright.
  - A key whose tokens include `user`, `enduser`, `principal`, `actor`, `subject`, `owner` or `account` MUST NOT carry a raw identifier (a raw UUID or a raw JWT/OIDC `sub`).
  - Other user-referencing keys (e.g. `author_id`, `sender_id`) carrying a raw UUID are equally forbidden. These are defended by code review only — layer 1 matches no UUID by value, and no layer-3 test covers this category. The compile-time lint value-checks the enumerated alias token set (see § "`OtelForbiddenAttributeRule` checks attribute-key positions").
  - User-axis rate-limit Redis keys (`{scope:…}:{user:<uuid>}`) reach the Lettuce `EVALSHA` span's `db.statement` verbatim: the instrumentation masks only ARGV, never KEYS. Layer 1 MUST drop `db.statement` and its stable-semconv name `db.query.text` from every Redis span (`db.system` or `db.system.name` = `redis`). The command stays in the span name. JDBC spans keep their sanitized `db.statement`, and the Redis key contract is unchanged. (Added by issue #694.)
- **Raw client IP** read from `CF-Connecting-IP` or `X-Forwarded-For`.
  - The sanctioned anonymization shape is `IpHasher.hash(ip)` (16-hex truncated SHA-256, exported from `:infra:otel`). IP-axis rate-limit Redis keys use it per [`rate-limit-infrastructure/spec.md`](/openspec/specs/rate-limit-infrastructure/spec.md).
  - Embedding the raw IP directly in any span attribute, log field or Redis key segment is forbidden. The hashed form is the only sanctioned way for IP-derived values to surface in telemetry.
  - The compile-time lint fires on a raw `clientIp` value (the canonical request-context accessor, read directly) under ANY attribute key (§ "`OtelForbiddenAttributeRule` checks attribute-key positions" check 6). Raw header reads are already forbidden by `RawXForwardedForRule`; an IP copied into a differently-named local is defended by code review.
- **OTel HTTP server / network semconv peer-identity attributes** — both name sets:
  - OLD-semconv names: `client.address`, `net.peer.ip`, `net.peer.port`, `net.sock.peer.addr`, `http.client_ip`.
  - NEW-semconv names: `client.address` (unchanged), `network.peer.address`, `network.peer.port`.
  
  The OTel Java 2.x instrumentation migrated to the new HTTP semconv (verified at staging soak: `opentelemetry-ktor-3.0:2.25.0-alpha` emits `network.peer.address`). Both name sets MUST be stripped to handle BOM upgrades and instrumentation alternates. Behind Cloudflare these attributes would carry the Cloudflare-edge peer IP (NOT the real client IP, which comes from `CF-Connecting-IP`). On the Cloud Run direct URL they carry the internal load-balancer link-local IP. Neither shape is acceptable per project posture. The implementation MUST suppress these keys via the SDK pipeline. The canonical mechanism is a `SpanExporter` decorator that strips forbidden keys before delegate export — see [`infra/otel/src/main/kotlin/id/nearyou/app/infra/otel/ForbiddenAttributeStripper.kt`](/infra/otel/src/main/kotlin/id/nearyou/app/infra/otel/ForbiddenAttributeStripper.kt).
- **OTel HTTP semconv raw-URL attributes** — `url.path`, `url.query`, `url.full`, and the old-semconv `http.target` / `http.url`.
  - The HTTP instrumentation records the raw request URL on every span. Server spans carry the path with its path parameters substituted (a raw user UUID on `/api/v1/users/{user_id}`) and the query string (search terms on `/api/v1/search?q=…`). Client spans carry the full outbound URL, query included.
  - The same `SpanExporter` decorator MUST strip these keys from every span, server and client, whatever the endpoint: other endpoints carry user content in the URL too.
  - The templated `http.route` (and the route-based server span name) is the sanctioned request identifier. Client spans keep `server.address` and the method.
  - The `CallLogging` request line follows the same rule on the log side ([`backend-bootstrap/spec.md`](/openspec/specs/backend-bootstrap/spec.md) § "Application entry point with mandatory plugins").
  - (Added by issue #522; previously the raw URL reached Tempo.)
- **Raw secrets** — raw JWT tokens, raw refresh tokens, raw API bearer tokens, raw OAuth client secrets, JWKS contents, raw Supabase service role key.
  - **Values with a stable marker** are compile-time-enforced by `OtelForbiddenAttributeRule` Tier 2 (§ "`OtelForbiddenAttributeRule` fences forbidden span-attribute writes"): JWT shape, PEM private key, JWKS RSA, credentialed `redis://` / `rediss://` / `postgres(ql)://` connection URIs, Google OAuth `GOCSPX-` client secrets / `ya29.` (incl. metadata-server `ya29.c.`) access tokens / `1//` refresh tokens, Supabase `sb_secret_` keys, raw Grafana Cloud `glc_` tokens, OpenAI keys (`sk-proj-` / `sk-svcacct-` / `sk-admin-`, or the `T3BlbkFJ` marker), RevenueCat / Stripe-style `sk_` keys.
  - **Prefix-less opaque secrets** have no value shape any regex can recognise: project-issued refresh tokens (`SecureRandom` base64url), Supabase GoTrue refresh tokens, operator-generated webhook / HMAC / AES secrets, Cloudflare API tokens, Resend API keys (`re_…` — rejected as a value pattern because the prefix collides with `re_threshold`-style identifiers), and the stored OTLP exporter credential (`otel-grafana-otlp-token` is a base64 Basic-auth wrapping, so its `glc_` prefix is not visible). Their values are defended by code review only — no layer can match them by value. The `Authorization` header reaches no span because `KtorServerTelemetry` is installed without a captured-request-headers configuration. The attribute KEYS that would carry them (`refresh_token`, `client_secret`, `authorization`, …) are compile-time-enforced by the credential-key check.
- **Raw JWT claims** (`sub`, `aud`, `iss`, custom claims). The truncated SHA-256 token correlation id pattern from [`internal-endpoint-auth/spec.md:18`](/openspec/specs/internal-endpoint-auth/spec.md) is the only sanctioned anonymization shape for token-related identifiers. The compile-time lint forbids the `jwt.sub` / `jwt.aud` / `jwt.iss` keys anywhere, AND a raw claim value (`.sub`, or `.subject` read off a token `payload` / `decoded` / `claims` / `jwt`) under ANY attribute key.
- **Raw `actual_location` GIS coordinates** from `posts`.
  - Forbid any attribute key whose tokens include a location token (`location`, `lat`, `latitude`, `lng`, `lon`, `longitude`, `coord`, `coordinate`, and their plural / compound forms enumerated in § "`OtelForbiddenAttributeRule` checks attribute-key positions") unless explicitly sanctioned.
  - **The one explicit sanction is the exact key `display_location`**, carrying the post's `display_location` column value: the HMAC-fuzzed coordinate, the only one that non-admin read paths may use. Derived or look-alike keys (`display_lat`, `display_lng`, `display_actual_location`) are NOT sanctioned — they could carry an unfuzzed viewer coordinate. The spatial-fuzzing invariant (non-admin paths use `display_location`, never `actual_location`) is unchanged.
  - The change that adds the first `display_location` span-attribute writer MUST also amend the Grafana Cloud processor disclosure in [`docs/06-Security-Privacy.md`](/docs/06-Security-Privacy.md) § Consent Flow (today: "hashed user IDs, parameterized SQL, route patterns") to name fuzzed post location, in the same PR. No writer exists today.
  - (Amended by `otel-attribute-rule-spec-parity`; previously even `display_location`-derived numbers were unsanctioned.)
- **Raw user-private content** — raw post `content`, raw chat message `content`, raw search query strings (e.g. the `q` query parameter on the search endpoint). The span attribute surface is observable to operators with read access, and these surfaces are user-private content. Their values have no recognizable shape, so no layer can match them by value.
  - The search query reaches span attributes only through the raw-URL attributes above, which layer 1 strips; a layer-3 test backs this. Span event attributes are not stripped by key (exception messages are only pattern-scrubbed, below), and an exception message can embed a URL (a Ktor client timeout names the full request URL). So outbound request URLs MUST NOT carry user content, and handlers MUST NOT put it in exception messages; code review enforces this.
  - Post and chat content reach no span attribute through any instrumentation in use: no request or response body is recorded, and JDBC statements are sanitized. A leak needs a developer-written attribute, span name or event, which code review rejects. Chat content is additionally layer-3 tested.
  - A JDBC span records a failing statement's exception as a span event. pgJDBC's default `logServerErrorDetail=true` puts the server's error detail in the exception message: `Detail: Key (…)=(…)` and `Failing row contains (…)` echo row values (user UUIDs, post content, exact coordinates), and a `Where:` line can quote the failing SQL with its literals. Layer 1 MUST run every span event's `exception.message` and `exception.stacktrace` through `PiiScrubber`. That is the scrubber Sentry's `beforeSend` uses, defined once in `:core:domain` ([`backend-error-reporting/spec.md`](/openspec/specs/backend-error-reporting/spec.md)). It keeps the error text and column names and replaces the values, and the whole `Where:` context, with `[redacted]`. The JDBC driver configuration is unchanged. (Added by issue #695.)
- **Plaintext password fields** — defensive: none are accepted by the current API, but the rule preempts a future regression. Attribute keys with a `password` / `passwd` / `secret` token are compile-time-enforced by the credential-key check.
- **Raw Redis cluster credentials.**
  - No Lettuce span attribute may carry the Redis password (`db.connection_string` included, if a future instrumentation emits it) — see the Mandatory span attributes requirement above.
  - Connection URIs with embedded credentials (`redis://`, `rediss://`, `postgres(ql)://`; with or without a username) are compile-time-enforced by Tier 2.

This requirement is enforced via three defense-in-depth layers:
1. **Runtime stripping** at the SDK export pipeline via `ForbiddenAttributeStripper.kt`. This covers what the instrumentation records without a developer-written call: peer identity, the raw request URL, `db.statement` on Redis spans, and the value shapes `PiiScrubber` recognises in exception events (pgJDBC server-error detail, emails, IPs, coordinates, bearer tokens, JWTs).
2. **Compile-time lint** at developer-written call sites via `OtelForbiddenAttributeRule`:
   - anywhere-firing Tier 1 keys, Tier 2 value patterns and IP-axis shapes (§ "`OtelForbiddenAttributeRule` fences forbidden span-attribute writes");
   - attribute-key-position checks for `user_id`, user-identity aliases, location keys, credential keys, raw JWT-claim values and raw client-IP values (§ "`OtelForbiddenAttributeRule` checks attribute-key positions").
3. **Sentinel-string span-capture tests**, run in CI (not at staging), for the categories an instrumentation can actually leak:
   - chat content — `ChatRealtimeBroadcastSpanPairingTest`;
   - peer IP and the raw request URL (search query, path parameters, outbound query string) — `UrlQueryNeverExportedTest`, through the real Ktor server and client instrumentation and the production export pipeline (a pre-strip recorder proves the instrumentation records each value). The client IP arrives as `CF-Connecting-IP` + `X-Forwarded-For` and surfaces as `client.address`; the test engine cannot produce a real peer socket, so the `network.peer.*` / `net.*` keys are covered by `ForbiddenAttributeStripperTest`'s key-set assertions;
   - raw IP in the Lua key — `LettuceSpanCaptureTest`;
   - a raw user UUID in a Redis key or in pgJDBC server-error detail — `ForbiddenAttributeStripperTest`, which passes instrumentation-shaped spans through the stripper (a pre-strip recorder shows each fixture carries its UUID; for the exception event it also shows the SDK records `exception.*` as event attributes). The instrumentation side is pinned separately: `LettuceSpanCaptureTest` asserts that real Lettuce spans carrying `db.statement` carry `db.system` or `db.system.name` = `redis`, and `JdbcSanitizationTest` asserts that a failing statement's real JDBC span records an `exception` event carrying `exception.message`. So the strip conditions match the pinned instrumentation.

   Post content, the bearer token, JWT claims and the Redis password have no instrumentation path to a span attribute. No request or response body is recorded, no request-header capture is configured, JDBC statements are sanitized, claims reach spans only through developer-written writes, and the Redis password never reaches the Lettuce tracing layer: `RedisURI.create` holds it apart from the address, the tracer sees only the socket address, and the pinned Lettuce instrumentation emits no `db.connection_string`. These categories are defended by code review plus layers 1–2, not by an integration test; their scenarios below say so.

#### Scenario: Setting raw user_id on a span is a code-review blocker
- **GIVEN** a hypothetical PR adds `Span.setAttribute("user.id", userId.toString())` (raw UUID)
- **WHEN** a reviewer applies this requirement
- **THEN** the change is rejected; the PR must use `UserIdHasher.hash(userId)` instead (the compile-time lint also fires on this shape — § "`OtelForbiddenAttributeRule` checks attribute-key positions")

#### Scenario: `display_location` is the sanctioned location attribute key
- **GIVEN** a hypothetical PR adds `Span.setAttribute("display_location", fuzzedWkt)` where the value comes from the `display_location` column
- **WHEN** a reviewer applies this requirement
- **THEN** the change is acceptable only if the same PR amends the Grafana Cloud processor disclosure in `docs/06-Security-Privacy.md` § Consent Flow AND an equivalent write under `display_lat` / `actual_location` / `geo.lat` / any other location-token key is rejected

#### Scenario: No raw post content appears in any span
- **GIVEN** a hypothetical PR that writes a post's raw `content` into a span attribute, span name or span event (e.g. `withSpan("post.create", mapOf("content" to request.content))`)
- **WHEN** a reviewer applies this requirement
- **THEN** the change is rejected. No layer-3 test backs this category, because post content reaches no span through any instrumentation: the HTTP instrumentation records no request body, and JDBC spans carry the sanitized statement, never bound parameters

#### Scenario: No raw chat message content appears in any span
- **GIVEN** a chat send whose body content is `"sentinel-chat-content-DO-NOT-LEAK"` AND a test that captures the `"chat.realtime.publish"` span it emits (the one span that handles the content; the HTTP instrumentation records no request body)
- **WHEN** the captured span's name, attribute values and event attribute values are scanned for the literal sentinel
- **THEN** the literal does NOT appear

#### Scenario: No raw client IP / peer IP appears in any server span
- **GIVEN** a request arriving with `CF-Connecting-IP: 1.2.3.4` AND the upstream peer IP (Cloudflare edge) being some address `E` AND the OTel HTTP server instrumentation configured with the project's attribute-suppression for the OLD-semconv keys (`client.address` / `net.peer.ip` / `net.peer.port` / `net.sock.peer.addr` / `http.client_ip`) AND the NEW-semconv keys (`client.port` / `network.peer.address` / `network.peer.port`)
- **WHEN** the resulting Ktor server span is exported
- **THEN** none of the keys `client.address`, `client.port`, `net.peer.ip`, `net.peer.port`, `net.sock.peer.addr`, `http.client_ip`, `network.peer.address`, `network.peer.port` appear on the span AND no attribute value equals `"1.2.3.4"` or the peer IP `E`

#### Scenario: No raw client IP appears in Lua key on EVALSHA span
- **GIVEN** a request arriving with `CF-Connecting-IP: 1.2.3.4` that triggers an IP-axis rate-limit check (e.g., on `/health/live`) AND a test SpanRecorder captures the Lettuce `EVALSHA` span emitted by the rate-limit Lua call
- **WHEN** the captured span's `db.statement` attribute is scanned for the literal `"1.2.3.4"` (substring match, dotted-quad)
- **THEN** the literal does NOT appear AND the `db.statement` value carries the hashed form `{ip:[0-9a-f]{16}}` instead (output of `IpHasher.hash("1.2.3.4")`)

#### Scenario: No raw user UUID from a rate-limit key appears in an exported Redis span
- **GIVEN** a Lettuce-shaped span with `db.system = "redis"` AND `db.statement = "EVALSHA <sha> 1 {scope:rate_like_day}:{user:<uuid>} ? ?"`, a second one using the stable-semconv pair `db.system.name` / `db.query.text`, AND a JDBC span with `db.system = "postgresql"` and a sanitized `db.statement`, all recorded by a pre-strip recorder that shows `<uuid>`
- **WHEN** the spans pass through `ForbiddenAttributeStripper`
- **THEN** the Redis spans carry no `db.statement` or `db.query.text` and no attribute containing `<uuid>`, AND keep `db.system` and the command span name, AND the JDBC span keeps its `db.statement`

#### Scenario: No pgJDBC server-error detail appears in an exported exception event
- **GIVEN** a span that recorded an exception with pgJDBC's server-error shape (`ERROR: duplicate key value violates unique constraint "…"`, `Detail: Key (reporter_id, target_type, target_id)=(<uuid>, post, <uuid>) already exists.`, and a `Where:` line quoting SQL with a literal UUID), AND a pre-strip recorder that shows the UUIDs in the event's `exception.message` and `exception.stacktrace`
- **WHEN** the span passes through `ForbiddenAttributeStripper`
- **THEN** the exported exception event keeps its name, `exception.type` and the error text, its message carries `Key (reporter_id, target_type, target_id)=([redacted])` and `Where: [redacted]`, AND no event attribute contains either UUID

#### Scenario: No raw bearer token appears in any span
- **GIVEN** a hypothetical PR that captures request headers on server spans (e.g. `setCapturedRequestHeaders(listOf("Authorization"))` on `KtorServerTelemetry`) OR writes the bearer token into a span attribute
- **WHEN** a reviewer applies this requirement
- **THEN** the change is rejected. No layer-3 test backs this category: `KtorServerTelemetry` is installed without a captured-request-headers configuration, so the `Authorization` header reaches no span, and a developer-written attribute key carrying it (`authorization`, `bearer`, `access token`) is caught by layer 2's credential-key check

#### Scenario: No raw JWT claim appears in any span
- **GIVEN** a hypothetical PR that writes a raw JWT claim (`sub`, `aud`, `iss`, or a custom claim) onto a span, under a `jwt.*` key or any other key
- **WHEN** a reviewer applies this requirement AND layer 2 runs
- **THEN** the change is rejected: the `user.id` attribute uses the truncated `UserIdHasher.hash(...)` form, and layer 2 fires on the `jwt.sub` / `jwt.aud` / `jwt.iss` keys anywhere and on a raw claim value (`.sub`, `payload.subject`) under any attribute key. No layer-3 test backs this category, because claims reach spans only through developer-written writes

#### Scenario: No raw search query appears in any span
- **GIVEN** a `GET /api/v1/search?q=<sentinel>` request where `<sentinel>` is the well-known string `"sentinel-search-query-DO-NOT-LEAK"`, a request to an unrouted path carrying the same sentinel in its query string, AND an outbound Ktor-client request whose URL query carries it, all traced by the real Ktor instrumentation into the production export pipeline (`ForbiddenAttributeStripper`) with a capturing exporter
- **WHEN** the exported spans' names, attribute values and event attribute values are scanned for the literal sentinel
- **THEN** the literal does NOT appear AND no exported span carries `url.query`, `url.path`, `url.full`, `http.target` or `http.url` AND the search server span's `http.route` is the route pattern `"/api/v1/search"`

#### Scenario: No raw Redis password appears in `db.connection_string` (Lettuce auto-instrumentation)
- **GIVEN** the production Lettuce client is built from a Redis URI carrying a password (`redis://default:<password>@<host>:<port>/0`) via `RedisURI.create(...)`, AND a hypothetical PR that writes a credentialed Redis URI into a span attribute
- **WHEN** Lettuce spans are produced AND a reviewer applies this requirement AND layer 2 runs
- **THEN** the password appears in no Lettuce span: `RedisURI.create` holds it in `RedisURI.password`, the Lettuce tracer receives only the socket address, and the pinned Lettuce instrumentation emits no `db.connection_string`. The PR is rejected, and a credentialed `redis://` / `rediss://` literal is caught by layer 2 Tier 2. No layer-3 test backs this category
