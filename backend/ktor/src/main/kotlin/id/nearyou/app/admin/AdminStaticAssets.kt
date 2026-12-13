package id.nearyou.app.admin

import id.nearyou.app.admin.auth.AdminAuthProvider
import id.nearyou.app.admin.auth.HashUtil
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import java.util.HexFormat

/**
 * Content-versioned URLs for the vendored panel assets (#671, `admin-panel-scaffold`
 * "Admin static asset URLs carry a content version").
 *
 * Cloudflare and browsers cache the files under `/admin/static/` for hours. Every template
 * reaches an asset only through the [PEBBLE_GLOBAL] Pebble global, which renders
 * `/admin/static/<file>?v=<version>`. A deploy that changes a file changes its URL, so both
 * caches miss; an unchanged file keeps its URL and stays cached. The served bytes are
 * untouched, so the `htmx.min.js.SHA256SUMS` pin still holds.
 */
class AdminStaticAssets(
    /** `file → version` for [TEMPLATE_ASSETS], read once at startup. */
    val versions: Map<String, String>,
) {
    /** `file → /admin/static/<file>?v=<version>`: the [PEBBLE_GLOBAL] value. */
    val urls: Map<String, String> = versions.mapValues { (file, version) -> "$URL_PREFIX$file?v=$version" }

    /**
     * The one `Cache-Control` the admin module sets outside the session gate (design D5): a
     * request that names a `v` other than [file]'s current version gets the current bytes
     * marked `no-store`, so neither Cloudflare nor the browser keeps them under that URL. In
     * a rollout, HTML from the new revision can send its `?v=<new>` request to an old
     * revision; without this the edge would cache the old bytes under the new URL. A matching
     * `v`, or none, leaves the response untouched.
     */
    fun markVersionMismatch(
        call: ApplicationCall,
        file: String,
    ) {
        val requested = call.request.queryParameters[VERSION_PARAM] ?: return
        if (requested != versions[file]) call.response.header(HttpHeaders.CacheControl, AdminAuthProvider.NO_STORE)
    }

    companion object {
        /** The classpath directory `staticResources` serves under `/admin/static/`. */
        const val RESOURCE_DIR = "admin/static"

        /** The Pebble global name: `{{ adminAssets['admin.js'] }}`. */
        const val PEBBLE_GLOBAL = "adminAssets"

        /**
         * Every file a template loads. The font is loaded by `admin.css`, which no template
         * variable reaches, so it stays unversioned (vendored once, never edited).
         */
        val TEMPLATE_ASSETS = listOf("admin.css", "htmx.min.js", "admin.js")

        private const val URL_PREFIX = "/admin/static/"
        private const val VERSION_PARAM = "v"
        private const val VERSION_LENGTH = 12

        /** The first 12 hex digits of the SHA-256 of [bytes]: equal bytes give an equal version. */
        fun version(bytes: ByteArray): String = HexFormat.of().formatHex(HashUtil.sha256(bytes)).take(VERSION_LENGTH)

        /** Reads [TEMPLATE_ASSETS] from the classpath and versions them; a missing asset fails startup. */
        fun load(classLoader: ClassLoader = AdminStaticAssets::class.java.classLoader): AdminStaticAssets =
            AdminStaticAssets(
                TEMPLATE_ASSETS.associateWith { file ->
                    val resource = checkNotNull(classLoader.getResource("$RESOURCE_DIR/$file")) { "admin static asset missing: $file" }
                    version(resource.readBytes())
                },
            )
    }
}
