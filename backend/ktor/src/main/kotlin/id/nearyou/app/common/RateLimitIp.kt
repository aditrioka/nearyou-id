package id.nearyou.app.common

import id.nearyou.app.admin.auth.InetSanitizer
import id.nearyou.app.infra.otel.IpHasher
import java.net.Inet4Address
import java.net.InetAddress

private const val IPV6_PREFIX_BYTES = 8 // /64

/**
 * The `{ip:…}` value of every IP-axis rate-limit key (`rate-limit-infrastructure`):
 * [IpHasher] over [rateLimitIpSubject], so an IPv6 client is bucketed by its /64 (#620).
 */
fun rateLimitIpHash(clientIp: String): String = IpHasher.hash(rateLimitIpSubject(clientIp))

/**
 * What an IP-axis limiter buckets on. An IPv6 client usually holds a whole /64 and can
 * bind a fresh source address per request, so an IPv6 literal collapses to its /64
 * network in one canonical form (`2001:db8:1:2:0:0:0:0/64`; case and `::` compression
 * no longer split a client's bucket).
 *
 *  - IPv4 is returned verbatim, so IPv4 keys are unchanged.
 *  - An IPv4-mapped literal (`::ffff:a.b.c.d`) becomes its dotted quad: it shares the
 *    plain IPv4 bucket instead of collapsing every mapped client into `::/64`.
 *  - A non-literal (`"unknown"`, a test engine's `"localhost"`) passes through, so it
 *    keeps today's single shared bucket and blank input still trips [IpHasher]'s guard.
 *
 * Only the limiter key is normalized; `call.clientIp` and the stored `INET` columns
 * keep the full address.
 */
internal fun rateLimitIpSubject(clientIp: String): String {
    if (':' !in clientIp || !InetSanitizer.isInetLiteral(clientIp)) return clientIp
    // A validated literal: parsing it performs no DNS lookup.
    val address = InetAddress.getByName(clientIp)
    if (address is Inet4Address) return address.hostAddress
    val prefix = address.address.apply { fill(0, IPV6_PREFIX_BYTES, size) } // getAddress() returns a copy
    return InetAddress.getByAddress(prefix).hostAddress + "/64"
}
