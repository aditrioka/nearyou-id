package id.nearyou.app.screens.chat

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Strips block comments (incl. KDoc) then line comments — mirrors PostCreationSourceGuardTest. */
private fun String.stripComments(): String {
    val noBlock = Regex("""/\*[\s\S]*?\*/""").replace(this, " ")
    return noBlock.lineSequence().joinToString("\n") { it.substringBefore("//") }
}

/**
 * `profile-send-message` — the `mobile-chat` scenario "The thread ViewModel carries no create-or-return
 * entry": `ChatThreadViewModel` is keyed on an existing conversation id and is never a create-or-return
 * caller (the callers are the other-user profile "Kirim pesan" via `ProfileViewModel`, the post-card send action
 * via `TimelineChatController`, and "Pesan baru" via `NewMessageViewModel`). Guards against
 * the deleted placeholder (`startConversation` / `startedConversationId` / `startOutcome`) creeping back.
 * Not a `*ScreenTest`, so it runs in every variant.
 */
class ChatThreadViewModelSourceGuardTest {
    @Test
    fun chatThreadViewModel_carriesNoCreateOrReturnEntry() {
        val file = File(findRepoRoot(), "mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/chat/ChatThreadViewModel.kt")
        assertTrue(file.exists(), "expected source file missing: ${file.path}")
        val code = file.readText().stripComments()
        for (token in listOf("startConversation", "startedConversationId", "startOutcome", "createOrReturn")) {
            assertFalse(code.contains(token), "ChatThreadViewModel must not declare/call `$token` (profile + card hosts call it)")
        }
    }

    // chat-thread-header-menu § "The header never holds the partner id": the header and the route carry no user id;
    // the only one in the thread's chrome is the one-shot profile target.
    @Test
    fun theHeaderNeverHoldsThePartnerId() {
        val chat = "mobile/app/src/commonMain/kotlin/id/nearyou/app/screens"
        val state = File(findRepoRoot(), "$chat/chat/ChatThreadUiState.kt").readText().stripComments()
        val nav = File(findRepoRoot(), "$chat/routing/NavKeys.kt").readText().stripComments()

        fun properties(
            code: String,
            type: String,
        ): List<String> {
            val body = code.substringAfter("data class $type(").substringBefore(")")
            return Regex("""val (\w+)""").findAll(body).map { it.groupValues[1] }.toList()
        }
        val idLike = Regex("(?i)(^id$|Id$|uuid)")
        assertTrue(properties(state, "ThreadHeader").isNotEmpty())
        assertTrue(properties(nav, "ChatThreadRoute").isNotEmpty())
        for (type in listOf("ThreadHeader" to state, "ChatThreadRoute" to nav)) {
            val ids = properties(type.second, type.first).filter { idLike.containsMatchIn(it) && it != "conversationId" }
            assertTrue(ids.isEmpty(), "${type.first} must not hold a user id: $ids")
        }
        val chromeIds = properties(state, "ThreadChrome").filter { idLike.containsMatchIn(it) }
        assertEquals(listOf("openProfileUserId"), chromeIds)
    }

    private fun findRepoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir")).canonicalFile
        while (dir != null && !File(dir, "settings.gradle.kts").exists()) {
            dir = dir.parentFile
        }
        return dir ?: error("could not locate the repo root (settings.gradle.kts) from ${System.getProperty("user.dir")}")
    }
}
