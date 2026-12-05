# client-ip-extraction Specification

## Purpose

The client-ip-extraction capability provides the Ktor `ClientIpExtractor` plugin, which fills a `clientIp` request-context attribute. The plugin trusts `CF-Connecting-IP` only when the request carries the `X-Origin-Verify` header that Cloudflare injects and that header matches the `cloudflare-origin-secret` slot (constant-time). Otherwise it falls back to the rightmost `X-Forwarded-For` hop that Google's front end appends, then to `remoteAddress`, so a client that bypasses Cloudflare cannot choose its IP. Every consumer that needs the caller's IP reads `clientIp` instead of headers: the IP-axis rate limiters, `login_events.ip` and the admin audit `ip`. The `RawXForwardedForRule` Detekt rule fails CI on any direct `X-Forwarded-For` / `CF-Connecting-IP` access, or use of Ktor's forwarded-header plugins, outside the extractor. While the slot is unset the gate fails soft (the pre-gate behaviour, plus an alert line at boot). The defensive `"unknown"` fallback means extraction never fails a request.

## Requirements
### Requirement: `clientIp` Ktor request-context value

A Ktor request-context attribute SHALL be populated at the top of the request pipeline with the resolved client IP address. The value MUST be reachable from any downstream handler via a typed accessor (e.g., `call.clientIp`) and MUST follow the canonical precedence ladder defined in [`docs/05-Implementation.md` § Client IP Extraction](docs/05-Implementation.md):

1. `CF-Connecting-IP`, only when it is **trusted** per the "Origin-secret trust gate for CF-Connecting-IP" requirement AND carries exactly one value that is an IPv4 or IPv6 literal.
2. Otherwise, the **rightmost** comma-separated entry of `X-Forwarded-For`, taken across all `X-Forwarded-For` header lines in order, when that entry is an IPv4 or IPv6 literal. That entry is the hop Google's front end appends for the connection it accepted, so the client cannot write it. Entries to its left are client-supplied and MUST NOT be used, not even when the rightmost entry is malformed.
3. Otherwise, `call.request.origin.remoteAddress` (the socket peer as an address string, with no reverse-DNS lookup) when non-blank.
4. Otherwise, the literal string `"unknown"`, so call-sites that key on it get a deterministic bucket rather than crashing.

IP-literal validation MUST use the project's single literal check (`InetSanitizer.isInetLiteral`), which never performs a DNS lookup. A value that fails it drops to the next rung. The resolved IP MUST be a string (NOT a parsed `InetAddress`) and MUST NOT be transformed (no normalization, no IPv6→IPv4 mapping) beyond trimming leading/trailing whitespace from each header value or entry.

The trusted-hop depth for rung 2 is one: Cloud Run without an external load balancer. A change that puts an external Application Load Balancer in front (which appends `CLIENT_IP,LB_IP`) MUST move rung 2 to the second entry from the right in the same change.

The intercept MUST run **before** authentication, rate-limiting, and any business handler.

#### Scenario: Trusted CF-Connecting-IP takes precedence
- **WHEN** the origin secret is configured AND a request arrives with a matching `X-Origin-Verify`, `CF-Connecting-IP: 1.2.3.4` AND `X-Forwarded-For: 5.6.7.8, 9.10.11.12`
- **THEN** `call.clientIp == "1.2.3.4"`

#### Scenario: Falls back to the rightmost XFF entry when CF-Connecting-IP is absent
- **WHEN** a request arrives without `CF-Connecting-IP` AND with `X-Forwarded-For: 5.6.7.8, 9.10.11.12`
- **THEN** `call.clientIp == "9.10.11.12"` (the GFE-appended hop, NOT the client-supplied first entry)

#### Scenario: Rightmost entry is taken across multiple XFF header lines
- **WHEN** a request carries two `X-Forwarded-For` header lines, `5.6.7.8` and then `9.10.11.12, 13.14.15.16`
- **THEN** `call.clientIp == "13.14.15.16"`

#### Scenario: IPv6 CF-Connecting-IP is returned verbatim
- **WHEN** a trusted `CF-Connecting-IP: 2001:db8::1` arrives
- **THEN** `call.clientIp == "2001:db8::1"`

#### Scenario: IPv6 rightmost XFF hop is returned verbatim
- **WHEN** an untrusted request arrives with `X-Forwarded-For: 198.51.100.7, 2001:db8::2`
- **THEN** `call.clientIp == "2001:db8::2"`

