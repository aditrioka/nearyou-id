package id.nearyou.app.admin

import io.ktor.http.HttpMethod
import io.ktor.server.application.Application
import io.ktor.server.application.plugin
import io.ktor.server.auth.AuthenticationRouteSelector
import io.ktor.server.routing.HttpMethodRouteSelector
import io.ktor.server.routing.PathSegmentConstantRouteSelector
import io.ktor.server.routing.PathSegmentOptionalParameterRouteSelector
import io.ktor.server.routing.PathSegmentParameterRouteSelector
import io.ktor.server.routing.PathSegmentRegexRouteSelector
import io.ktor.server.routing.PathSegmentTailcardRouteSelector
import io.ktor.server.routing.PathSegmentWildcardRouteSelector
import io.ktor.server.routing.RootRouteSelector
import io.ktor.server.routing.RoutingNode
import io.ktor.server.routing.RoutingRoot
import io.ktor.server.routing.TrailingSlashRouteSelector
import io.ktor.server.routing.getAllRoutes
import java.util.UUID

/**
 * One route of the live routing tree under `/admin`. [gate] is the auth provider it is
 * mounted under ([ADMIN_AUTH_NAME] or [ADMIN_ENROLLING_AUTH_NAME]), null outside both.
 */
internal data class AdminEndpoint(val method: HttpMethod, val template: String, val requestPath: String, val gate: String?) {
    val key = "${method.value} $template"
}

/** Every admin route of the started application, so a new route is walked with no edit to a test. */
internal fun Application.adminEndpoints(): List<AdminEndpoint> =
    plugin(RoutingRoot).getAllRoutes()
        .map { it.toEndpoint() }
        .filter { it.template == "/admin" || it.template.startsWith("/admin/") }

/** `staticResources`' own transparent child selector (internal to Ktor, so matched by name). */
private const val STATIC_CONTENT_SELECTOR = "io.ktor.server.http.content.TailcardSelector"

/** Placeholder for every `{param}`: a well-formed id that matches no row. */
internal val PLACEHOLDER_ID: UUID = UUID.fromString("00000000-0000-4000-8000-000000000660")

private fun RoutingNode.toEndpoint(): AdminEndpoint {
    val chain = generateSequence(this) { it.parent }.toList().asReversed()
    val template = StringBuilder()
    val request = StringBuilder()
    for (node in chain) {
        when (val s = node.selector) {
            is PathSegmentConstantRouteSelector -> {
                template.append('/').append(s.value)
                request.append('/').append(s.value)
            }
            is PathSegmentParameterRouteSelector -> {
                template.append('/').append(s.prefix.orEmpty()).append('{').append(s.name).append('}').append(s.suffix.orEmpty())
                request.append('/').append(s.prefix.orEmpty()).append(PLACEHOLDER_ID).append(s.suffix.orEmpty())
            }
            is PathSegmentTailcardRouteSelector -> {
                template.append("/{...}")
                request.append("/admin.js")
            }
            is TrailingSlashRouteSelector -> {
                template.append('/')
                request.append('/')
            }
            is PathSegmentOptionalParameterRouteSelector,
            is PathSegmentWildcardRouteSelector,
            is PathSegmentRegexRouteSelector,
            -> error("teach AdminRouteWalk to walk ${s::class.simpleName} ($this)")
            is RootRouteSelector, is HttpMethodRouteSelector, is AuthenticationRouteSelector -> Unit
            else ->
                check(s::class.qualifiedName == STATIC_CONTENT_SELECTOR) {
                    "teach AdminRouteWalk to walk ${s::class.qualifiedName} ($this): a condition selector " +
                        "(header, param, accept, ...) would be requested without its condition"
                }
        }
    }
    val method = checkNotNull((selector as? HttpMethodRouteSelector)?.method) { "endpoint without a method selector: $this" }
    val gate = chain.firstNotNullOfOrNull { (it.selector as? AuthenticationRouteSelector)?.names?.singleOrNull() }
    return AdminEndpoint(method, template.toString(), request.toString(), gate)
}
