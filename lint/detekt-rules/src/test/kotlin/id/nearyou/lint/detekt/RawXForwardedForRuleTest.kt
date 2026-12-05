package id.nearyou.lint.detekt

import io.gitlab.arturbosch.detekt.test.lint
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.string.shouldContain
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText

class RawXForwardedForRuleTest : StringSpec({

    val rule = RawXForwardedForRule()

    "header read with X-Forwarded-For literal fires" {
        val code =
            """
            package id.nearyou.app.somefeature

            class Handler {
                fun ip(): String? = "X-Forwarded-For".let { null }
            }
            """.trimIndent()
        rule.lint(code) shouldHaveSize 1
    }

    "case-insensitive match fires on lowercase x-forwarded-for" {
        val code =
            """
            package id.nearyou.app.something

            val raw = "x-forwarded-for"
            """.trimIndent()
        rule.lint(code) shouldHaveSize 1
    }

    "ClientIpExtractor.kt is allow-listed" {
        val dir = Files.createTempDirectory("xff-rule-extractor")
        val path = dir.resolve("ClientIpExtractor.kt")
        path.writeText(
            """
            package id.nearyou.app.common

            fun resolve() = "X-Forwarded-For"
            """.trimIndent(),
        )
        try {
            rule.lint(path).shouldBeEmpty()
        } finally {
            cleanupDir(dir)
        }
    }

    "consumer file outside ClientIpExtractor.kt fails" {
        val dir = Files.createTempDirectory("xff-rule-consumer")
        val path = dir.resolve("OtherHandler.kt")
        path.writeText(
            """
            package id.nearyou.app.consumer

            fun look() = "X-Forwarded-For"
            """.trimIndent(),
        )
        try {
            rule.lint(path) shouldHaveSize 1
        } finally {
            cleanupDir(dir)
        }
    }

    "header read with CF-Connecting-IP literal fires (it would skip the origin-secret gate)" {
        val code =
            """
            package id.nearyou.app.somefeature

            fun ip(headers: Map<String, String>): String? = headers["cf-connecting-ip"]
            """.trimIndent()
        rule.lint(code) shouldHaveSize 1
    }

    "HttpHeaders.XForwardedFor reference fires" {
        val code =
            """
            package id.nearyou.app.somefeature

            object HttpHeaders { const val XForwardedFor = "x" }

            fun name(): String = HttpHeaders.XForwardedFor
            """.trimIndent()
        // The declaration name is not a reference; only the read fires.
        rule.lint(code) shouldHaveSize 1
    }

    "installing a forwarded-headers plugin fires once, not on its import" {
        val code =
            """
            package id.nearyou.app.somefeature

            import io.ktor.server.plugins.forwardedheaders.XForwardedHeaders

            fun install(plugin: Any) = Unit

            fun wire() = install(XForwardedHeaders)
            """.trimIndent()
        rule.lint(code) shouldHaveSize 1
    }

    "ForwardedHeaders (RFC 7239) plugin reference fires" {
        val code =
            """
            package id.nearyou.app.somefeature

            import io.ktor.server.plugins.forwardedheaders.ForwardedHeaders

            fun install(plugin: Any) = Unit

            fun wire() = install(ForwardedHeaders)
            """.trimIndent()
        rule.lint(code) shouldHaveSize 1
    }

    "an aliased import of a forwarded-headers plugin is reported at the import" {
        val code =
            """
            package id.nearyou.app.somefeature

            import io.ktor.server.plugins.forwardedheaders.XForwardedHeaders as Xfh

            fun install(plugin: Any) = Unit

            fun wire() = install(Xfh)
            """.trimIndent()
        rule.lint(code) shouldHaveSize 1
    }

    "the finding points at call.clientIp and docs/05 § Client IP Extraction" {
        val message =
            rule.lint(
                """
                package id.nearyou.app.somefeature

                val raw = "CF-Connecting-IP"
                """.trimIndent(),
            ).single().message
        message shouldContain "call.clientIp"
        message shouldContain "ClientIpExtractor"
        message shouldContain "§ Client IP Extraction"
    }

    "ClientIpExtractor.kt may read CF-Connecting-IP" {
        val dir = Files.createTempDirectory("xff-rule-extractor-cf")
        val path = dir.resolve("ClientIpExtractor.kt")
        path.writeText(
            """
            package id.nearyou.app.common

            private const val CF_CONNECTING_IP = "CF-Connecting-IP"
            """.trimIndent(),
        )
        try {
            rule.lint(path).shouldBeEmpty()
        } finally {
            cleanupDir(dir)
        }
    }

    "unrelated string does not fire" {
        val code =
            """
            package id.nearyou.app.something

            val msg = "Forwarded message"
            """.trimIndent()
        rule.lint(code).shouldBeEmpty()
    }
})

private fun cleanupDir(dir: Path) {
    Files.walk(dir).sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
}
