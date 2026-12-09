## 1. Limiter-key helper

- [x] 1.1 Add `rateLimitIpHash` / `rateLimitIpSubject` in `backend/ktor/src/main/kotlin/id/nearyou/app/common/RateLimitIp.kt` (IPv4 verbatim, IPv4-mapped → dotted quad, IPv6 → canonical /64, non-literal verbatim; literal check via `InetSanitizer.isInetLiteral`, no DNS)
- [x] 1.2 Swap `IpHasher.hash(...)` → `rateLimitIpHash(...)` at the six IP-axis call sites: `AuthRoutes` (signin, refresh), `SignupRoutes`, `HealthRoutes`, `AdminLoginRoutes`, `CsamWebhookRoutes`
- [x] 1.3 Refresh the KDoc that names the key's hash source (`AuthRateLimiter`, `AdminLoginRoutes.throttleTiers`, `HealthRoutes.checkRateLimit`, `IpHasher`) and the admin-login concurrency-gate comment (a fresh bucket per /64)

## 2. Tests

- [x] 2.1 `RateLimitIpTest`: IPv4 keys unchanged; addresses in one /64 share a subject and hash; different /64s distinct; textual forms of one /64 share a bucket; IPv4-mapped shares the IPv4 bucket; `unknown` / non-literals pass through; blank fails fast; 16-hex shape
- [x] 2.2 `HealthRoutesScenariosTest`: 60 rotated addresses in one /64 admitted, the 61st 429, the neighbouring /64 admitted; captured keys equal the two /64 hashes and carry no raw address
- [x] 2.3 Existing coverage (unchanged): `ClientIpExtractorTest` "IPv6 trusted CF-Connecting-IP is returned verbatim" (the resolved IP is not normalised); IPv4 key assertions in `HealthRoutesScenariosTest`, `AdminLoginThrottleTest`, `AuthRateLimiterTest`
- [x] 2.4 Source-scan guard (in `RateLimitIpTest`): no file under `backend/ktor/src/main` except `common/RateLimitIp.kt` references `IpHasher`, so an IP-axis call site cannot bypass the /64 subject
- [x] 2.5 `AuthEndpointRateLimitTest`: signin buckets IPv6 by /64 (a second address in the prefix → 429, the neighbouring /64 → admitted) and `login_events` records the full address
- [x] 2.6 `RateLimitIpTest`: pin the accepted collapses (`::1`, IPv4-compatible `::1.2.3.4`, NAT64) and the docs/07 example `2001:db8::1:2:3:4`

## 3. Docs

- [x] 3.1 docs/05: the hash-tag key note, the auth-limiter note, and the Client IP Extraction "IPv6 prefixes" line
- [x] 3.2 docs/07: the admin-login break-glass step that computes the IP-tier hash (IPv6 subject form)

## 4. Verify

- [x] 4.1 Pre-push gate: `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`
- [x] 4.2 Local E2E against real Redis: rotated IPv6 addresses inside one /64 hit 429 on `/health/live` (before: never); a neighbouring /64 and IPv4 are admitted; one Redis key per /64
- [ ] 4.3 Staging smoke after CI is green (IPv4 path and health unaffected)
- [x] 4.4 Operator: confirm Cloudflare Pseudo IPv4 on the zone is Off or "Add header" (not "Overwrite headers"). Confirmed 2026-12-10 (read-only, dashboard → nearyou.id → Network): Pseudo IPv4 = Off; IPv6 Compatibility = on.
