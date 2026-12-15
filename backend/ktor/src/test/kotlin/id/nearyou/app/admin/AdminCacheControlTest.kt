package id.nearyou.app.admin

import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.admin.auth.AdminAuthProvider
import id.nearyou.app.admin.auth.AdminAuthTestSupport
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeIn
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.call.body
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.formUrlEncode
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
import java.io.File
import java.util.UUID

/**
 * `admin-panel-scaffold` "Authenticated admin responses are never stored by the browser" (#660).
 *
 * The route walk reads the live routing tree, so a route added inside the session gate is
 * covered with no edit here, and a route added outside it fails until it is reviewed into
 * [UNGATED_ADMIN_ROUTES]. DB-backed (the session gate reads `admin_sessions`).
 */
@Tags("database")
class AdminCacheControlTest : StringSpec({

    val dataSource: HikariDataSource = AdminAuthTestSupport.hikari()
    afterSpec { dataSource.close() }

    val seeded = mutableListOf<UUID>()
    afterEach {
        seeded.forEach { AdminAuthTestSupport.cleanupAdmin(dataSource, it) }
        seeded.clear()
    }

    fun sessionToken(): String {
        val admin = AdminAuthTestSupport.seedAdmin(dataSource).also { seeded += it.id }
        return AdminAuthTestSupport.seedSession(dataSource, admin.id)
    }

    fun HttpResponse.cacheControl(): List<String> = headers.getAll(HttpHeaders.CacheControl).orEmpty()

    "every route inside the session gate answers no-store, and only the reviewed routes sit outside it" {
        val cookie = "${AdminAuthProvider.COOKIE_NAME}=${sessionToken()}"
        // Production StatusPages, so a handler that throws on a placeholder id still answers.
        AdminAuthTestSupport.withAdminApp(dataSource, productionBodyLimit = true) { client ->
            startApplication()
            val endpoints =
                application.plugin(RoutingRoot).getAllRoutes()
                    .map { it.toEndpoint() }
                    .filter { it.template == "/admin" || it.template.startsWith("/admin/") }
            val (gated, ungated) = endpoints.partition { it.gated }

            ungated.map { it.key }.toSet() shouldBe UNGATED_ADMIN_ROUTES
            gated.map { it.key } shouldContainAll
                listOf("GET /admin/", "POST /admin/logout", "GET /admin/users/{id}", "GET /admin/blocks")

            // GETs also as an HTMX fragment; state-changing verbs go without a CSRF token, so they
            // stop at the CSRF 403 (or at a 404 where the handler rejects the placeholder path id
            // first, e.g. an unknown wordlist slug) and the walk changes no state.
            assertSoftly {
                for (endpoint in gated) {
                    val htmxVariants = if (endpoint.method == HttpMethod.Get) listOf(false, true) else listOf(false)
                    for (htmx in htmxVariants) {
                        val res =
                            client.request(endpoint.requestPath) {
                                method = endpoint.method
                                header(HttpHeaders.Cookie, cookie)
                                if (htmx) header("HX-Request", "true")
                                if (endpoint.method != HttpMethod.Get) {
                                    contentType(ContentType.Application.FormUrlEncoded)
                                    setBody("")
                                }
                            }
                        withClue("${endpoint.key} (htmx=$htmx) answered ${res.status}") {
                            res.cacheControl() shouldBe listOf(AdminAuthProvider.NO_STORE)
                            if (endpoint.method != HttpMethod.Get) res.status shouldBeIn REJECTED_BEFORE_ANY_WRITE
                            // #671: every rendered page links its assets by versioned URL.
                            STATIC_REF.findAll(res.bodyAsText()).forEach { it.value shouldBeIn VERSIONED_URLS }
                        }
                    }
                }
            }
        }
    }

    "a role-gate rejection carries no-store" {
        val readOnly = AdminAuthTestSupport.seedAdmin(dataSource, role = "read_only").also { seeded += it.id }
        val cookie = "${AdminAuthProvider.COOKIE_NAME}=${AdminAuthTestSupport.seedSession(dataSource, readOnly.id)}"
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            // Both GET pages are owner/admin-only (AdminRoleGate.requireOwnerOrAdmin).
            for (path in listOf("/admin/appeals", "/admin/chat-messages/$PLACEHOLDER_ID")) {
                val res = client.request(path) { header(HttpHeaders.Cookie, cookie) }
                withClue(path) {
                    res.status shouldBe HttpStatusCode.Forbidden
                    res.cacheControl() shouldBe listOf(AdminAuthProvider.NO_STORE)
                }
            }
        }
    }

    "the logout redirect carries no-store" {
        val token = sessionToken()
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res =
                client.request("/admin/logout") {
                    method = HttpMethod.Post
                    header(HttpHeaders.Cookie, "${AdminAuthProvider.COOKIE_NAME}=$token")
                    contentType(ContentType.Application.FormUrlEncoded)
                    setBody(listOf("_csrf" to AdminAuthTestSupport.csrfFor(token)).formUrlEncode())
                }
            res.status shouldBe HttpStatusCode.Found
            res.headers[HttpHeaders.Location] shouldBe "/admin/login"
            res.cacheControl() shouldBe listOf(AdminAuthProvider.NO_STORE)
        }
    }

    "the enrollment routes answer no-store on every path, including the invalid-link 404" {
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val unknown = "A".repeat(43)
            val get = client.request("/admin/enroll/$unknown")
            val post =
                client.request("/admin/enroll/$unknown") {
                    method = HttpMethod.Post
                    contentType(ContentType.Application.FormUrlEncoded)
                    setBody(listOf("password" to "x").formUrlEncode())
                }
            val malformed = client.request("/admin/enroll/not-a-token")
            for (res in listOf(get, post, malformed)) {
                res.status shouldBe HttpStatusCode.NotFound
                res.cacheControl() shouldBe listOf(AdminAuthProvider.NO_STORE)
            }
        }
    }

    "the bare /admin redirect and the static assets keep their caching" {
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val bare = client.request("/admin")
            bare.status shouldBe HttpStatusCode.Found
            bare.cacheControl().none { AdminAuthProvider.NO_STORE in it } shouldBe true

            val asset = client.request("/admin/static/admin.js")
            asset.status shouldBe HttpStatusCode.OK
            asset.cacheControl().none { AdminAuthProvider.NO_STORE in it } shouldBe true
        }
    }

    "the login page links every asset by versioned URL" {
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val body = client.request("/admin/login").bodyAsText()
            STATIC_REF.findAll(body).map { it.value }.toSet() shouldBe VERSIONED_URLS.toSet()
        }
    }

    "a current or absent asset version is left cacheable; an outdated one is answered no-store" {
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            for (file in AdminStaticAssets.TEMPLATE_ASSETS) {
                val bare = client.request("/admin/static/$file")
                val current = client.request(AdminAuthTestSupport.ASSET_URLS.getValue(file))
                val outdated = client.request("/admin/static/$file?v=000000000000")
                withClue(file) {
                    listOf(bare, current, outdated).forEach { it.status shouldBe HttpStatusCode.OK }
                    current.body<ByteArray>() shouldBe bare.body<ByteArray>()
                    outdated.body<ByteArray>() shouldBe bare.body<ByteArray>()
                    bare.cacheControl() shouldBe emptyList()
                    current.cacheControl() shouldBe emptyList()
                    outdated.cacheControl() shouldBe listOf(AdminAuthProvider.NO_STORE)
                }
            }
            // A file with no version (the font) has no current `v` to match.
            client.request("/admin/static/plus-jakarta-sans-latin.woff2?v=1").cacheControl() shouldBe
                listOf(AdminAuthProvider.NO_STORE)
        }
    }

    "the panel script reloads a page restored from the back/forward cache" {
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val js = client.request("/admin/static/admin.js").bodyAsText()
            js shouldContain "window.addEventListener('pageshow', function (evt) {"
            js shouldContain "if (evt.persisted) {"
            js shouldContain "window.location.reload();"
        }
    }

    "only the reviewed files set Cache-Control in the admin module" {
        val setters =
            File("src/main/kotlin/id/nearyou/app/admin").walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .filter { file -> file.readLines().any { it.isCode() && CACHE_CONTROL_CODE.containsMatchIn(it) } }
                .map { it.name }
                .toList()
        setters.sorted() shouldBe
            listOf("AdminAuthPlugin.kt", "AdminEnrollmentRoutes.kt", "AdminIpAllowlist.kt", "AdminStaticAssets.kt")
    }
})

