package id.nearyou.app.admin

import java.security.MessageDigest
import java.util.HexFormat

/**
 * Content-versioned URLs for the vendored panel assets (#671, `admin-panel-scaffold`
 * "Admin static asset URLs carry a content version").
 *
 * Cloudflare and browsers cache the files under `/admin/static/` for hours. Every template reaches an
 * asset only through the [PEBBLE_GLOBAL] Pebble global, which renders
 * `/admin/static/<file>?v=<version>`. A deploy that changes a file changes its URL, so
 * both caches miss; an unchanged file keeps its URL and stays cached. The served bytes
 * are untouched, so the `htmx.min.js.SHA256SUMS` pin still holds.
 */
object AdminStaticAssets {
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
    private const val VERSION_LENGTH = 12

    /** The first 12 hex digits of the SHA-256 of [bytes]: equal bytes give an equal version. */
    fun version(bytes: ByteArray): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)).take(VERSION_LENGTH)

    /**
     * `file → /admin/static/<file>?v=<version>` for [TEMPLATE_ASSETS], read from the
     * classpath. Called once when the admin module starts; a missing asset fails startup.
     */
    fun versionedUrls(classLoader: ClassLoader = AdminStaticAssets::class.java.classLoader): Map<String, String> =
        TEMPLATE_ASSETS.associateWith { file ->
            val bytes =
                checkNotNull(classLoader.getResource("$RESOURCE_DIR/$file")) { "admin static asset missing: $file" }
                    .readBytes()
            "$URL_PREFIX$file?v=${version(bytes)}"
        }
}
