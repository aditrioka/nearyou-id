package id.nearyou.app.chat

import id.nearyou.app.TestDb
import id.nearyou.app.auth.configureUserJwt
import id.nearyou.app.auth.jwt.JwtIssuer
import id.nearyou.app.auth.jwt.RsaKeyLoader
import id.nearyou.app.auth.jwt.TestKeys
import id.nearyou.app.config.StubRemoteConfig
import id.nearyou.app.core.domain.ratelimit.InMemoryRateLimiter
import id.nearyou.app.guard.ContentLengthGuard
import id.nearyou.app.infra.repo.JdbcUserRepository
import id.nearyou.app.infra.supabase.realtime.NoopChatRealtimeClient
import id.nearyou.app.moderation.TestModerationFixtures
import id.nearyou.app.notifications.NoopNotificationDispatcher
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.sql.Date
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * `chat-list-preview-search`: the item-level `last_message`, the `q` filter and the creator-only empty conversation on
 * `GET /api/v1/conversations` (+ by-id). One test per spec scenario in `chat-conversations` § "Conversation last-message
 * preview", § "Conversation search by partner name" and the scenarios this change adds to the two endpoint requirements.
 */
@Tags("database")
class ChatListPreviewSearchRouteTest : StringSpec({

    val dataSource = autoClose(TestDb.runtimePool())
    val keys = RsaKeyLoader(TestKeys.freshEncodedPemPrivateKey(), kid = "test-chat-preview")
    val jwtIssuer = JwtIssuer(keys)
    val users = JdbcUserRepository(dataSource)
    val repository = ChatRepository(dataSource)
    val service =
        ChatService(
            repository = repository,
            notifications = NoopUnreadEmitter,
            dispatcher = NoopNotificationDispatcher(),
            rateLimiter = InMemoryRateLimiter(),
            remoteConfig = StubRemoteConfig(),
            textModerator = TestModerationFixtures.ALLOW_ONLY_MODERATOR,
            moderationQueue = TestModerationFixtures.SHARED_QUEUE_REPO,
        )
    val contentGuard = ContentLengthGuard(mapOf(CHAT_CONTENT_KEY to 2000))
    val adminIds = mutableListOf<UUID>()
    val t0 = Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MICROS)

    fun seedUser(
        displayName: String = "Preview Tester",
        usernamePrefix: String = "cp_",
        shadowBanned: Boolean = false,
    ): Pair<UUID, String> {
        val id = UUID.randomUUID()
        val short = id.toString().replace("-", "").take(8)
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO users (id, username, display_name, date_of_birth, invite_code_prefix, is_shadow_banned)
                VALUES (?, ?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setString(2, "$usernamePrefix$short")
                ps.setString(3, displayName)
                ps.setDate(4, Date.valueOf(LocalDate.of(1990, 1, 1)))
                ps.setString(5, "p${short.take(7)}")
                ps.setBoolean(6, shadowBanned)
                ps.executeUpdate()
            }
        }
        return id to jwtIssuer.issueAccessToken(id, tokenVersion = 0)
    }

    fun conv(
        creator: UUID,
        other: UUID,
    ): UUID = repository.findOrCreate1to1(creator, other).conversation.id

    // Moves last_message_at like a real send does.
    fun message(
        conversationId: UUID,
        senderId: UUID,
        content: String?,
        at: Instant,
        snapshot: String? = null,
        id: UUID = UUID.randomUUID(),
    ): UUID {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "INSERT INTO chat_messages (id, conversation_id, sender_id, content, embedded_post_snapshot, created_at) " +
                    "VALUES (?, ?, ?, ?, ?::jsonb, ?)",
            ).use { ps ->
                ps.setObject(1, id)
                ps.setObject(2, conversationId)
                ps.setObject(3, senderId)
                ps.setString(4, content)
                ps.setString(5, snapshot)
                ps.setTimestamp(6, Timestamp.from(at))
                ps.executeUpdate()
            }
            conn.prepareStatement("UPDATE conversations SET last_message_at = GREATEST(last_message_at, ?) WHERE id = ?").use { ps ->
                ps.setTimestamp(1, Timestamp.from(at))
                ps.setObject(2, conversationId)
                ps.executeUpdate()
            }
        }
        return id
    }

    fun block(
        blockerId: UUID,
        blockedId: UUID,
    ) {
        dataSource.connection.use { conn ->
            conn.prepareStatement("INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?)").use { ps ->
                ps.setObject(1, blockerId)
                ps.setObject(2, blockedId)
                ps.executeUpdate()
            }
        }
    }

    // chat_messages.redacted_by is an FK to admin_users: a throwaway admin per redaction, deleted in cleanup.
    fun redact(messageId: UUID) {
        val adminId = UUID.randomUUID()
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO admin_users (id, email, display_name, password_hash, role)
                VALUES (?, ?, 'Preview Redactor', 'argon2id-placeholder', 'moderator')
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, adminId)
                ps.setString(2, "preview-redact-$adminId@test.local")
                ps.executeUpdate()
            }
            conn.prepareStatement(
                "UPDATE chat_messages SET redacted_at = NOW(), redacted_by = ?, redaction_reason = 'reason-marker' WHERE id = ?",
            ).use { ps ->
                ps.setObject(1, adminId)
                ps.setObject(2, messageId)
                ps.executeUpdate()
            }
        }
        adminIds += adminId
    }

    fun cleanup(vararg userIds: UUID) {
        dataSource.connection.use { conn ->
            val ids = conn.createArrayOf("uuid", userIds.toList().toTypedArray())
            conn.prepareStatement("DELETE FROM user_blocks WHERE blocker_id = ANY(?) OR blocked_id = ANY(?)").use { ps ->
                ps.setArray(1, ids)
                ps.setArray(2, ids)
                ps.executeUpdate()
            }
            // Conversations cascade to participants + messages.
            conn.prepareStatement(
                """
                DELETE FROM conversations c
                 WHERE c.created_by = ANY(?)
                    OR EXISTS (SELECT 1 FROM conversation_participants cp WHERE cp.conversation_id = c.id AND cp.user_id = ANY(?))
                """.trimIndent(),
            ).use { ps ->
                ps.setArray(1, ids)
                ps.setArray(2, ids)
                ps.executeUpdate()
            }
            if (adminIds.isNotEmpty()) {
                conn.prepareStatement("DELETE FROM admin_users WHERE id = ANY(?)").use { ps ->
                    ps.setArray(1, conn.createArrayOf("uuid", adminIds.toTypedArray()))
                    ps.executeUpdate()
                }
                adminIds.clear()
            }
            conn.prepareStatement("DELETE FROM users WHERE id = ANY(?)").use { ps ->
                ps.setArray(1, ids)
                ps.executeUpdate()
            }
        }
    }

    suspend fun withChat(test: suspend ApplicationTestBuilder.() -> Unit) {
        testApplication {
            application {
                install(ContentNegotiation) {
                    json(
                        Json {
                            ignoreUnknownKeys = true
                            explicitNulls = false
                        },
                    )
                }
                install(Authentication) { configureUserJwt(keys, users, Instant::now) }
                chatRoutes(service, contentGuard, NoopChatRealtimeClient())
            }
            test()
        }
    }

    suspend fun ApplicationTestBuilder.list(
        token: String,
        vararg params: Pair<String, String>,
    ): HttpResponse =
        client.get("/api/v1/conversations") {
            header(HttpHeaders.Authorization, "Bearer $token")
            params.forEach { (key, value) -> parameter(key, value) }
        }

    suspend fun ApplicationTestBuilder.byId(
        token: String,
        conversationId: UUID,
    ): HttpResponse = client.get("/api/v1/conversations/$conversationId") { header(HttpHeaders.Authorization, "Bearer $token") }

    suspend fun HttpResponse.items(): List<JsonObject> =
        Json.parseToJsonElement(bodyAsText()).jsonObject["conversations"]!!.jsonArray.map { it.jsonObject }

    fun JsonObject.conversationId(): UUID = UUID.fromString(this["conversation"]!!.jsonObject["id"]!!.jsonPrimitive.content)

    fun JsonObject.lastMessage(): JsonObject? = this["last_message"]?.jsonObject

    fun JsonObject.text(key: String): String? = this[key]?.jsonPrimitive?.content

    fun JsonObject.flag(key: String): Boolean = this[key]!!.jsonPrimitive.boolean

    suspend fun ApplicationTestBuilder.search(
        token: String,
        q: String,
    ): List<UUID> = list(token, "q" to q).items().map { it.conversationId() }

    suspend fun ApplicationTestBuilder.pageThrough(
        token: String,
        vararg params: Pair<String, String>,
    ): List<UUID> {
        val seen = mutableListOf<UUID>()
        var cursor: String? = null
        do {
            val page = list(token, *params, *listOfNotNull(cursor?.let { "cursor" to it }).toTypedArray())
            page.status shouldBe HttpStatusCode.OK
            seen += page.items().map { it.conversationId() }
            cursor = Json.parseToJsonElement(page.bodyAsText()).jsonObject["next_cursor"]?.jsonPrimitive?.content
            check(seen.size <= 100) { "the cursor does not advance: $seen" }
        } while (cursor != null)
        return seen
    }

    // ---- § Conversation last-message preview ------------------------------------------

    "the partner's newest message is the preview" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        try {
            val x = conv(a, b)
            message(x, a, "Halo", t0)
            message(x, b, "Nanti aku kabari", t0.plusSeconds(5))
            withChat {
                val preview = list(tokA).items().single().lastMessage()!!
                preview.keys shouldBe setOf("content", "created_at", "is_own", "is_redacted")
                preview.text("content") shouldBe "Nanti aku kabari"
                Instant.parse(preview.text("created_at")!!) shouldBe t0.plusSeconds(5)
                preview.flag("is_own") shouldBe false
                preview.flag("is_redacted") shouldBe false
            }
        } finally {
            cleanup(a, b)
        }
    }

    "the caller's own newest message is marked as own, for that caller only" {
        val (a, tokA) = seedUser()
        val (b, tokB) = seedUser()
        try {
            val x = conv(a, b)
            message(x, b, "Halo", t0)
            message(x, a, "Oke", t0.plusSeconds(5))
            withChat {
                val forA = list(tokA).items().single().lastMessage()!!
                val forB = list(tokB).items().single().lastMessage()!!
                forA.text("content") shouldBe "Oke"
                forA.flag("is_own") shouldBe true
                forB.text("content") shouldBe "Oke"
                forB.flag("is_own") shouldBe false
            }
        } finally {
            cleanup(a, b)
        }
    }

    "two messages with the same timestamp follow the thread order" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        try {
            val x = conv(a, b)
            // The lower id is inserted first: without the id tiebreak the index returns ties in insertion order.
            message(x, b, "id rendah", t0, id = UUID.fromString("00000000-0000-4000-8000-${x.toString().takeLast(12)}"))
            message(x, b, "id tinggi", t0, id = UUID.fromString("ffffffff-0000-4000-8000-${x.toString().takeLast(12)}"))
            withChat {
                val thread = client.get("/api/v1/chat/$x/messages") { header(HttpHeaders.Authorization, "Bearer $tokA") }
                val first = Json.parseToJsonElement(thread.bodyAsText()).jsonObject["messages"]!!.jsonArray.first().jsonObject
                first.text("content") shouldBe "id tinggi"
                list(tokA).items().single().lastMessage()!!.text("content") shouldBe "id tinggi"
            }
        } finally {
            cleanup(a, b)
        }
    }

    "a long message is cut to 100 characters without splitting an emoji" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        try {
            val x = conv(a, b)
            message(x, b, "x".repeat(99) + "\uD83D\uDE00" + "y".repeat(50), t0)
            withChat {
                list(tokA).items().single().lastMessage()!!.text("content") shouldBe "x".repeat(99) + "\uD83D\uDE00"
            }
        } finally {
            cleanup(a, b)
        }
    }

    "a redacted newest message hides its text and the reason" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        try {
            val x = conv(a, b)
            message(x, a, "Halo", t0)
            redact(message(x, b, "teks-terhapus", t0.plusSeconds(5)))
            withChat {
                for (response in listOf(list(tokA), byId(tokA, x))) {
                    val body = response.bodyAsText()
                    body shouldNotContain "teks-terhapus"
                    body shouldNotContain "redaction_reason"
                    body shouldNotContain "reason-marker"
                }
                val preview = list(tokA).items().single().lastMessage()!!
                preview.flag("is_redacted") shouldBe true
                preview.containsKey("content") shouldBe false
            }
        } finally {
            cleanup(a, b)
        }
    }

    "a shared post without text has no content and no snapshot" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        try {
            val x = conv(a, b)
            message(x, b, content = null, at = t0, snapshot = """{"content":"isi-postingan","authorUsername":"penulis-asli"}""")
            withChat {
                val response = list(tokA)
                val preview = response.items().single().lastMessage()!!
                preview.flag("is_redacted") shouldBe false
                preview.containsKey("content") shouldBe false
                response.bodyAsText() shouldNotContain "isi-postingan"
                response.bodyAsText() shouldNotContain "penulis-asli"
            }
        } finally {
            cleanup(a, b)
        }
    }

    "a shadow-banned partner's messages never become the preview" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser(shadowBanned = true)
        try {
            val x = conv(a, b)
            message(x, a, "Halo", t0)
            message(x, b, "Balas dong", t0.plusSeconds(5))
            withChat {
                val response = list(tokA)
                val preview = response.items().single().lastMessage()!!
                preview.text("content") shouldBe "Halo"
                Instant.parse(preview.text("created_at")!!) shouldBe t0
                response.bodyAsText() shouldNotContain "Balas dong"
            }
        } finally {
            cleanup(a, b)
        }
    }

    "a conversation with only hidden messages is listed without a preview" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser(shadowBanned = true)
        try {
            val x = conv(b, a)
            message(x, b, "Balas dong", t0)
            withChat {
                val item = list(tokA).items().single()
                item.conversationId() shouldBe x
                item["partner"]!!.jsonObject.text("username") shouldBe "akun_dihapus"
                item.containsKey("last_message") shouldBe false
            }
        } finally {
            cleanup(a, b)
        }
    }

    "a shadow-banned caller sees their own messages in the preview" {
        val (a, tokA) = seedUser(shadowBanned = true)
        val (b, _) = seedUser()
        try {
            val x = conv(a, b)
            message(x, b, "Halo", t0)
            message(x, a, "Pesanku", t0.plusSeconds(5))
            withChat {
                val preview = list(tokA).items().single().lastMessage()!!
                preview.text("content") shouldBe "Pesanku"
                preview.flag("is_own") shouldBe true
            }
        } finally {
            cleanup(a, b)
        }
    }

    "a block in either direction keeps the preview with a zero unread count" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        val (c, _) = seedUser()
        try {
            message(conv(a, b), b, "Halo", t0)
            message(conv(a, c), c, "Halo", t0.plusSeconds(1))
            block(a, b)
            block(c, a)
            withChat {
                val items = list(tokA).items()
                items.size shouldBe 2
                items.forEach {
                    it.lastMessage()!!.text("content") shouldBe "Halo"
                    it["unread_count"]!!.jsonPrimitive.int shouldBe 0
                }
            }
        } finally {
            cleanup(a, b, c)
        }
    }

    "an empty conversation has no preview" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        try {
            conv(a, b)
            withChat { list(tokA).items().single().containsKey("last_message") shouldBe false }
        } finally {
            cleanup(a, b)
        }
    }

    "a page of rows takes one statement" {
        val (a, _) = seedUser()
        val partners = List(5) { seedUser().first }
        try {
            partners.forEachIndexed { i, p -> message(conv(a, p), p, "pesan $i", t0.plusSeconds(i.toLong())) }
            val counting = CountingDataSource(dataSource)
            val rows = ChatRepository(counting).listMyConversations(a, cursor = null, limit = 50, query = "cp_")
            counting.statements.get() shouldBe 1
            rows.map { it.lastMessage?.content } shouldContainExactly listOf("pesan 4", "pesan 3", "pesan 2", "pesan 1", "pesan 0")
        } finally {
            cleanup(a, *partners.toTypedArray())
        }
    }

    "the preview read uses the conversation index and runs above the page's LIMIT" {
        // The statement the list endpoint really sends, not a copy of it. Captured first: the DROP below locks the table.
        val counting = CountingDataSource(dataSource)
        ChatRepository(counting).listMyConversations(UUID.randomUUID(), cursor = null, limit = 51)
        // On a near-empty table the planner may cost the sender index lower; drop that competitor inside the rolled-back
        // txn (owner-only DDL, so the migrator role), as the unread EXPLAIN test does.
        TestDb.migratorConnection().use { conn ->
            conn.autoCommit = false
            try {
                conn.createStatement().use {
                    it.execute("SET LOCAL enable_seqscan = off")
                    it.execute("DROP INDEX chat_messages_sender_idx")
                }
                val plan = mutableListOf<String>()
                conn.prepareStatement("EXPLAIN (COSTS OFF) ${counting.sql.single()}").use { ps ->
                    ps.setObject(1, UUID.randomUUID())
                    ps.setObject(2, UUID.randomUUID())
                    ps.setInt(3, 51)
                    ps.executeQuery().use { rs -> while (rs.next()) plan += rs.getString(1) }
                }
                withClue(plan.joinToString("\n")) {
                    // The page's Limit is the first input of the outer join; the preview read is the second one, after it.
                    val pageSort = plan.indexOfFirst { it.contains("Sort Key: c.last_message_at") }
                    val previewSort = plan.indexOfFirst { it.contains("Sort Key: cm.created_at") }
                    val indent = { i: Int -> plan[i].takeWhile { it == ' ' }.length }
                    (pageSort in 0 until previewSort) shouldBe true
                    (indent(previewSort) <= indent(pageSort)) shouldBe true
                    val previewRead = plan.drop(previewSort)
                    previewRead.any { it.contains("chat_messages_conv_idx") } shouldBe true
                    previewRead.any { it.contains("Index Cond: (conversation_id = ") } shouldBe true
                }
            } finally {
                conn.rollback()
                conn.autoCommit = true
            }
        }
    }

    // ---- § Get-conversation-by-id endpoint --------------------------------------------

    "the by-id read carries the same last message as the list" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        try {
            val x = conv(a, b)
            message(x, b, "Halo", t0)
            withChat {
                val single = Json.parseToJsonElement(byId(tokA, x).bodyAsText()).jsonObject
                single.lastMessage()!!.text("content") shouldBe "Halo"
                single.lastMessage() shouldBe list(tokA).items().single().lastMessage()
            }
        } finally {
            cleanup(a, b)
        }
    }

    "the other participant can read an empty conversation by id" {
        val (a, _) = seedUser()
        val (b, tokB) = seedUser()
        try {
            val x = conv(a, b)
            withChat {
                val response = byId(tokB, x)
                response.status shouldBe HttpStatusCode.OK
                Json.parseToJsonElement(response.bodyAsText()).jsonObject.containsKey("last_message") shouldBe false
            }
        } finally {
            cleanup(a, b)
        }
    }

    // ---- § List-conversations endpoint: empty conversations (#489) ----------------------

    "an empty conversation is listed only for its creator" {
        val (a, tokA) = seedUser()
        val (b, tokB) = seedUser()
        try {
            val x = conv(a, b)
            withChat {
                list(tokA).items().map { it.conversationId() } shouldContainExactly listOf(x)
                list(tokB).items().shouldBeEmpty()
            }
        } finally {
            cleanup(a, b)
        }
    }

    "the first message lists the conversation for the other participant" {
        val (a, tokA) = seedUser()
        val (b, tokB) = seedUser()
        try {
            val x = conv(a, b)
            withChat {
                list(tokB).items().shouldBeEmpty()
                client.post("/api/v1/chat/$x/messages") {
                    header(HttpHeaders.Authorization, "Bearer $tokA")
                    contentType(ContentType.Application.Json)
                    setBody("""{"content":"Halo"}""")
                }.status shouldBe HttpStatusCode.Created
                val item = list(tokB).items().single()
                item.conversationId() shouldBe x
                item.lastMessage()!!.text("content") shouldBe "Halo"
            }
        } finally {
            cleanup(a, b)
        }
    }

    "hidden empty conversations do not break paging" {
        val (a, tokA) = seedUser()
        val partners = List(8) { seedUser().first }
        try {
            val withMessages = partners.take(3).mapIndexed { i, p -> conv(a, p).also { message(it, p, "m$i", t0.plusSeconds(i.toLong())) } }
            // Three own empties, so a page also starts from a cursor inside the NULL tail.
            val ownEmpty = partners.subList(3, 6).map { conv(a, it) }
            partners.drop(6).forEach { conv(it, a) }
            withChat { pageThrough(tokA, "limit" to "2") shouldContainExactly withMessages.reversed() + ownEmpty.reversed() }
        } finally {
            cleanup(a, *partners.toTypedArray())
        }
    }

    // ---- § Conversation search by partner name ----------------------------------------

    "a search does not show an empty conversation that the other person opened" {
        val (a, tokA) = seedUser()
        val (rina, _) = seedUser("Rina Kusuma")
        try {
            conv(rina, a)
            withChat { search(tokA, "rina").shouldBeEmpty() }
        } finally {
            cleanup(a, rina)
        }
    }

    "a partner is found by part of the display name or username, in any case, with or without the at sign" {
        val (a, tokA) = seedUser()
        val (rina, _) = seedUser("Rina Kusuma", "rina_jkt")
        val (budi, _) = seedUser("Budi Santoso", "budi.s")
        try {
            val withRina = conv(a, rina)
            val withBudi = conv(a, budi)
            withChat {
                search(tokA, "kusu") shouldContainExactly listOf(withRina)
                search(tokA, "BUDI.") shouldContainExactly listOf(withBudi)
                search(tokA, "@budi") shouldContainExactly listOf(withBudi)
                search(tokA, "  rina  ") shouldContainExactly listOf(withRina)
            }
        } finally {
            cleanup(a, rina, budi)
        }
    }

    "wildcard characters are literal" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser(usernamePrefix = "rina_jkt")
        val (c, _) = seedUser(usernamePrefix = "rinaxjkt")
        try {
            val withB = conv(a, b)
            conv(a, c)
            withChat {
                search(tokA, "rina_j") shouldContainExactly listOf(withB)
                search(tokA, "%").shouldBeEmpty()
                search(tokA, "\\").shouldBeEmpty()
                // Full-width forms: NFKC turns them into the ASCII characters before the match.
                search(tokA, "\uFF52\uFF49\uFF4E\uFF41\uFF3F\uFF4A") shouldContainExactly listOf(withB)
                search(tokA, "\uFF05").shouldBeEmpty()
            }
        } finally {
            cleanup(a, b, c)
        }
    }

    "a hidden partner cannot be found by the real name or by the placeholder" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser("Rina Kusuma", "rina_jkt", shadowBanned = true)
        try {
            message(conv(a, b), a, "Halo", t0)
            withChat {
                list(tokA).items().size shouldBe 1
                listOf("rina", "kusuma", "akun", "Dihapus").forEach { q -> withClue(q) { search(tokA, q).shouldBeEmpty() } }
            }
        } finally {
            cleanup(a, b)
        }
    }

    "another person's conversations are never returned" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser("Budi Santoso")
        val (c, _) = seedUser("Citra")
        try {
            message(conv(b, c), b, "Halo", t0)
            withChat {
                search(tokA, "budi").shouldBeEmpty()
                search(tokA, "citra").shouldBeEmpty()
            }
        } finally {
            cleanup(a, b, c)
        }
    }

    "message text is not searched" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser("Budi Santoso")
        try {
            message(conv(a, b), b, "ketemu di stasiun", t0)
            withChat { search(tokA, "stasiun").shouldBeEmpty() }
        } finally {
            cleanup(a, b)
        }
    }

    "a blocked partner can still be found, in either direction" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser("Budi Satu")
        val (c, _) = seedUser("Budi Dua")
        try {
            val withB = conv(a, b)
            val withC = conv(a, c)
            block(a, b)
            block(c, a)
            withChat { search(tokA, "budi") shouldContainExactlyInAnyOrder listOf(withB, withC) }
        } finally {
            cleanup(a, b, c)
        }
    }

    "a blank query returns the full list" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        val (c, _) = seedUser()
        // A hidden partner has no searchable name, so a blank query applied as a filter would drop this row.
        val (hidden, _) = seedUser(shadowBanned = true)
        try {
            message(conv(a, b), b, "Halo", t0)
            message(conv(a, hidden), a, "Hai", t0)
            conv(a, c)
            withChat {
                list(tokA).items().size shouldBe 3
                val full = list(tokA).bodyAsText()
                listOf("", "  ", "@", " @ ").forEach { q -> withClue("[$q]") { list(tokA, "q" to q).bodyAsText() shouldBe full } }
            }
        } finally {
            cleanup(a, b, c, hidden)
        }
    }

    "a query over 60 characters is rejected and one of 60 is accepted" {
        val (a, tokA) = seedUser()
        try {
            withChat {
                val tooLong = list(tokA, "q" to "x".repeat(61))
                tooLong.status shouldBe HttpStatusCode.BadRequest
                Json.parseToJsonElement(tooLong.bodyAsText()).jsonObject["error"]!!.jsonObject.text("code") shouldBe "invalid_request"
                list(tokA, "q" to "x".repeat(60)).status shouldBe HttpStatusCode.OK
                // Characters, not UTF-16 units: 60 emoji are 120 units.
                list(tokA, "q" to "\uD83D\uDE00".repeat(60)).status shouldBe HttpStatusCode.OK
            }
        } finally {
            cleanup(a)
        }
    }

    "a NUL character does not break the read" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser("Budi Santoso")
        try {
            val withB = conv(a, b)
            withChat {
                val response = list(tokA, "q" to "bu\u0000di")
                response.status shouldBe HttpStatusCode.OK
                response.items().map { it.conversationId() } shouldContainExactly listOf(withB)
            }
        } finally {
            cleanup(a, b)
        }
    }

    "a search pages with the cursor, through messaged and empty conversations" {
        val (a, tokA) = seedUser()
        // One match is by username only.
        val matching = List(4) { seedUser("Sari $it").first } + seedUser("Dewi", "sari_jkt").first
        val others = List(3) { seedUser("Orang $it").first }
        try {
            // Matches and non-matches alternate; the last match has no message, so the cursor crosses into the NULL tail.
            val messaged =
                (0 until 4).map { i ->
                    others.getOrNull(i)?.let { o -> message(conv(a, o), o, "lain $i", t0.plusSeconds(i * 10L)) }
                    conv(a, matching[i]).also { message(it, matching[i], "pesan $i", t0.plusSeconds(i * 10L + 5)) }
                }
            val empty = conv(a, matching[4])
            withChat { pageThrough(tokA, "q" to "sari", "limit" to "2") shouldContainExactly messaged.reversed() + empty }
        } finally {
            cleanup(a, *matching.toTypedArray(), *others.toTypedArray())
        }
    }
})
