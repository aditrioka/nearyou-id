package id.nearyou.app.infra.otel

import id.nearyou.app.core.domain.privacy.PiiScrubber
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.sdk.common.CompletableResultCode
import io.opentelemetry.sdk.trace.data.DelegatingSpanData
import io.opentelemetry.sdk.trace.data.EventData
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
 * Two value-bearing surfaces are handled by shape rather than key name:
 *  - Redis spans (`db.system` or `db.system.name` = `redis`) lose `db.statement` / `db.query.text`. The Lettuce
 *    sanitizer masks ARGV but keeps KEYS verbatim, and user-axis rate-limit keys embed the raw
 *    user UUID (`{scope:rate_like_day}:{user:<uuid>}`). The command stays in the span name
 *    (issue #694). JDBC `db.statement` (parameterized by the sanitizer) is kept.
 *  - Span events' `exception.message` / `exception.stacktrace` pass through [PiiScrubber] (the
 *    one Sentry uses): a JDBC span records the pgJDBC exception verbatim, whose `Detail:` /
 *    `Where:` lines echo row values such as `Key (reporter_id, …)=(<uuid>, …)` (issue #695).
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
        val isRedis = original.get(DB_SYSTEM) == REDIS || original.get(DB_SYSTEM_NAME) == REDIS
        val drop = if (isRedis) REDIS_DROP_KEYS else FORBIDDEN_KEYS
        // Name-based detection: `client.port`/`network.peer.port`/`net.peer.port` are
        // LONG-typed in semconv, so a string-typed `get(stringKey)` probe would miss a
        // span whose only forbidden attributes are ports and skip the rebuild.
        val dropsAttributes = original.asMap().keys.any { it.key in drop }
        val scrubsEvents = source.events.any { event -> SCRUBBED_EVENT_KEYS.any { event.attributes.get(it) != null } }
        if (!dropsAttributes && !scrubsEvents) return source
        val filtered = if (dropsAttributes) original.toBuilder().removeIf { it.key in drop }.build() else original
        val events = if (scrubsEvents) source.events.map(::scrub) else source.events
        return object : DelegatingSpanData(source) {
            override fun getAttributes(): Attributes = filtered

            // Subtract only what this strip removed, so the SDK's own limit drops stay visible.
            override fun getTotalAttributeCount(): Int = source.totalAttributeCount - (original.size() - filtered.size())

            override fun getEvents(): List<EventData> = events
        }
    }

    private fun scrub(event: EventData): EventData {
        val attributes = event.attributes
        if (SCRUBBED_EVENT_KEYS.none { attributes.get(it) != null }) return event
        val builder = attributes.toBuilder()
        SCRUBBED_EVENT_KEYS.forEach { key -> attributes.get(key)?.let { builder.put(key, PiiScrubber.scrub(it)) } }
        return EventData.create(event.epochNanos, event.name, builder.build(), event.totalAttributeCount)
    }

    companion object {
        private const val REDIS = "redis"
        private val DB_SYSTEM = AttributeKey.stringKey("db.system")
        private val DB_SYSTEM_NAME = AttributeKey.stringKey("db.system.name")

        /** Exception-event attributes run through [PiiScrubber] on every span (#695). */
        private val SCRUBBED_EVENT_KEYS =
            listOf(AttributeKey.stringKey("exception.message"), AttributeKey.stringKey("exception.stacktrace"))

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
                // in case a future writer bypasses `UserIdHasher`.
                "user_id",
                "user_uuid",
                "user.uuid",
            )

        /** [FORBIDDEN_KEYS] plus the statement keys (old + stable DB semconv), for Redis spans only (#694). */
        private val REDIS_DROP_KEYS: Set<String> = FORBIDDEN_KEYS + setOf("db.statement", "db.query.text")
    }
}
