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

- **A client with a /48 or /56 can still rotate /64s.** A /64 is the smallest unit an ISP hands out, so bucketing wider would merge unrelated households. The per-email admin tiers and the admin concurrency gate (#532) are the bounds that don't depend on the IP.
- **Teredo (`2001::/32`) embeds the relay server in bits 32–63**, so all clients of one relay share a /64. Teredo is effectively retired; accepted.
- **The deprecated IPv4-compatible form `::a.b.c.d`** is not IPv4-mapped, so it falls into `::/64` together with `::1`. No real client sends it; accepted.
- **Cloudflare Worker subrequests** already arrive from one shared egress address. No change.
- **IPv6 buckets reset once at deploy** (the key changes). That's at most one window of extra headroom. Accepted.
