package id.nearyou.app.infra.otel

import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.sdk.common.CompletableResultCode
import io.opentelemetry.sdk.trace.data.DelegatingSpanData
import io.opentelemetry.sdk.trace.data.SpanData
import io.opentelemetry.sdk.trace.export.SpanExporter

/**
 * SpanExporter wrapper that strips attribute keys forbidden by the
 * `observability-otel-foundation` capability spec § "Forbidden span attributes"
 * before delegating to the wrapped exporter.
 *
 * The Ktor 3.x server instrumentation attaches the OTel HTTP semconv keys
 * `client.address`, `net.peer.ip`, `net.sock.peer.addr`, `http.client_ip` by
 * default; behind Cloudflare these carry the Cloudflare-edge peer IP. The
 * project's posture forbids exposing peer-IPs even when they're edge IPs —
 * the real client IP lives in `CF-Connecting-IP` and is sourced via the
 * `clientIp` request-context value at attribute-set sites, never via the
 * auto-instrumented HTTP semconv.
 *
 * The same instrumentation also records the raw request URL: `url.path` (path params
 * substituted — a raw user UUID on `/api/v1/users/{user_id}`) and `url.query` (search terms on
 * `/api/v1/search?q=…`) on server spans, `url.full` on client spans. Those are stripped too, for
 * every endpoint; the templated `http.route` stays as the request identifier (issue #522).
 *
 * The strip is applied at export time (defense in depth: regardless of which
 * instrumentation set the attribute, it never reaches Tempo). The internal
 * `Span.current()` API still observes the attribute on the live span, but
 * the persisted shape excludes it.
 *
 * Forbidden keys are intentionally a small enumerated set rather than a
 * regex — wrong-positives are worse than wrong-negatives here, and a
 * concrete list lets reviewers confirm exactly what's stripped.
 */
internal class ForbiddenAttributeStripper(
    private val delegate: SpanExporter,
) : SpanExporter {
    override fun export(spans: Collection<SpanData>): CompletableResultCode = delegate.export(spans.map { strip(it) })

    override fun flush(): CompletableResultCode = delegate.flush()

    override fun shutdown(): CompletableResultCode = delegate.shutdown()

    private fun strip(source: SpanData): SpanData {
        val original = source.attributes
        // Name-based detection: `client.port`/`network.peer.port`/`net.peer.port` are
        // LONG-typed in semconv, so a string-typed `get(stringKey)` probe would miss a
        // span whose only forbidden attributes are ports and skip the rebuild.
        if (original.asMap().keys.none { it.key in FORBIDDEN_KEYS }) {
            return source
        }
        val builder = Attributes.builder()
        original.forEach { key, value ->
            if (key.key !in FORBIDDEN_KEYS) {
                copyAttribute(builder, key, value)
            }
        }
        val filtered = builder.build()
        return object : DelegatingSpanData(source) {
            override fun getAttributes(): Attributes = filtered

            override fun getTotalAttributeCount(): Int = filtered.size()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun copyAttribute(
        builder: io.opentelemetry.api.common.AttributesBuilder,
        key: AttributeKey<*>,
        value: Any,
    ) {
        // OTel API erases the type parameter at runtime; the only safe form is
        // a key-typed put with the unchecked cast. The original `Attributes`
        // got it right by construction, so the cast preserves correctness.
        builder.put(key as AttributeKey<Any>, value)
    }

    companion object {
        /**
         * Forbidden attribute keys per the spec § "Forbidden span attributes".
         * These are OTel HTTP / network semconv keys the Ktor server (and
         * other) instrumentations attach by default that carry peer-IP data or the
         * raw request URL.
         *
         * The set covers BOTH old (`net.peer.ip`) and new (`network.peer.address`)
         * OTel semantic-convention names because OTel Java 2.x migrated to
         * the new HTTP semconv (verified via Tempo on staging deploy of this
         * very change — the `opentelemetry-ktor-3.0:2.25.0-alpha` instrumentation
         * emits `network.peer.address` not `net.peer.ip`). Stripping both
         * names is defense-in-depth across BOM upgrades that may flip the
         * naming back, OR consumers using older instrumentation libraries.
         *
         * NOT stripped: `server.address` / `server.port`. On client spans they name the
         * upstream; on server spans they come from the `Host` / `Forwarded` request header,
         * so the requester controls them, but they carry no one else's data.
         */
        val FORBIDDEN_KEYS: Set<String> =
            setOf(
                // Client identity (HTTP semconv — same name across old + new).
                "client.address",
                "client.port",
                "http.client_ip",
                // Raw request URL — new semconv (server: path + query; client: full URL) and the
                // old-semconv equivalents. User content and raw user UUIDs travel in the URL;
                // `http.route` (templated) stays. Verified leaking on
                // `opentelemetry-ktor-3.0:2.28.1-alpha` by `UrlQueryNeverExportedTest`.
                // ponytail: dropped, not query-redacted — client spans stay identifiable by
                // `server.address` + method; redact instead if a client span ever needs its path,
                // and redact path params as well as the query (RevenueCat puts the raw
                // `appUserId` in the path).
                "url.path",
                "url.query",
                "url.full",
                "http.target",
                "http.url",
                // Peer/network — new semconv (OTel Java 2.x).
                "network.peer.address",
                "network.peer.port",
                // Peer/network — old semconv (kept for backward-compat).
                "net.peer.ip",
                "net.peer.port",
                "net.sock.peer.addr",
                // Defensive: also strip raw user UUIDs at common typo'd keys
                // in case a future writer bypasses `UserIdHasher`. The spec's
                // sentinel-based tests will still catch a value-leak.
                "user_id",
                "user_uuid",
                "user.uuid",
            )
    }
}