internal data class Endpoint(val method: HttpMethod, val template: String, val requestPath: String, val gated: Boolean) {
    val key = "${method.value} $template"
}

/**
 * The admin routes mounted outside `authenticate(ADMIN_AUTH_NAME)`, each reviewed for #660:
 * the bare `/admin` → `/admin/` redirect carries no content, the login form renders no
 * per-admin data (no echoed email, no token), and the vendored static assets are public.
 * The login page is neither required nor forbidden to carry `no-store`.
 */
private val UNGATED_ADMIN_ROUTES =
    setOf(
        "GET /admin",
        "GET /admin/login",
        "POST /admin/login",
        "GET /admin/static/{...}",
        // admin-account-management: the single-use enrollment link. It shows a TOTP
        // secret, so it sets its own no-store (asserted below), not the gate's.
        "GET /admin/enroll/{token}",
        "POST /admin/enroll/{token}",
    )

/**
 * A code reference to `Cache-Control`: `HttpHeaders.CacheControl`, a header literal, Ktor's
 * `cacheControl(...)` / `CacheControl.*` / `caching =` / `CachingOptions` / `CachingHeaders`.
 */
private val CACHE_CONTROL_CODE = Regex("""(?i)cache-?control|CachingHeaders|CachingOptions|\bcaching\s*=""")

