package id.nearyou.app.common

import id.nearyou.app.infra.sentryjvm.testing.SentryEventRecorder
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.callid.CallId
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication

/**
 * backend-error-reporting § "Unhandled route exception is reported" + "A request error carries its
 * call_id tag" — end to end through the EXACT production StatusPages mapping and the production
 * CallId/CallLogging MDC key, with the Sentry transport replaced by the vendor-free recorder.
 */
class SentryErrorCaptureTest : StringSpec({
    "a route exception returns the fixed 500 AND is reported with its call_id tag" {
        SentryEventRecorder.start(env = "test").use { recorder ->
            testApplication {
                application {
                    install(ContentNegotiation) { json(AppJson) }
                    install(CallId) {
                        retrieveFromHeader(HttpHeaders.XRequestId)
                        replyToHeader(HttpHeaders.XRequestId)
                    }
                    installCallLogging() // production config: route template + call_id MDC
                    installAppStatusPages()
                    routing { get("/probe/boom") { error("synthetic server fault") } }
                }
                val response = client.get("/probe/boom?lat=-6.2088&lng=106.8456") { header(HttpHeaders.XRequestId, "abc-123") }
                response.status shouldBe HttpStatusCode.InternalServerError
                response.bodyAsText() shouldContain "internal_error"
            }
            // Keyed by call_id, not single(): a lingering background coroutine from an earlier spec
            // in this JVM may log an unrelated ERROR while the recorder is live.
            val event = recorder.events.single { it.tags["call_id"] == "abc-123" }
            event.message shouldBe "event=unhandled_exception method=GET path=/probe/boom"
            event.exceptionTypes shouldContain "IllegalStateException"
            event.exceptionValues shouldContain "synthetic server fault"
            event.hasUser shouldBe false
        }
    }

    "a 500 on a parameterized route logs the route template, never the path parameter" {
        // The admin enrollment token travels in the path (/admin/enroll/{token}); an unhandled
        // error there (DB down, key provider failure) must not write the live token to the log.
        val token = "BC116fMTNsAs3SrGotvgxaaqJc88EoZcnLE_6hR0Bow"
        SentryEventRecorder.start(env = "test").use { recorder ->
            testApplication {
                application {
                    install(ContentNegotiation) { json(AppJson) }
                    install(CallId) {
                        retrieveFromHeader(HttpHeaders.XRequestId)
                        replyToHeader(HttpHeaders.XRequestId)
                    }
                    installCallLogging()
                    installAppStatusPages()
                    routing { get("/probe/enroll/{token}") { error("synthetic server fault") } }
                }
                client.get("/probe/enroll/$token") { header(HttpHeaders.XRequestId, "tpl-456") }
                    .status shouldBe HttpStatusCode.InternalServerError
            }
            val event = recorder.events.single { it.tags["call_id"] == "tpl-456" }
            event.message shouldBe "event=unhandled_exception method=GET path=/probe/enroll/{token}"
            event.message shouldNotContain token
        }
    }
})
