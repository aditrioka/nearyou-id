## Context

`IpHasher.hash(ip)` (`:infra:otel`) is spec'd as "no normalisation", and all six production callers are IP-axis limiter keys. `call.clientIp` is spec'd as the verbatim resolved literal (`client-ip-extraction`). #620 asks for /64 keying for limiters only, with the stored `INET` columns keeping the full address.

## Decisions

**D1: normalise in a backend helper at key construction, not in `IpHasher`.** Masking needs an IP-literal parse that never does DNS. `InetSanitizer.isInetLiteral` is that check and lives in `backend/ktor`, which `:infra:otel` cannot depend on; a second literal parser in `:infra:otel` would be a second pattern for one concern. Leaving `IpHasher` alone also keeps its contract, and the span-attribute anonymisation surface, as spec'd. The six call sites already sit in `backend/ktor`, so `rateLimitIpHash` is one swap per site.

**D2: IPv4 stays verbatim.** The existing keys stay byte-identical, so live IPv4 buckets survive the deploy and the existing IPv4 key assertions need no change.

**D3: IPv4-mapped goes to the dotted quad.** `InetAddress.getByName` already returns an `Inet4Address` for any mapped form. Masking a mapped address to /64 would give `::/64` and collapse every mapped client into one bucket, the opposite of the intent.

**D4: one canonical text form for the /64** (`InetAddress.getByAddress(masked).hostAddress + "/64"`, i.e. `2001:db8:1:2:0:0:0:0/64`). JDK output has no compression and no leading zeros, and is lowercase, so the forms #620 left open (`2001:DB8::1` vs `2001:db8::1`) no longer split a bucket. The `/64` suffix keeps the subject self-describing in the docs/07 runbook.

**D5: non-literals pass through.** `"unknown"` / `"localhost"` keep today's shared bucket, and blank input still reaches `IpHasher`'s fail-fast guard.

**D6: caps unchanged.** One /64 is one subscriber line in practice: 3GPP mobile gives a /64 per device, and home broadband gives a /56–/64 per household, the same unit as today's IPv4 household NAT. Prefix-size-aware caps would need data we don't have, so they wait until telemetry shows real collateral.

## Risks / Trade-offs

- **A client with a /48 or /56 can still rotate /64s.** A /48 is not just an ISP allocation: a free tunnel broker (e.g. Hurricane Electric) routes one to anyone, which is 65,536 /64 buckets. A /64 is the smallest unit an ISP hands out, so bucketing wider by default would merge unrelated households. Signin needs a valid Google id_token, so the practical exposure is `/health/*`, signup and refresh. The per-email admin tiers and the admin concurrency gate (#532) are the bounds that don't depend on the IP. Upgrade path, when telemetry shows /64 rotation: add a coarse secondary `/48` tier at N× the cap alongside the /64 key.
- **Unset origin-secret mode widens a forged-header DoS.** While `cloudflare-origin-secret` is unset, `CF-Connecting-IP` is trusted as-is (fail-soft, #619), so a forger can now exhaust a victim's whole /64 rather than one guessed /128. The email tiers are already a stronger lockout vector, and staging has the gate set; production must have it set before launch (docs/07 runbook).
- **Cloudflare Pseudo IPv4 set to "Overwrite headers"** would rewrite `CF-Connecting-IP` to a Class E IPv4 (240.0.0.0/4), so IPv6 clients would be keyed per pseudo-IPv4 and the /64 collapse would never run. The zone must keep Pseudo IPv4 Off (or "Add header"); flagged for the operator to confirm.
- **Teredo (`2001::/32`) embeds the relay server in bits 32–63**, so all clients of one relay share a /64. Teredo is effectively retired; accepted.
- **NAT64 `64:ff9b::a.b.c.d`** is not IPv4-mapped, so every embedded IPv4 shares `64:ff9b:0:0:0:0:0:0/64`. The server never sees it: NAT64 translates on the client side, and Cloudflare or Google's front end writes the address. Accepted, and pinned by a test.
- **The deprecated IPv4-compatible form `::a.b.c.d`** is not IPv4-mapped, so it falls into `::/64` together with `::1`. No real client sends it; accepted.
- **Cloudflare Worker subrequests** already arrive from one shared egress address. No change.
- **Shared VPN/relay egress over IPv6** (e.g. Cloudflare WARP, common in Indonesia) puts its users in one /64 bucket, as their IPv4 egress already does. If refresh 429s cluster on such a prefix, that's the telemetry trigger to revisit caps.
- **IPv6 buckets reset once at deploy** (the key changes). That's at most one window of extra headroom. Accepted.
