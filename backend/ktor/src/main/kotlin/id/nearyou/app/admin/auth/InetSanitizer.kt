package id.nearyou.app.admin.auth

import java.net.InetAddress

/**
 * Guards the `INET`-typed columns (`admin_sessions.ip`,
 * `admin_actions_log.ip`) against non-literal `clientIp` values.
 *
 * `call.clientIp` (per the `client-ip-extraction` capability) resolves to a
 * trusted `CF-Connecting-IP` → the rightmost `X-Forwarded-For` hop →
 * `remoteAddress` → the literal `"unknown"`. The two header rungs are
 * validated with [isInetLiteral] by the extractor itself, but the
 * `remoteAddress` fallback can be a non-literal (a test engine's
 * `"localhost"`, Ktor's own `"unknown"`) and the last resort is `"unknown"`;
 * Postgres rejects both at the `?::inet` cast, throwing a `PSQLException`
 * out of the login / audit INSERT (→ HTTP 500, and worse, a 500 on a
 * failure path breaks the no-enumeration contract).
 *
 * This sanitizer keeps a value only if it's a plausible IPv4/IPv6 literal,
 * substituting a caller-chosen fallback otherwise. The `admin_sessions.ip`
 * (NOT NULL) writer uses the `"0.0.0.0"` sentinel; the
 * `admin_actions_log.ip` (nullable) writer uses `null`.
 */
object InetSanitizer {
    private const val MAX_LITERAL_LEN = 45 // longest textual IPv6 (incl. IPv4-mapped) form

    private val IPV4 = Regex("""^(\d{1,3}\.){3}\d{1,3}$""")

    // Hex, colons and (for an embedded IPv4 tail such as `::ffff:1.2.3.4`) dots; the
    // first character must be hex or ':' so InetAddress parses a literal (see below).
    private val IPV6 = Regex("""^[0-9a-fA-F:][0-9a-fA-F:.]*$""")

    /** Sentinel for the NOT NULL `admin_sessions.ip` column when the
     *  resolved client IP is not an IP literal. */
    const val UNKNOWN_IP_SENTINEL = "0.0.0.0"

    /**
     * Returns [ip] when it's a plausible IPv4 or IPv6 literal; otherwise
     * [fallback]. Rejects hostnames (`localhost`) + the `unknown` fallback
     * string so the `?::inet` cast never throws.
     */
    fun orFallback(
        ip: String,
        fallback: String?,
    ): String? = if (isInetLiteral(ip)) ip else fallback

    fun isInetLiteral(ip: String): Boolean {
        if (ip.length > MAX_LITERAL_LEN) return false
        if (IPV4.matches(ip)) return isIpv4(ip)
        // IPv6 literals always contain ':'; the charset pre-screen rejects hostnames
        // ("localhost"/"unknown" carry non-hex letters). A string that starts with a
        // hex digit or ':' and contains ':' is always parsed by InetAddress as a
        // literal and rejected without a DNS lookup when invalid — the pre-screen
        // guarantees both. The round-trip then rejects structurally invalid colon-junk
        // (":::", "12345::", 9-group strings) that the charset check alone admits —
        // values Postgres would throw on at the `?::inet` cast, 500-ing the login/audit
        // path this class exists to protect. An embedded IPv4 tail must itself be a
        // valid dotted quad (#530 review: `::ffff:1.2.3.4` is a real IPv6 form).
        if (!ip.contains(':') || !IPV6.matches(ip)) return false
        if ('.' in ip && !isIpv4(ip.substringAfterLast(':'))) return false
        return runCatching { InetAddress.getByName(ip) }.isSuccess
    }

    private fun isIpv4(ip: String): Boolean =
        IPV4.matches(ip) && ip.split('.').all { octet -> octet.toIntOrNull()?.let { it in 0..255 } == true }
}
