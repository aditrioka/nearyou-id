package id.nearyou.app.common

import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.plugins.callid.callIdMdc
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.calllogging.processingTimeMillis
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.routing.RoutingRoot
import io.ktor.util.AttributeKey

private val ROUTE_TEMPLATE = AttributeKey<String>("RouteTemplate")
private val UUID_SEGMENT = Regex("""[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}""")

// A long opaque path segment is a capability (the 43-char admin enrollment token); an
// unmatched request (HEAD from a link unfurler, trailing slash) must not log it either.
private val OPAQUE_SEGMENT = Regex("""(?<=/)[A-Za-z0-9_-]{32,}(?=/|$)""")

/**
 * What a log line may name for [call]'s target: the matched route template, else the path with
 * UUID-shaped and long opaque segments masked. Never a raw path parameter: it can be a credential
 * (the admin enrollment token on `/admin/enroll/{token}`) or a user id.
 */
internal fun loggableTarget(call: ApplicationCall): String =
    call.attributes.getOrNull(ROUTE_TEMPLATE)
        ?: call.request.path().replace(UUID_SEGMENT, "{uuid}").replace(OPAQUE_SEGMENT, "{opaque}")

/**
 * CallLogging (with the `call_id` MDC) whose per-request line is
 * `<status>: <method> <route template> in <n>ms` — the log-side twin of the OTel raw-URL strip
 * (issue #522). Ktor's default line logs the raw path (a raw user UUID on `/users/{user_id}`)
 * and, on a 302, the redirect `Location` (which can carry a query); this one logs neither, and
 * never the query string (search terms, Nearby `lat` / `lng`). A request that matched no route
 * logs its path without the query and with UUID-shaped and long opaque segments masked.
 */
fun Application.installCallLogging() {
    // Same source as the OTel `http.route`: the resolved route minus its method selector.
    monitor.subscribe(RoutingRoot.RoutingCallStarted) { call -> call.attributes.put(ROUTE_TEMPLATE, call.route.parent.toString()) }
    install(CallLogging) {
        callIdMdc("call_id")
        format { call ->
            val status = call.response.status() ?: "Unhandled"
            "$status: ${call.request.httpMethod.value} ${loggableTarget(call)} in ${call.processingTimeMillis()}ms"
        }
    }
}
