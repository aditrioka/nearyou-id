package id.nearyou.app.common

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import id.nearyou.app.admin.auth.InetSanitizer
import id.nearyou.app.infra.otel.installKtorServerTelemetry
import id.nearyou.app.infra.otel.testing.SpanRecorder
import id.nearyou.app.infra.sentryjvm.testing.SentryEventRecorder
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.hooks.CallSetup
import io.ktor.server.application.install
import io.ktor.server.plugins.callid.CallId
import io.ktor.server.plugins.callid.callIdMdc
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.mutableOriginConnectionPoint
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import org.slf4j.LoggerFactory
import java.io.File

private const val SECRET = "0f1e2d3c4b5a69788796a5b4c3d2e1f00f1e2d3c4b5a69788796a5b4c3d2e1f0"
private const val OLD_SECRET = "aa11bb22cc33dd44ee55ff6600778899aa11bb22cc33dd44ee55ff6600778899"
private const val CF_EDGE = "172.68.242.34"

private val SET = OriginSecretGate.of(SECRET)

private fun headers(vararg pairs: Pair<String, List<String>>): Headers = headersOf(*pairs)

private fun resolve(
    gate: OriginSecretGate,
    vararg pairs: Pair<String, List<String>>,
    remoteAddress: String = "10.0.0.1",
): String = resolveClientIp(headers(*pairs), remoteAddress, gate)

/** Boots the plugin as production installs it and returns `call.clientIp` for one request. */
private fun clientIpVia(
    originSecret: String?,
    alertIfUnset: Boolean = false,
    request: HttpRequestBuilder.() -> Unit = {},
): String {
    var resolved = ""
    testApplication {
        application {
            install(ClientIpExtractorPlugin) {
                this.originSecret = originSecret
                this.alertIfUnset = alertIfUnset
            }
            routing { get("/ip") { call.respondText(call.clientIp) } }
        }
        resolved = client.get("/ip", request).bodyAsText()
    }
    return resolved
}

private var activeExtractorLog: ListAppender<ILoggingEvent>? = null

private fun <T> captureExtractorLog(block: () -> T): Pair<T, List<ILoggingEvent>> {
    val logger = LoggerFactory.getLogger("id.nearyou.app.common.ClientIpExtractor") as Logger
    val appender = ListAppender<ILoggingEvent>().apply { start() }
    logger.addAppender(appender)
    activeExtractorLog = appender
    try {
        return block() to appender.list.toList()
    } finally {
        activeExtractorLog = null
        logger.detachAppender(appender)
    }
}

/** `event=client_ip_origin_secret_unset` lines captured so far by the enclosing [captureExtractorLog]. */
private fun unsetLines(): Int = activeExtractorLog!!.list.count { it.formattedMessage.contains("event=client_ip_origin_secret_unset") }