/** Comment lines (KDoc, `//`, block comments) are prose, not setters. */
private fun String.isCode(): Boolean = trimStart().let { !it.startsWith("//") && !it.startsWith("*") && !it.startsWith("/*") }

/** An `/admin/static/...` reference in rendered HTML, up to its closing quote. */
private val STATIC_REF = Regex("""/admin/static/[^"'\s)<>&]*""")

/** The only static URLs a page may render: the template assets at their current version (#671). */
private val VERSIONED_URLS = AdminAuthTestSupport.ASSET_URLS.values.toList()

/** `staticResources`' own transparent child selector (internal to Ktor, so matched by name). */
private const val STATIC_CONTENT_SELECTOR = "io.ktor.server.http.content.TailcardSelector"

/** How a state-changing route answers the walk's tokenless request: CSRF gate, or path id parse. */
private val REJECTED_BEFORE_ANY_WRITE = listOf(HttpStatusCode.Forbidden, HttpStatusCode.NotFound)

/** Placeholder for every `{param}`: a well-formed id that matches no row. */
private val PLACEHOLDER_ID: UUID = UUID.fromString("00000000-0000-4000-8000-000000000660")

internal fun RoutingNode.toEndpoint(): Endpoint {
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
            -> error("teach AdminCacheControlTest to walk ${s::class.simpleName} ($this)")
            is RootRouteSelector, is HttpMethodRouteSelector, is AuthenticationRouteSelector -> Unit
            else ->
                check(s::class.qualifiedName == STATIC_CONTENT_SELECTOR) {
                    "teach AdminCacheControlTest to walk ${s::class.qualifiedName} ($this): a condition selector " +
                        "(header, param, accept, ...) would be requested without its condition"
                }
        }
    }
    val method = checkNotNull((selector as? HttpMethodRouteSelector)?.method) { "endpoint without a method selector: $this" }
    val gated = chain.any { (it.selector as? AuthenticationRouteSelector)?.names?.contains(ADMIN_AUTH_NAME) == true }
    return Endpoint(method, template.toString(), request.toString(), gated)
}
