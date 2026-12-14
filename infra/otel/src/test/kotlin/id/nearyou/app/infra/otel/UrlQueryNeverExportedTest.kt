package id.nearyou.app.infra.otel

import id.nearyou.app.infra.otel.testing.SpanRecorder
import id.nearyou.app.infra.otel.testing.instrumentedMockClient
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.common.CompletableResultCode
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.data.SpanData
import io.opentelemetry.sdk.trace.export.SpanExporter
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.seconds

/**
 * `observability-otel-foundation` § "Forbidden span attributes" — scenario "No raw search
 * query appears in any span" — plus the "no attribute carries the raw path value" half of
 * "Server span carries route pattern, not raw URL" (issue #522).
 *
 * The OTel HTTP semconv records the raw request URL: `url.path` + `url.query` on server spans,
 * `url.full` on client spans. For `GET /api/v1/search?q=<terms>` that would export a user's
 * search terms to Grafana Tempo, and for `GET /api/v1/users/{user_id}` a raw user UUID. This
 * drives real requests through the real Ktor server and client instrumentation into the
 * production export pipeline and asserts neither value reaches any exported span name,
 * attribute value, or event attribute value. A peer IP sent as `X-Forwarded-For` (recorded as
 * `client.address`) covers § "No raw client IP / peer IP appears in any server span" the same
 * way. A recorder ahead of the stripper proves the instrumentation really records all three,
 * so the export-side assertions can't pass vacuously after an instrumentation upgrade.
 *
 * The routes here are stubs: the URL lands on the span from the server instrumentation, which
 * is handler-independent, and `SearchRoutes` sets no span attributes of its own. The unrouted
 * request shows the strip is generic, not search-only.
 */
class UrlQueryNeverExportedTest : StringSpec({
    "no raw query string or path parameter reaches an exported span (server and client)" {
        val exported = CopyOnWriteArrayList<SpanData>()
        val capture =
            object : SpanExporter {
                override fun export(spans: Collection<SpanData>): CompletableResultCode {
                    exported.addAll(spans)
                    return CompletableResultCode.ofSuccess()
                }

                override fun flush(): CompletableResultCode = CompletableResultCode.ofSuccess()

                override fun shutdown(): CompletableResultCode = CompletableResultCode.ofSuccess()
            }
        val raw = SpanRecorder()
        val provider =
            SdkTracerProvider.builder()
                .addSpanProcessor(raw)
                .addSpanProcessor(OtelBootstrap.exportProcessor(capture))
                .build()
        val otel = OpenTelemetrySdk.builder().setTracerProvider(provider).build()

        testApplication {
            application {
                installKtorServerTelemetry(otel)
                routing {
                    get("/api/v1/search") { call.respondText("[]") }
                    get("/api/v1/users/{user_id}") { call.respondText("{}") }
                }
            }
            client.get("/api/v1/search?q=$SENTINEL") {
                header("CF-Connecting-IP", PEER_IP)
                header("X-Forwarded-For", PEER_IP)
            }
            client.get("/api/v1/users/$SENTINEL_USER_ID")
            client.get("/api/v1/unrouted?token=$SENTINEL")
        }
        instrumentedMockClient(otel) { respond("{}") }.use { it.get("https://upstream.test/v1/keys?key=$SENTINEL") }
        // The client instrumentation ends its span from a coroutine that joins the call's job, so
        // it can land after `get` returns; closing the provider first would drop it.
        eventually(5.seconds) { raw.recordedSpans().count { it.kind == SpanKind.CLIENT } shouldBe 1 }
        provider.close() // shutdown flushes the batch processor and joins

        exported.filter { it.kind == SpanKind.SERVER } shouldHaveSize 3
        exported.filter { it.kind == SpanKind.CLIENT } shouldHaveSize 1
        val leaks = listOf(SENTINEL, SENTINEL_USER_ID, PEER_IP)
        val rawValues = raw.recordedSpans().flatMap { s -> s.attributes.asMap().values.map { it.toString() } }
        leaks.forEach { leak ->
            withClue("instrumentation recorded $leak pre-strip") { rawValues.any { leak in it } shouldBe true }
        }
        exported.forEach { span ->
            withClue("exported ${span.kind} '${span.name}' ${span.attributes}") {
                leaks.forEach { leak ->
                    span.name shouldNotContain leak
                    span.attributes.asMap().values.forEach { it.toString() shouldNotContain leak }
                    span.events.forEach { e -> e.attributes.asMap().values.forEach { it.toString() shouldNotContain leak } }
                }
                span.attributes.asMap().keys.map { it.key }.filter { it in ForbiddenAttributeStripper.FORBIDDEN_KEYS }.shouldBeEmpty()
            }
        }
        // The route pattern stays observable.
        exported.mapNotNull { it.attributes.get(AttributeKey.stringKey("http.route")) }
            .shouldContainExactlyInAnyOrder("/api/v1/search", "/api/v1/users/{user_id}")
    }
})

private const val SENTINEL = "sentinel-search-query-DO-NOT-LEAK"
private const val SENTINEL_USER_ID = "5e171e1a-0000-4000-8000-00000000d0e5"
private const val PEER_IP = "203.0.113.77"
