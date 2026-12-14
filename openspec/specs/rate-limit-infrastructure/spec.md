# rate-limit-infrastructure Specification

## Purpose

The rate-limit-infrastructure capability provides the shared Redis-backed primitives every per-endpoint rate limit reuses: the `:infra:redis` Lettuce client, the `RateLimiter` interface with daily-WIB-stagger and rolling-hour windowing strategies, the `computeTTLToNextReset(userId)` helper that distributes daily-cap reset across 00:00–01:00 WIB so traffic is not synchronized at midnight, and the `releaseMostRecent` escape hatch for idempotent no-op paths. The `RateLimitTtlRule` and `RedisHashTagRule` Detekt rules pin the conventions at every call site — a daily limiter must call `computeTTLToNextReset`, and every rate-limit Redis key must include a `{scope:<value>}` hash tag for cluster-safe multi-key ops.
## Requirements
### Requirement: `:infra:redis` module exists and exposes a Lettuce-backed client

A Gradle module `:infra:redis` SHALL exist as a Kotlin/JVM module (`src/main`). The module MUST add Lettuce (group `io.lettuce`, artifact `lettuce-core`) as a dependency declared in `gradle/libs.versions.toml`. The module MUST expose one factory function (`RedisHandles.kt` — `redisHandlesFromUrl(url)`) that builds the Lettuce `io.lettuce.core.RedisClient` from a Redis URL, so `:backend:ktor` never imports the Lettuce SDK. `redisHandlesFromUrl` builds ONE shared `RedisClient` behind the rate limiter, the health probe, and the string cache; the module MUST NOT expose a per-consumer factory that builds a private client. The module does not ship a Koin module; `Application.kt` resolves the URL once via the existing `SecretResolver` chain with the bare slot name `redis-url` (env var `REDIS_URL`) and passes it to the factory.

The module MUST NOT be imported from `:core:domain` or `:core:data` — only `:backend:ktor` and `:lint:detekt-rules` (test fixtures) may depend on it. No vendor SDK leaks: the `RateLimiter` interface (next requirement) is the only seam into business code.

#### Scenario: Module exists with Lettuce dependency
- **WHEN** reading `gradle/libs.versions.toml`
- **THEN** there is a single entry pinning `lettuce-core` to a specific version

#### Scenario: Backend depends on `:infra:redis`
- **WHEN** reading `backend/ktor/build.gradle.kts`
- **THEN** `dependencies { ... }` contains an entry referencing `:infra:redis`

#### Scenario: Core does NOT depend on `:infra:redis`
- **WHEN** reading `core/domain/build.gradle.kts` AND `core/data/build.gradle.kts`
- **THEN** neither declares a dependency on `:infra:redis`

#### Scenario: Redis URL resolved via SecretResolver
- **WHEN** `Application.kt` builds the shared Redis handles with `KTOR_ENV=staging`
- **THEN** the URL passed to `redisHandlesFromUrl(...)` is the value of `secrets.resolve("redis-url")` (env var `REDIS_URL`), which the staging deploy binds as `REDIS_URL=staging-redis-url:latest` from GCP Secret Manager; it is NOT composed via `secretKey("staging", "redis-url")`, which would look up a `STAGING_REDIS_URL` env var the deploy never sets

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

