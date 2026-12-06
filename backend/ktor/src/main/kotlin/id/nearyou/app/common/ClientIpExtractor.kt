package id.nearyou.app.common

import id.nearyou.app.admin.auth.InetSanitizer
import io.ktor.http.Headers
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.hooks.CallSetup
import io.ktor.server.plugins.origin
import io.ktor.util.AttributeKey
import org.slf4j.LoggerFactory
import java.security.MessageDigest

/**
 * Populates `call.clientIp` (`AttributeKey<String>("ClientIp")`) on every request
 * via the precedence ladder in
 * [`docs/05-Implementation.md`](../../../../../../../../docs/05-Implementation.md)
 * § Client IP Extraction (`client-ip-extraction` capability):
 *
 *  1. `CF-Connecting-IP` — only when TRUSTED (see below) and a single IPv4/IPv6 literal.
 *  2. The RIGHTMOST `X-Forwarded-For` entry (across all XFF lines) when it is an IP
 *     literal: the hop Google's front end appends for the connection it accepted.
 *     Earlier entries are client-written and are never used.
 *  3. `call.request.origin.remoteAddress` — the socket peer, no reverse-DNS lookup
 *     (unlike `remoteHost`). Locally this is the client; on Cloud Run it is the
 *     internal link-local proxy, so rung 2 always wins there.
 *  4. Literal `"unknown"` — deterministic bucket key when every source is empty.
 *
 * **Hop depth = 1** (Cloud Run behind Google's front end, no load balancer). If an
 * external Application Load Balancer is added (BARU-1b), it appends
 * `CLIENT_IP,LB_IP`, so rung 2 must move to the second entry from the right.
 *
 * ## Origin-secret trust gate (#530)
 *
 * The Cloud Run origin is reachable without Cloudflare (`*.run.app`, or
 * `ghs.googlehosted.com` with a Host override), so a bare `CF-Connecting-IP` proves
 * nothing. A Cloudflare IP-range check doesn't either: a Worker on ANY Cloudflare
 * account can fetch our origin with a `CF-Connecting-IP` of its choosing, from
 * inside those ranges. The proof is a secret our own zone injects: a Cloudflare
 * Transform Rule sets [ORIGIN_VERIFY_HEADER] to the value of the
 * `cloudflare-origin-secret` slot, and `CF-Connecting-IP` is trusted only when
 * that header matches (constant-time, over SHA-256 digests).
 *
 *  - **Rotation:** the slot may hold `NEW,OLD`. Either value is accepted, so the
 *    Transform Rule can switch without a mismatch window.
 *  - **Unset slot = fail-soft:** `CF-Connecting-IP` stays trusted, as before #530, and
 *    one `event=client_ip_origin_secret_unset` line is logged at install: WARN locally,
 *    ERROR (so it reaches Sentry) where [ClientIpExtractorConfig.alertIfUnset] is set
 *    (staging/production). Failing closed would key every Cloudflare-proxied request
 *    on a (varying) edge IP.
 *  - **Hygiene:** neither the header value nor the secret is ever logged; the plugin
 *    keeps only the digests and clears the raw value from its config at install.
 *
 * Operator runbook (slot creation, Transform Rule, rotation, rollback):
 * `docs/07-Operations.md` § Secret Management Runbook → Cloudflare origin secret.
 *
 * `X-Forwarded-For` is read in this file only — the `RawXForwardedForRule` Detekt rule
 * forbids direct reads elsewhere, keeping this ladder the single sanctioned consumer.
 *
 * ## Install order
 *
 * Install BEFORE authentication, rate-limiting, and any business handler — see
 * `Application.module()` ordering. Down-stream consumers read `call.clientIp` via
 * the typed extension on this file.
 */
val ClientIpAttributeKey: AttributeKey<String> = AttributeKey("ClientIp")

const val UNKNOWN_CLIENT_IP: String = "unknown"

/** Request header our Cloudflare Transform Rule sets to the origin secret. */
const val ORIGIN_VERIFY_HEADER: String = "X-Origin-Verify"

private const val CF_CONNECTING_IP = "CF-Connecting-IP"
private const val X_FORWARDED_FOR = "X-Forwarded-For"

