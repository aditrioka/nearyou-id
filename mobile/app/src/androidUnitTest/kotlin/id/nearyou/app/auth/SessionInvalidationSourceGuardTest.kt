package id.nearyou.app.auth

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `mobile-auth-signin` § "Ktor HTTP client attaches Bearer token and handles 401 refresh" — scenario "Only the
 * shared auth layer invalidates the session" (#595). Every terminal `401` is invalidated in ONE place: a failed
 * refresh or a retry rejected after a successful one, both inside `auth/TokenRefresher.kt`. A repository,
 * ViewModel or screen that invalidates on its own forks that pattern; #587's appeal-local path was one.
 * Scans every non-test source set under `src/` (flavor ones included: the test-login activities live in
 * `src/dev` / `src/stagingDebug`) for a call, bare or qualified, or a `::invalidate` reference. Comments are
 * stripped so a KDoc naming the call does not trip the scan. A plain JVM test, so it runs in every variant.
 */
class SessionInvalidationSourceGuardTest {
    private val invalidateCall = Regex("""(?<!fun )\binvalidate\s*\(\s*\)|::invalidate\b""")

    @Test
    fun onlyTokenRefresherInvalidatesTheSession() {
        val sources =
            File("src")
                .listFiles()
                .orEmpty()
                .filterNot { it.name.endsWith("Test") }
                .map { File(it, "kotlin") }
                .filter { it.isDirectory }
                .flatMap { dir -> dir.walkTopDown().filter { it.extension == "kt" }.toList() }
        assertTrue(sources.size > 100, "expected the :mobile:app main sources, found ${sources.size}")

        val callers =
            sources
                .filter { file ->
                    val code =
                        file.readText()
                            .replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
                            .replace(Regex("//[^\n]*"), "")
                    invalidateCall.containsMatchIn(code)
                }.map { it.invariantSeparatorsPath.substringAfter("/kotlin/id/nearyou/app/") }

        assertEquals(listOf("auth/TokenRefresher.kt"), callers, "SessionInvalidator.invalidate() call sites")
    }
}
