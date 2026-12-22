package id.nearyou.app.admin.routes

import id.nearyou.app.admin.auth.AdminAuthTestSupport
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.File

/**
 * Regression guard for #525: admin templates once used frame-specific classes
 * (`quota-chip`, `ff-*`, `wl-*`) with no rule in `admin.css`, plus ad-hoc
 * inline `style=` attributes, so those surfaces rendered with browser
 * defaults instead of the board look (docs/11 § 3.6: vendored CSS, no inline
 * styles in production templates). #531 adds the script half: no inline
 * `<script>` / `on*=` handler, so the panel runs under CSP 'self'. Source scan
 * only — no DB, runs in PR CI.
 */
class AdminTemplateStyleTest : StringSpec({

    val templates = resource("templates/admin").listFiles { f -> f.extension == "peb" }.orEmpty().toList()
    val cssClasses =
        CSS_CLASS.findAll(resource("admin/static/admin.css").readText().replace(CSS_COMMENT, ""))
            .map { it.groupValues[1] }
            .toSet()

    "no admin template carries an inline style attribute" {
        templates.map { it.name } shouldContain "layout.peb"
        templates
            .filter { STYLE_ATTR.containsMatchIn(it.readText()) }
            .map { it.name }
            .shouldBeEmpty()
    }

    "no admin template carries an inline script, inline event handler or eval-dependent htmx feature" {
        // #531: the panel runs under CSP script-src 'self' (no 'unsafe-inline' /
        // 'unsafe-eval') with htmx allowEval:false — any of these would fail silently
        // in the browser (a console event only). Panel JS lives in admin.js.
        templates
            .filter { f ->
                val src = f.readText()
                AdminAuthTestSupport.INLINE_SCRIPT_TAG.containsMatchIn(src) || CSP_BLOCKED.containsMatchIn(src)
            }.map { it.name }
            .shouldBeEmpty()
    }

    "every quantized sparkline bar height spark() can emit has an admin.css class" {
        (SPARK_STEP_PCT..100 step SPARK_STEP_PCT)
            .map { "h-$it" }
            .filter { it !in cssClasses }
            .shouldBeEmpty()
    }

    "every admin banner opens with its board glyph" {
        // board frames 2/4/8-21: each .banner leads with an icon; a bare-text
        // banner reads as an unstyled block next to its glyphed siblings
        templates
            .flatMap { f -> BANNER_WITHOUT_GLYPH.findAll(f.readText()).map { "${f.name}: ${it.value}" }.toList() }
            .shouldBeEmpty()
    }

    "refused requests: admin.js writes the reason as text, from one hook into the layout's one area" {
        // admin-panel-scaffold "A refused or failed HTMX request shows its reason in one live
        // error area". A body may repeat what the admin typed or come from a proxy, so it must
        // never be read as HTML; htmx's own error events are lost with a replaced form.
        val js = resource("admin/static/admin.js").readText().replace(JS_COMMENT, "")
        val layout = resource("templates/admin/layout.peb").readText()
        REQUEST_ERROR_AREA.findAll(layout).count() shouldBe 1
        js shouldContain "document.querySelector('[data-request-error]')"
        js.split("htmx:beforeRequest").size - 1 shouldBe 1
        js.split("errorText.").size - 1 shouldBe 2 // clear and write
        listOf(
            "errorText.textContent = reason;",
            "errorArea.hidden = false;",
            "xhr.addEventListener('load', report);",
            "xhr.addEventListener('error', report);",
            "document.querySelectorAll('.outcome-message').forEach(function (line) {",
        ).forEach { js shouldContain it }
        HTML_SINK.findAll(js).map { it.value }.toList().shouldBeEmpty()
        OTHER_ERROR_HANDLING.findAll(js + layout).map { it.value }.toList().shouldBeEmpty()
    }

    "expired session: admin.js opens the page the gate redirects to in the window instead of swapping it" {
        val js = resource("admin/static/admin.js").readText().replace(JS_COMMENT, "")
        SIGN_IN_NOT_SWAPPED.findAll(js).count() shouldBe 1
        js.split("htmx:beforeSwap").size - 1 shouldBe 1
    }

    "only the shared template renders an outcome message" {
        templates
            .filter { f -> classTokens(f.readText()).any { it == "outcome-message" } }
            .map { it.name } shouldBe listOf("outcome-message.peb")
    }

    "every table sits in the scroll wrapper" {
        // admin.css gives table.tbl a minimum width on a narrow window; without the
        // wrapper its last column, the action buttons, is cut off.
        templates
            .filter { UNWRAPPED_TABLE.containsMatchIn(it.readText()) }
            .map { it.name }
            .shouldBeEmpty()
    }

    "every frame-family class used by an admin template has an admin.css rule" {
        templates
            .flatMap { f ->
                classTokens(f.readText())
                    .filter { FRAME_FAMILY.matches(it) && it !in cssClasses }
                    .map { "${f.name}: .$it" }
            }.distinct()
            .shouldBeEmpty()
    }
})