private val log = LoggerFactory.getLogger("id.nearyou.app.common.ClientIpExtractor")

class ClientIpExtractorConfig {
    /**
     * Raw value of the `cloudflare-origin-secret` slot (`SecretResolver.resolve(...)`),
     * comma-separated during a rotation. Null/blank = unset mode (fail-soft).
     */
    var originSecret: String? = null

    /** Log an unset slot at ERROR instead of WARN: set where the slot must exist (staging/production). */
    var alertIfUnset: Boolean = false
}

/**
 * Ktor application plugin that resolves the client IP and sets [ClientIpAttributeKey]
 * on every request. The plugin is idempotent — re-installing or re-invoking does not
 * overwrite a value that's already been set on the call.
 */
val ClientIpExtractorPlugin =
    createApplicationPlugin(name = "ClientIpExtractor", createConfiguration = ::ClientIpExtractorConfig) {
        val gate = OriginSecretGate.of(pluginConfig.originSecret)
        pluginConfig.originSecret = null // the plugin instance outlives install; keep only the digests
        if (gate.isUnset) {
            val line = "event=client_ip_origin_secret_unset slot=cloudflare-origin-secret cf_connecting_ip=unverified"
            if (pluginConfig.alertIfUnset) log.error(line) else log.warn(line)
        }
        on(CallSetup) { call ->
            if (call.attributes.contains(ClientIpAttributeKey)) return@on
            call.attributes.put(ClientIpAttributeKey, resolveClientIp(call.request.headers, call.request.origin.remoteAddress, gate))
        }
    }

/**
 * Read-only typed accessor so call-sites use `call.clientIp` rather than raw
 * `call.attributes[ClientIpAttributeKey]`. If the plugin did not run (tests that
 * skip it — production installs it application-wide) the defensive path resolves
 * in unset mode.
 */
val ApplicationCall.clientIp: String
    get() =
        attributes.getOrNull(ClientIpAttributeKey)
            ?: resolveClientIp(request.headers, request.origin.remoteAddress, OriginSecretGate.UNSET).also {
                attributes.put(ClientIpAttributeKey, it)
            }

/** Holds only SHA-256 digests of the configured origin secrets; empty = unset mode. */
internal class OriginSecretGate private constructor(
    private val digests: List<ByteArray>,
) {
    val isUnset: Boolean get() = digests.isEmpty()

    fun trusts(headers: Headers): Boolean {
        if (isUnset) return true
        val provided = headers.getAll(ORIGIN_VERIFY_HEADER)?.singleOrNull()?.takeIf { it.isNotEmpty() } ?: return false
        val candidate = sha256(provided)
        var match = false
        // No short-circuit: every digest is compared on every request.
        for (digest in digests) match = MessageDigest.isEqual(candidate, digest) or match
        return match
    }

    companion object {
        val UNSET = OriginSecretGate(emptyList())

        fun of(raw: String?): OriginSecretGate =
            OriginSecretGate(
                raw.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.map(::sha256),
            )

        private fun sha256(value: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
    }
}

internal fun resolveClientIp(
    headers: Headers,
    remoteAddress: String,
    gate: OriginSecretGate,
): String {
    if (gate.trusts(headers)) cfConnectingIp(headers)?.let { return it }
    rightmostForwardedHop(headers)?.let { return it }
    return remoteAddress.trim().ifEmpty { UNKNOWN_CLIENT_IP }
}

private fun cfConnectingIp(headers: Headers): String? =
    headers.getAll(CF_CONNECTING_IP)?.singleOrNull()?.trim()?.takeIf(InetSanitizer::isInetLiteral)

// ponytail: trusted-hop depth = 1 (Cloud Run, no load balancer). An external
// Application Load Balancer appends `CLIENT_IP,LB_IP`, so BARU-1b must take the
// second entry from the right. A malformed last entry never falls back to an
// earlier (client-written) one.
private fun rightmostForwardedHop(headers: Headers): String? =
    headers.getAll(X_FORWARDED_FOR)
        ?.joinToString(",")
        ?.substringAfterLast(',')
        ?.trim()
        ?.takeIf(InetSanitizer::isInetLiteral)
