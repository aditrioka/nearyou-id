package id.nearyou.app.admin.routes

import id.nearyou.app.health.HealthCheck
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.pebble.Pebble
import io.ktor.server.pebble.PebbleContent
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.pebbletemplates.pebble.loader.ClasspathLoader

/**
 * Renders `index.peb` (the Operational Dashboard) directly against a model —
 * no DB, runs in PR CI — to cover the two template-conditional behaviors the
 * spec pins: the DB-size widget omit path
 * ("Database-size widget is omitted when unavailable") and the deferred-widget
 * negative guard ("Deferred tiles are not rendered"). Mirrors
 * `AdminTemplateEscapeTest`'s standalone-Pebble approach.
 */
class AdminDashboardTemplateTest : StringSpec({

    fun model(overrides: Map<String, Any> = emptyMap()): Map<String, Any> =
        buildMap {
            put("adminName", "Oka")
            put("pendingReports", 0L)
            put("oldestPendingAge", "—")
            put("pendingQueueItems", 0L)
            put("oldestPendingQueueAge", "—")
            put("rejectedLast24h", 0L)
            put("rejectedTopReason", "—")
            put("auditActionsToday", 0L)
            put("auditLastActionType", "—")
            put("postsLast24h", 3L)
            put("postsSpark", listOf(0, 40, 100))
            put("signupsLast24h", 1L)
            put("signupsSpark", listOf(100))
            put("ageGateRejections24h", 0L)
            put("reportsLast24h", 0L)
            put("reportsSpark", emptyList<Int>())
            put("topCities", emptyList<Any>())
            put("dbSizePresent", true)
            put("dbSize", "12.3 MB")
            put("dbGrowthPresent", false)
            put("activeUsers24h", 0L)
            put("activeUsers30d", 0L)
            put("tokenReuse24h", 0L)
            put("premiumActive", 0L)
            put("premiumPaid", 0L)
            put("premiumReferral", 0L)
            put("premiumUnattributedPresent", false)
            put("premiumUnattributed", 0L)
            put("healthPresent", false)
            put("healthAllOk", true)
            put("healthChecks", emptyList<Any>())
            putAll(overrides)
        }

    "renders the database-size card when the size is present" {
        renderIndex(model(mapOf("dbSizePresent" to true, "dbSize" to "12.3 MB"))) { body ->
            body shouldContain "Database size"
            body shouldContain "12.3 MB"
        }
    }

    "omits the database-size card when the size is unavailable" {
        renderIndex(model(mapOf("dbSizePresent" to false, "dbSize" to "—"))) { body ->
            body shouldNotContain "Database size"
        }
    }

    "renders the 7-day DB growth row only when a trend exists" {
        renderIndex(model(mapOf("dbGrowthPresent" to true, "dbGrowth" to "+18.0 MB/day"))) { body ->
            body shouldContain "<dt>Growth · 7 d</dt><dd>+18.0 MB/day</dd>"
        }
        renderIndex(model()) { body ->
            body shouldContain "Database size"
            body shouldNotContain "Growth · 7 d"
        }
    }

    "renders the premium card split into paid and referral" {
        val counts = mapOf("premiumActive" to 214L, "premiumPaid" to 178L, "premiumReferral" to 36L)
        renderIndex(model(counts)) { body ->
            body shouldContain "Premium</h4>"
            body shouldContain "<dt>Active</dt><dd>214</dd><dt>Paid</dt><dd>178</dd><dt>Referral</dt><dd>36</dd>"
            body shouldNotContain "No billing event"
        }
        renderIndex(model(counts + mapOf("premiumUnattributedPresent" to true, "premiumUnattributed" to 3L))) { body ->
            body shouldContain "<dt>No billing event</dt><dd>3</dd>"
        }
    }

    "does not render any deferred-cluster widget" {
        renderIndex(model()) { body ->
            // Deferred widgets (spec negative guard; #303 tracks the cluster).
            listOf(
                "Subscription", "CSAM", "Attestation", "RevenueCat",
                "Sentry", "Amplitude", "Resend", "Realtime", "Anomaly",
            ).forEach { body shouldNotContain it }
        }
    }

    "renders the active-users card as a labelled sign-in-or-refresh count" {
        renderIndex(model(mapOf("activeUsers24h" to 12L, "activeUsers30d" to 345L))) { body ->
            body shouldContain "Active users"
            body shouldContain "<dt>DAU · 24 h</dt><dd>12</dd>"
            body shouldContain "<dt>MAU · 30 d</dt><dd>345</dd>"
            body shouldContain "Users with a sign-in or session refresh"
        }
    }

    "renders the token-reuse count" {
        renderIndex(model(mapOf("tokenReuse24h" to 2L))) { body ->
            body shouldContain "Token reuse"
            body shouldContain "<dt>Last 24 h</dt><dd>2</dd>"
        }
    }

    "health check shows ALL GREEN with one row per probe" {
        val checks =
            listOf("postgres" to 4L, "redis" to 1L, "supabase_realtime" to 120L)
                .map { (name, ms) -> healthRow(HealthCheck(name, ok = true, latencyMs = ms)) }
        renderIndex(model(mapOf("healthPresent" to true, "healthAllOk" to true, "healthChecks" to checks))) { body ->
            body shouldContain "Health check"
            body shouldContain "<span class=\"st ok\">ALL GREEN</span>"
            body shouldContain "<dt>postgres</dt><dd>ok · 4 ms</dd>"
            body shouldContain "<dt>redis</dt><dd>ok · 1 ms</dd>"
            body shouldContain "<dt>supabase_realtime</dt><dd>ok · 120 ms</dd>"
            body shouldNotContain "DEGRADED"
        }
    }

    "health check shows DEGRADED and the failing probe's error code" {
        val checks =
            listOf(
                healthRow(HealthCheck("postgres", ok = true, latencyMs = 4)),
                healthRow(HealthCheck("redis", ok = true, latencyMs = 1)),
                healthRow(HealthCheck("supabase_realtime", ok = false, latencyMs = 1500, error = "timeout")),
            )
        renderIndex(model(mapOf("healthPresent" to true, "healthAllOk" to false, "healthChecks" to checks))) { body ->
            body shouldContain "<span class=\"st err\">DEGRADED</span>"
            body shouldContain "<dt>supabase_realtime</dt><dd>timeout</dd>"
            body shouldNotContain "ALL GREEN"
        }
    }

    "omits the health-check card when no probe runner is wired" {
        renderIndex(model(mapOf("healthPresent" to false))) { body ->
            body shouldNotContain "Health check"
            body shouldNotContain "ALL GREEN"
        }
    }

    "renders sparkline bars from a per-hour series" {
        renderIndex(model(mapOf("postsSpark" to listOf(0, 40, 100)))) { body ->
            body shouldContain "class=\"spark\""
            body shouldContain "<i class=\"h-40\"></i>"
            body shouldContain "<i class=\"h-100\"></i>"
            body shouldNotContain "style="
        }
    }
})

private suspend fun renderIndex(
    model: Map<String, Any>,
    assert: (String) -> Unit,
) {
    testApplication {
        application {
            install(Pebble) {
                loader(ClasspathLoader().apply { prefix = "templates/admin" })
            }
            routing {
                get("/render-index") {
                    call.respond(PebbleContent("index.peb", model = model))
                }
            }
        }
        assert(client.get("/render-index").bodyAsText())
    }
}
