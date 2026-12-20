package id.nearyou.app.ui.components

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Strips block comments (incl. KDoc) then line comments, so a KDoc naming the token cannot trip the scan. */
private fun String.stripComments(): String {
    val noBlock = Regex("""/\*[\s\S]*?\*/""").replace(this, " ")
    return noBlock.lineSequence().joinToString("\n") { it.substringBefore("//") }
}

/**
 * `mobile-design-system` § "A list stays pinned to the top when items are prepended": every list that can
 * prepend routes through the one shared [PinToTopOnPrepend] helper and never re-implements the pin inline.
 */
class PinToTopOnPrependSourceGuardTest {
    private val repoRoot: File =
        generateSequence(File(System.getProperty("user.dir")).canonicalFile) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() }
            ?: error("could not locate the repo root from ${System.getProperty("user.dir")}")

    private fun code(relativePath: String): String {
        val file = File(repoRoot, relativePath)
        assertTrue(file.exists(), "expected source file missing: $relativePath")
        return file.readText().stripComments()
    }

    @Test
    fun prependingLists_callTheSharedHelper_andNeverRequestScrollDirectly() {
        val lists =
            listOf(
                "mobile/app/src/commonMain/kotlin/id/nearyou/app/ui/components/PostFeedList.kt",
                "mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/notifications/NotificationsScreen.kt",
                "mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/chat/ConversationListScreen.kt",
            )
        lists.forEach { path ->
            val source = code(path)
            assertTrue(source.contains("PinToTopOnPrepend("), "$path must pin through PinToTopOnPrepend")
            assertFalse(source.contains("requestScrollToItem"), "$path must not re-implement the pin inline")
        }
    }
}
