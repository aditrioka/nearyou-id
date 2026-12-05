package id.nearyou.lint.detekt

import io.gitlab.arturbosch.detekt.api.CodeSmell
import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.api.Debt
import io.gitlab.arturbosch.detekt.api.Entity
import io.gitlab.arturbosch.detekt.api.Issue
import io.gitlab.arturbosch.detekt.api.Rule
import io.gitlab.arturbosch.detekt.api.Severity
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtReferenceExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType

/**
 * Forbids direct reads of the client-IP headers outside the canonical
 * `ClientIpExtractor`.
 *
 * Per the project critical-invariant in
 * [`CLAUDE.md`](../../../../../../../../CLAUDE.md) and
 * [`openspec/project.md`](../../../../../../../../openspec/project.md): client IP
 * MUST be read via the `clientIp` request-context value, which the extractor resolves
 * through its ladder (`CF-Connecting-IP` only behind the origin-secret gate, then the
 * rightmost `X-Forwarded-For` hop). A direct read of either header skips that gate
 * and lets a client choose its own IP.
 *
 * The rule fires on:
 *  - Kotlin string literals containing `X-Forwarded-For` or `CF-Connecting-IP` — the
 *    grep-level shape catches `request.headers["X-Forwarded-For"]`,
 *    `call.request.header("CF-Connecting-IP")` and `headers.get(...)` uniformly;
 *  - references to `HttpHeaders.XForwardedFor`, and to Ktor's `XForwardedHeaders` /
 *    `ForwardedHeaders` plugins, which rewrite `origin.remoteAddress` from the
 *    client-written `X-Forwarded-For` / RFC 7239 `Forwarded` header (#530). Plain
 *    import lines are skipped so one use reports once; an aliased import is reported
 *    itself, since uses of the alias carry another name.
 *
 * ## Allow-list
 *
 *  - `ClientIpExtractor.kt` (the canonical extractor) — exact filename match.
 *  - Synthetic in-memory test files (filename `Test.kt` from detekt-test's
 *    `lint(String)` overload) are NOT exempt — tests that exercise the rule
 *    naturally land at the `Test.kt` virtual path, but they always pass code
 *    fixtures that should fire OR not fire on their own merits; only the
 *    canonical extractor source path is structurally safe to bypass.
 */
class RawXForwardedForRule(config: Config = Config.empty) : Rule(config) {
    override val issue: Issue =
        Issue(
            id = RULE_ID,
            severity = Severity.Defect,
            description =
                "Direct reads of the `X-Forwarded-For` / `CF-Connecting-IP` headers (and the " +
                    "Ktor forwarded-headers plugins) are forbidden. Use `call.clientIp` " +
                    "(populated by the `ClientIpExtractor` Ktor plugin) instead. " +
                    "See docs/05-Implementation.md § Client IP Extraction.",
            debt = Debt.TEN_MINS,
        )

    override fun visitStringTemplateExpression(expression: KtStringTemplateExpression) {
        super.visitStringTemplateExpression(expression)
        val file: KtFile = expression.containingKtFile
        if (isExtractorFile(file)) return
        if (!HEADER_PATTERN.containsMatchIn(expression.text)) return
        report(CodeSmell(issue, Entity.from(expression), issue.description))
    }

    override fun visitReferenceExpression(expression: KtReferenceExpression) {
        super.visitReferenceExpression(expression)
        if (expression !is KtNameReferenceExpression) return
        if (expression.getReferencedName() !in FORBIDDEN_NAMES) return
        if (expression.getParentOfType<KtImportDirective>(strict = true) != null) return
        if (isExtractorFile(expression.containingKtFile)) return
        report(CodeSmell(issue, Entity.from(expression), issue.description))
    }

    override fun visitImportDirective(importDirective: KtImportDirective) {
        super.visitImportDirective(importDirective)
        if (importDirective.aliasName == null) return
        if (importDirective.importedFqName?.shortName()?.asString() !in FORBIDDEN_NAMES) return
        if (isExtractorFile(importDirective.containingKtFile)) return
        report(CodeSmell(issue, Entity.from(importDirective), issue.description))
    }

    private fun isExtractorFile(file: KtFile): Boolean {
        val normalized = file.virtualFilePath.replace('\\', '/')
        val baseName = normalized.substringAfterLast('/')
        return baseName == EXTRACTOR_FILE_NAME
    }

    companion object {
        const val RULE_ID: String = "RawXForwardedForRule"
        const val EXTRACTOR_FILE_NAME: String = "ClientIpExtractor.kt"

        // Case-insensitive — header names are case-insensitive per HTTP RFC, and
        // both `X-Forwarded-For` and `x-forwarded-for` appear in the wild.
        private val HEADER_PATTERN: Regex = Regex("""X-Forwarded-For|CF-Connecting-IP""", RegexOption.IGNORE_CASE)

        // `HttpHeaders.XForwardedFor` and the Ktor forwarded-headers plugins.
        private val FORBIDDEN_NAMES: Set<String> = setOf("XForwardedFor", "XForwardedHeaders", "ForwardedHeaders")
    }
}
