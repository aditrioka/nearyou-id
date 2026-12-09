## Why

Every IP-axis limiter (signin / signup / refresh, `/health/*`, the admin-login IP tier, the CSAM Worker path) keys on `IpHasher.hash(call.clientIp)`, which hashes the full address. An IPv6 client usually holds at least a /64 and can bind a fresh source address per request (freebind, or `ip route add local <prefix>/64`). Through Cloudflare the trusted `CF-Connecting-IP` is that fresh address, and on a direct `*.run.app` hit so is the hop Google's front end appends. Each request then lands in a fresh bucket, so the per-IP caps do not hold against anyone with an IPv6 prefix. #619 closed header spoofing; this closes the remaining gap it left (#620).

## What Changes

- **New limiter-key helper** `rateLimitIpHash(clientIp)` in `backend/ktor` (`id.nearyou.app.common`) = `IpHasher.hash(rateLimitIpSubject(clientIp))`. The subject is:
  - IPv4: verbatim, so every IPv4 key is byte-identical to today's.
  - IPv4-mapped IPv6 (`::ffff:a.b.c.d`): its dotted quad, sharing the IPv4 bucket. It is never collapsed into `::/64`, which would put every mapped client in one bucket.
  - Other IPv6: the /64 network in one canonical form (`2001:db8:1:2:0:0:0:0/64`), so case and `::` compression also stop splitting a bucket.
  - Non-literals (`"unknown"`, `"localhost"`, junk): verbatim. The literal check is `InetSanitizer.isInetLiteral`, the project's single, DNS-free check.
- **All six IP-axis call sites** (`AuthRoutes` signin + refresh, `SignupRoutes`, `HealthRoutes`, `AdminLoginRoutes`, `CsamWebhookRoutes`) switch from `IpHasher.hash(...)` to `rateLimitIpHash(...)`. Key shapes (`{scope:…}:{ip:<16-hex>}`), caps and windows are unchanged.
- **Unchanged:** `IpHasher` itself and its spec'd contract (no normalisation in the hasher), `call.clientIp`, and the stored `INET` columns (`login_events.ip`, `admin_sessions.ip`, `admin_actions_log.ip`), which keep the full address.
- **Docs:** docs/05 (hash-tag key note, auth-limiter note, the "IPv6 prefixes" gap line under Client IP Extraction) and the docs/07 admin-login break-glass runbook (how to compute the IP-tier hash for an IPv6 client).

## Capabilities

### New Capabilities

_None._

### Modified Capabilities

- `rate-limit-infrastructure`: ADDED "IP-axis rate-limit keys bucket IPv6 clients by their /64 prefix" (the helper and its subject rules). The IP-keyed caller convention in "`RateLimiter` interface in `:core:domain`" and the auth-endpoint limiter requirement cite `rateLimitIpHash` instead of `IpHasher.hash(clientIp)`.
- `health-check`: the `/health/*` key's `<hashed-ip>` is `rateLimitIpHash(call.clientIp)`, plus a scenario for IPv6 rotation inside one /64.
- `admin-login`: the IP tier's `<hashed-ip>` is `rateLimitIpHash(call.clientIp)`, and the concurrency-gate rationale says "a fresh bucket per /64".
- `observability-otel-foundation`: the `IpHasher` requirement points IP-axis callers at the `rateLimitIpHash` wrapper and drops its "normalisation can be added later" deferral. The hasher itself stays byte-exact.
- `internal-endpoint-auth` (no delta): the CSAM Worker path's "100 requests/hour per client IP" now means per /64 for IPv6, via the ADDED `rate-limit-infrastructure` requirement.

## Impact

- **Code:** one new file `common/RateLimitIp.kt`; six one-token call-site swaps, plus KDoc in `AuthRateLimiter`, `AdminLoginRoutes`, `HealthRoutes` and `:infra:otel` `IpHasher` (comments only; the hasher is unchanged).
- **Tests:** `RateLimitIpTest` (unit: IPv4 unchanged, /64 collapse, distinct /64s, textual forms, IPv4-mapped, non-literals and `unknown`, blank guard, 16-hex shape, the pinned `::1` / `::a.b.c.d` / NAT64 collapses, and a source-scan guard that only `RateLimitIp.kt` imports `IpHasher` in backend main). `AuthEndpointRateLimitTest` adds signin IPv6 /64 bucketing with `login_events` keeping the full address. `HealthRoutesScenariosTest` adds a route-level rotation scenario: 60 admitted, the 61st 429, a neighbouring /64 admitted. Existing IPv4 key assertions keep passing unchanged.
- **Behaviour:** an IPv6 /64 shares one bucket at the existing caps. That is the same collateral an IPv4 household or NAT already has. Mobile carriers assign a /64 per device, so mobile users are unaffected.
- **Rollout:** no migration, wire, mobile or admin UI change. The one operator step is a check, not a change: confirm that Cloudflare Pseudo IPv4 on the zone is Off or "Add header", not "Overwrite headers" (design Risks). IPv6 keys change at deploy, so live IPv6 buckets restart once: at most one window of extra headroom, then the cap holds.
