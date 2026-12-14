package id.nearyou.app.common

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.request.get
import io.ktor.client.request.head
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import org.slf4j.LoggerFactory

/**
 * The production `installCallLogging()` line carries the route template — never the raw path
 * (raw user UUIDs), the query string (search terms, Nearby coordinates) or a redirect target.
 * Log-side twin of `UrlQueryNeverExportedTest` (issue #522).
 */
class RequestLoggingTest : StringSpec({
    "request log lines carry the route template, never the raw path, query or redirect target" {
        val root = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger
        val lines = ListAppender<ILoggingEvent>().apply { start() }
        root.addAppender(lines)
        try {
            testApplication {
                application {
                    installCallLogging()
                    routing {
                        get("/api/v1/search") { call.respondText("ok") }
                        get("/api/v1/timeline/nearby") { call.respondText("ok") }
                        get("/api/v1/users/{user_id}") { call.respondText("ok") }
                        get("/go") { call.respondRedirect("/api/v1/search?q=$SENTINEL") }
                        get("/admin/enroll/{token}") { call.respondText("ok") }
                    }
                }
                client.get("/api/v1/search?q=$SENTINEL")
                client.get("/api/v1/timeline/nearby?lat=$LAT&lng=$LNG")
                client.get("/api/v1/users/$USER_ID")
                client.get("/api/v1/users/$USER_ID/unrouted?q=$SENTINEL")
                createClient { followRedirects = false }.get("/go")
                // Unmatched requests on the enrollment link (a link unfurler's HEAD, a trailing
                // slash) fall back to the path: its opaque token segment is masked too.
                client.get("/admin/enroll/$ENROLL_TOKEN")
                client.head("/admin/enroll/$ENROLL_TOKEN")
                client.get("/admin/enroll/$ENROLL_TOKEN/")
            }
        } finally {
            root.detachAppender(lines)
        }
        val logged = lines.list.map { it.formattedMessage.orEmpty() }

        withClue(logged.joinToString("\n")) {
            // Positive controls: one line per request, each naming the route template.
            listOf(
                "200 OK: GET /api/v1/search in ",
                "200 OK: GET /api/v1/timeline/nearby in ",
                "200 OK: GET /api/v1/users/{user_id} in ",
                "404 Not Found: GET /api/v1/users/{uuid}/unrouted in ",
                "302 Found: GET /go in ",
                "200 OK: GET /admin/enroll/{token} in ",
            ).forEach { prefix -> logged.any { it.startsWith(prefix) } shouldBe true }
            logged.any { "HEAD /admin/enroll/{opaque} in " in it } shouldBe true
            logged.any { "GET /admin/enroll/{opaque}/ in " in it } shouldBe true
            logged.forEach { line ->
                listOf(SENTINEL, USER_ID, LAT, LNG, ENROLL_TOKEN).forEach { leak -> line shouldNotContain leak }
            }
        }
    }
})

private const val SENTINEL = "sentinel-search-query-DO-NOT-LEAK"
private const val USER_ID = "5e171e1a-0000-4000-8000-00000000d0e5"
private const val LAT = "-6.2088"
private const val LNG = "106.8456"
private const val ENROLL_TOKEN = "BC116fMTNsAs3SrGotvgxaaqJc88EoZcnLE_6hR0Bow"
