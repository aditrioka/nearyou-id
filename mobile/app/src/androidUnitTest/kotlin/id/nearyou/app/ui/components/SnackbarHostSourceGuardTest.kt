package id.nearyou.app.ui.components

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** Strips block comments (incl. KDoc) then line comments, so a KDoc naming the token cannot trip the scan. */
private fun String.stripComments(): String {
    val noBlock = Regex("""/\*[\s\S]*?\*/""").replace(this, " ")
    return noBlock.lineSequence().joinToString("\n") { it.substringBefore("//") }
}

/**
 * `mobile-design-system` § "Every snackbar is announced by TalkBack and VoiceOver": Material's host is silent on iOS, so
 * only [NearYouSnackbarHost] may use it. `BottomSheetScaffold` brings that host by default, and a `material3.*` import would
 * hide a use from this scan, so both count as one.
 */
class SnackbarHostSourceGuardTest {
    private val sources: File =
        generateSequence(File(System.getProperty("user.dir")).canonicalFile) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() }
            ?.resolve("mobile/app/src")
            ?: error("could not locate the repo root from ${System.getProperty("user.dir")}")

    @Test
    fun onlyTheSharedHost_usesTheMaterialSnackbar() {
        val material = Regex("""\bmaterial3\.((Snackbar(Host)?|BottomSheetScaffold)\b|\*)""")
        val users =
            sources
                .listFiles { dir -> dir.isDirectory && !dir.name.endsWith("Test") }
                .orEmpty()
                .flatMap { it.walkTopDown() }
                .filter { it.extension == "kt" && material.containsMatchIn(it.readText().stripComments()) }
                .map { it.name }
        assertEquals(listOf("NearYouSnackbarHost.kt"), users)
    }
}