class ClientIpExtractorTest : StringSpec({

    // --- Origin-secret trust gate (client-ip-extraction § Origin-secret trust gate) ---

    "spoofed CF-Connecting-IP without the origin secret is ignored — the GFE-appended hop wins" {
        resolve(
            SET,
            "CF-Connecting-IP" to listOf("1.2.3.4"),
            "X-Forwarded-For" to listOf("198.51.100.7, 203.0.113.9"),
        ) shouldBe "203.0.113.9"
    }

    "mismatched origin secret is ignored" {
        resolve(
            SET,
            ORIGIN_VERIFY_HEADER to listOf("not-the-secret"),
            "CF-Connecting-IP" to listOf("1.2.3.4"),
            "X-Forwarded-For" to listOf("203.0.113.9"),
        ) shouldBe "203.0.113.9"
    }

    "a same-length wrong secret is ignored too (digest compare, not prefix)" {
        val wrong = SECRET.dropLast(1) + "1"
        resolve(
            SET,
            ORIGIN_VERIFY_HEADER to listOf(wrong),
            "CF-Connecting-IP" to listOf("1.2.3.4"),
            "X-Forwarded-For" to listOf("203.0.113.9"),
        ) shouldBe "203.0.113.9"
    }

    "matching origin secret is honoured — the real client, not the Cloudflare edge hop" {
        resolve(
            SET,
            ORIGIN_VERIFY_HEADER to listOf(SECRET),
            "CF-Connecting-IP" to listOf("1.2.3.4"),
            "X-Forwarded-For" to listOf("1.2.3.4, $CF_EDGE"),
        ) shouldBe "1.2.3.4"
    }

    "either value of a NEW,OLD rotation pair is honoured" {
        val rotating = OriginSecretGate.of(" $SECRET , $OLD_SECRET ,, ")
        for (value in listOf(SECRET, OLD_SECRET)) {
            resolve(
                rotating,
                ORIGIN_VERIFY_HEADER to listOf(value),
                "CF-Connecting-IP" to listOf("1.2.3.4"),
                "X-Forwarded-For" to listOf("1.2.3.4, $CF_EDGE"),
            ) shouldBe "1.2.3.4"
        }
        // A value outside the pair still fails.
        resolve(
            rotating,
            ORIGIN_VERIFY_HEADER to listOf("third"),
            "CF-Connecting-IP" to listOf("1.2.3.4"),
            "X-Forwarded-For" to listOf("203.0.113.9"),
        ) shouldBe "203.0.113.9"
    }

    "blank or duplicated origin-secret headers never match" {
        resolve(
            SET,
            ORIGIN_VERIFY_HEADER to listOf(""),
            "CF-Connecting-IP" to listOf("1.2.3.4"),
            "X-Forwarded-For" to listOf("203.0.113.9"),
        ) shouldBe "203.0.113.9"
        for (values in listOf(listOf(SECRET, "attacker-appended"), listOf("attacker-prepended", SECRET))) {
            resolve(
                SET,
                ORIGIN_VERIFY_HEADER to values,
                "CF-Connecting-IP" to listOf("1.2.3.4"),
                "X-Forwarded-For" to listOf("203.0.113.9"),
            ) shouldBe "203.0.113.9"
        }
    }

    "a blank or comma-only slot is unset mode" {
        OriginSecretGate.of(null).isUnset shouldBe true
        OriginSecretGate.of("   ").isUnset shouldBe true
        OriginSecretGate.of(" , ,").isUnset shouldBe true
        SET.isUnset shouldBe false
    }

    "unset slot keeps the pre-gate behaviour (CF-Connecting-IP trusted without the header)" {
        resolve(
            OriginSecretGate.UNSET,
            "CF-Connecting-IP" to listOf("1.2.3.4"),
            "X-Forwarded-For" to listOf("5.6.7.8, $CF_EDGE"),
        ) shouldBe "1.2.3.4"
    }

    "installed plugin: unset slot trusts CF-Connecting-IP and warns exactly once, naming only the slot" {
        for (unset in listOf(null, "   ")) {
            val (ip, events) =
                captureExtractorLog {
                    clientIpVia(unset) {
                        header("CF-Connecting-IP", "1.2.3.4")
                        header("X-Forwarded-For", "5.6.7.8")
                    }
                }
            ip shouldBe "1.2.3.4"
            val warns = events.filter { it.formattedMessage.contains("event=client_ip_origin_secret_unset") }
            warns shouldHaveSize 1
            warns.single().level.toString() shouldBe "WARN"
            warns.single().formattedMessage shouldContain "slot=cloudflare-origin-secret"
        }
    }

    "installed plugin: alertIfUnset logs the unset slot at ERROR (Sentry) instead, still fail-soft" {
        val (ip, events) =
            captureExtractorLog {
                clientIpVia(null, alertIfUnset = true) { header("CF-Connecting-IP", "1.2.3.4") }
            }
        ip shouldBe "1.2.3.4"
        val lines = events.filter { it.formattedMessage.contains("event=client_ip_origin_secret_unset") }
        lines shouldHaveSize 1
        lines.single().level.toString() shouldBe "ERROR"
        // A configured slot never alerts, whatever the flag.
        captureExtractorLog { clientIpVia(SECRET, alertIfUnset = true) }.second
            .filter { it.formattedMessage.contains("client_ip_origin_secret_unset") }.shouldBeEmpty()
    }

    "the unset line is logged once per install, before and independent of any request" {
        for (alert in listOf(false, true)) {
            val (counts, _) =
                captureExtractorLog {
                    val seen = mutableListOf<Int>()
                    testApplication {
                        application {
                            install(ClientIpExtractorPlugin) {
                                originSecret = null
                                alertIfUnset = alert
                            }
                            routing { get("/ip") { call.respondText(call.clientIp) } }
                        }
                        startApplication()
                        seen += unsetLines()
                        repeat(2) { client.get("/ip") { header("CF-Connecting-IP", "1.2.3.4") }.bodyAsText() shouldBe "1.2.3.4" }
                        seen += unsetLines()
                    }
                    seen
                }
            counts shouldBe listOf(1, 1)
        }
    }

    "the alertIfUnset ERROR reaches Sentry (Sentry starts before the plugin in Application.kt)" {
        SentryEventRecorder.start(env = "test").use { sentry ->
            clientIpVia(null, alertIfUnset = true)
            sentry.rawItems.any { it.contains("event=client_ip_origin_secret_unset") } shouldBe true
        }
        val src = File("src/main/kotlin/id/nearyou/app/Application.kt").readText()
        src.indexOf("SentryBootstrap.start(") shouldBeLessThan src.indexOf("install(ClientIpExtractorPlugin)")
    }

    "installed plugin clears the raw secret from its config after digesting it" {
        var config: ClientIpExtractorConfig? = null
        testApplication {
            application {
                install(ClientIpExtractorPlugin) {
                    originSecret = SECRET
                    config = this
                }
                routing { get("/ip") { call.respondText(call.clientIp) } }
            }
            client.get("/ip") {
                header(ORIGIN_VERIFY_HEADER, SECRET)
                header("CF-Connecting-IP", "1.2.3.4")
            }.bodyAsText() shouldBe "1.2.3.4" // the digest still verifies
        }
        config.shouldNotBeNull().originSecret shouldBe null
    }

    "installed plugin: configured slot enforces the gate and logs no unset warning" {
        val (spoofed, events) =
            captureExtractorLog {
                clientIpVia(SECRET) {
                    header("CF-Connecting-IP", "1.2.3.4")
                    header("X-Forwarded-For", "198.51.100.7, 203.0.113.9")
                }
            }
        spoofed shouldBe "203.0.113.9"
        events.filter { it.formattedMessage.contains("client_ip_origin_secret_unset") }.shouldBeEmpty()

        clientIpVia(SECRET) {
            header(ORIGIN_VERIFY_HEADER, SECRET)
            header("CF-Connecting-IP", "1.2.3.4")
            header("X-Forwarded-For", "1.2.3.4, $CF_EDGE")
        } shouldBe "1.2.3.4"
    }

    // --- Ladder (client-ip-extraction § clientIp Ktor request-context value) ---

    "falls back to the RIGHTMOST XFF entry, never the client-supplied first one" {
        resolve(OriginSecretGate.UNSET, "X-Forwarded-For" to listOf("5.6.7.8, 9.10.11.12")) shouldBe "9.10.11.12"
        resolve(SET, "X-Forwarded-For" to listOf("5.6.7.8, 9.10.11.12")) shouldBe "9.10.11.12"
    }

    "rightmost entry is taken across multiple XFF header lines" {
        resolve(
            SET,
            "X-Forwarded-For" to listOf("5.6.7.8", "9.10.11.12, 13.14.15.16"),
        ) shouldBe "13.14.15.16"
    }

    "IPv6 trusted CF-Connecting-IP is returned verbatim" {
        resolve(
            SET,
            ORIGIN_VERIFY_HEADER to listOf(SECRET),
            "CF-Connecting-IP" to listOf("2001:db8::1"),
            "X-Forwarded-For" to listOf("2001:db8::1, 2606:4700::1"),
        ) shouldBe "2001:db8::1"
    }

    "IPv6 rightmost XFF hop is returned verbatim" {
        resolve(SET, "X-Forwarded-For" to listOf("198.51.100.7, 2001:db8::2")) shouldBe "2001:db8::2"
    }

    "IPv6 with an embedded IPv4 tail is an IP literal on both header rungs" {
        resolve(
            SET,
            ORIGIN_VERIFY_HEADER to listOf(SECRET),
            "CF-Connecting-IP" to listOf("::ffff:1.2.3.4"),
            "X-Forwarded-For" to listOf("::ffff:1.2.3.4, $CF_EDGE"),
        ) shouldBe "::ffff:1.2.3.4"
        resolve(SET, "X-Forwarded-For" to listOf("198.51.100.7, 64:ff9b::1.2.3.4")) shouldBe "64:ff9b::1.2.3.4"
    }

    "malformed trusted CF-Connecting-IP drops to the XFF hop" {
        resolve(
            SET,
            ORIGIN_VERIFY_HEADER to listOf(SECRET),
            "CF-Connecting-IP" to listOf("not-an-ip"),
            "X-Forwarded-For" to listOf("9.10.11.12"),
        ) shouldBe "9.10.11.12"
        // Unset mode validates too (the pre-#530 extractor returned the raw string).
        resolve(
            OriginSecretGate.UNSET,
            "CF-Connecting-IP" to listOf("unknown"),
            "X-Forwarded-For" to listOf("9.10.11.12"),
        ) shouldBe "9.10.11.12"
        // Two CF-Connecting-IP values = malformed.
        resolve(
            OriginSecretGate.UNSET,
            "CF-Connecting-IP" to listOf("1.2.3.4", "5.6.7.8"),
            "X-Forwarded-For" to listOf("9.10.11.12"),
        ) shouldBe "9.10.11.12"
    }

    "malformed rightmost XFF entry drops to remoteAddress, never to an earlier entry" {
        resolve(SET, "X-Forwarded-For" to listOf("5.6.7.8, garbage"), remoteAddress = "10.0.0.1") shouldBe "10.0.0.1"
        resolve(SET, "X-Forwarded-For" to listOf("5.6.7.8, "), remoteAddress = "10.0.0.1") shouldBe "10.0.0.1"
        resolve(SET, "X-Forwarded-For" to listOf("5.6.7.8:443"), remoteAddress = "10.0.0.1") shouldBe "10.0.0.1"
    }

    "falls back to remoteAddress when both proxy headers are absent" {
        resolve(SET, remoteAddress = "127.0.0.1") shouldBe "127.0.0.1"
        // Through the real plugin: the socket peer's address, never its (reverse-DNS) host name.
        var resolved = ""
        testApplication {
            application {
                install(
                    createApplicationPlugin("FakePeer") {
                        on(CallSetup) { call ->
                            call.mutableOriginConnectionPoint.remoteAddress = "10.9.8.7"
                            call.mutableOriginConnectionPoint.remoteHost = "peer.example"
                        }
                    },
                )
                install(ClientIpExtractorPlugin) { originSecret = SECRET }
                routing { get("/ip") { call.respondText(call.clientIp) } }
            }
            resolved = client.get("/ip").bodyAsText()
        }
        resolved shouldBe "10.9.8.7"
    }

    "returns \"unknown\" when every source is empty or invalid" {
        resolve(SET, remoteAddress = "") shouldBe UNKNOWN_CLIENT_IP
        resolve(
            OriginSecretGate.UNSET,
            "CF-Connecting-IP" to listOf("   "),
            "X-Forwarded-For" to listOf("garbage"),
            remoteAddress = "  ",
        ) shouldBe UNKNOWN_CLIENT_IP
    }

    "trims whitespace from CF-Connecting-IP and from the XFF hop" {
        resolve(
            SET,
            ORIGIN_VERIFY_HEADER to listOf(SECRET),
            "CF-Connecting-IP" to listOf("   1.2.3.4   "),
        ) shouldBe "1.2.3.4"
        resolve(SET, "X-Forwarded-For" to listOf("5.6.7.8 ,   9.10.11.12  ")) shouldBe "9.10.11.12"
    }

    "a non-literal clientIp is sanitized at INET write sites (InetSanitizer path)" {
        val unknown = resolve(SET, remoteAddress = "")
        InetSanitizer.orFallback(unknown, InetSanitizer.UNKNOWN_IP_SENTINEL) shouldBe "0.0.0.0"
        InetSanitizer.orFallback(unknown, null) shouldBe null
        val engineHost = resolve(SET, remoteAddress = "localhost")
        engineHost shouldBe "localhost"
        InetSanitizer.orFallback(engineHost, null) shouldBe null
        // Header rungs only ever yield literals, which pass through unchanged.
        val v6 = resolve(SET, "X-Forwarded-For" to listOf("2001:db8::2"))
        InetSanitizer.orFallback(v6, null) shouldBe "2001:db8::2"
    }

    "plugin is idempotent: attribute set once even if the accessor is invoked multiple times" {
        testApplication {
            application {
                install(ClientIpExtractorPlugin)
                routing {
                    get("/ip") {
                        val first = call.clientIp
                        val second = call.clientIp
                        call.respondText("$first|$second")
                    }
                }
            }
            client.get("/ip") { header("CF-Connecting-IP", "1.2.3.4") }.bodyAsText() shouldBe "1.2.3.4|1.2.3.4"
        }
    }

    "plugin-less accessor resolves in unset mode" {
        testApplication {
            application {
                routing { get("/ip") { call.respondText(call.clientIp) } }
            }
            client.get("/ip") { header("CF-Connecting-IP", "1.2.3.4") }.bodyAsText() shouldBe "1.2.3.4"
        }
    }

    // --- Secret hygiene ---

    "the origin secret never reaches logs, MDC, spans or Sentry events" {
        val root = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger
        val lines = ListAppender<ILoggingEvent>().apply { start() }
        root.addAppender(lines)
        val (sdk, spans) = SpanRecorder.newPipeline()
        try {
            SentryEventRecorder.start(env = "test").use { sentry ->
                testApplication {
                    application {
                        installKtorServerTelemetry(sdk)
                        install(ClientIpExtractorPlugin) { originSecret = "$SECRET,$OLD_SECRET" }
                        install(ContentNegotiation) { json(AppJson) }
                        install(CallId) {
                            retrieveFromHeader(HttpHeaders.XRequestId)
                            replyToHeader(HttpHeaders.XRequestId)
                        }
                        install(CallLogging) { callIdMdc("call_id") }
                        installAppStatusPages()
                        routing {
                            get("/ip") { call.respondText(call.clientIp) }
                            get("/boom") { error("synthetic fault for ${call.clientIp}") }
                        }
                    }
                    val ok =
                        client.get("/ip") {
                            header(ORIGIN_VERIFY_HEADER, SECRET)
                            header("CF-Connecting-IP", "1.2.3.4")
                            header("X-Forwarded-For", "1.2.3.4, $CF_EDGE")
                        }
                    ok.bodyAsText() shouldBe "1.2.3.4"
                    val boom =
                        client.get("/boom") {
                            header(ORIGIN_VERIFY_HEADER, SECRET)
                            header(HttpHeaders.XRequestId, "hygiene-530")
                            header("CF-Connecting-IP", "1.2.3.4")
                        }
                    boom.status shouldBe HttpStatusCode.InternalServerError
                }
                // Positive controls: every sink actually captured these requests.
                lines.list.any { it.mdcPropertyMap["call_id"] == "hygiene-530" } shouldBe true // MDC populated
                lines.list.any { it.formattedMessage.orEmpty().contains("/ip") } shouldBe true // CallLogging line
                spans.recordedSpans().shouldNotBeEmpty()
                sentry.events.single { it.tags["call_id"] == "hygiene-530" }
                val payloads = sentry.rawItems
                payloads.any { it.contains("hygiene-530") } shouldBe true

                for (secret in listOf(SECRET, OLD_SECRET)) {
                    for (e in lines.list) {
                        e.formattedMessage.orEmpty() shouldNotContain secret
                        e.mdcPropertyMap.values.joinToString() shouldNotContain secret
                        e.throwableProxy?.message.orEmpty() shouldNotContain secret
                    }
                    for (span in spans.recordedSpans()) {
                        span.attributes.asMap().values.joinToString() shouldNotContain secret
                        span.events.joinToString { "${it.name} ${it.attributes.asMap().values}" } shouldNotContain secret
                        span.name shouldNotContain secret
                    }
                    // The full serialized envelope (request, contexts, extras, breadcrumbs), not a projection.
                    payloads.forEach { it shouldNotContain secret }
                }
            }
        } finally {
            root.detachAppender(lines)
        }
    }

    // --- Production wiring pins (source scan; a booted app needs the full env) ---

    "Application.kt installs the plugin with the bare cloudflare-origin-secret slot" {
        val src = File("src/main/kotlin/id/nearyou/app/Application.kt").readText()
        Regex(
            """install\(ClientIpExtractorPlugin\)\s*\{\s*originSecret\s*=\s*\w+\.resolve\(\s*"cloudflare-origin-secret"\s*\)\s*""" +
                """alertIfUnset\s*=\s*otelEnv\s*==\s*"staging"\s*\|\|\s*otelEnv\s*==\s*"production"\s*}""",
        ).findAll(src).count() shouldBe 1
        src shouldContain """val otelEnv = environment.config.propertyOrNull("ktor.environment")"""
    }

    "deploy-staging.yml binds CLOUDFLARE_ORIGIN_SECRET to the staging slot" {
        val workflow = File("../../.github/workflows/deploy-staging.yml").readText()
        val setSecrets = Regex("""--set-secrets="([^"]+)"""").findAll(workflow).map { it.groupValues[1] }.toList()
        setSecrets.shouldNotBeEmpty()
        setSecrets.flatMap { it.split(',') } shouldContain "CLOUDFLARE_ORIGIN_SECRET=staging-cloudflare-origin-secret:latest"
    }
})
