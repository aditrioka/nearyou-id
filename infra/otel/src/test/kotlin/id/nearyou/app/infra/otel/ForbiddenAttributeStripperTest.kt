package id.nearyou.app.infra.otel

import id.nearyou.app.infra.otel.testing.SpanRecorder
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.sdk.common.CompletableResultCode
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.SpanLimits
import io.opentelemetry.sdk.trace.data.SpanData
import io.opentelemetry.sdk.trace.export.SpanExporter

/**
 * Regression tests for [ForbiddenAttributeStripper.FORBIDDEN_KEYS] coverage.
 *
 * Locks both OLD and NEW OTel semantic-convention names for peer-IP / client
 * info — caught at staging soak verification of the
 * `observability-otel-foundation` change: the deployed
 * `opentelemetry-ktor-3.0:2.25.0-alpha` instrumentation emitted
 * `network.peer.address` (new semconv), but the original `FORBIDDEN_KEYS`
 * list only covered old names (`net.peer.ip`), letting peer-IP values reach
 * Tempo. See PR #66 staging soak findings.
 */
class ForbiddenAttributeStripperTest : StringSpec({
    "FORBIDDEN_KEYS covers OLD-semconv peer-IP names" {
        ForbiddenAttributeStripper.FORBIDDEN_KEYS shouldContain "net.peer.ip"
        ForbiddenAttributeStripper.FORBIDDEN_KEYS shouldContain "net.peer.port"
        ForbiddenAttributeStripper.FORBIDDEN_KEYS shouldContain "net.sock.peer.addr"
    }

    "FORBIDDEN_KEYS covers NEW-semconv peer-IP names (OTel Java 2.x)" {
        // Verified in production at staging soak: opentelemetry-ktor-3.0:2.25.0-alpha
        // emits `network.peer.address`, not the old `net.peer.ip`. Keep both
        // mapped so a BOM downgrade or alternate instrumentation source does
        // not regress.
        ForbiddenAttributeStripper.FORBIDDEN_KEYS shouldContain "network.peer.address"
        ForbiddenAttributeStripper.FORBIDDEN_KEYS shouldContain "network.peer.port"
    }

    "FORBIDDEN_KEYS covers HTTP-semconv client identity names" {
        ForbiddenAttributeStripper.FORBIDDEN_KEYS shouldContain "client.address"
        ForbiddenAttributeStripper.FORBIDDEN_KEYS shouldContain "client.port"
        ForbiddenAttributeStripper.FORBIDDEN_KEYS shouldContain "http.client_ip"
    }

    "FORBIDDEN_KEYS covers raw-URL keys, new and old semconv (issue #522)" {
        // url.path / url.query / url.full are exercised end-to-end by UrlQueryNeverExportedTest;
        // the old-semconv http.target / http.url are not emitted by the pinned instrumentation.
        listOf("url.path", "url.query", "url.full", "http.target", "http.url").forEach {
            ForbiddenAttributeStripper.FORBIDDEN_KEYS shouldContain it
        }
    }

    "FORBIDDEN_KEYS covers defensive raw user-UUID typo'd keys" {
        ForbiddenAttributeStripper.FORBIDDEN_KEYS shouldContain "user_id"
        ForbiddenAttributeStripper.FORBIDDEN_KEYS shouldContain "user_uuid"
        ForbiddenAttributeStripper.FORBIDDEN_KEYS shouldContain "user.uuid"
    }

    "FORBIDDEN_KEYS does NOT include server's own bind info" {
        // server.address / server.port = the server's own bind address/port,
        // not the peer/client. Not a privacy concern; keep observable.
        (ForbiddenAttributeStripper.FORBIDDEN_KEYS.contains("server.address")) shouldBe false
        (ForbiddenAttributeStripper.FORBIDDEN_KEYS.contains("server.port")) shouldBe false
    }

    "drops db.statement / db.query.text on Redis spans only (issue #694)" {
        val (otel, recorder) = SpanRecorder.newPipeline()
        val tracer = otel.getTracer("stripper-test")
        val luaCall = "EVALSHA 0123abcd 1 {scope:rate_like_day}:{user:$RAW_USER_ID} ? ?"
        tracer.spanBuilder("EVALSHA").startSpan().apply {
            setAttribute("db.system", "redis")
            setAttribute("db.statement", luaCall)
        }.end()
        tracer.spanBuilder("EVALSHA").startSpan().apply {
            setAttribute("db.system.name", "redis")
            setAttribute("db.query.text", luaCall)
        }.end()
        tracer.spanBuilder("SELECT").startSpan().apply {
            setAttribute("db.system", "postgresql")
            setAttribute("db.statement", "SELECT id FROM visible_users WHERE id = ?")
        }.end()
        val recorded = recorder.recordedSpans()
        // Pre-strip: the instrumentation-shaped statement carries the raw user UUID.
        recorded.take(2).forEach { it.attributes.toString() shouldContain RAW_USER_ID }

        val (oldRedis, stableRedis, jdbc) = exportThroughStripper(recorded)

        oldRedis.attributes.get(AttributeKey.stringKey("db.statement")) shouldBe null
        oldRedis.attributes.get(AttributeKey.stringKey("db.system")) shouldBe "redis"
        oldRedis.name shouldBe "EVALSHA"
        stableRedis.attributes.get(AttributeKey.stringKey("db.query.text")) shouldBe null
        stableRedis.attributes.get(AttributeKey.stringKey("db.system.name")) shouldBe "redis"
        stableRedis.name shouldBe "EVALSHA"
        listOf(oldRedis, stableRedis).forEach { it.attributes.toString() shouldNotContain RAW_USER_ID }
        jdbc.attributes.get(AttributeKey.stringKey("db.statement")) shouldBe "SELECT id FROM visible_users WHERE id = ?"
    }

    "scrubs pgJDBC server-error detail from exception events (issue #695)" {
        val (otel, recorder) = SpanRecorder.newPipeline()
        val pgError =
            "ERROR: duplicate key value violates unique constraint \"reports_reporter_target_uq\"\n" +
                "  Detail: Key (reporter_id, target_type, target_id)=($RAW_USER_ID, post, $RAW_POST_ID) already exists.\n" +
                "  Where: SQL statement \"INSERT INTO reports VALUES ('$RAW_USER_ID')\""
        otel.getTracer("stripper-test").spanBuilder("INSERT").startSpan().apply {
            setAttribute("db.system", "postgresql")
            recordException(IllegalStateException(pgError))
        }.end()
        val recorded = recorder.recordedSpans().single()
        // Pre-strip: both raw UUIDs are in `exception.message` AND `exception.stacktrace`.
        EXCEPTION_TEXT_KEYS.forEach { key ->
            recorded.events.single().attributes.get(key).orEmpty().let {
                it shouldContain RAW_USER_ID
                it shouldContain RAW_POST_ID
            }
        }

        val event = exportThroughStripper(listOf(recorded)).single().events.single()

        event.name shouldBe "exception"
        val message = event.attributes.get(AttributeKey.stringKey("exception.message")).orEmpty()
        message shouldContain "duplicate key value violates unique constraint"
        message shouldContain "Key (reporter_id, target_type, target_id)=([redacted])"
        message shouldContain "Where: [redacted]"
        event.attributes.get(AttributeKey.stringKey("exception.type")) shouldBe "java.lang.IllegalStateException"
        event.attributes.toString().let {
            it shouldNotContain RAW_USER_ID
            it shouldNotContain RAW_POST_ID
        }
    }

    "a wrapped exception with no message: the stacktrace is scrubbed but keeps its frames (issue #695)" {
        val (otel, recorder) = SpanRecorder.newPipeline()
        val pgError =
            "ERROR: x\n  Detail: Key (reporter_id)=($RAW_USER_ID) already exists.\n" +
                "  Where: SQL statement \"INSERT ('$RAW_USER_ID')\""
        otel.getTracer("stripper-test").spanBuilder("INSERT").startSpan().apply {
            recordException(RuntimeException(null as String?, IllegalStateException(pgError)))
        }.end()
        val recorded = recorder.recordedSpans().single().events.single().attributes
        recorded.get(AttributeKey.stringKey("exception.message")) shouldBe null
        recorded.get(AttributeKey.stringKey("exception.stacktrace")).orEmpty() shouldContain RAW_USER_ID

        val stack =
            exportThroughStripper(recorder.recordedSpans()).single().events.single()
                .attributes.get(AttributeKey.stringKey("exception.stacktrace")).orEmpty()

        stack shouldNotContain RAW_USER_ID
        // `Where:` redaction stops at the next stack line, so the trace stays usable.
        stack shouldContain "Caused by: java.lang.IllegalStateException"
        stack shouldContain "Where: [redacted]\n\t"
    }

    "a span needing both an attribute drop and an event scrub gets both" {
        // Every server span that records a 500 takes this path (peer / URL keys + an exception event).
        val (otel, recorder) = SpanRecorder.newPipeline()
        otel.getTracer("stripper-test").spanBuilder("GET /api/v1/x").startSpan().apply {
            setAttribute("client.address", "203.0.113.9")
            recordException(IllegalStateException("Detail: Key (reporter_id)=($RAW_USER_ID) already exists."))
        }.end()

        val exported = exportThroughStripper(recorder.recordedSpans()).single()

        exported.attributes.get(AttributeKey.stringKey("client.address")) shouldBe null
        exported.events.single().attributes.toString() shouldNotContain RAW_USER_ID
    }

    "the dropped-attribute count keeps SDK limit drops and hides only the strip" {
        val recorder = SpanRecorder()
        val provider =
            SdkTracerProvider.builder()
                .setSpanLimits(SpanLimits.builder().setMaxNumberOfAttributes(2).build())
                .addSpanProcessor(recorder)
                .build()
        provider.get("stripper-test").spanBuilder("probe").startSpan().apply {
            setAttribute("client.address", "203.0.113.9")
            setAttribute("http.route", "/api/v1/x")
            setAttribute("over.limit", "dropped by the SDK")
        }.end()

        val exported = exportThroughStripper(recorder.recordedSpans()).single()

        exported.attributes.size() shouldBe 1
        (exported.totalAttributeCount - exported.attributes.size()) shouldBe 1
    }

    "strips a span whose ONLY forbidden attributes are long-typed port keys" {
        // The pre-fix fast path probed string-typed keys only — a span carrying just
        // `client.port` (LONG in semconv) skipped the rebuild and leaked the port.
        val (otel, recorder) = SpanRecorder.newPipeline()
        val span = otel.getTracer("stripper-test").spanBuilder("probe").startSpan()
        span.setAttribute("client.port", 443L)
        span.setAttribute("http.route", "/api/v1/x")
        span.end()
        val exported = exportThroughStripper(recorder.recordedSpans()).single()
        exported.attributes.get(AttributeKey.longKey("client.port")) shouldBe null
        exported.attributes.get(AttributeKey.stringKey("http.route")) shouldBe "/api/v1/x"
    }
})

private const val RAW_USER_ID = "0b5e1a2c-0000-4000-8000-0000000006a4"
private const val RAW_POST_ID = "0b5e1a2c-0000-4000-8000-0000000006a5"
private val EXCEPTION_TEXT_KEYS = listOf(AttributeKey.stringKey("exception.message"), AttributeKey.stringKey("exception.stacktrace"))

private fun exportThroughStripper(spans: List<SpanData>): List<SpanData> {
    val captured = mutableListOf<SpanData>()
    val delegate =
        object : SpanExporter {
            override fun export(spans: MutableCollection<SpanData>): CompletableResultCode {
                captured.addAll(spans)
                return CompletableResultCode.ofSuccess()
            }

            override fun flush(): CompletableResultCode = CompletableResultCode.ofSuccess()

            override fun shutdown(): CompletableResultCode = CompletableResultCode.ofSuccess()
        }
    ForbiddenAttributeStripper(delegate).export(spans)
    return captured
}
