## ADDED Requirements

### Requirement: IP-axis rate-limit keys bucket IPv6 clients by their /64 prefix

Every IP-axis rate-limit key SHALL take its `{ip:<hashed-ip>}` value from `rateLimitIpHash(clientIp)` (`backend/ktor`, package `id.nearyou.app.common`), which is `IpHasher.hash(rateLimitIpSubject(clientIp))`. An IP-axis call site SHALL NOT pass the client IP to `IpHasher.hash` directly. An IPv6 client usually holds at least a /64 and can bind a fresh source address per request, so keying on the full address hands it a fresh bucket per request.

The bucket subject `rateLimitIpSubject(clientIp)` is:

- **IPv4 literal:** the value verbatim, so every IPv4 key is byte-identical to the key before this requirement.
- **IPv4-mapped IPv6 literal** (`::ffff:a.b.c.d`, in any textual form): its dotted-quad IPv4 address, so it shares the plain IPv4 bucket and is never collapsed into `::/64` with every other mapped client.
- **Any other IPv6 literal:** its /64 network in one canonical text form: the address with its low 64 bits zeroed, written as eight lowercase colon-separated hex groups without leading zeros or `::` compression, followed by `/64` (for example `2001:db8:1:2:0:0:0:0/64`). Case, zero-padding and compression therefore never split one client's bucket.
- **Not an IP literal** per `InetSanitizer.isInetLiteral` (the `"unknown"` fallback, a test engine's `"localhost"`, malformed colon strings): the value verbatim. It keeps its existing shared bucket, and blank input still fails `IpHasher`'s non-blank guard.

Literal detection SHALL use the project's single literal check (`InetSanitizer.isInetLiteral`) and SHALL NOT perform a DNS lookup. The normalisation applies to the limiter key only: `call.clientIp` stays the full address (per `client-ip-extraction`), and so do the stored `INET` columns (`login_events.ip`, `admin_sessions.ip`, `admin_actions_log.ip`). Per-key caps are unchanged: one IPv6 /64 is held to the cap of one IPv4 address, the same sharing an IPv4 household or NAT already has.

#### Scenario: IPv4 keys are unchanged
- **WHEN** `rateLimitIpHash` is computed for an IPv4 literal such as `203.0.113.7`
- **THEN** the bucket subject is `203.0.113.7` verbatim AND the hash equals `IpHasher.hash("203.0.113.7")`

#### Scenario: Addresses inside one IPv6 /64 share a bucket
- **WHEN** an IPv6 client sends 61 requests to `/health/live` within 60 seconds, each from a different address inside `2001:db8:1:2::/64`
- **THEN** the first 60 are admitted AND the 61st returns `429 Too Many Requests`
- **AND** every request is keyed `{scope:health}:{ip:<IpHasher.hash("2001:db8:1:2:0:0:0:0/64")>}`

#### Scenario: Different /64 prefixes keep distinct buckets
- **WHEN** `rateLimitIpHash` is computed for `2001:db8:1:2::1` and for `2001:db8:1:3::1`
- **THEN** the two hashes differ AND a request from `2001:db8:1:3::1` is admitted while `2001:db8:1:2::/64` is over its cap

#### Scenario: Textual forms of one /64 share a bucket
- **WHEN** `rateLimitIpSubject` is computed for `2001:DB8:1:2::1`, `2001:0db8:0001:0002:0000:0000:0000:0001` and `2001:db8:1:2:0:0:0:1`
- **THEN** each subject is `2001:db8:1:2:0:0:0:0/64`

#### Scenario: IPv4-mapped IPv6 shares the plain IPv4 bucket
- **WHEN** `rateLimitIpSubject` is computed for `::ffff:203.0.113.7` and for its hex form `::FFFF:cb00:7107`
- **THEN** both subjects are `203.0.113.7` AND `rateLimitIpHash("::ffff:203.0.113.7")` equals `rateLimitIpHash("203.0.113.7")`
- **AND** two different mapped addresses keep distinct hashes (no collapse into `::/64`)

#### Scenario: Non-literal values pass through unchanged
- **WHEN** `rateLimitIpSubject` is computed for `"unknown"`, `"localhost"`, `":::"` or `"fe80::1%eth0"`
- **THEN** the subject is the value verbatim AND no DNS lookup is performed

#### Scenario: Blank input still fails fast
- **WHEN** `rateLimitIpHash("")` is invoked
- **THEN** it throws `IllegalArgumentException` from `IpHasher`'s non-blank guard

#### Scenario: The key never carries a raw address
- **WHEN** `rateLimitIpHash` is computed for an IPv4, IPv6, IPv4-mapped or `"unknown"` input
- **THEN** the result matches `^[0-9a-f]{16}$`

#### Scenario: Signin buckets an IPv6 client by its /64 and still records the full address
- **WHEN** with a signin cap of 1, signin requests arrive from `2001:db8:1:2::1`, then `2001:db8:1:2::2`, then `2001:db8:1:3::1`
- **THEN** the responses are admitted, `429`, admitted
- **AND** the `login_events` rows record `2001:db8:1:2::1` and `2001:db8:1:3::1` in full

#### Scenario: No IP-axis call site bypasses the bucket subject
- **WHEN** any Kotlin file under `backend/ktor/src/main` other than `common/RateLimitIp.kt` imports or names `id.nearyou.app.infra.otel.IpHasher`
- **THEN** the source-scan guard in `RateLimitIpTest` fails, so a limiter key cannot hash the client IP without the /64 subject

#### Scenario: The resolved client IP is not normalised
- **WHEN** a request arrives with a trusted IPv6 `CF-Connecting-IP`
- **THEN** `call.clientIp` is that IPv6 literal verbatim (the /64 normalisation happens only inside the limiter key)

## MODIFIED Requirements

### Requirement: `RateLimiter` interface in `:core:domain`

An interface `id.nearyou.app.core.domain.ratelimit.RateLimiter` SHALL exist in `:core:domain`. The interface MUST define exactly three methods:

```kotlin
fun tryAcquire(userId: UUID, key: String, capacity: Int, ttl: Duration): Outcome
fun tryAcquireByKey(key: String, capacity: Int, ttl: Duration): Outcome
fun releaseMostRecent(userId: UUID, key: String)
```

`Outcome` MUST be declared as a sealed interface in Kotlin with exactly two implementing data classes (mirroring V9 `ReportRateLimiter.Outcome` byte-for-byte — see `backend/ktor/src/main/kotlin/id/nearyou/app/moderation/ReportRateLimiter.kt:90-94`):

```kotlin
sealed interface Outcome {
    data class Allowed(val remaining: Int) : Outcome
    data class RateLimited(val retryAfterSeconds: Long) : Outcome
}
```

- `Allowed.remaining` is the number of slots left in the window AFTER consumption.
- `RateLimited.retryAfterSeconds` is the seconds until the oldest counted event ages out, suitable for a `Retry-After` HTTP header. MUST be coerced to at least 1.

The `key` parameter is the full hash-tag-formatted Redis key constructed by the caller (the limiter does not synthesize it). The `ttl` parameter is the Redis key TTL — daily callers pass `computeTTLToNextReset(userId)`; hourly callers pass `Duration.ofHours(1)` directly; sub-hourly anti-scrape callers (e.g., `/health` 60-second window) pass the window duration directly.

`tryAcquire` MUST be atomic across concurrent calls with the same `userId + key`: two simultaneous requests at slot `capacity` MUST NOT both observe `Allowed`. The `userId` parameter feeds into per-user telemetry (logs, metrics) and serves as the input to `computeTTLToNextReset(userId)` when the caller is a daily-cap site.

`tryAcquireByKey` MUST be atomic across concurrent calls with the same `key`: two simultaneous requests at slot `capacity` MUST NOT both observe `Allowed`. It is the axis-agnostic counterpart of `tryAcquire` for non-user-keyed buckets (IP, geocell, fingerprint, global circuit-breaker, etc.). It MUST share the **identical** Redis-side Lua sliding-window implementation as `tryAcquire` — no separate script, no behavioral divergence — only the call-site contract differs (no `userId`, no WIB-stagger TTL inference). Telemetry MUST tag the call with the `key` rather than a `userId`.

The convention for IP-keyed callers (the first such call site is the `health-check` capability) is the hash-tag key shape `{scope:<role>}:{ip:<hashed-ip>}` constructed by the caller from `rateLimitIpHash(clientIp)` — `IpHasher.hash` over the bucket subject defined in "IP-axis rate-limit keys bucket IPv6 clients by their /64 prefix", so an IPv6 client is keyed by its /64 rather than its full address (per the project critical invariant: callers use the `clientIp` request-context value resolved by the `client-ip-extraction` capability — `CF-Connecting-IP` only behind its origin-secret gate, else the rightmost `X-Forwarded-For` hop — and never read `X-Forwarded-For` or `CF-Connecting-IP` themselves; per the privacy posture: raw IP values MUST NOT appear in Lua keys — they leak into Tempo `db.statement` span attributes and the `key=` structured-log field). `IpHasher` is the sanctioned anonymization helper exported from `:infra:otel` (sibling of `UserIdHasher`, same shape: first 16 hex of `SHA-256(ip.toByteArray(StandardCharsets.UTF_8))`).

`releaseMostRecent` MUST pop the most-recently-added entry for `userId + key`. No-op if the bucket is empty (defensive — callers only invoke it after a successful `tryAcquire`). A `releaseMostRecent` overload for `tryAcquireByKey` is intentionally NOT introduced in this MODIFIED iteration: the only `tryAcquireByKey` call site at the time of this change (`/health/*` anti-scrape) does not exhibit the idempotent-re-action pattern (likes/posts re-application) that `releaseMostRecent` exists to support. A future change MAY add `releaseMostRecentByKey` if a key-axis call site needs the same idempotent-release affordance.

#### Scenario: Interface lives in :core:domain
- **WHEN** running `find core/domain/src/main -name 'RateLimiter.kt'`
- **THEN** exactly one file is found AND its package is `id.nearyou.app.core.domain.ratelimit`

#### Scenario: Outcome shape matches V9 ReportRateLimiter precedent
- **WHEN** comparing `Outcome.Allowed`, `Outcome.RateLimited` field names
- **THEN** they match `id.nearyou.app.moderation.ReportRateLimiter.Outcome.Allowed.remaining` and `Outcome.RateLimited.retryAfterSeconds` from V9 byte-for-byte

#### Scenario: Concurrent tryAcquire at capacity boundary
- **WHEN** ten concurrent calls (issued via `runBlocking { (1..10).map { async(Dispatchers.IO) { tryAcquire(userId, key, capacity = 10, ttl = ...) } }.awaitAll() }` — real parallel coroutines, NOT a sequential loop) execute against an empty bucket
- **THEN** exactly ten observe `Allowed` AND any 11th concurrent call observes `RateLimited`

#### Scenario: Concurrent tryAcquireByKey at capacity boundary
- **WHEN** sixty concurrent calls (real parallel coroutines, not a sequential loop) execute against an empty bucket via `tryAcquireByKey(key = "{scope:health}:{ip:abc123def4567890}", capacity = 60, ttl = Duration.ofSeconds(60))`
- **THEN** exactly sixty observe `Allowed` AND any 61st concurrent call observes `RateLimited`

#### Scenario: tryAcquireByKey shares Lua script with tryAcquire
- **WHEN** comparing the Redis-side Lua script invoked by `tryAcquireByKey` vs `tryAcquire` in the `:infra:redis` `RedisRateLimiter` implementation
- **THEN** the SHA1 hash of the script bytes is identical (the implementations MUST converge on the same `EVALSHA` cache slot — divergence is a spec violation)

#### Scenario: tryAcquireByKey omits userId from telemetry
- **WHEN** `tryAcquireByKey(key = "{scope:health}:{ip:abc123def4567890}", capacity = 60, ttl = Duration.ofSeconds(60))` is invoked AND a structured log is emitted
- **THEN** the log entry includes `key=<key>` AND does NOT include a `user_id` field (and MUST NOT log a sentinel UUID like `00000000-0000-0000-0000-000000000000` — sentinel-UUID values are a code smell and forbidden)

#### Scenario: IP-axis key shape uses hashed IP, never raw
- **WHEN** any IP-axis caller (e.g., the `health-check` capability) constructs a Redis key for `tryAcquireByKey`
- **THEN** the `<addr>` segment in `{scope:<role>}:{ip:<addr>}` MUST be the result of `rateLimitIpHash(clientIp)` (`IpHasher`'s 16-hex truncated SHA-256 from `:infra:otel`, over the /64-bucketed subject) AND MUST NOT be the raw IPv4 dotted-quad or IPv6 colon-delimited literal AND any literal matching the regex `\b\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}\b` or containing `::` between brace segments is a spec violation AND any structured log field carrying an IP-derived value alongside the rate-limit `key=<key>` field (per the telemetry log mandate above) MUST contain only the hashed form — emitting a `key.ip = <raw>` alias or any sibling log field with the raw IP literal is forbidden by the same posture

#### Scenario: releaseMostRecent on empty bucket is a no-op
- **WHEN** `releaseMostRecent(userId, key)` is called against a key that has never been written OR a key whose entries have all aged out and been pruned
- **THEN** the call returns without error AND the bucket size remains 0 AND no Redis error is propagated to the caller (defensive contract — the only legitimate caller is the no-op-idempotent path which only invokes after a successful `tryAcquire`, but the implementation MUST still tolerate the empty-bucket case for future call sites)

#### Scenario: releaseMostRecent reverses the most recent slot
- **WHEN** a caller observes `Allowed` then calls `releaseMostRecent` immediately AND then `tryAcquire` is called again with the same `(userId, key)`
- **THEN** the second `tryAcquire` succeeds (the first slot was returned)

### Requirement: Application-level rate limits on the unauthenticated auth endpoints

The system SHALL apply an in-process, IP-hash-keyed rate limiter to the three unauthenticated auth-exchange endpoints — `POST /api/v1/auth/signin`, `POST /api/v1/auth/signup`, and `POST /api/v1/auth/refresh` — as defense-in-depth, independent of (and not a replacement for) the pre-launch Cloudflare / Cloud Armor edge layer (docs/08 #39).

The limiter SHALL reuse the shipped substrate: the `RateLimiter` `tryAcquireByKey(key, capacity, ttl)` entry point, `rateLimitIpHash(call.clientIp)` for the IP axis (an IPv6 client is bucketed by its /64), and the `429 Too Many Requests` + `Retry-After` response idiom. Each endpoint SHALL use a distinct hash-tag-conforming key of the form `{scope:rate_auth_<endpoint>}:{ip:<hashed-ip>}` and a sliding window (no `_day` marker):

- `signin` — capacity **10**, window **1 minute**, scope `rate_auth_signin`
- `signup` — capacity **5**, window **1 hour**, scope `rate_auth_signup`
- `refresh` — capacity **60**, window **1 minute**, scope `rate_auth_refresh`

The limiter check SHALL run before request-body deserialization and any verification / DB work, and on a rate-limited outcome SHALL respond `429` with a `Retry-After` header (seconds) and the endpoint's existing error envelope, performing none of the endpoint's normal work (id-token verification, signup processing, refresh-token rotation, and login-history recording are all skipped — a `429`'d attempt intentionally leaves no `login_events` row, the limiter itself being the anti-abuse signal).

Because caller identity is unknown before id-token verification, the limiter applies uniformly to every caller and SHALL NOT exempt any user class (including banned/suspended users); the caps are sized to leave ample headroom for legitimate use, including a banned user obtaining their limited-scope appeal token from the `/signin` `403` path.

The binding SHALL fail soft: when the rate limiter is the NoOp / unconfigured-Redis implementation, every call SHALL be admitted (parity with all shipped per-endpoint limiters), so the limiter can never make Redis a hard dependency of authentication.

#### Scenario: Signin over cap returns 429 + Retry-After
- **WHEN** more than 10 `POST /api/v1/auth/signin` requests arrive from the same hashed IP within 1 minute (Redis-backed limiter)
- **THEN** the over-cap request receives `429 Too Many Requests` with a `Retry-After` header carrying a positive seconds value
- **AND** the id-token verification and the `users` lookup for that request are not performed

#### Scenario: Signin under cap is admitted
- **WHEN** 10 or fewer `POST /api/v1/auth/signin` requests arrive from the same hashed IP within 1 minute
- **THEN** each request proceeds to normal sign-in processing (no `429` from the limiter)

#### Scenario: Signup over cap returns 429 + Retry-After
- **WHEN** more than 5 `POST /api/v1/auth/signup` requests arrive from the same hashed IP within 1 hour (Redis-backed limiter)
- **THEN** the over-cap request receives `429 Too Many Requests` with a `Retry-After` header
- **AND** the signup service is not invoked for that request

#### Scenario: Refresh over cap returns 429 + Retry-After
- **WHEN** more than 60 `POST /api/v1/auth/refresh` requests arrive from the same hashed IP within 1 minute (Redis-backed limiter)
- **THEN** the over-cap request receives `429 Too Many Requests` with a `Retry-After` header
- **AND** the refresh-token rotation is not performed for that request

#### Scenario: Auth limiter keys conform to the hash-tag standard and never carry a raw IP
- **WHEN** any of the three auth-endpoint limiter keys is constructed
- **THEN** the key has the two-segment form `{scope:rate_auth_<endpoint>}:{ip:<hashed-ip>}` (passing `RedisHashTagRule`)
- **AND** the `{ip:…}` segment carries `rateLimitIpHash(call.clientIp)`, never the raw client IP (passing `OtelForbiddenAttributeRule`)

#### Scenario: NoOp / unconfigured Redis fails soft (always admits)
- **WHEN** the bound rate limiter is the NoOp / unconfigured-Redis implementation (dev / test / Redis-unset)
- **THEN** every `signin` / `signup` / `refresh` request is admitted with no `429` from the limiter
- **AND** authentication does not depend on Redis availability

#### Scenario: Mobile maps a signin 429 to a rate-limited outcome
- **WHEN** the mobile client receives `429` from `POST /api/v1/auth/signin`
- **THEN** `AuthApiClient` parses the `Retry-After` header into `retryAfterSeconds` (absent → `null`)
- **AND** `AuthRepository` maps it to `SignInOutcome.RateLimited`, surfacing a static "too many attempts, try again shortly" string (no PII) — not the generic network-error state

#### Scenario: Mobile maps a signup 429 to a rate-limited outcome
- **WHEN** the mobile client receives `429` from `POST /api/v1/auth/signup`
- **THEN** `AuthRepository` maps it to `SignUpOutcome.RateLimited` carrying the parsed `retryAfterSeconds`, surfacing the static rate-limited copy — not the generic retryable-error state

#### Scenario: A banned user is still served the appeal token within the signin cap
- **WHEN** a banned/suspended user calls `POST /api/v1/auth/signin` within the signin cap (Redis-backed limiter)
- **THEN** the request proceeds normally and the `403` response carries the limited-scope `appeal_token` (content-moderation-appeal)
- **AND** the limiter does not exempt the banned user (their identity is unknown before id-token verification), but the signin cap (10/min) leaves ample headroom to obtain the appeal token, and the ban-exempt appeal realm itself is not gated by this change

#### Scenario: A rate-limited refresh does not invalidate the session (leader and followers)
- **WHEN** the mobile `TokenRefresher` receives `429` from `POST /api/v1/auth/refresh`
- **THEN** the persisted token pair is kept (the user is not logged out) and `SessionInvalidator.invalidate()` is not called
- **AND** the leader surfaces the `429` as a transient/retryable signal by THROWING (the transport-failure contract, propagated to followers via the shared deferred), NEVER by returning `null` — returning `null` is the rejected-refresh-token / invalidate contract and would log followers out
- **AND** a concurrent follower awaiting the in-flight refresh observes the same transient outcome and also keeps its tokens, distinct from the rejected-refresh-token path that does invalidate