#### Scenario: IPv6 with an embedded IPv4 tail is an IP literal
- **WHEN** a trusted `CF-Connecting-IP: ::ffff:1.2.3.4` arrives, OR an untrusted request's rightmost XFF entry is `64:ff9b::1.2.3.4`
- **THEN** `call.clientIp` is that value verbatim (the embedded tail must itself be a valid dotted quad)

#### Scenario: Malformed CF-Connecting-IP drops to the XFF hop
- **WHEN** a trusted request carries `CF-Connecting-IP: not-an-ip` AND `X-Forwarded-For: 9.10.11.12`
- **THEN** `call.clientIp == "9.10.11.12"`

#### Scenario: Malformed rightmost XFF entry drops to remoteAddress, never to an earlier entry
- **WHEN** a request without `CF-Connecting-IP` carries `X-Forwarded-For: 5.6.7.8, garbage`
- **THEN** `call.clientIp` equals `call.request.origin.remoteAddress` (or `"unknown"` when that is blank) AND is NOT `"5.6.7.8"`

#### Scenario: Falls back to remoteAddress when both proxy headers absent
- **WHEN** a request arrives with neither `CF-Connecting-IP` nor `X-Forwarded-For`
- **THEN** `call.clientIp` equals `call.request.origin.remoteAddress` AND is not `"unknown"`

#### Scenario: Returns "unknown" when extraction fails entirely
- **WHEN** all three sources are empty, null, or invalid
- **THEN** `call.clientIp == "unknown"` (no exception, deterministic bucket key)

#### Scenario: Trims whitespace
- **WHEN** a trusted header value is `CF-Connecting-IP:   1.2.3.4   ` (leading/trailing whitespace from a misbehaving proxy)
- **THEN** `call.clientIp == "1.2.3.4"`