The convention for IP-keyed callers (the first such call site is the `health-check` capability) is the hash-tag key shape `{scope:<role>}:{ip:<hashed-ip>}` constructed by the caller from `rateLimitIpHash(clientIp)` — `IpHasher.hash` over the bucket subject defined in "IP-axis rate-limit keys bucket IPv6 clients by their /64 prefix", so an IPv6 client is keyed by its /64 rather than its full address (per the project critical invariant: callers use the `clientIp` request-context value resolved by the `client-ip-extraction` capability — `CF-Connecting-IP` only behind its origin-secret gate, else the rightmost `X-Forwarded-For` hop — and never read `X-Forwarded-For` or `CF-Connecting-IP` themselves; per the privacy posture: raw IP values MUST NOT appear in Lua keys — they reach the Lettuce span's `db.statement` (dropped at export since issue #694, so the hash is the first of two defenses) and the `key=` structured-log field). `IpHasher` is the sanctioned anonymization helper exported from `:infra:otel` (sibling of `UserIdHasher`, same shape: first 16 hex of `SHA-256(ip.toByteArray(StandardCharsets.UTF_8))`).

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

### Requirement: Redis-backed `RateLimiter` implementation via Lua sliding window

The `:infra:redis` module SHALL provide a Redis-backed implementation of `RateLimiter` that uses a single Lua script (atomic on the Redis side) for ROLLING-WINDOW keys to:

1. `ZREMRANGEBYSCORE key 0 (now_ms - window_ms)` — prune entries older than the window. `window_ms` is always `ttl_ms` (the caller-supplied `ttl` converted to milliseconds): hourly callers pass `Duration.ofHours(1)` directly; sub-hourly anti-scrape callers pass the window duration directly (e.g., the `/health` 60-second window passes `Duration.ofSeconds(60)`). There is no hardcoded `window_ms` in the script — it is always an `ARGV` value derived from the caller's `ttl`.
2. `ZCARD key` — count remaining entries.
3. If count `>= capacity`: read the oldest score via `ZRANGE key 0 0 WITHSCORES`, compute `retry_after_seconds = ceil((oldest_ms + window_ms - now_ms) / 1000)` coerced to `>= 1`, return `RateLimited(retry_after_seconds)`. Do NOT add an entry.
4. Else: `ZADD key now_ms <unique-jti>`, `PEXPIRE key ttl_ms`, return `Allowed(capacity - count - 1)`.

DAILY keys — every key whose scope hash-tag ends in `_day` (marker substring `_day}`, exposed as `RateLimiter.FIXED_WINDOW_KEY_MARKER`) — SHALL instead use a FIXED-WINDOW Lua script: `INCR key`; `PEXPIRE key ttl_ms` only when the incremented count is 1 (first event of the window — `ttl` is `computeTTLToNextReset(userId)` at that moment, so the bucket expires exactly at the user's WIB-staggered reset); reject with `retry_after_seconds = ceil(PTTL / 1000)` (coerced `>= 1`) when the count exceeds `capacity`. Rationale (amended 2026-06-10, holistic audit finding 02-H4): under the previous always-sliding rule, `window_ms = ttl_ms` made the prune window equal the time *remaining* until reset — entries spent early in the day aged out before the reset, silently refilling daily caps several-fold late in the day. Fixed-window counting makes "N per day" mean exactly N between resets.

`releaseMostRecent` MUST be implemented as `ZPOPMAX key 1` (atomic) for rolling keys, and as an atomic decrement floored at zero (TTL preserved) for fixed-window `_day}` keys.

The Lua call is a BLOCKING Lettuce `sync()` invocation behind the non-suspend `RateLimiter` interface, so the implementation cannot dispatch internally; CALLERS MUST invoke it off the request coroutine on a bounded dispatcher (`withContext(dbDispatcher)` per docs/11 §3.2 — the original `withContext(Dispatchers.IO)`-inside-the-implementation wording was unimplementable against the non-suspend interface; reconciled 2026-06-11, see `RedisRateLimiter` KDoc).

The unique-jti added to the sorted set MUST be a per-call random nonce (e.g., `UUID.randomUUID().toString()`) so that two simultaneous `ZADD` calls with the same `now_ms` from the same user do not collide on the sorted-set member key.

Both `tryAcquire(userId, key, capacity, ttl)` and `tryAcquireByKey(key, capacity, ttl)` MUST invoke the **same** Lua script (same SHA1 hash, same `EVALSHA` cache slot). The only difference between the two methods is at the Kotlin call site: `tryAcquireByKey` does NOT take a `userId` parameter and MUST NOT log one. The `userId` is not consumed by the Lua script — only the `key`, `capacity`, `now_ms`, `window_ms`, and `ttl_ms` are passed as `KEYS[]`/`ARGV[]`. Therefore no script change is required to support the new method; the implementation is a thin Kotlin overload.

#### Scenario: Empty bucket admits up to capacity then rejects
- **WHEN** `capacity = 10` AND `tryAcquire` is called sequentially `12` times within `window_ms`
- **THEN** the first 10 return `Allowed` AND the 11th and 12th return `RateLimited` AND the 11th's `retryAfterSeconds` is approximately `window_seconds - elapsed_since_first`

#### Scenario: Old entries pruned on next call
- **WHEN** the bucket has 10 entries all older than `window_ms` AND `tryAcquire` is called once
- **THEN** the call returns `Allowed(remaining = 9)` AND the bucket size after the call is exactly 1

#### Scenario: Two same-millisecond inserts both land via random JTI
- **WHEN** two `tryAcquire` calls from the same `userId + key` execute via parallel coroutines such that both Lua scripts observe the same `now_ms` value
- **THEN** both `ZADD` operations succeed AND the bucket size after both calls is exactly 2 (the random per-call JTI prevents the sorted-set member key from colliding even when the score is identical)

#### Scenario: Daily-key slots do not refill before the reset
- **WHEN** a user exhausts a `_day}` key's capacity early in the day (ttl-at-spend = time remaining to the WIB-staggered reset) AND more time elapses than the ttl-at-spend value before the reset moment
- **THEN** the next `tryAcquire` on that key still returns `RateLimited` AND its `retryAfterSeconds` is at most the time remaining to the reset (no sliding-window age-out refill)

#### Scenario: Daily-key bucket resets at the WIB-staggered boundary
- **WHEN** a `_day}` key's bucket expires at the user's reset moment AND the user calls `tryAcquire` again
- **THEN** the call returns `Allowed` AND a fresh window opens with the new call's `computeTTLToNextReset` value as its expiry

#### Scenario: Bucket already over-capacity preserved on cap reduction
- **WHEN** the bucket holds 7 entries within the window AND a subsequent `tryAcquire` is issued with `capacity = 5` (e.g., `premium_like_cap_override` was lowered mid-window)
- **THEN** the call returns `RateLimited` (not `Allowed`) AND the bucket size after the call remains 7 (the script does NOT truncate excess entries — they age out naturally as the window rolls forward, and the user becomes admittable again only when the live count drops below the new capacity)

#### Scenario: Hash-tag key format honored end-to-end (CRC16 math equivalent)
- **WHEN** `tryAcquire(userId = U, key = "{scope:rate_like_day}:{user:U}", ...)` is called against the CI standalone `redis:7-alpine` test container
- **THEN** the Lua script executes successfully AND a unit-level assertion verifies `getSlot("scope:rate_like_day")` equals `getSlot("user:U")` via Lettuce's CRC16 helper. NOTE: standalone Redis cannot raise `CROSSSLOT` at runtime — that error is only producible against an actual cluster; the test exercises the CRC16 math invariant that would prevent the runtime error in production, not the runtime rejection itself. Real-cluster `CROSSSLOT` rejection is exercised only via staging/prod traffic.

#### Scenario: ZPOPMAX restores the slot for releaseMostRecent
- **WHEN** the bucket holds three entries at scores `t1 < t2 < t3` AND `releaseMostRecent` is called
- **THEN** the entry with score `t3` is removed AND the bucket size is 2

#### Scenario: tryAcquireByKey delegates to the same Lua script as tryAcquire
- **WHEN** `tryAcquireByKey(key = "{scope:health}:{ip:1.2.3.4}", capacity = 60, ttl = Duration.ofSeconds(60))` is invoked
- **THEN** the Redis `EVALSHA` invocation references the SAME `scriptSha` constant as the `tryAcquire` invocation (verified by reading `RedisRateLimiter.scriptSha` once at construction and asserting both methods route through it)

### Requirement: `computeTTLToNextReset(userId)` shared helper

A pure function `id.nearyou.app.core.domain.ratelimit.computeTTLToNextReset(userId: UUID, now: Instant = Instant.now()): Duration` SHALL exist in `:core:domain`. The function MUST implement exactly the WIB-stagger formula in [`docs/05-Implementation.md`](../../../docs/05-Implementation.md) §1751-1755:

1. `offset_seconds = abs(userId.hashCode()) % 3600` — per-user offset in `[0, 3600)`.
2. Compute `next_midnight_wib`: the next `00:00:00` in `Asia/Jakarta` (WIB, UTC+7) AT or AFTER `now`. If `now` is exactly midnight WIB, `next_midnight_wib = now + 24h`.
3. Effective reset `= next_midnight_wib + Duration.ofSeconds(offset_seconds)`.
4. Return `Duration.between(now, effective_reset)`.

The function MUST NOT depend on `:infra:redis`. The `now` parameter MUST be supplied by tests to verify behavior across midnight WIB.

The returned `Duration` MUST be strictly positive.

#### Scenario: Helper lives in :core:domain
- **WHEN** running `find core/domain/src/main -name 'ComputeTtlToNextReset*' -o -name '*ratelimit*'`
- **THEN** at least one file is found AND its package is `id.nearyou.app.core.domain.ratelimit`

#### Scenario: Same user same offset across calls
- **WHEN** `computeTTLToNextReset(U, now1)` and `computeTTLToNextReset(U, now2)` are called for the same `U` AND `now2` is exactly 1 second after `now1`
- **THEN** the returned `Duration` for `now2` is exactly 1 second SHORTER than for `now1` (the offset is stable per user)

#### Scenario: Different users different offsets (with high probability)
- **WHEN** `computeTTLToNextReset(U1, now)` and `computeTTLToNextReset(U2, now)` are called for two distinct random `UUID` values at the same `now`, sampled across **100,000** independent random pairs
- **THEN** for at least **99,500** of those 100,000 pairs (≥ 99.5%), the returned `Duration` values differ by a non-zero amount (`abs(U1.hashCode().toLong()) % 3600L != abs(U2.hashCode().toLong()) % 3600L`). Threshold derivation: with per-pair collision probability `1/3600` (the offset bucket from `ComputeTtlToNextReset.kt:36`), the expected collision count in 100,000 pairs is `λ ≈ 27.78` (`σ ≈ 5.27`); the "≤ 500 collisions" floor sits ~89σ above the mean — failure probability is effectively zero on any reasonable hashCode distribution.

#### Scenario: Offset bounded to `[0, 3600)` seconds
- **WHEN** `computeTTLToNextReset(U, now)` is called for any 1000 random `U` AND a fixed `now = 2026-01-01T00:00:00Z` (exact UTC midnight = 07:00 WIB)
- **THEN** every returned `Duration` is in the range `[17h, 17h + 1h)` — i.e., the gap between 07:00 WIB now and the next 00:00–01:00 WIB window

#### Scenario: Crossing midnight WIB
- **WHEN** `now = 2026-01-01T16:59:59Z` (= 23:59:59 WIB on Jan 1) AND user U has offset 0 seconds AND `computeTTLToNextReset(U, now)` is called THEN immediately again at `now = 2026-01-01T17:00:01Z` (= 00:00:01 WIB on Jan 2)
- **THEN** the first call returns `Duration.ofSeconds(1)` AND the second call returns approximately `Duration.ofHours(24).minusSeconds(1)` — the window has rolled over

#### Scenario: Pure function, no I/O
- **WHEN** searching the `computeTTLToNextReset` source for any direct file I/O, network, or DB call
- **THEN** none is found — the function uses only `java.time` APIs and the `userId` argument

### Requirement: Hash-tag key format standard for rate-limit keys

Every Redis key constructed for a rate-limit purpose SHALL use the hash-tag format `{scope:<scope_name>}:{user:<user_uuid>}` (or `{scope:<scope_name>}:{<other_axis>:<value>}` for non-per-user limits). Both segments MUST be wrapped in braces `{}`. The first segment names the rate-limit scope; the second names the partition axis.

Existing precedent (V9 `reports`): `{scope:rate_report}:{user:<uuid>}`.

New keys introduced by this change:
- `{scope:rate_like_day}:{user:<uuid>}` — daily 10/day Free like limiter.
- `{scope:rate_like_burst}:{user:<uuid>}` — rolling 500/hour burst (both tiers) like limiter.

The format ensures Upstash Redis Cluster co-locates the segments to the same slot, making Lua scripts and MULTI/EXEC operations safe across both segments.

#### Scenario: New like limiter keys conform
- **WHEN** the like service constructs the daily and burst keys for `userId = U`
- **THEN** the daily key equals exactly `"{scope:rate_like_day}:{user:U}"` AND the burst key equals exactly `"{scope:rate_like_burst}:{user:U}"`

#### Scenario: Hash-tag co-location verified end-to-end
- **WHEN** the like service issues both `tryAcquire` calls within the same request against an Upstash cluster
- **THEN** neither call returns a `CROSSSLOT` error AND both segments map to the same Redis Cluster slot

### Requirement: `RateLimitTtlRule` Detekt rule fences daily-window TTL

The repo SHALL ship a custom Detekt rule `RateLimitTtlRule` under `lint/detekt-rules/src/main/kotlin/id/nearyou/lint/detekt/`. The rule MUST fire on any Kotlin call to `RateLimiter.tryAcquire(...)` where:

1. The `key` argument is a string template whose source contains either of the daily-window markers — substring `_day}` OR matches the regex `^\{scope:rate_[a-z_]+_day\}`.
2. AND the `ttl` argument is NOT a call to `computeTTLToNextReset(...)` (recognized by short-name match — both `id.nearyou.app.core.domain.ratelimit.computeTTLToNextReset` and any unqualified call named `computeTTLToNextReset` count).

The rule MUST NOT fire when the `ttl` argument is `computeTTLToNextReset(<anything>)`. The rule MUST NOT fire on hourly/burst keys (those whose key string does not contain `_day}`).

The rule MUST be registered in `NearYouRuleSetProvider` so `./gradlew detekt` picks it up.

Allowlist (rule does NOT fire even on a violating call site):
1. **Test fixtures**: file path contains `/src/test/`.
2. **Annotation bypass**: enclosing declaration (or any ancestor declaration) is annotated `@AllowDailyTtlOverride(reason: String)`. Short-name check only. **The rule MUST fire if the annotation has no argument or its argument resolves to an empty string** — silent bypass via `@AllowDailyTtlOverride()` or `@AllowDailyTtlOverride("")` is forbidden. The annotation is declared with a non-nullable `String` parameter so that empty-string is the only possible silent-bypass shape, and that shape is rule-enforced.

Both gates MUST support the detekt-test `lint(String)` synthetic-file harness via package-FQN fallback (mirror `BlockExclusionJoinRule.isAllowedPath`).

#### Scenario: Daily key with hardcoded ttl fires
- **WHEN** a non-test Kotlin file contains `tryAcquire(userId, "{scope:rate_like_day}:{user:$id}", capacity = 10, ttl = Duration.ofDays(1))`
- **THEN** the rule reports a code smell on that call

#### Scenario: Daily key with computeTTLToNextReset passes
- **WHEN** a non-test Kotlin file contains `tryAcquire(userId, "{scope:rate_like_day}:{user:$id}", capacity = 10, ttl = computeTTLToNextReset(userId))`
- **THEN** the rule does NOT fire

#### Scenario: Burst key with hardcoded ttl passes
- **WHEN** a non-test Kotlin file contains `tryAcquire(userId, "{scope:rate_like_burst}:{user:$id}", capacity = 500, ttl = Duration.ofHours(1))`
- **THEN** the rule does NOT fire (burst key has no `_day}` marker)

#### Scenario: Test file passes
- **WHEN** a file under `.../src/test/kotlin/.../*.kt` contains a daily-key call with hardcoded `Duration.ofDays(1)`
- **THEN** the rule does NOT fire

#### Scenario: @AllowDailyTtlOverride annotation with non-empty reason passes
- **WHEN** a function annotated `@AllowDailyTtlOverride("benchmark fixture")` contains a daily-key call with hardcoded `ttl`
- **THEN** the rule does NOT fire on calls inside that function

#### Scenario: @AllowDailyTtlOverride with empty-string reason still fires
- **WHEN** a function annotated `@AllowDailyTtlOverride("")` contains a daily-key call with hardcoded `ttl`
- **THEN** the rule reports a code smell on that call (empty-reason silent bypass is rejected)

#### Scenario: Synthetic-file-harness via package-FQN fallback
- **WHEN** the detekt-test `lint(String)` synthetic harness loads a fixture that has no `virtualFilePath` BUT whose package FQN is `id.nearyou.test.fixtures.<anything>` (recognized as a test fixture)
- **THEN** the rule does NOT fire on calls in that fixture (mirroring the `BlockExclusionJoinRule.isAllowedPath` package-FQN-fallback precedent)

#### Scenario: Rule registered via NearYouRuleSetProvider
- **WHEN** reading `NearYouRuleSetProvider.instance(config)`
- **THEN** the returned `RuleSet` includes an instance of `RateLimitTtlRule`

### Requirement: `RedisHashTagRule` Detekt rule fences rate-limit key shape

The repo SHALL ship a custom Detekt rule `RedisHashTagRule` under `lint/detekt-rules/src/main/kotlin/id/nearyou/lint/detekt/`. The rule MUST fire on any Kotlin string literal (`KtStringTemplateExpression`) whose source text matches the rate-limit-key pattern (case-sensitive):

- Starts with `rate:` (legacy non-hash-tagged form), OR
- Contains the substring `{scope:` AND the literal does NOT contain a balanced `}:{` separator between scope and partition segments.

The rule MUST NOT fire on string literals that fully conform: starts with `{scope:<scope_name>}:{<axis>:<value>}` (both segments wrapped in `{}` and separated by a single `:`).

The rule MUST be registered in `NearYouRuleSetProvider`.

Allowlist:
1. **Test fixtures**: file path contains `/src/test/`.
2. **Annotation bypass**: enclosing declaration (or any ancestor declaration) is annotated `@AllowRawRedisKey(reason: String)`. Short-name check only. **The rule MUST fire if the annotation has no argument or its argument resolves to an empty string** — silent bypass via `@AllowRawRedisKey()` or `@AllowRawRedisKey("")` is forbidden. Same enforcement shape as `@AllowDailyTtlOverride` above.

Both gates MUST support the detekt-test synthetic-file harness via package-FQN fallback.

#### Scenario: Legacy `rate:user:<id>` literal fires
- **WHEN** a non-test Kotlin file contains the string literal `"rate:user:$userId"`
- **THEN** the rule reports a code smell on that literal

#### Scenario: Malformed `{scope:` literal fires
- **WHEN** a non-test Kotlin file contains the string literal `"{scope:rate_like_day}:user:$id"` (second segment not in braces)
- **THEN** the rule fires

#### Scenario: Conforming literal passes
- **WHEN** a non-test Kotlin file contains the string literal `"{scope:rate_like_day}:{user:$id}"`
- **THEN** the rule does NOT fire

#### Scenario: Non-rate-limit string passes
- **WHEN** a non-test Kotlin file contains the string literal `"SELECT id FROM users WHERE id = ?"`
- **THEN** the rule does NOT fire

#### Scenario: Test file passes
- **WHEN** a file under `.../src/test/kotlin/.../*.kt` contains `"rate:legacy"`
- **THEN** the rule does NOT fire

#### Scenario: @AllowRawRedisKey annotation with non-empty reason passes
- **WHEN** a function annotated `@AllowRawRedisKey("backfill cleanup")` contains `"rate:legacy:$x"`
- **THEN** the rule does NOT fire on literals inside that function

#### Scenario: @AllowRawRedisKey with empty-string reason still fires
- **WHEN** a function annotated `@AllowRawRedisKey("")` contains `"rate:legacy:$x"`
- **THEN** the rule reports a code smell on that literal (empty-reason silent bypass is rejected)

#### Scenario: Synthetic-file-harness via package-FQN fallback
- **WHEN** the detekt-test `lint(String)` synthetic harness loads a fixture whose package FQN starts with `id.nearyou.test.fixtures.`
- **THEN** the rule does NOT fire on literals in that fixture (package-FQN-fallback precedent from `BlockExclusionJoinRule.isAllowedPath`)

#### Scenario: Rule registered via NearYouRuleSetProvider
- **WHEN** reading `NearYouRuleSetProvider.instance(config)`
- **THEN** the returned `RuleSet` includes an instance of `RedisHashTagRule`

### Requirement: Test coverage — Redis-backed RateLimiter integration test

A test class `RedisRateLimiterIntegrationTest` (tagged `database`, runs against the CI `redis:7-alpine` service container — note: standalone Redis, NOT cluster mode) SHALL exist in `:infra:redis/src/test/kotlin/`. The test MUST cover, at minimum:

1. Empty-bucket admit-then-reject across the capacity boundary (capacity 10: 10 admit, 11th rate-limited).
2. `Retry-After` math reflects oldest counted submission within ±5 seconds of expected (CI runner clock + Redis `TIME` skew can exceed 2s on shared infrastructure; the assertion tolerance is widened to absorb that without giving up the property check).
3. `releaseMostRecent` returns the slot (admit again succeeds after release).
4. `releaseMostRecent` on an empty bucket is a no-op (no exception, no error propagated, bucket size remains 0).
5. Concurrent tryAcquire calls — 10 actually-parallel coroutines via `runBlocking { (1..10).map { async(Dispatchers.IO) { ... } }.awaitAll() }`, capacity 10 against fresh bucket — exactly 10 admit and any 11th observes RateLimited.
6. Old entries pruned: bucket pre-loaded with 10 expired scores, fresh `tryAcquire` returns `Allowed(remaining = 9)`.
7. Hash-tag CRC16 equivalence: assert `Lettuce.crc16("scope:rate_test_day") == Lettuce.crc16("user:<uuid>")` for the test key shape `{scope:rate_test_day}:{user:<uuid>}` — verifies the math invariant that prevents `CROSSSLOT` in production cluster mode.
8. Two same-`now_ms` inserts both land — issue two parallel `tryAcquire` calls and assert bucket size is 2 even when both Lua executions observe the same millisecond timestamp.
9. Bucket already over-capacity preserved on cap reduction — pre-load 7 entries, call `tryAcquire(capacity = 5)`, assert RateLimited AND bucket size remains 7 (no silent truncation).
10. **V9 contract subsumption** — the test MUST replicate the `ReportRateLimiter`-flavored assertions from V9's `ReportRateLimiterTest` against the Redis-backed implementation: 10-succeed-window, 11th-rate-limited, Retry-After-reflects-oldest, 409-style release on empty-bucket. This explicitly lives in `RedisRateLimiterIntegrationTest` (not in V9's existing test class) because Lua's `redis.call('TIME')` does not honor V9's injected `clock: () -> Instant` seam — the V9 test class cannot be repointed at Redis without a clock-injection refactor that this change explicitly does not undertake.

A test class `ComputeTtlToNextResetTest` (`:core:domain/src/test/`) SHALL exist and cover, at minimum:

1. Same user same offset across calls.
2. Different users different offsets at high probability.
3. Offset bounded to `[0, 3600)` seconds at a fixed `now`.
4. Crossing midnight WIB: TTL just before midnight + offset is small; TTL just after is approximately 24h - elapsed.
5. Pure function — repeated calls with same `(userId, now)` return byte-identical `Duration`.

A test class `RateLimitTtlRuleTest` and `RedisHashTagRuleTest` (`:lint:detekt-rules/src/test/`) SHALL exist with at least one positive-fail and one negative-pass fixture per Detekt rule, mirroring the `CoordinateJitterLintTest` precedent (17 scenarios) — minimum 6 scenarios per rule including allowlist-by-path, annotation bypass, conforming-passes, malformed-fires.

#### Scenario: All test classes discoverable
- **WHEN** running `./gradlew :infra:redis:test :core:domain:test :lint:detekt-rules:test`
- **THEN** `RedisRateLimiterIntegrationTest`, `ComputeTtlToNextResetTest`, `RateLimitTtlRuleTest`, and `RedisHashTagRuleTest` are all discovered AND every numbered scenario above corresponds to at least one `@Test` method

### Requirement: Redis-backed admit emits structured log on every Redis-evaluated outcome

The Redis-backed `RateLimiter` implementation in `:infra:redis` (per the parent capability's "Redis-backed `RateLimiter` implementation via Lua sliding window" requirement) SHALL emit a structured log entry on every admit attempt that successfully invokes the Lua sliding-window script — both `Allowed` and `RateLimited` outcomes — at level `DEBUG`. The log SHALL use the format:

```
event=rate_limit_check user_id={uuid} key={key} outcome=allowed remaining={int}
event=rate_limit_check user_id={uuid} key={key} outcome=rate_limited retry_after_seconds={int}
```

…when the admit was invoked via `tryAcquire(userId, ...)` (user-axis), AND the format:

```
event=rate_limit_check key={key} outcome=allowed remaining={int}
event=rate_limit_check key={key} outcome=rate_limited retry_after_seconds={int}
```

…when the admit was invoked via `tryAcquireByKey(key, ...)` (key-axis). The two formats MUST be selected at the call site via the same `if (telemetryUserId != null)` conditional that already routes the failure-path EVALSHA log between user-axis and key-axis variants in `RedisRateLimiter.admit()`. A future refactor that consolidates the two formats into a single statement with a placeholder eaten when null (e.g., `logger.debug("event=... user_id={} ...", telemetryUserId, ...)` invoked with `telemetryUserId = null`) is forbidden — that pattern silently emits the literal text `user_id=null` in the formatted message, which violates the key-axis anti-info-leak invariant the parent capability already enforces on the failure path.

The `outcome` field value MUST be exactly `allowed` or `rate_limited` (lowercase, snake-case). The `remaining` field appears only for `outcome=allowed` (matching the `Outcome.Allowed.remaining` payload). The `retry_after_seconds` field appears only for `outcome=rate_limited` (matching the `Outcome.RateLimited.retryAfterSeconds` payload, coerced to ≥ 1 per the parent capability's existing requirement).

The log level is `DEBUG` (not `INFO`) because the success-path log fires on every admit attempt — at production scale this is one log line per request that touches a rate-limited path. INFO-level emission would multiply Cloud Logging volume by the rate-limit cadence; DEBUG keeps the log opt-in for incident triage (operators raise the `id.nearyou.app.infra.redis.RedisRateLimiter` logger level via Logback config edit + redeploy when investigating a hot-key incident; there is no env-var-driven runtime override mechanism in the current `application.conf` / `logback.xml` shape).

The connection-failure path (`event=redis_connect_failed`) and the EVALSHA-failure path (`event=redis_acquire_failed`) at WARN level are unchanged. The parent capability's "tryAcquireByKey omits userId from telemetry" scenario continues to apply across all log emissions — this requirement makes its IF clause concrete in steady state (success-path) rather than vacuous as it was prior to this change.

**Fail-soft early-return is excluded by design.** When `sync()` returns null (Redis unreachable; the implementation's fail-soft path), `admit()` returns `Allowed(remaining = capacity)` without invoking the Lua script. The new `event=rate_limit_check` log MUST NOT fire on this path — the existing `event=redis_connect_failed` WARN log at the `sync()` failure site already carries the operator signal, and emitting `event=rate_limit_check` with synthetic `remaining=capacity` would be misleading (the bucket count is unknown when Redis is unreachable). This is why the requirement title scopes to "Redis-evaluated outcome" rather than "every outcome."

#### Scenario: Success-path log carries user_id only on user-axis call

- **WHEN** `tryAcquire(userId = U, key = "{scope:rate_test_day}:{user:U}", capacity = 10, ttl = computeTTLToNextReset(U))` is invoked against a fresh bucket AND the admit returns `Allowed` AND a Logback DEBUG-level appender attached to `RedisRateLimiter` captures the resulting log events
- **THEN** exactly one captured event has formatted message containing `event=rate_limit_check` AND `user_id=<U as string>` AND `key={scope:rate_test_day}:{user:U}` AND `outcome=allowed` AND `remaining=9` AND no captured event for that admit contains `event=redis_acquire_failed` or `event=redis_connect_failed` (positive verification of all expected fields, format-arg-ordering-resistant — a future maintainer who swaps `key` and `userId` in the call would fail the assertion because the swapped key value would not equal the literal expected `{scope:rate_test_day}:{user:U}` substring)

#### Scenario: Success-path log on key-axis call omits user_id

- **WHEN** `tryAcquireByKey(key = "{scope:health}:{ip:abc123def4567890}", capacity = 60, ttl = Duration.ofSeconds(60))` is invoked against a fresh bucket AND the admit returns `Allowed` AND a Logback DEBUG-level appender attached to `RedisRateLimiter` captures the resulting log events
- **THEN** exactly one captured event has formatted message containing `event=rate_limit_check` AND `key={scope:health}:{ip:abc123def4567890}` AND `outcome=allowed` AND `remaining=59` AND every captured DEBUG event from this admit MUST NOT contain `user_id=` (forEach-shape assertion mirroring [`RedisRateLimiterTelemetryTest:97-100`](../../../infra/redis/src/test/kotlin/id/nearyou/app/infra/redis/RedisRateLimiterTelemetryTest.kt) precedent — stronger than "exactly one event without user_id," catches future refactors that emit a second log line) AND every captured event MUST NOT contain `00000000-0000-0000-0000-000000000000` (sentinel-UUID anti-info-leak invariant)

#### Scenario: User-axis rate-limited path carries retry_after_seconds outcome

- **WHEN** `tryAcquire(userId = U, key = "{scope:rate_test_day}:{user:U}", capacity = 1, ttl = Duration.ofSeconds(60))` is invoked twice sequentially against a fresh bucket — the first admit returns `Allowed`, the second returns `RateLimited` — AND a Logback DEBUG-level appender attached to `RedisRateLimiter` captures the resulting log events
- **THEN** the captured event for the second admit has formatted message containing `event=rate_limit_check` AND `user_id=<U as string>` AND `key={scope:rate_test_day}:{user:U}` AND `outcome=rate_limited` AND `retry_after_seconds=<int ≥ 1>` AND the captured `retry_after_seconds` integer value matches the `Outcome.RateLimited.retryAfterSeconds` returned to the caller byte-for-byte (no ±tolerance — the value travels through the same admit() return statement as the log, so they cannot diverge)

#### Scenario: Key-axis rate-limited path omits user_id and carries retry_after_seconds

- **WHEN** `tryAcquireByKey(key = "{scope:health}:{ip:abc123def4567890}", capacity = 1, ttl = Duration.ofSeconds(60))` is invoked twice sequentially against a fresh bucket — the first admit returns `Allowed`, the second returns `RateLimited` — AND a Logback DEBUG-level appender attached to `RedisRateLimiter` captures the resulting log events
- **THEN** the captured event for the second admit has formatted message containing `event=rate_limit_check` AND `key={scope:health}:{ip:abc123def4567890}` AND `outcome=rate_limited` AND `retry_after_seconds=<int ≥ 1>` AND every captured DEBUG event from this admit MUST NOT contain `user_id=` (key-axis-rate-limited symmetry with the user-axis-rate-limited scenario above; canonical call site is the `health-check` capability's 60-req/min anti-scrape limiter on a hot IP)

#### Scenario: Fail-soft early-return path emits no rate_limit_check log

- **WHEN** `sync()` returns null (Redis unreachable) AND `tryAcquireByKey(key = "{scope:health}:{ip:abc123def4567890}", capacity = 60, ttl = Duration.ofSeconds(60))` is invoked AND a Logback DEBUG-level appender attached to `RedisRateLimiter` captures the resulting log events
- **THEN** the admit returns `Allowed(remaining = 60)` (the synthetic fail-soft outcome, equal to capacity) AND zero captured events contain `event=rate_limit_check` (the new log MUST NOT fire on the early-return path; the existing `event=redis_connect_failed` WARN log at the `sync()` failure site is the operator signal) AND at least one captured event contains `event=redis_connect_failed` (the existing fail-soft contract from the parent capability is preserved)

#### Scenario: DEBUG-filtered emission contract (log is opt-in, never load-bearing)

- **WHEN** the `id.nearyou.app.infra.redis.RedisRateLimiter` logger's effective level is INFO or higher (the new log entries are filtered out by the appender) AND `tryAcquireByKey(key = "{scope:test}:{user:U}", capacity = 10, ttl = Duration.ofSeconds(60))` is invoked
- **THEN** the admit returns `Allowed(remaining = 9)` (the call still succeeds; the runtime contract is unchanged regardless of log level) AND zero `event=rate_limit_check` entries are captured (the log is opt-in via DEBUG-level enablement; never load-bearing for runtime correctness; future logback-pin refactors that disable DEBUG emission MUST not break the admit contract)

#### Scenario: Source-level structural conditional enforces else-branch placement

- **WHEN** reading `infra/redis/src/main/kotlin/id/nearyou/app/infra/redis/RedisRateLimiter.kt`
- **THEN** the source contains a regex match for `if \(telemetryUserId !=\s*null\) \{[\s\S]*?event=rate_limit_check user_id=\{\} key=\{\} outcome=allowed[\s\S]*?\} else \{[\s\S]*?event=rate_limit_check key=\{\} outcome=allowed[\s\S]*?\}` (success-path branches structurally enforced — key-only format string MUST sit inside an `else` branch of the user-axis conditional, not appear after the conditional or stack alongside the user-axis line) AND analogous regex match for the `outcome=rate_limited retry_after_seconds=\{\}` shape — mirroring the existing failure-path conditional at lines 145-160 byte-for-byte. A consolidated single-format-string success-path log (without the if/else conditional), OR a copy-paste-error refactor that emits BOTH lines unconditionally with the user-axis line outside the conditional, is a spec violation regardless of runtime behavior because the structural test catches refactor-induced silent `user_id=null` leakage that runtime tests can miss when the appender's formatter eats literal-null output. The regex tolerance for `[\s\S]*?` between landmarks accommodates inline comments and reasonable formatting variations.

### Requirement: Test coverage — Redis-backed admit telemetry success-path

A test class `RedisRateLimiterTelemetryTest` SHALL exist at `infra/redis/src/test/kotlin/id/nearyou/app/infra/redis/RedisRateLimiterTelemetryTest.kt` (it already exists; this requirement extends its scenario enumeration with success-path coverage). The test class MUST cover, in addition to the existing fail-soft-connect-failure + structural-source-shape scenarios:

1. **User-axis success-path log**: connect to the CI `redis:7-alpine` service container (test tagged `database`; pre-clear via UUID-suffixed test key — MUST NOT use `FLUSHDB` since sibling integration tests in the same JVM share the Redis instance per the [`RedisRateLimiterIntegrationTest`](../../../infra/redis/src/test/kotlin/id/nearyou/app/infra/redis/RedisRateLimiterIntegrationTest.kt) `freshKey(scope)` precedent), attach a Logback `ListAppender<ILoggingEvent>` to `RedisRateLimiter` with level lowered to DEBUG inside a `try { ... } finally { ... }` block, invoke `tryAcquire(userId = U, key, capacity, ttl)` against a fresh bucket, assert exactly one captured DEBUG event with `event=rate_limit_check`, `user_id=<U>`, `key=<key>`, `outcome=allowed`, `remaining=<capacity-1>`.
2. **Key-axis success-path log MUST NOT carry user_id**: same context, invoke `tryAcquireByKey(key, capacity, ttl)`, assert via `forEach { line -> line.contains("user_id=") shouldBe false }` shape that EVERY captured DEBUG event omits `user_id=` AND none contain `00000000-0000-0000-0000-000000000000`.
3. **Rate-limited path log carries retry_after_seconds**: same context with `capacity = 1`, invoke `tryAcquire` twice sequentially, assert the second event captures `event=rate_limit_check`, `outcome=rate_limited`, `retry_after_seconds=<int ≥ 1>`. The captured `retry_after_seconds` value MUST match the `Outcome.RateLimited.retryAfterSeconds` byte-for-byte.
4. **Key-axis rate-limited test**: same context with `tryAcquireByKey(key, capacity = 1, ttl)` invoked twice; assert second event captures `event=rate_limit_check`, `key=<key>`, `outcome=rate_limited`, `retry_after_seconds=<int ≥ 1>`, AND every captured DEBUG event omits `user_id=`. (Symmetric with scenario 3 for the key-axis path; covers the canonical `/health` 60-req/min anti-scrape call site behavior at saturation.)
5. **Fail-soft early-return non-emission**: connect to an unreachable Redis (mirroring the existing `RedisRateLimiterTelemetryTest` precedent at line 42 `unreachableUrl = "redis://127.0.0.1:1"`), invoke `tryAcquireByKey(key, capacity, ttl)`, assert the captured DEBUG appender contains zero `event=rate_limit_check` entries AND at least one `event=redis_connect_failed` entry. Negative-emission contract: the new log MUST NOT fire on the early-return path.
6. **DEBUG-filtered emission contract**: connect to real Redis (database-tagged); attach the appender at INFO level (NOT DEBUG); invoke `tryAcquireByKey(key, capacity, ttl)`; assert the admit succeeds (returns `Allowed(remaining = capacity-1)`) AND zero `event=rate_limit_check` entries captured (proves the log is opt-in via DEBUG-level enablement, not load-bearing for runtime).
7. **Source-level structural extension**: extend the existing `"RedisRateLimiter source has admit-time log conditional on telemetryUserId"` test (currently asserts on the failure-path two-format-string shape) to ALSO assert (via regex `Regex.matches`) that the success-path conditional has the if/else shape with the user-axis format string inside the `if` branch and the key-axis format string inside the `else` branch — closes the copy-paste-error gap (the existing substring-only check would pass a refactor that stacks both lines outside the conditional). The existing failure-path assertions are preserved.

The test class's appender helper MUST restore the original logger level on teardown. Implementation pattern: save the level via `logger.level` BEFORE `setLevel(DEBUG)`, restore in the `finally` block. The restore MUST be exception-safe across all paths (test fixture init failure, assertion failure, test timeout) — wrap the `setLevel(originalLevel)` call in a nested `try { restoreLevel() } catch (Exception) { /* best-effort */ }` so a teardown error does not mask the original test failure. Cross-test pollution (DEBUG level leaking into other tests in the same JVM) is forbidden.

#### Scenario: All success-path telemetry test scenarios discoverable

- **WHEN** running `./gradlew :infra:redis:test --tests RedisRateLimiterTelemetryTest`
- **THEN** the test class is discovered AND each of the seven scenarios above (user-axis success, key-axis success without user_id, user-axis rate-limited, key-axis rate-limited, fail-soft non-emission, DEBUG-filtered non-emission, source-level structural extension) corresponds to at least one test method that asserts the documented invariant

#### Scenario: Cross-test pollution prevented via effectiveLevel comparison

- **WHEN** the success-path scenarios complete AND a subsequent assertion in the same `RedisRateLimiterTelemetryTest` spec reads the logger via `LoggerFactory.getLogger(RedisRateLimiter::class.java) as Logback.Logger` AND retrieves `logger.effectiveLevel` (NOT `logger.level` — `level` returns the configured level which may be `null` for inherited-from-root loggers; `effectiveLevel` always resolves to the parent's level via the Logback inheritance chain)
- **THEN** the effective level matches the value observed BEFORE any DEBUG-bumping scenario ran (typically TRACE inherited from `<root level="trace">` in `logback.xml`, or whatever `logback-test.xml` overrides for the test classpath) — confirming the appender helper's teardown restored the original level cleanly. The scenario MUST run AFTER all DEBUG-bumping scenarios via Kotest `IsolationMode.SingleInstance` (default for `StringSpec`) and explicit ordering — list this scenario LAST in the `StringSpec` block.

#### Scenario: Source-level structural assertion catches success-path conditional drop

- **WHEN** a hypothetical refactor consolidates the success-path two-format-string conditional into a single-format-string statement (e.g., `logger.debug("event=rate_limit_check user_id={} key={} outcome={} ...", telemetryUserId, key, outcome, ...)` invoked with `telemetryUserId = null` for key-axis calls), OR copy-pastes both format strings outside the if/else conditional so they fire unconditionally
- **THEN** the source-level structural test fails because the regex `if \(telemetryUserId !=\s*null\) \{[\s\S]*?event=rate_limit_check user_id=\{\} key=\{\} outcome=allowed[\s\S]*?\} else \{[\s\S]*?event=rate_limit_check key=\{\} outcome=allowed[\s\S]*?\}` no longer matches the source — preventing the silent `user_id=null` leak (single-format-string variant) AND the silent `user_id=` re-introduction-on-key-axis leak (unconditional-stacked variant) that runtime appender tests can miss when the appender's formatter eats literal-null output OR when the unconditional second emission creates two log entries whose user_id-absence assertion only inspects "exactly one event"

### Requirement: `OtelForbiddenAttributeRule` fences raw IP literal in `{ip:<value>}` rate-limit-key segments

The `OtelForbiddenAttributeRule` Detekt rule (shipped under the `observability-otel-foundation` capability — see [`observability-otel-foundation/spec.md`](../observability-otel-foundation/spec.md) § "`OtelForbiddenAttributeRule` fences forbidden span-attribute writes") SHALL ALSO fire on any Kotlin string literal containing an `{ip:<value>}` segment where `<value>` is none of: (a) exactly 16 lowercase hexadecimal characters (the canonical `IpHasher.hash` output shape), (b) a Kotlin template-string placeholder — simple-name `$<identifier>` OR block-form `${<expression>}` — whose runtime value the implementation cannot statically verify.

**The check is NOT scoped to `tryAcquireByKey(...)` call-context.** Rationale: the canonical production call site at [`backend/ktor/.../health/HealthRoutes.kt:166-170`](../../../../../backend/ktor/src/main/kotlin/id/nearyou/app/health/HealthRoutes.kt) hoists the literal `val key = "{scope:health}:{ip:$hashedIp}"` BEFORE passing it to `tryAcquireByKey`. The string-template-expression's PSI parent is `KtProperty`, NOT `KtCallExpression(tryAcquireByKey)`. A PSI parent-walk that requires `tryAcquireByKey` as the immediate enclosing call would produce ZERO findings against the real production codebase, defeating the rule's purpose. Firing on any `{ip:<value>}` literal anywhere is the correct enforcement boundary; the path-based allowlist (next requirement) handles test fixtures that legitimately need raw inputs.

**Functional contract** (the authoritative spec; implementation phase selects an equivalent regex / PSI logic):
1. **PASS** — `{ip:[0-9a-f]{16}}` (exactly 16 lowercase hex chars between the braces).
2. **PASS** — `{ip:$<identifier>}` (Kotlin simple-name template — the canonical production shape, e.g., `$hashedIp`).
3. **PASS** — `{ip:${<expression>}}` (Kotlin block-form template — e.g., `${IpHasher.hash(clientIp)}`).
4. **FIRE** — anything else: raw IPv4 dotted-quad (`{ip:1.2.3.4}`), IPv6 colon-delimited (`{ip:[2001:db8::1]}`), 15-hex / 17-hex / uppercase-hex / mixed-case / shapes containing colons or dots inside the value.

**Recommended regex** (illustrative; final shape selected at implementation time): `\{ip:(?![0-9a-f]{16}\})(?!\$)[^}]*\}` — fires when the value at the position after `{ip:` is NEITHER exactly 16 lowercase hex chars followed by `}` (negative lookahead 1, handling clause 1) NOR begins with `$` (negative lookahead 2, handling clauses 2 AND 3 — `$<identifier>` and `${<expression>}` both start with `$`).

#### Scenario: Raw IPv4 literal anywhere fires
- **WHEN** a non-allowlisted Kotlin file contains the literal `"{scope:health}:{ip:1.2.3.4}"` — bound to a `val`, passed as a method arg, embedded in a log message, anywhere
- **THEN** the rule fires on that literal

#### Scenario: Raw IPv6 literal anywhere fires
- **WHEN** a non-allowlisted Kotlin file contains the literal `"{scope:health}:{ip:[2001:db8::1]}"`
- **THEN** the rule fires

#### Scenario: Canonical 16-hex literal passes
- **WHEN** a non-allowlisted Kotlin file contains the literal `"{scope:health}:{ip:abcdef0123456789}"`
- **THEN** the rule does NOT fire on that literal

#### Scenario: Kotlin simple-name interpolation passes (canonical production shape)
- **WHEN** a non-allowlisted Kotlin file contains the literal `"{scope:health}:{ip:${'$'}hashedIp}"` where `hashedIp` is a Kotlin identifier — the canonical production shape at `HealthRoutes.kt:167`
- **THEN** the rule does NOT fire (the value between `{ip:` and `}` begins with `$` — passes per the functional contract's clause (2); the implementation cannot statically verify the identifier's runtime value, so trust the caller)

#### Scenario: Kotlin block-form interpolation passes
- **WHEN** a non-allowlisted Kotlin file contains the literal `"{scope:health}:{ip:${'$'}{IpHasher.hash(clientIp)}}"` (block-form template with the helper consumption inline)
- **THEN** the rule does NOT fire (the value between `{ip:` and `}` begins with `${'$'}{` — passes per the functional contract's clause (3))

#### Scenario: 15-hex value fires (off-canonical length)
- **WHEN** a non-allowlisted Kotlin file contains the literal `"{scope:health}:{ip:abcdef012345678}"` (15 hex chars — one short of canonical)
- **THEN** the rule fires (the canonical shape is EXACTLY 16 hex chars)

#### Scenario: 17-hex value fires (off-canonical length)
- **WHEN** a non-allowlisted Kotlin file contains the literal `"{scope:health}:{ip:abcdef01234567890}"` (17 hex chars)
- **THEN** the rule fires

#### Scenario: Uppercase-hex 16-char value fires (off-canonical case)
- **WHEN** a non-allowlisted Kotlin file contains the literal `"{scope:health}:{ip:ABCDEF0123456789}"`
- **THEN** the rule fires (canonical `IpHasher.hash` output is lowercase; uppercase indicates a different source)

#### Scenario: Non-IP-axis key passes (no-op for unrelated axes)
- **WHEN** a non-allowlisted Kotlin file contains the literal `"{scope:rate_like_day}:{user:${'$'}userId}"` — no `{ip:...}` segment present
- **THEN** the rule's IP-axis check does NOT fire on that literal

#### Scenario: Test-source allowlist applies
- **WHEN** a file under any `/src/test/` path (e.g., `infra/redis/src/test/kotlin/.../RedisRateLimiterTelemetryTest.kt`, `core/domain/src/test/kotlin/.../RateLimiterTest.kt`, `backend/ktor/src/test/kotlin/.../HealthRoutesScenariosTest.kt`) contains a fixture string `"{scope:health}:{ip:1.2.3.4}"` to verify the limiter's behavior on raw inputs OR a regex-string asserting the canonical shape `"""^\{scope:health\}:\{ip:[0-9a-f]{16}\}${'$'}"""`
- **THEN** the rule does NOT fire on those literals (the `/src/test/` path allowlist suppresses; tests of the limiter and the canonical-shape assertion legitimately need raw / regex-literal inputs)

### Requirement: Detekt test coverage for the IP-axis lint mode

The `OtelForbiddenAttributeLintTest` class shipped under the `observability-otel-foundation` capability (see [`observability-otel-foundation/spec.md`](../observability-otel-foundation/spec.md) § "Detekt test coverage for `OtelForbiddenAttributeRule`") SHALL include, in addition to the OTel attribute scenarios, the following IP-axis-mode test cases:

1. **Raw IPv4 anywhere fires**: fixture `val k = "{scope:health}:{ip:1.2.3.4}"` in a non-`/src/test/` path → rule fires.
2. **Raw IPv6 anywhere fires**: fixture with `{ip:[2001:db8::1]}` literal in non-test path → rule fires.
3. **Canonical 16-hex passes**: fixture with `{ip:abcdef0123456789}` literal → rule does NOT fire.
4. **Simple-name interpolation passes (canonical prod shape)**: fixture `val k = "{scope:health}:{ip:${'$'}hashedIp}"` → rule does NOT fire.
5. **Block-form interpolation passes**: fixture with `{ip:${'$'}{IpHasher.hash(clientIp)}}` → rule does NOT fire.
6. **15-hex fires**: fixture with `{ip:abcdef012345678}` → rule fires.
7. **17-hex fires**: fixture with `{ip:abcdef01234567890}` → rule fires.
8. **Uppercase-hex fires**: fixture with `{ip:ABCDEF0123456789}` → rule fires.
9. **Non-IP-axis (user-axis) passes**: fixture with `{scope:rate_like_day}:{user:${'$'}userId}` (no `{ip:...}` segment) → no fire on IP-axis check.
10. **Test-path allowlist for `/src/test/`**: fixture under simulated `/infra/redis/src/test/.../IpFixturesTest.kt` with raw `{ip:1.2.3.4}` → rule does NOT fire.
11. **Composition with `RedisHashTagRule` two-way**: a fixture `"rate:user:${'$'}userId"` (legacy non-hash-tagged, NO `{ip:...}` segment) → fires `RedisHashTagRule` but NOT IP-axis check; a fixture `"rate:health:{ip:1.2.3.4}"` (legacy prefix AND raw IP) → fires BOTH rules independently with no cross-suppression.
12. **Mode B fires on val-hoisted literal (not call-context-restricted)**: fixture `val k = "{scope:health}:{ip:1.2.3.4}"` (literal bound to a property, never passed anywhere) → rule fires (rule is NOT scoped to `tryAcquireByKey` call-context; firing on any `{ip:...}` literal is the canonical behavior per the functional contract above).

#### Scenario: Test class exists and IP-axis cases pass
- **WHEN** running `./gradlew :lint:detekt-rules:test`
- **THEN** `OtelForbiddenAttributeLintTest` is discovered AND every IP-axis-mode test case above is covered AND all cases pass

### Requirement: `IpAxisMustUseTryAcquireByKeyRule` fences user-axis method on IP-axis keys

The `:lint:detekt-rules` module SHALL ship a Detekt `Rule` named `IpAxisMustUseTryAcquireByKeyRule` that fires on any `KtCallExpression` whose callee short name is `tryAcquire` AND whose `key` argument is a Kotlin `KtStringTemplateExpression` whose flat textual content matches the regex `\{[^}]*ip:`. The `key` argument MAY appear positionally (index 1) OR as the named argument `key = ...`; both shapes MUST be handled. The fire location SHALL point to the `key`-argument PSI element (the string literal), not the enclosing call. The error message SHALL include a recommended fix: "Use `RateLimiter.tryAcquireByKey(key, capacity, ttl)` for IP-axis bucketing — `tryAcquire(userId, key, ...)` is the user-axis entry point."

The rule SHALL be registered in `lint/detekt-rules/src/main/kotlin/id/nearyou/lint/detekt/NearYouRuleSetProvider.kt` AND listed with `active: true` in the project Detekt configs (`backend/ktor/config/detekt/detekt.yml`, `config/detekt/invariants.yml`). The original "default-active pattern" claim here was WRONG — detekt 1.23 treats rules absent from a provided config as INACTIVE; the unlisted rules were silently skipped in every project run until the 2026-06-11 backend review activated all 10 (`DetektConfigActivationTest` now pins the configs against the provider's rule list).

The rule's effective enforcement scope MATCHES the project Detekt source-set configuration. As of this change that scope is `:backend:ktor`'s `src/main/kotlin` only (per [`build-logic/src/main/kotlin/nearyou.ktor.gradle.kts:20`](../../../../../build-logic/src/main/kotlin/nearyou.ktor.gradle.kts) `source.setFrom(files("src/main/kotlin"))`). Other modules (`:core:domain`, `:infra:redis`, `:infra:otel`, `:shared:*`, `:lint:detekt-rules`) are NOT scanned today. The canonical call-site surface for `RateLimiter.tryAcquire(...)` is `:backend:ktor`; `:infra:redis` and `:core:domain` define the interface but do not consume it. A future change MAY extend the Detekt source scope to additional modules if a regression risk surfaces there.

The rule SHALL short-circuit (return early without firing) on any `KtFile` whose:
- `virtualFilePath` contains the substring `/src/test/` (path-based test-source allowlist), OR
- `packageFqName` equals `id.nearyou.test.fixtures` OR begins with `id.nearyou.test.fixtures.` (package-FQN fallback covering Detekt-test-harness synthetic files whose `virtualFilePath` is null).

This dual-allowlist pattern mirrors the canonical project shape used by `RedisHashTagRule.isAllowedPath()` at [`RedisHashTagRule.kt:115-120`](../../../../../lint/detekt-rules/src/main/kotlin/id/nearyou/lint/detekt/RedisHashTagRule.kt), `RateLimitTtlRule.isAllowedPath()` at [`RateLimitTtlRule.kt:92-100`](../../../../../lint/detekt-rules/src/main/kotlin/id/nearyou/lint/detekt/RateLimitTtlRule.kt), and `BlockExclusionJoinRule.isAllowedPath()` at [`BlockExclusionJoinRule.kt:176-186`](../../../../../lint/detekt-rules/src/main/kotlin/id/nearyou/lint/detekt/BlockExclusionJoinRule.kt) — all three use `id.nearyou.test.fixtures.*` as the fallback FQN. (Note: `OtelForbiddenAttributeRule` uses `id.nearyou.lint.detekt.*` instead — it is the outlier because its KDoc examples embed raw IP literals that would otherwise self-trigger; the IP-axis-method rule has no analogous self-fixture concern.) Without the package-FQN fallback every positive-case fixture in `IpAxisMustUseTryAcquireByKeyLintTest` would silently pass (the `lint(String)` test overload synthesises files with `virtualFilePath = null`).

The rule SHALL NOT introduce an annotation-bypass mechanism (no `@AllowIpAxisOnTryAcquire` or equivalent). The standard Detekt `@Suppress("IpAxisMustUseTryAcquireByKey")` mechanism remains available as the per-call escape hatch (consistent with every other rule in the project ruleset); code-review is the canonical defence against `@Suppress` misuse.

This requirement complements — and does NOT replace — the existing `### Requirement: RateLimiter interface in :core:domain` scenario "tryAcquireByKey omits userId from telemetry" (which forbids the literal sentinel UUID `00000000-0000-0000-0000-000000000000` at runtime/log level) AND the existing `### Requirement: OtelForbiddenAttributeRule fences raw IP literal in {ip:<value>} rate-limit-key segments` (which fires on raw IP value-shapes at compile time). Together the three layers form defense-in-depth on the IP-axis bucketing contract: value-shape (compile-time, OtelForbiddenAttributeRule), method-choice (compile-time, this rule), telemetry surface (runtime, RedisRateLimiter structured-log).

#### Scenario: tryAcquire with literal IP-axis key fires
- **WHEN** a non-allowlisted Kotlin file contains the call `RateLimiter.tryAcquire(userId, "{scope:health}:{ip:abc123def4567890}", capacity, ttl)` (with a real `userId` UUID — not a sentinel — and a properly-hashed 16-hex IP)
- **THEN** the rule fires on the `key`-argument literal AND the error message recommends `tryAcquireByKey`

#### Scenario: tryAcquire with IP-derived UUID + IP-axis key fires
- **WHEN** a non-allowlisted Kotlin file contains the call `RateLimiter.tryAcquire(UUID.nameUUIDFromBytes(ip.toByteArray()), "{scope:foo}:{ip:abc123def4567890}", capacity, ttl)` — the regression vector that motivates this change
- **THEN** the rule fires on the `key`-argument literal (the IP-derived `userId` is NOT the rule's gate; the gate is the `{ip:...}` axis in the `key`)

#### Scenario: tryAcquire with literal sentinel UUID + IP-axis key fires
- **WHEN** a non-allowlisted Kotlin file contains the call `RateLimiter.tryAcquire(UUID.fromString("00000000-0000-0000-0000-000000000000"), "{scope:foo}:{ip:abc123def4567890}", capacity, ttl)` — the compile-time complement to the runtime-only structured-log scenario
- **THEN** the rule fires (mechanically, without inspecting the `userId` value — the rule's gate is the `key`-argument shape alone)

#### Scenario: tryAcquire with template-string IP value fires
- **WHEN** a non-allowlisted Kotlin file contains the call `RateLimiter.tryAcquire(userId, "{scope:foo}:{ip:${'$'}hashedIp}", capacity, ttl)` (Kotlin simple-name interpolation — the canonical production value shape)
- **THEN** the rule fires (the `{ip:...}` axis-key shape is statically present in the literal regardless of the value's runtime resolution; the canonical method for any `{ip:...}` axis is `tryAcquireByKey`)

#### Scenario: tryAcquire with named-argument IP-axis key fires
- **WHEN** a non-allowlisted Kotlin file contains the call `RateLimiter.tryAcquire(userId = u, key = "{scope:foo}:{ip:abc123def4567890}", capacity = 10, ttl = ttl)` (explicit named-argument syntax)
- **THEN** the rule fires (the named-argument fallback resolves the `key` parameter identically to the positional form)

#### Scenario: tryAcquireByKey with IP-axis key passes
- **WHEN** a non-allowlisted Kotlin file contains the call `RateLimiter.tryAcquireByKey("{scope:health}:{ip:abc123def4567890}", capacity, ttl)`
- **THEN** the rule does NOT fire (correct method for the IP axis)

#### Scenario: tryAcquire with user-axis key passes
- **WHEN** a non-allowlisted Kotlin file contains the call `RateLimiter.tryAcquire(userId, "{scope:rate_like_day}:{user:${'$'}userId}", capacity, ttl)` (no `{ip:...}` segment)
- **THEN** the rule does NOT fire

#### Scenario: tryAcquire with non-IP non-user axis key passes
- **WHEN** a non-allowlisted Kotlin file contains the call `RateLimiter.tryAcquire(userId, "{scope:foo}:{geocell:abc}", capacity, ttl)` (geocell axis, no `{ip:...}` segment)
- **THEN** the rule does NOT fire (rule scope is intentionally narrow to `ip:` only — see `design.md` § Decision 3 for the future-extension path)

#### Scenario: Semaphore.tryAcquire short-name collision passes
- **WHEN** a non-allowlisted Kotlin file contains the call `semaphore.tryAcquire(1, TimeUnit.SECONDS)` where `semaphore` is a `java.util.concurrent.Semaphore` instance
- **THEN** the rule does NOT fire (the second positional argument is not a `KtStringTemplateExpression` — the argument-shape gate eliminates the false-positive surface)

#### Scenario: Test-source allowlist applies
- **WHEN** a Kotlin file under any `/src/test/` path (e.g., `infra/redis/src/test/kotlin/.../RedisRateLimiterTelemetryTest.kt`, `core/domain/src/test/kotlin/.../RateLimiterTest.kt`, the new `lint/detekt-rules/src/test/kotlin/.../IpAxisMustUseTryAcquireByKeyLintTest.kt`) contains the call `RateLimiter.tryAcquire(userId, "{scope:health}:{ip:abc123def4567890}", capacity, ttl)` to verify the limiter's behavior on a wrong-method call site
- **THEN** the rule does NOT fire on that call (the `/src/test/` path allowlist suppresses; tests of the limiter and the rule itself legitimately need wrong-method fixtures)

#### Scenario: Composition with RedisHashTagRule + OtelForbiddenAttributeRule produces independent findings
- **WHEN** a non-allowlisted Kotlin file contains the call `RateLimiter.tryAcquire(userId, "{scope:foo}:{ip:1.2.3.4}", capacity, ttl)` — a single line that triggers (a) `IpAxisMustUseTryAcquireByKeyRule` (wrong method for IP axis) AND (b) `OtelForbiddenAttributeRule` IP-axis Mode B (raw IPv4 in the `{ip:...}` value position)
- **THEN** both rules fire independently AND each finding is reported separately AND there is no cross-suppression between them

#### Scenario: Rule registered via NearYouRuleSetProvider
- **WHEN** the Kotest block `"rule registered in NearYouRuleSetProvider"` co-located inside `IpAxisMustUseTryAcquireByKeyLintTest.kt` invokes `NearYouRuleSetProvider().instance(Config.empty)` (note: `Config.empty` is a property, not a method call) AND maps `ruleSet.rules.map { it::class.simpleName }`
- **THEN** the resulting list contains the string `"IpAxisMustUseTryAcquireByKeyRule"` (mirrors the precedent at [`OtelForbiddenAttributeLintTest.kt:807-812`](../../../../../lint/detekt-rules/src/test/kotlin/id/nearyou/lint/detekt/OtelForbiddenAttributeLintTest.kt) — the registration block lives inside each rule's own `*LintTest.kt`, NOT in a separate `NearYouRuleSetProviderTest.kt` file)

### Requirement: Detekt test coverage for `IpAxisMustUseTryAcquireByKeyRule`

The `:lint:detekt-rules` module SHALL ship a Kotest test class `IpAxisMustUseTryAcquireByKeyLintTest` covering the following fixture scenarios. Each scenario is a Detekt-rule unit test exercising the rule against a single inline-Kotlin fixture string via the project's existing Detekt-test harness (mirror `OtelForbiddenAttributeLintTest` shipped under `observability-otel-foundation`).

1. **Positive — literal IP-axis key**: fixture `RateLimiter.tryAcquire(userId, "{scope:health}:{ip:abc123def4567890}", 10, ttl)` in a non-test simulated path → exactly one finding.
2. **Positive — IP-derived UUID**: fixture `RateLimiter.tryAcquire(UUID.nameUUIDFromBytes(ip.toByteArray()), "{scope:foo}:{ip:abc123def4567890}", 10, ttl)` → exactly one finding.
3. **Positive — literal sentinel UUID**: fixture `RateLimiter.tryAcquire(UUID.fromString("00000000-0000-0000-0000-000000000000"), "{scope:foo}:{ip:abc123def4567890}", 10, ttl)` → exactly one finding.
4. **Positive — template-string IP value**: fixture `RateLimiter.tryAcquire(userId, "{scope:foo}:{ip:${'$'}hashedIp}", 10, ttl)` → exactly one finding.
5. **Positive — named-argument syntax**: fixture `RateLimiter.tryAcquire(userId = u, key = "{scope:foo}:{ip:abc123def4567890}", capacity = 10, ttl = ttl)` → exactly one finding.
6. **Negative — tryAcquireByKey with IP key**: fixture `RateLimiter.tryAcquireByKey("{scope:health}:{ip:abc123def4567890}", 60, Duration.ofSeconds(60))` → zero findings.
7. **Negative — user-axis key**: fixture `RateLimiter.tryAcquire(userId, "{scope:rate_like_day}:{user:${'$'}userId}", 10, ttl)` → zero findings.
8. **Negative — non-IP non-user axis**: fixture `RateLimiter.tryAcquire(userId, "{scope:foo}:{geocell:abc}", 10, ttl)` → zero findings (scope intentionally narrow per Decision 3).
9. **Negative — Semaphore short-name collision**: fixture `semaphore.tryAcquire(1, TimeUnit.SECONDS)` → zero findings (argument-shape gate rejects).
10. **Allowlist — test-source path**: fixture identical to (1) BUT placed under simulated `/infra/redis/src/test/.../IpFixturesTest.kt` → zero findings (path allowlist suppresses).
11. **Composition — IP-axis rule + OtelForbiddenAttributeRule**: fixture `RateLimiter.tryAcquire(userId, "{scope:foo}:{ip:1.2.3.4}", 10, ttl)` → produces TWO independent findings (one per rule), no cross-suppression. The test runs BOTH rules against the same fixture and asserts both finding-IDs appear in the output.
12. **Provider registration**: a Kotest block named `"rule registered in NearYouRuleSetProvider"` co-located inside `IpAxisMustUseTryAcquireByKeyLintTest.kt` asserting `NearYouRuleSetProvider().instance(Config.empty).ruleSet.rules.map { it::class.simpleName }.contains("IpAxisMustUseTryAcquireByKeyRule")`. Mirrors the actual just-shipped pattern at [`OtelForbiddenAttributeLintTest.kt:807-812`](../../../../../lint/detekt-rules/src/test/kotlin/id/nearyou/lint/detekt/OtelForbiddenAttributeLintTest.kt) (and `RedisHashTagRuleTest.kt:244` + `RateLimitTtlRuleTest.kt:242`) — there is **no separate `NearYouRuleSetProviderTest.kt` file** in the project; each rule's test file owns its own registration assertion.
13. **Block-form template `${...}` interpolation fires**: fixture `RateLimiter.tryAcquire(userId, "{scope:foo}:{ip:${'$'}{IpHasher.hash(clientIp)}}", 10, ttl)` (Kotlin block-form template — the `${IpHasher.hash(clientIp)}` shape) → exactly one finding (the regex `\{[^}]*ip:` matches at the OUTER `{ip:` position regardless of inner-block content; the rule is method-choice not value-shape).
14. **Triple-quoted string fires**: fixture `RateLimiter.tryAcquire(userId, """{scope:foo}:{ip:abc123def4567890}""", 10, ttl)` (triple-quoted string literal containing the IP-axis key) → exactly one finding. The implementation MUST handle both single-quoted and triple-quoted `KtStringTemplateExpression` shapes uniformly via the rule's flat-content extraction.
15. **Chained-call shape fires** (canonical production form): fixture `rateLimiter.tryAcquire(userId, "{scope:foo}:{ip:abc123def4567890}", 10, ttl)` where `rateLimiter` is a `RateLimiter` field/property (the `KtCallExpression` is wrapped in a `KtDotQualifiedExpression`) → exactly one finding. Confirms task 1.5's `KtSimpleNameExpression` callee check correctly handles the dot-receiver shape (the receiver lives on the outer `KtDotQualifiedExpression`; the inner `KtCallExpression.calleeExpression` remains a `KtSimpleNameExpression`).
16. **3-rule composition**: fixture `RateLimiter.tryAcquire(userId, "rate:health:{ip:1.2.3.4}", 10, ttl)` — a single line that triggers `IpAxisMustUseTryAcquireByKeyRule` (wrong method) + `OtelForbiddenAttributeRule` IP-axis Mode B (raw IPv4 in `{ip:...}` value) + `RedisHashTagRule` (legacy non-hash-tagged `rate:` prefix). Asserts all three finding-IDs appear in the captured findings list, no cross-suppression.
17. **Path allowlist non-allowlisted companion**: fixture (1) under simulated non-allowlisted production path `backend/ktor/src/main/kotlin/id/nearyou/app/SomeService.kt` → exactly one finding (paired with case 10's allowlisted-suppresses to lock both sides of the allowlist behavior; mirror precedent from [`OtelForbiddenAttributeLintTest.kt:683-696`](../../../../../lint/detekt-rules/src/test/kotlin/id/nearyou/lint/detekt/OtelForbiddenAttributeLintTest.kt)).

#### Scenario: Test class exists and all positive cases fire
- **WHEN** running `./gradlew :lint:detekt-rules:test`
- **THEN** `IpAxisMustUseTryAcquireByKeyLintTest` is discovered AND every positive-case fixture (1, 2, 3, 4, 5, 13, 14, 15, 17) produces exactly one finding under `IpAxisMustUseTryAcquireByKeyRule` AND each finding's reported message includes the recommended-fix text mentioning `tryAcquireByKey`

#### Scenario: All negative cases pass
- **WHEN** running `./gradlew :lint:detekt-rules:test`
- **THEN** every negative-case fixture (6, 7, 8, 9) produces zero findings under `IpAxisMustUseTryAcquireByKeyRule`

#### Scenario: Test-path allowlist suppresses
- **WHEN** the fixture (1) is placed under a simulated `/src/test/` virtual file path AND the rule visits the file
- **THEN** zero findings are produced (the path-allowlist short-circuit fires before the per-call detection)

#### Scenario: Composition produces independent findings
- **WHEN** fixture (11) is run against BOTH `IpAxisMustUseTryAcquireByKeyRule` AND `OtelForbiddenAttributeRule` in the same Detekt invocation
- **THEN** the output contains exactly one finding from each rule (two findings total) AND neither rule suppresses the other AND the two finding-IDs (`IpAxisMustUseTryAcquireByKey` and `OtelForbiddenAttribute`) both appear in the captured findings list

#### Scenario: Provider registration block discovered inside the lint-test file
- **WHEN** running `./gradlew :lint:detekt-rules:test`
- **THEN** the Kotest block `"rule registered in NearYouRuleSetProvider"` inside `IpAxisMustUseTryAcquireByKeyLintTest.kt` is discovered AND passes (the rule's simpleName appears in the materialised `RuleSet`); mirrors the actual project pattern, not a fabricated `NearYouRuleSetProviderTest.kt` file

#### Scenario: Block-form template `${...}` interpolation fires
- **WHEN** a non-allowlisted Kotlin file contains the call `RateLimiter.tryAcquire(userId, "{scope:foo}:{ip:${'$'}{IpHasher.hash(clientIp)}}", 10, ttl)` (block-form template with the helper consumption inline — the value-shape that `OtelForbiddenAttributeRule` IP-axis Mode B explicitly passes per its own clause 3)
- **THEN** the rule fires (the rule is method-choice not value-shape; `tryAcquireByKey` is the canonical method even for block-form-templated values)

#### Scenario: Triple-quoted string fires
- **WHEN** a non-allowlisted Kotlin file contains the call `RateLimiter.tryAcquire(userId, """{scope:foo}:{ip:abc123def4567890}""", 10, ttl)` (triple-quoted string literal)
- **THEN** the rule fires (triple-quoted `KtStringTemplateExpression` is handled identically to single-quoted; the implementation extracts flat content via `removeSurrounding("\"\"\"")` or equivalent)

#### Scenario: Chained-call shape fires (canonical production form)
- **WHEN** a non-allowlisted Kotlin file contains the call `rateLimiter.tryAcquire(userId, "{scope:foo}:{ip:abc123def4567890}", 10, ttl)` where `rateLimiter` is a `RateLimiter` property
- **THEN** the rule fires (`KtCallExpression.calleeExpression` of the inner call remains `KtSimpleNameExpression "tryAcquire"` regardless of the outer `KtDotQualifiedExpression` receiver shape)

#### Scenario: 3-rule composition produces three independent findings
- **WHEN** a non-allowlisted Kotlin file contains `RateLimiter.tryAcquire(userId, "rate:health:{ip:1.2.3.4}", 10, ttl)` — a line that violates THREE rules: `IpAxisMustUseTryAcquireByKeyRule` (wrong method) + `OtelForbiddenAttributeRule` IP-axis Mode B (raw IPv4) + `RedisHashTagRule` (legacy `rate:` prefix without hash tag) — and all three rules are run together
- **THEN** the captured findings list contains exactly three findings (one per rule) AND no rule suppresses another

#### Scenario: Path-allowlist non-allowlisted companion fires
- **WHEN** the same fixture as the test-source allowlist scenario above is placed under a simulated NON-allowlisted production path (e.g., `backend/ktor/src/main/kotlin/id/nearyou/app/SomeService.kt`)
- **THEN** the rule fires (paired with the allowlisted-suppresses scenario above to lock both sides of the allowlist; without this companion, a regression where the allowlist always returned true would still pass the test suite)

#### Scenario: Project Detekt run includes the rule
- **WHEN** running `./gradlew detekt` against the full project codebase (post-implementation)
- **THEN** `IpAxisMustUseTryAcquireByKeyRule` is one of the executed rules AND no production source file produces a finding (this asserts the rule is active AND that no current production call site violates the contract; if a violation exists, it MUST be fixed before this change can ship)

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

#### Scenario: A banned user's repeated sign-ins are capped like any caller
- **WHEN** a banned/suspended user calls `POST /api/v1/auth/signin` more times than the signin cap within the window from the same hashed IP (e.g. repeated re-check taps on the mobile banned sign-in screen, per `mobile-auth-signin`)
- **THEN** each call within the cap receives the `403` with an `appeal_token`, and every over-cap call receives `429 Too Many Requests` with a `Retry-After` header
- **AND** no id-token verification is performed and no `appeal_token` is minted for an over-cap call

#### Scenario: A rate-limited refresh does not invalidate the session (leader and followers)
- **WHEN** the mobile `TokenRefresher` receives `429` from `POST /api/v1/auth/refresh`
- **THEN** the persisted token pair is kept (the user is not logged out) and `SessionInvalidator.invalidate()` is not called
- **AND** the leader surfaces the `429` as a transient/retryable signal by THROWING (the transport-failure contract, propagated to followers via the shared deferred), NEVER by returning `null` — returning `null` is the rejected-refresh-token / invalidate contract and would log followers out
- **AND** a concurrent follower awaiting the in-flight refresh observes the same transient outcome and also keeps its tokens, distinct from the rejected-refresh-token path that does invalidate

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

