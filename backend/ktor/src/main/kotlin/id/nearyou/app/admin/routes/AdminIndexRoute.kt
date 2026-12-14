package id.nearyou.app.admin.routes

import id.nearyou.app.core.domain.health.ProbeError
import id.nearyou.app.health.HealthCheck
import io.ktor.server.application.call
import io.ktor.server.pebble.PebbleContent
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import java.time.Duration
import java.time.Instant
import java.util.Locale
import kotlin.math.abs

/**
 * `GET /admin/` — the admin index ("Dashboard") page.
 *
 * Wired INSIDE the `authenticate("admin") { ... }` block so the session
 * middleware (per `admin-login-argon2-totp` spec Req "Session middleware
 * validates the cookie on every authenticated request") guarantees a
 * valid session before the handler runs.
 *
 * Renders the Operational Dashboard (mockup frame 3; `admin-operational-dashboard`
 * spec): the greeting + three quick-link stat cards retained from frame 2
 * (`admin-panel-scaffold` Req "Scaffold landing renders greeting and live stat
 * cards"), plus the operational widgets — posts/signups/reports volume with
 * per-hour sparklines, top active cities, database size with its 7-day growth,
 * active users (DAU / MAU), premium users by source, the health-check card and
 * the token-reuse count — and the CSRF info
 * banner. The shell model (CSRF token, identity box, env chip, page title)
 * comes from [AdminLayout.putShellModel].
 */
fun Route.adminIndex(
    layout: AdminLayout,
    statsRepository: AdminIndexStatsRepository,
    readinessCheck: suspend () -> List<HealthCheck> = { emptyList() },
    clock: () -> Instant = Instant::now,
) {
    get("/") {
        val stats = statsRepository.load()
        // ponytail: probes run after the stats load (≤2 s cap); run them concurrently if page latency matters.
        val health = readinessCheck()
        val model =
            buildMap<String, Any> {
                layout.putShellModel(call, this, pageTitle = "Dashboard", activePath = "/admin/")
                put("pendingReports", stats.pendingReports)
                put("oldestPendingAge", stats.oldestPendingAt?.let { relativeAge(it, clock()) } ?: EMPTY_SLOT)
                put("pendingQueueItems", stats.pendingQueueItems)
                put("oldestPendingQueueAge", stats.oldestPendingQueueAt?.let { relativeAge(it, clock()) } ?: EMPTY_SLOT)
                put("rejectedLast24h", stats.rejectedLast24h)
                put("rejectedTopReason", stats.rejectedTopReason ?: EMPTY_SLOT)
                put("auditActionsToday", stats.auditActionsToday)
                put("auditLastActionType", stats.auditLastActionType ?: EMPTY_SLOT)
                // Operational widgets (admin-operational-dashboard). Sparkline
                // bar heights are precomputed server-side (no template
                // arithmetic; the template only binds each value) as a % of
                // the series max.
                put("postsLast24h", stats.postsLast24h)
                put("postsSpark", spark(stats.postsByHour))
                put("signupsLast24h", stats.signupsLast24h)
                put("signupsSpark", spark(stats.signupsByHour))
                put("ageGateRejections24h", stats.ageGateRejections24h)
                put("reportsLast24h", stats.reportsLast24h)
                put("reportsSpark", spark(stats.reportsByHour))
                put("topCities", stats.topCities)
                val dbSizeBytes = stats.dbSizeBytes
                put("dbSizePresent", dbSizeBytes != null)
                if (dbSizeBytes != null) put("dbSize", humanBytes(dbSizeBytes))
                val dbGrowth = stats.dbGrowthBytesPerDay
                put("dbGrowthPresent", dbGrowth != null)
                if (dbGrowth != null) put("dbGrowth", growthPerDay(dbGrowth))
                put("activeUsers24h", stats.activeUsers24h)
                put("activeUsers30d", stats.activeUsers30d)
                put("tokenReuse24h", stats.tokenReuseFamilies24h)
                put("premiumActive", stats.premiumActive)
                put("premiumPaid", stats.premiumPaid)
                put("premiumReferral", stats.premiumReferral)
                val premiumUnattributed = stats.premiumActive - stats.premiumPaid - stats.premiumReferral
                put("premiumUnattributedPresent", premiumUnattributed > 0)
                put("premiumUnattributed", premiumUnattributed)
                put("healthPresent", health.isNotEmpty())
                put("healthAllOk", health.all { it.ok })
                put("healthChecks", health.map(::healthRow))
            }
        call.respond(PebbleContent("index.peb", model = model))
    }
}

/**
 * One health-check card row: the probe name + `ok · N ms`, or the probe's error code
 * (the fixed `ProbeError` vocabulary, never an exception message).
 */
data class HealthRow(
    val name: String,
    val ok: Boolean,
    val detail: String,
)

internal fun healthRow(check: HealthCheck): HealthRow =
    HealthRow(
        name = check.name,
        ok = check.ok,
        detail = if (check.ok) "ok · ${check.latencyMs} ms" else check.error ?: ProbeError.UNKNOWN,
    )

/** Placeholder for empty-state secondary slots (spec: zero counts render with `—`). */
private const val EMPTY_SLOT = "—"

/**
 * Coarse relative age for the "Oldest" slot, mirroring the mockup's
 * "2 h ago" shape: `just now` under a minute, then `N m ago` / `N h ago` /
 * `N d ago`. Server-side per design.md D4 (no template logic).
 */
internal fun relativeAge(
    at: Instant,
    now: Instant,
): String {
    val elapsed = Duration.between(at, now)
    return when {
        elapsed.toMinutes() < 1 -> "just now"
        elapsed.toHours() < 1 -> "${elapsed.toMinutes()} m ago"
        elapsed.toDays() < 1 -> "${elapsed.toHours()} h ago"
        else -> "${elapsed.toDays()} d ago"
    }
}

/** Minimum rendered bar height (% of the spark box) for a non-zero hour, so a 1-count bar stays visible. */
private const val SPARK_MIN_PCT = 10

/** Bar heights snap to this % step, each one a `.spark .h-N` rule in admin.css. */
internal const val SPARK_STEP_PCT = 5

/**
 * Precompute sparkline bar heights (% of the box) from a per-hour series,
 * scaled to the series max and rounded to the nearest [SPARK_STEP_PCT].
 * Server-side (no template arithmetic): the template binds each height as an
 * `h-N` class, so the bars need no inline style (docs/11 § 3.6, CSP-safe).
 * All-zero series → all-zero bars (empty sparkline).
 */
internal fun spark(series: List<Long>): List<Int> {
    val max = series.maxOrNull() ?: 0L
    if (max <= 0L) return series.map { 0 }
    return series.map {
        if (it <= 0L) {
            0
        } else {
            val pct = ((it * 100) / max).toInt()
            maxOf(SPARK_MIN_PCT, (pct + SPARK_STEP_PCT / 2) / SPARK_STEP_PCT * SPARK_STEP_PCT)
        }
    }
}

/** Human-readable byte size for the DB-size widget (binary units, en-US decimal). */
internal fun humanBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB", "PB")
    var value = bytes.toDouble() / 1024
    var idx = 0
    while (value >= 1024 && idx < units.size - 1) {
        value /= 1024
        idx++
    }
    return String.format(Locale.US, "%.1f %s", value, units[idx])
}

/** Signed daily growth for the DB-size trend row, e.g. `+18.0 MB/day`. */
internal fun growthPerDay(bytesPerDay: Long): String =
    (if (bytesPerDay < 0) "-" else "+") + humanBytes(abs(bytesPerDay)) + "/day"