#### Scenario: A non-literal clientIp is sanitized at INET write sites
- **WHEN** the ladder resolves a value that is not an IP literal (e.g., `"unknown"`, or a test engine's `"localhost"` remote address)
- **THEN** `InetSanitizer.orFallback` substitutes the caller's fallback (`"0.0.0.0"` for `admin_sessions.ip`, NULL for `admin_actions_log.ip` / `login_events.ip`), so the `?::inet` cast never throws

#### Scenario: Direct `X-Forwarded-For` reads forbidden
- **WHEN** searching `backend/ktor/src/main/**` for `request.headers["X-Forwarded-For"]` or `header("X-Forwarded-For")`
- **THEN** zero matches outside the `ClientIpExtractor` itself (CI lint rule enforces this — direct reads bypass the extractor's spoof-protection ladder)

### Requirement: Ktor intercept registered as a `RouteScopedPlugin`

The extractor SHALL be implemented as a Ktor `RouteScopedPlugin` (or equivalent application-level intercept on `Plugins` phase) registered before any other plugin that consumes `clientIp`. The plugin MUST:

- Run on every request that reaches the Ktor router (no path filter).
- Set the `clientIp` attribute exactly once per request.
- Be idempotent if invoked twice (e.g., during reverse proxy hop nesting) — the second invocation MUST observe the existing attribute and skip re-resolution.

The plugin MUST be installed in `Application.module()` before `installAuth(...)` and before any rate-limiter wiring.

#### Scenario: Plugin runs before auth
- **WHEN** examining `Application.module()` install order
- **THEN** the `ClientIpPlugin` install statement appears before `installAuth(...)` AND before any `RateLimiter` Koin binding consumption

#### Scenario: Plugin sets attribute exactly once
- **WHEN** a request flows through the plugin AND a downstream interceptor inspects `call.attributes`
- **THEN** the `ClientIp` attribute key is present exactly once (no duplicate keys)

### Requirement: Detekt rule `RawXForwardedForRule`

A Detekt rule under `:lint:detekt-rules` SHALL flag, outside the `ClientIpExtractor` source file:

- any string literal naming `X-Forwarded-For` or `CF-Connecting-IP` (case-insensitive), which covers `request.headers["X-Forwarded-For"]`, `call.request.header("CF-Connecting-IP")` and `call.request.headers.get(...)` alike. A direct `CF-Connecting-IP` read would skip the origin-secret trust gate;
- any reference to `HttpHeaders.XForwardedFor`;
- any reference to Ktor's `XForwardedHeaders` or `ForwardedHeaders` plugins, which rewrite `origin.remoteAddress` from the client-written first `X-Forwarded-For` entry. Import directives SHALL NOT be reported, so one use reports once.

The rule's allow-list MUST include the extractor itself; everything else fails the lint with a message pointing at the canonical extractor and at `docs/05-Implementation.md` § Client IP Extraction.

The rule MUST be wired into the Detekt configuration so that `./gradlew :lint:detekt-rules:test` AND `./gradlew detekt` both run it on every CI build.

#### Scenario: Direct XFF read flagged
- **WHEN** a Kotlin file outside `ClientIpExtractor.kt` contains `call.request.header("X-Forwarded-For")`
- **THEN** the Detekt rule fails the build with a message naming the file and pointing to `ClientIpExtractor` as the canonical reader

#### Scenario: ClientIpExtractor itself is allow-listed
- **WHEN** the extractor's own source file reads `X-Forwarded-For` as part of the precedence ladder
- **THEN** the Detekt rule does NOT flag the read (the extractor is the single sanctioned consumer)

#### Scenario: Direct CF-Connecting-IP read flagged
- **WHEN** a Kotlin file outside `ClientIpExtractor.kt` contains `headers["cf-connecting-ip"]`
- **THEN** the Detekt rule reports exactly one finding

#### Scenario: Header constant and forwarded-headers plugin flagged
- **WHEN** a Kotlin file outside `ClientIpExtractor.kt` reads `HttpHeaders.XForwardedFor`, OR imports and installs `XForwardedHeaders`
- **THEN** the Detekt rule reports exactly one finding per use (the import line is not reported)

### Requirement: Origin-secret trust gate for CF-Connecting-IP

The extractor SHALL trust `CF-Connecting-IP` only when the request provably transited our Cloudflare zone. The proof is a secret header that a Cloudflare Transform Rule on our zone sets on every request to the API host: `X-Origin-Verify: <secret>`. A check that the peer belongs to Cloudflare's published IP ranges MUST NOT be used as the proof. A Worker on any Cloudflare account can fetch the origin with an arbitrary `CF-Connecting-IP` from inside those ranges.

- The secret SHALL be resolved once, when the plugin is installed, from the Secret Manager slot `cloudflare-origin-secret` via `SecretResolver.resolve("cloudflare-origin-secret")` (env `CLOUDFLARE_ORIGIN_SECRET`; staging slot `staging-cloudflare-origin-secret`, bound by `--set-secrets` in `.github/workflows/deploy-staging.yml`).
- The slot value MAY hold several secrets separated by `,` (whitespace trimmed, blanks dropped), so a rotation can accept the old and new value at once. Each configured value SHALL be retained only as its SHA-256 digest: the plugin SHALL clear the raw value from its configuration once it has computed the digests.
- A request SHALL be **trusted** when it carries exactly one `X-Origin-Verify` value whose SHA-256 digest equals one of the configured digests. The comparison MUST be constant-time (`MessageDigest.isEqual` over fixed-length digests) and MUST evaluate every configured digest without short-circuiting.
- A request with no `X-Origin-Verify`, a blank one, more than one value, or a non-matching one is **untrusted**. Its `CF-Connecting-IP` MUST be ignored and the ladder continues at the rightmost-XFF rung.
- **Fail-soft when unset:** when the slot resolves to null or blank, `CF-Connecting-IP` SHALL be trusted, as before this gate existed, so the limiters never fall back to keying every Cloudflare-proxied request on a Cloudflare edge IP. The plugin SHALL then emit exactly one log line at install, `event=client_ip_origin_secret_unset`, naming only the slot. It SHALL be a WARN by default and an ERROR (which reaches Sentry) where the deployment requires the slot, which `Application.module()` sets for `ktor.environment` `staging` and `production`. Either way the request path stays fail-soft. The `call.clientIp` accessor's defensive path, used when the plugin is not installed, SHALL resolve in this unset mode.
- The `X-Origin-Verify` value and the configured secret MUST NOT appear in any log line, MDC value, span attribute or Sentry event.
- The operator guidance (slot creation, Transform Rule, rotation order, rollback) SHALL live in `docs/07-Operations.md`. The extractor's KDoc SHALL cite it together with [`docs/05-Implementation.md` § Client IP Extraction](docs/05-Implementation.md) and the load-balancer hop-depth note.

#### Scenario: Spoofed CF-Connecting-IP from a client that bypasses Cloudflare is ignored
- **GIVEN** the origin secret is configured
- **WHEN** a request without `X-Origin-Verify` arrives with `CF-Connecting-IP: 1.2.3.4` AND `X-Forwarded-For: 198.51.100.7, 203.0.113.9`
- **THEN** `call.clientIp == "203.0.113.9"`

#### Scenario: Mismatched secret is ignored
- **GIVEN** the origin secret is configured
- **WHEN** a request carries `X-Origin-Verify: <wrong value>`, `CF-Connecting-IP: 1.2.3.4` AND `X-Forwarded-For: 203.0.113.9`
- **THEN** `call.clientIp == "203.0.113.9"`

#### Scenario: Matching secret is honoured
- **GIVEN** the origin secret is configured
- **WHEN** a request carries the matching `X-Origin-Verify`, `CF-Connecting-IP: 1.2.3.4` AND `X-Forwarded-For: 1.2.3.4, 172.68.242.34`
- **THEN** `call.clientIp == "1.2.3.4"` (the real client, NOT the Cloudflare edge hop)

#### Scenario: Either value of a rotation pair is honoured
- **GIVEN** the slot holds `NEW,OLD`
- **WHEN** one request carries `X-Origin-Verify: NEW` and another carries `X-Origin-Verify: OLD`, each with `CF-Connecting-IP: 1.2.3.4`
- **THEN** both resolve `call.clientIp == "1.2.3.4"`

#### Scenario: Blank or duplicated secret headers never match
- **GIVEN** the origin secret is configured
- **WHEN** a request carries an empty `X-Origin-Verify`, OR two `X-Origin-Verify` values (one of them correct), with `CF-Connecting-IP: 1.2.3.4` AND `X-Forwarded-For: 203.0.113.9`
- **THEN** `call.clientIp == "203.0.113.9"`

#### Scenario: Unset slot keeps the pre-gate behaviour and warns once
- **GIVEN** the `cloudflare-origin-secret` slot resolves to null or blank
- **WHEN** the plugin is installed AND a request arrives with `CF-Connecting-IP: 1.2.3.4` and no `X-Origin-Verify`
- **THEN** `call.clientIp == "1.2.3.4"`
- **AND** exactly one WARN log line carrying `event=client_ip_origin_secret_unset` was emitted at install

#### Scenario: Unset slot where the slot is required alerts at ERROR
- **GIVEN** the slot resolves to null AND the plugin is installed with the required-slot flag (staging / production)
- **WHEN** a request arrives with `CF-Connecting-IP: 1.2.3.4` and no `X-Origin-Verify`
- **THEN** `call.clientIp == "1.2.3.4"` (still fail-soft)
- **AND** exactly one ERROR log line carrying `event=client_ip_origin_secret_unset` was emitted at install
- **AND** a configured slot emits no such line, whatever the flag

#### Scenario: The raw secret is not retained after install
- **GIVEN** the plugin is installed with a configured secret
- **WHEN** installation completes
- **THEN** the plugin configuration's raw secret value is null
- **AND** a request carrying the matching `X-Origin-Verify` is still trusted (the digest verifies)

#### Scenario: The secret never reaches logs, spans or Sentry
- **GIVEN** the origin secret is configured AND the request passes through `CallLogging`, the Ktor server OTel telemetry and a handler that logs an ERROR (a Sentry event)
- **WHEN** the request carries the matching `X-Origin-Verify`
- **THEN** the secret value appears in no captured log message or MDC value, no span attribute, and nowhere in the serialized Sentry envelope

#### Scenario: Production wiring binds the bare slot
- **WHEN** reading `Application.module()` and `.github/workflows/deploy-staging.yml`
- **THEN** `ClientIpExtractorPlugin` is installed with the value of `resolve("cloudflare-origin-secret")` (the bare slot, never `secretKey(...)` output) and with the required-slot flag set for `ktor.environment` `staging` or `production`, AND the staging deploy's `--set-secrets` maps `CLOUDFLARE_ORIGIN_SECRET=staging-cloudflare-origin-secret:latest`

#### Scenario: Operator guidance documented
- **WHEN** reading the `ClientIpExtractor` source file
- **THEN** its KDoc cites `docs/05-Implementation.md` § Client IP Extraction and the `docs/07-Operations.md` origin-secret runbook AND states the fail-soft unset mode and the load-balancer hop-depth note