private val STYLE_ATTR = Regex("""\sstyle\s*=""")

// on*= handler attributes, hx-on / hx-vars, js:/javascript: values, hx-trigger [filters].
private val CSP_BLOCKED =
    Regex("""\son[a-z]+\s*=|hx-on|hx-vars|\bjs:|javascript:|hx-trigger\s*=\s*["'][^"']*\[""", RegexOption.IGNORE_CASE)
private val CLASS_ATTR = Regex("""class="([^"]*)"""")
private val PEBBLE_TAG = Regex("""\{%.*?%}|\{\{.*?}}""")
private val CSS_COMMENT = Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL)
private val JS_COMMENT = Regex("""/\*[\s\S]*?\*/|^\s*//.*$""", RegexOption.MULTILINE)
private val REQUEST_ERROR_AREA = Regex("""role="alert">\s*<div class="banner err" data-request-error hidden>""")
private val SIGN_IN_NOT_SWAPPED =
    Regex(
        """'htmx:beforeSwap', function \(evt\) \{\s*var path = evt\.detail\.pathInfo\.responsePath;""" +
            """\s*if \(\['/admin/login', '/admin/', '/admin/security'\]\.indexOf\(path\) !== -1\) \{""" +
            """\s*evt\.preventDefault\(\);\s*window\.location\.assign\(path\);""",
    )
private val HTML_SINK =
    Regex(
        """innerHTML|outerHTML|insertAdjacentHTML|setHTML|createContextualFragment|importNode|adoptNode|""" +
            """document\.write|htmx\.swap|\.(append|prepend|replaceWith|replaceChildren|appendChild|insertBefore)\b""",
    )

// A second way to handle a refused request, beside the one hook.
private val OTHER_ERROR_HANDLING =
    Regex("""responseHandling|shouldSwap|htmx:(responseError|sendError|afterRequest|afterOnLoad|afterSwap)""")
private val CSS_CLASS = Regex("""\.([a-zA-Z][\w-]*)""")

private val UNWRAPPED_TABLE = Regex("""(?<!<div class="tbl-wrap">\s{0,40})<table class="tbl""")

private val BANNER_WITHOUT_GLYPH = Regex("""<div class="banner[^"]*">(?!\s*\{\{\s*icon\()""")

// The surface-specific families #525 named: feature flags, wordlist editor, and
// the queue-fragment quota pill. Plus the pager links: appeals.peb pages with
// `pagination-newer` and csam-log-table.peb with `pagination-next`, which once
// had no rule beside `pagination-older`; and the table column hooks (`col-*`).
private val FRAME_FAMILY = Regex("""(ff|wl)-[\w-]+|quota[\w-]*|pagination-[\w-]+|col-[\w-]+""")

private fun classTokens(template: String): List<String> =
    CLASS_ATTR.findAll(template)
        .flatMap { it.groupValues[1].replace(PEBBLE_TAG, " ").split(' ') }
        .filter { it.isNotBlank() }
        .toList()

private fun resource(path: String): File = File(checkNotNull(AdminTemplateStyleTest::class.java.classLoader.getResource(path)).toURI())
