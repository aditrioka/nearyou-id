## MODIFIED Requirements

### Requirement: `IpHasher` SHALL anonymize client IP for span-attribute and rate-limit-key surfaces

`:infra:otel` SHALL expose `IpHasher.hash(ip: String): String` that returns the first 16 hex characters of `SHA-256(ip.toByteArray(StandardCharsets.UTF_8))` (16 hex = 64-bit truncated digest). Every site that constructs an IP-axis Redis key for the `RateLimiter.tryAcquireByKey` overload SHALL go through this helper, by way of the `rateLimitIpHash` wrapper defined in [`rate-limit-infrastructure/spec.md`](../rate-limit-infrastructure/spec.md) § "IP-axis rate-limit keys bucket IPv6 clients by their /64 prefix" (never by passing the client IP to it directly). Embedding the raw IPv4 dotted-quad or IPv6 colon-delimited literal in the Lua key (which surfaces in Tempo `db.statement` span attributes on the Lettuce `EVALSHA` span AND in the `key=` field of structured logs mandated by [`rate-limit-infrastructure/spec.md`](../rate-limit-infrastructure/spec.md)) is forbidden.

The truncation length and digest function are fixed (changing them is an explicit follow-up change requiring a separate proposal). The shape mirrors `UserIdHasher` ("first 16 hex chars of `SHA-256(...)`"), keeping the operator mental model unified across user/IP/token correlation IDs.

`IpHasher.hash` MUST `require(ip.isNotBlank())` defensively — blank input is a `clientIp` extraction regression and silently collapsing disparate requests to a single shared rate-limit bucket would invert the intent of the limiter. The fail-fast guard makes regressions in `ClientIpExtractor` immediately observable.

`IpHasher` accepts whatever non-blank string the caller supplies (for rate-limit keys, `rateLimitIpSubject(clientIp)`, which is an IPv4 literal, a canonical IPv6 `/64` string, or a non-literal fallback passed through). It does NOT normalize IPv6 forms (`::1` vs `0:0:0:0:0:0:0:1` vs `2001:DB8::1` vs `2001:db8::1` all hash differently) AND it does NOT trim whitespace (`"1.2.3.4 "` vs `"1.2.3.4"` hash differently — `ClientIpExtractor` is the canonical trim site). Normalisation for rate-limit keys (IPv6 `/64` bucketing, canonical IPv6 text, IPv4-mapped to IPv4) lives in the `rateLimitIpSubject` wrapper, not in this helper, so the hasher stays byte-exact on its input.

#### Scenario: Hash is deterministic
- **GIVEN** an IP literal `I` (e.g., `"1.2.3.4"`)
- **WHEN** `IpHasher.hash(I)` is invoked twice
- **THEN** both calls return the identical 16-character hex string

#### Scenario: Hash differs between distinct IPs
- **GIVEN** two distinct IP literals `I1 != I2` (e.g., `"1.2.3.4"` and `"5.6.7.8"`)
- **WHEN** `IpHasher.hash(I1)` and `IpHasher.hash(I2)` are computed
- **THEN** the two return values differ

#### Scenario: Hash output is exactly 16 hex characters
- **GIVEN** any non-blank IP literal
- **WHEN** `IpHasher.hash(ip)` is invoked
- **THEN** the return value matches the regex `^[0-9a-f]{16}$`

#### Scenario: Hash output is exactly 16 hex characters across many random IPv4 addresses
- **GIVEN** 1000 randomly-generated IPv4 literals (each `<a>.<b>.<c>.<d>` with `0 <= a,b,c,d <= 255`)
- **WHEN** `IpHasher.hash(ip)` is invoked for each
- **THEN** every return value matches the regex `^[0-9a-f]{16}$`

#### Scenario: IPv6 input produces 16-hex output
- **GIVEN** the IPv6 literal `"2001:db8::1"`
- **WHEN** `IpHasher.hash(ip)` is invoked
- **THEN** the return value matches the regex `^[0-9a-f]{16}$` (no IPv6-specific path; same shape as IPv4)

#### Scenario: Blank input fails fast
- **GIVEN** a blank IP literal (`""`, `" "`, `"\t"`, or any string where `ip.isBlank()` is true)
- **WHEN** `IpHasher.hash(ip)` is invoked
- **THEN** an `IllegalArgumentException` is thrown (via `require(ip.isNotBlank())`) — defensive guard against a regression in `ClientIpExtractor` that would otherwise collapse disparate requests to one bucket

#### Scenario: Whitespace is not trimmed
- **GIVEN** the IP literal `"1.2.3.4"` and the same value with trailing whitespace `"1.2.3.4 "`
- **WHEN** `IpHasher.hash` is invoked on each
- **THEN** the two return values differ (no implicit trim — `ClientIpExtractor` is the canonical trim site, the hasher is byte-exact on its input)

#### Scenario: IPv6 case sensitivity is preserved
- **GIVEN** the IPv6 literal `"2001:DB8::1"` and its lowercase form `"2001:db8::1"`
- **WHEN** `IpHasher.hash` is invoked on each
- **THEN** the two return values differ (the hasher itself never normalizes; rate-limit IPv6 normalization happens before it, in `rateLimitIpSubject`)
