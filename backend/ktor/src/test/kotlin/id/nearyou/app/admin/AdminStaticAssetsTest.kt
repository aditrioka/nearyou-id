package id.nearyou.app.admin

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldMatch
import java.io.File

/**
 * `admin-panel-scaffold` "Admin static asset URLs carry a content version" (#671): the
 * version follows the bytes, and no template links an asset except through the global.
 * The rendered-page side lives in `AdminCacheControlTest` (its walk renders every page).
 */
class AdminStaticAssetsTest : StringSpec({

    "the version is stable for the same bytes and changes when one byte changes" {
        // FIPS 180-2 test vector: SHA-256("abc") = ba7816bf8f01cfea…
        AdminStaticAssets.version("abc".toByteArray()) shouldBe "ba7816bf8f01"
        val bytes = "body { color: red; }".toByteArray()
        val version = AdminStaticAssets.version(bytes)
        version shouldMatch Regex("[0-9a-f]{12}")
        AdminStaticAssets.version(bytes.copyOf()) shouldBe version
        val changed = bytes.copyOf().also { it[it.lastIndex] = '!'.code.toByte() }
        AdminStaticAssets.version(changed) shouldNotBe version
    }

    "each template asset URL carries the prefix of its CI-pinned SHA-256" {
        // The SHA256SUMS manifest is hash-checked against the served files in CI (docs/13 § 4).
        val pins =
            checkNotNull(javaClass.classLoader.getResource("admin/static/htmx.min.js.SHA256SUMS"))
                .readText()
                .lines()
                .map { it.trim().split(Regex("\\s+")) }
                .filter { it.size == 2 }
                .associate { (hash, file) -> file to hash }
        val urls = AdminStaticAssets.load().urls
        urls.keys shouldBe AdminStaticAssets.TEMPLATE_ASSETS.toSet()
        for ((file, url) in urls) url shouldBe "/admin/static/$file?v=${pins.getValue(file).take(12)}"
    }

    "a missing asset fails startup instead of rendering a broken link" {
        val empty = object : ClassLoader(null) {}
        runCatching { AdminStaticAssets.load(empty) }.exceptionOrNull()?.message shouldBe
            "admin static asset missing: admin.css"
    }

    "no template hard-codes an /admin/static/ URL, and every asset it names is versioned" {
        val templates =
            File("src/main/resources/templates/admin").walkTopDown().filter { it.isFile && it.extension == "peb" }.toList()
        templates.map { it.name } shouldContainAll listOf("layout.peb", "login.peb")
        val named = mutableSetOf<String>()
        for (template in templates) {
            val text = template.readText()
            withClue("${template.name} links a static asset without the adminAssets global") {
                text.contains("/admin/static/") shouldBe false
            }
            ASSET_LOOKUP.findAll(text).forEach { named += it.groupValues[1] }
        }
        named shouldBe AdminStaticAssets.TEMPLATE_ASSETS.toSet()
    }
})

/** `adminAssets['file']` (either quote style) in a template. */
private val ASSET_LOOKUP = Regex("""${AdminStaticAssets.PEBBLE_GLOBAL}\[\s*['"]([^'"]+)['"]\s*]""")
