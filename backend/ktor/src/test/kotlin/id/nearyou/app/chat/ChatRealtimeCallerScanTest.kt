package id.nearyou.app.chat

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File

/**
 * Source scans for `chat-realtime-broadcast`:
 *  - § Privileged publish path, "Only the send and mark-read routes invoke publish": the realtime client's `publish` is
 *    called only from the send handler and `publishReadReceipt` only from the mark-read handler;
 *  - § ChatRealtimeClient domain interface, "Interface lives in :core:domain": the interface and its three wire types are
 *    declared there and import no vendor package.
 * Tests run from the `backend/ktor` module directory.
 */
class ChatRealtimeCallerScanTest : StringSpec({

    val routesFile = File("src/main/kotlin/id/nearyou/app/chat/ChatRoutes.kt")
    val routes = routesFile.readText()

    /** [text] with comments removed, so KDoc that names a call does not count as one. */
    fun code(text: String): String =
        text
            .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""//[^\n]*"""), "")

    fun handlerBody(
        source: String,
        declaration: String,
    ): String {
        val start = source.indexOf(declaration)
        withClue(declaration) { (start >= 0) shouldBe true }
        // A route handler ends where the next route declaration or the routing block begins.
        val next =
            Regex("""\n\s+(get|post|patch|put|delete)\("/""").find(source, start + declaration.length)?.range?.first
                ?: source.indexOf("\n}\n", start)
        return source.substring(start, next)
    }

    "Only the send and mark-read routes invoke publish" {
        val main = File("src/main/kotlin")
        val sources = main.walkTopDown().filter { it.isFile && it.extension == "kt" }.associateWith { code(it.readText()) }

        // Only DI and the chat routes hold the client at all.
        sources.filterValues { "ChatRealtimeClient" in it }.keys.map { it.name } shouldContainExactlyInAnyOrder
            listOf("Application.kt", "ChatRoutes.kt")

        val routeCode = code(routes)
        // The client methods are each called once, inside their helper.
        Regex("""chatRealtimeClient\.publish\(""").findAll(routeCode).count() shouldBe 1
        Regex("""chatRealtimeClient\.publishReadReceipt\(""").findAll(routeCode).count() shouldBe 1
        sources.filterKeys { it.name != "ChatRoutes.kt" }.values.forEach { it shouldNotContain ".publishReadReceipt(" }

        // Each helper is called once, from its own handler.
        val send = handlerBody(routeCode, """post("/api/v1/chat/{conversation_id}/messages")""")
        val markRead = handlerBody(routeCode, """patch("/api/v1/chat/{conversation_id}/read")""")
        // A call passes the client as its first argument; the declaration names its type (`chatRealtimeClient:`).
        Regex("""\bpublishBroadcast\(\s*chatRealtimeClient\s*,""").findAll(routeCode).count() shouldBe 1
        Regex("""\bpublishReadReceipt\(\s*chatRealtimeClient\s*,""").findAll(routeCode).count() shouldBe 1
        send shouldContain "publishBroadcast(chatRealtimeClient"
        markRead shouldContain "publishReadReceipt("
        markRead shouldNotContain "publishBroadcast("
        send shouldNotContain "publishReadReceipt("
    }

    "Interface lives in :core:domain" {
        val file = File("../../core/domain/src/main/kotlin/id/nearyou/app/core/domain/chat/ChatRealtimeClient.kt")
        val text = file.readText()
        text shouldContain "interface ChatRealtimeClient"
        text shouldContain "data class ChatMessageBroadcast"
        text shouldContain "data class ReadReceiptBroadcast"
        text shouldContain "sealed class PublishResult"
        val imports = text.lines().filter { it.startsWith("import ") }
        imports.filter { line -> listOf("supabase", "io.ktor", "io.github.jan").any { it in line } } shouldBe emptyList()
    }
})
