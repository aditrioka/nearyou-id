package id.nearyou.app.screens.guest

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `mobile-design-system` § "The app shell owns a single Scaffold and window insets", guest part: one
 * Scaffold under `screens/guest/`, and no top bar of the guest screens' own. Comments are stripped first.
 */
class GuestHomeSourceGuardTest {
    private val sources =
        File("src/commonMain/kotlin/id/nearyou/app/screens/guest")
            .listFiles()
            .orEmpty()
            .associate { file ->
                val withoutBlocks = Regex("""/\*[\s\S]*?\*/""").replace(file.readText(), " ")
                file.name to withoutBlocks.lineSequence().joinToString("\n") { it.substringBefore("//") }
            }

    @Test
    fun onlyGuestHomeScreenDeclaresAScaffold() {
        assertEquals(listOf("GuestHomeScreen.kt"), sources.flatMap { (name, text) -> Regex("Scaf" + "fold\\(").findAll(text).map { name } })
        // Material's bars and the app's own one.
        assertEquals(emptySet(), sources.filterValues { it.contains("Top" + "AppBar") || it.contains("NearYouTop" + "Bar") }.keys)
    }
}
