package id.nearyou.app.chat

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.TestDb
import id.nearyou.app.auth.configureUserJwt
import id.nearyou.app.auth.jwt.JwtIssuer
import id.nearyou.app.auth.jwt.RsaKeyLoader
import id.nearyou.app.auth.jwt.TestKeys
import id.nearyou.app.config.StubRemoteConfig
import id.nearyou.app.core.domain.ratelimit.InMemoryRateLimiter
import id.nearyou.app.guard.ContentLengthGuard
import id.nearyou.app.infra.repo.JdbcUserRepository
import id.nearyou.app.notifications.NoopNotificationDispatcher
import id.nearyou.app.notifications.NotificationEmitter
import id.nearyou.data.repository.NotificationType
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.Date
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource

private fun hikari(): HikariDataSource {
    val config =
        HikariConfig().apply {
            jdbcUrl = System.getenv("DB_URL") ?: "jdbc:postgresql://localhost:5433/nearyou_dev"
            username = System.getenv("DB_USER") ?: "postgres"
            password = System.getenv("DB_PASSWORD") ?: "postgres"
            maximumPoolSize = 2
            minimumIdle = 0
            initializationFailTimeout = -1
        }
    return HikariDataSource(config)
}

/**
 * `chat-unread-badge`: the item-level `unread_count` on `GET /api/v1/conversations` (+ by-id) and
 * `PATCH /api/v1/chat/{conversation_id}/read`. One test per spec scenario in
 * `chat-conversations` § "Conversation unread count" + § "Mark-conversation-read endpoint" (the
 * not-rate-limited scenario lives with its siblings in [ChatSendRateLimitTest]).
 */
@Tags("database")
class ChatUnreadRouteTest : StringSpec({

    val dataSource = autoClose(hikari())
    val keys = RsaKeyLoader(TestKeys.freshEncodedPemPrivateKey(), kid = "test-chat-unread")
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
            textModerator = id.nearyou.app.moderation.TestModerationFixtures.ALLOW_ONLY_MODERATOR,
            moderationQueue = id.nearyou.app.moderation.TestModerationFixtures.SHARED_QUEUE_REPO,
        )
    val contentGuard = ContentLengthGuard(mapOf(CHAT_CONTENT_KEY to 2000))

    // Records publishes and read receipts, so the mark-read tests can assert what was (not) sent.
    val realtime = FakeChatRealtimeClient()
    val adminIds = mutableListOf<UUID>()

    fun seedUser(shadowBanned: Boolean = false): Pair<UUID, String> {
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
                ps.setString(2, "cu_$short")
                ps.setString(3, "Unread Tester")
                ps.setDate(4, Date.valueOf(LocalDate.of(1990, 1, 1)))
                ps.setString(5, "u${short.take(7)}")
                ps.setBoolean(6, shadowBanned)
                ps.executeUpdate()
            }
        }
        return id to jwtIssuer.issueAccessToken(id, tokenVersion = 0)
    }

    fun conv(
        a: UUID,
        b: UUID,
    ): UUID = repository.findOrCreate1to1(a, b).conversation.id

    // Every real send moves last_message_at; a conversation without it is listed only for its creator (#489).
    fun bumpLastMessageAt(conversationId: UUID) {
        dataSource.connection.use { conn ->
            conn.prepareStatement("UPDATE conversations SET last_message_at = NOW() WHERE id = ?").use { ps ->
                ps.setObject(1, conversationId)
                ps.executeUpdate()
            }
        }
    }

    fun seedMessage(
        conversationId: UUID,
        senderId: UUID,
        createdAt: Instant? = null,
    ): UUID {
        val id = UUID.randomUUID()
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "INSERT INTO chat_messages (id, conversation_id, sender_id, content, created_at) " +
                    "VALUES (?, ?, ?, 'm', COALESCE(?, NOW()))",
            ).use { ps ->
                ps.setObject(1, id)
                ps.setObject(2, conversationId)
                ps.setObject(3, senderId)
                ps.setTimestamp(4, createdAt?.let { Timestamp.from(it) })
                ps.executeUpdate()
            }
        }
        bumpLastMessageAt(conversationId)
        return id
    }

    fun seedMessages(
        conversationId: UUID,
        senderId: UUID,
        count: Int,
    ) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "INSERT INTO chat_messages (conversation_id, sender_id, content) " +
                    "SELECT ?, ?, 'm' || g FROM generate_series(1, ?) g",
            ).use { ps ->
                ps.setObject(1, conversationId)
                ps.setObject(2, senderId)
                ps.setInt(3, count)
                ps.executeUpdate()
            }
        }
        bumpLastMessageAt(conversationId)
    }

    fun setLastReadAt(
        conversationId: UUID,
        userId: UUID,
        ts: Instant?,
        column: String = "last_read_at",
    ) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "UPDATE conversation_participants SET $column = ? WHERE conversation_id = ? AND user_id = ?",
            ).use { ps ->
                ps.setTimestamp(1, ts?.let { Timestamp.from(it) })
                ps.setObject(2, conversationId)
                ps.setObject(3, userId)
                ps.executeUpdate()
            }
        }
    }

    fun lastReadAt(
        conversationId: UUID,
        userId: UUID,
        column: String = "last_read_at",
    ): Instant? {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "SELECT $column FROM conversation_participants WHERE conversation_id = ? AND user_id = ?",
            ).use { ps ->
                ps.setObject(1, conversationId)
                ps.setObject(2, userId)
                ps.executeQuery().use { rs ->
                    check(rs.next())
                    return rs.getTimestamp(1)?.toInstant()
                }
            }
        }
    }

    fun setLeft(
        conversationId: UUID,
        userId: UUID,
    ) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "UPDATE conversation_participants SET left_at = NOW() WHERE conversation_id = ? AND user_id = ?",
            ).use { ps ->
                ps.setObject(1, conversationId)
                ps.setObject(2, userId)
                ps.executeUpdate()
            }
        }
    }

    fun seedBlock(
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

    // chat_messages.redacted_by is an FK to admin_users: seed a throwaway admin per redaction, deleted in cleanup.
    fun redact(messageId: UUID) {
        val adminId = UUID.randomUUID()
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO admin_users (id, email, display_name, password_hash, role)
                VALUES (?, ?, 'Unread Redactor', 'argon2id-placeholder', 'moderator')
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, adminId)
                ps.setString(2, "unread-redact-$adminId@test.local")
                ps.executeUpdate()
            }
            conn.prepareStatement(
                "UPDATE chat_messages SET redacted_at = NOW(), redacted_by = ?, redaction_reason = 'spam' WHERE id = ?",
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

    suspend fun withChat(block: suspend ApplicationTestBuilder.() -> Unit) {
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
                chatRoutes(service, contentGuard, realtime)
            }
            block()
        }
    }

    suspend fun ApplicationTestBuilder.listBody(token: String): String =
        client.get("/api/v1/conversations") { header(HttpHeaders.Authorization, "Bearer $token") }.bodyAsText()

    suspend fun ApplicationTestBuilder.unreadFor(
        token: String,
        conversationId: UUID,
    ): Int? =
        Json.parseToJsonElement(listBody(token)).jsonObject["conversations"]!!.jsonArray
            .map { it.jsonObject }
            .firstOrNull { it["conversation"]!!.jsonObject["id"]!!.jsonPrimitive.content == conversationId.toString() }
            ?.let { it["unread_count"]!!.jsonPrimitive.int }

    suspend fun ApplicationTestBuilder.patchRead(
        token: String?,
        rawConversationId: String,
    ): HttpResponse =
        client.patch("/api/v1/chat/$rawConversationId/read") {
            token?.let { header(HttpHeaders.Authorization, "Bearer $it") }
        }

    suspend fun ApplicationTestBuilder.countResponse(token: String?): HttpResponse =
        client.get("/api/v1/conversations/unread-count") { token?.let { header(HttpHeaders.Authorization, "Bearer $it") } }

    suspend fun ApplicationTestBuilder.unreadConversations(token: String): Int {
        val resp = countResponse(token)
        resp.status shouldBe HttpStatusCode.OK
        return Json.parseToJsonElement(resp.bodyAsText()).jsonObject["count"]!!.jsonPrimitive.int
    }

    // Every list row with unread_count > 0, following the cursor two rows at a time so the walk spans pages.
    suspend fun ApplicationTestBuilder.listRowsWithUnread(token: String): Int {
        var cursor: String? = null
        var rows = 0
        do {
            val body =
                client.get("/api/v1/conversations?limit=2" + (cursor?.let { "&cursor=$it" } ?: "")) {
                    header(HttpHeaders.Authorization, "Bearer $token")
                }.bodyAsText()
            val json = Json.parseToJsonElement(body).jsonObject
            rows += json["conversations"]!!.jsonArray.count { it.jsonObject["unread_count"]!!.jsonPrimitive.int > 0 }
            cursor = json["next_cursor"]?.jsonPrimitive?.content
        } while (cursor != null)
        return rows
    }

    fun softDelete(userId: UUID) {
        dataSource.connection.use { conn ->
            conn.prepareStatement("UPDATE users SET deleted_at = NOW() WHERE id = ?").use { ps ->
                ps.setObject(1, userId)
                ps.executeUpdate()
            }
        }
    }

    // ---- § Conversation unread count -------------------------------------------------

    "partner messages after last_read_at are counted" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        try {
            val x = conv(a, b)
            val readAt = Instant.now().minus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MICROS)
            setLastReadAt(x, a, readAt)
            seedMessage(x, b, readAt.minus(2, ChronoUnit.MINUTES))
            seedMessage(x, b, readAt.minus(1, ChronoUnit.MINUTES))
            seedMessage(x, b, readAt) // exactly at last_read_at: already read (strict >)
            repeat(3) { seedMessage(x, b, readAt.plus(it + 1L, ChronoUnit.MINUTES)) }
            withChat { unreadFor(tokA, x) shouldBe 3 }
        } finally {
            cleanup(a, b)
        }
    }

    "a never-read conversation counts every partner message" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        try {
            val x = conv(a, b)
            seedMessages(x, b, 4)
            withChat { unreadFor(tokA, x) shouldBe 4 }
        } finally {
            cleanup(a, b)
        }
    }

    "the caller's own messages never count" {
        val (a, tokA) = seedUser()
        val (b, tokB) = seedUser()
        try {
            val x = conv(a, b)
            seedMessages(x, a, 5)
            withChat {
                unreadFor(tokA, x) shouldBe 0
                unreadFor(tokB, x) shouldBe 5
            }
        } finally {
            cleanup(a, b)
        }
    }

    "a redacted partner message is not counted" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        try {
            val x = conv(a, b)
            val first = seedMessage(x, b)
            seedMessage(x, b)
            seedMessage(x, b)
            redact(first)
            withChat { unreadFor(tokA, x) shouldBe 2 }
        } finally {
            cleanup(a, b)
        }
    }

    "a block in either direction zeroes the count but keeps the row" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        val (c, _) = seedUser()
        val (d, _) = seedUser()
        try {
            val callerBlocked = conv(a, b)
            val partnerBlocked = conv(a, c)
            val unblocked = conv(a, d)
            seedMessages(callerBlocked, b, 3)
            seedMessages(partnerBlocked, c, 3)
            seedMessages(unblocked, d, 2)
            seedBlock(a, b) // the caller blocked the partner
            seedBlock(c, a) // the partner blocked the caller
            withChat {
                unreadFor(tokA, callerBlocked) shouldBe 0
                unreadFor(tokA, partnerBlocked) shouldBe 0
                // Control: the caller's blocks zero only the blocked pairs, not every conversation.
                unreadFor(tokA, unblocked) shouldBe 2
            }
        } finally {
            cleanup(a, b, c, d)
        }
    }

    "a shadow-banned partner contributes no unread count and stays masked" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser(shadowBanned = true)
        try {
            val x = conv(a, b)
            seedMessages(x, b, 3)
            withChat {
                unreadFor(tokA, x) shouldBe 0
                val row =
                    Json.parseToJsonElement(listBody(tokA)).jsonObject["conversations"]!!.jsonArray
                        .map { it.jsonObject }
                        .single { it["conversation"]!!.jsonObject["id"]!!.jsonPrimitive.content == x.toString() }
                row["partner"]!!.jsonObject["username"]!!.jsonPrimitive.content shouldBe "akun_dihapus"
            }
        } finally {
            cleanup(a, b)
        }
    }

    "a shadow-banned caller still sees an unbanned partner's unread messages" {
        val (a, tokA) = seedUser(shadowBanned = true)
        val (b, _) = seedUser()
        try {
            val x = conv(a, b)
            seedMessages(x, b, 2)
            withChat { unreadFor(tokA, x) shouldBe 2 }
        } finally {
            cleanup(a, b)
        }
    }

    "the count is capped at 100" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        try {
            val x = conv(a, b)
            seedMessages(x, b, 120)
            withChat { unreadFor(tokA, x) shouldBe UNREAD_COUNT_CAP }
        } finally {
            cleanup(a, b)
        }
    }

    "the count reads only the caller's last_read_at and never exposes the partner's" {
        val (a, tokA) = seedUser()
        val (b, tokB) = seedUser()
        try {
            val x = conv(a, b)
            seedMessages(x, b, 2)
            withChat {
                patchRead(tokB, x.toString()).status shouldBe HttpStatusCode.NoContent
                unreadFor(tokA, x) shouldBe 2
                listBody(tokA) shouldNotContain "last_read_at"
                client.get("/api/v1/conversations/$x") {
                    header(HttpHeaders.Authorization, "Bearer $tokA")
                }.bodyAsText() shouldNotContain "last_read_at"
            }
        } finally {
            cleanup(a, b)
        }
    }

    "the list computes every row's unread_count in one statement" {
        val (a, _) = seedUser()
        val (b, _) = seedUser()
        val (c, _) = seedUser()
        val (d, _) = seedUser()
        try {
            val xb = conv(a, b)
            val xc = conv(a, c)
            val xd = conv(a, d)
            seedMessages(xb, b, 1)
            seedMessages(xc, c, 2)
            seedMessages(xd, d, 3)
            val counting = CountingDataSource(dataSource)
            val rows = ChatRepository(counting).listMyConversations(a, cursor = null, limit = 50)
            counting.statements.get() shouldBe 1
            rows.associate { it.conversation.id to it.unreadCount } shouldBe mapOf(xb to 1, xc to 2, xd to 3)
        } finally {
            cleanup(a, b, c, d)
        }
    }

    "the unread subquery bounds created_at in the index condition, not a per-row filter" {
        // An `IS NULL OR created_at > ...` bound demotes created_at to a Filter, so a caught-up conversation walks its
        // whole history per list row. Plan the real list SELECT with seq scans off, inside a rolled-back txn.
        // On a near-empty table (CI) the planner may cost the sender index lower, which says nothing about the query
        // shape; drop that competitor inside the txn so the plan shows whether the conversation index carries the bound.
        // DROP INDEX needs the owner: the migrator, not the suite DB_USER (main_app in CI, #657).
        TestDb.migratorConnection().use { conn ->
            conn.autoCommit = false
            try {
                conn.createStatement().use {
                    it.execute("SET LOCAL enable_seqscan = off")
                    it.execute("DROP INDEX chat_messages_sender_idx")
                }
                val plan = StringBuilder()
                conn.prepareStatement("EXPLAIN $CONVERSATION_LIST_SELECT").use { ps ->
                    ps.setObject(1, UUID.randomUUID())
                    ps.setObject(2, UUID.randomUUID())
                    ps.executeQuery().use { rs -> while (rs.next()) plan.appendLine(rs.getString(1)) }
                }
                val lines = plan.lines()
                withClue(plan.toString()) {
                    lines.any { it.contains("Index Cond") && it.contains("created_at >") } shouldBe true
                    // The walk stays in this conversation: the conversation index serves the created_at bound.
                    lines.any { it.contains("chat_messages_conv_idx") } shouldBe true
                    lines.none { it.contains("Filter") && it.contains("last_read_at") } shouldBe true
                }
            } finally {
                conn.rollback()
                conn.autoCommit = true
            }
        }
    }

    "the by-id read carries the same unread_count as the list row" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        try {
            val x = conv(a, b)
            seedMessages(x, b, 3)
            withChat {
                val byId =
                    Json.parseToJsonElement(
                        client.get("/api/v1/conversations/$x") {
                            header(HttpHeaders.Authorization, "Bearer $tokA")
                        }.bodyAsText(),
                    ).jsonObject
                byId["unread_count"]!!.jsonPrimitive.int shouldBe 3
                unreadFor(tokA, x) shouldBe 3
            }
        } finally {
            cleanup(a, b)
        }
    }

    // ---- § GET /api/v1/conversations/unread-count (chat-bottom-nav-section) --------------

    "the unread-conversation count rejects an unauthenticated call with 401" {
        withChat {
            val resp = countResponse(null)
            resp.status shouldBe HttpStatusCode.Unauthorized
            Json.parseToJsonElement(resp.bodyAsText()).jsonObject["error"]!!.jsonObject["code"]!!.jsonPrimitive.content shouldBe
                "token_revoked"
        }
    }

    "the unread-conversation count skips a conversation the list does not show" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        try {
            // No send path leaves a message without moving last_message_at; this state stands in for one that did. The
            // list shows a conversation with no last message only to its creator (b), so a's count skips it too.
            val c = conv(b, a)
            seedMessage(c, b)
            dataSource.connection.use { conn ->
                conn.prepareStatement("UPDATE conversations SET last_message_at = NULL WHERE id = ?").use { ps ->
                    ps.setObject(1, c)
                    ps.executeUpdate()
                }
            }
            withChat {
                listRowsWithUnread(tokA) shouldBe 0
                unreadConversations(tokA) shouldBe 0
            }
        } finally {
            cleanup(a, b)
        }
    }

    "the unread-conversation count counts conversations, not messages" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        val (c, _) = seedUser()
        val (d, _) = seedUser()
        try {
            seedMessages(conv(a, b), b, 2)
            seedMessages(conv(a, c), c, 1)
            val read = conv(a, d)
            seedMessage(read, d, createdAt = Instant.now().minusSeconds(60))
            setLastReadAt(read, a, Instant.now())
            withChat { unreadConversations(tokA) shouldBe 2 }
        } finally {
            cleanup(a, b, c, d)
        }
    }

    "nothing unread returns 200 with a zero count" {
        val (a, tokA) = seedUser()
        val (b, tokB) = seedUser()
        val (c, _) = seedUser()
        try {
            val x = conv(b, c)
            seedMessage(x, c, createdAt = Instant.now().minusSeconds(60))
            setLastReadAt(x, b, Instant.now())
            withChat {
                unreadConversations(tokA) shouldBe 0 // no conversations at all
                unreadConversations(tokB) shouldBe 0 // every conversation read
            }
        } finally {
            cleanup(a, b, c)
        }
    }

    "blocked and shadow-banned partners do not count" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        val (c, _) = seedUser()
        val (d, _) = seedUser(shadowBanned = true)
        try {
            seedMessages(conv(a, b), b, 2)
            seedMessages(conv(a, c), c, 2)
            seedMessages(conv(a, d), d, 2)
            seedBlock(a, b)
            seedBlock(c, a)
            withChat { unreadConversations(tokA) shouldBe 0 }
        } finally {
            cleanup(a, b, c, d)
        }
    }

    "redacted partner messages and the caller's own messages do not count" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        try {
            val x = conv(a, b)
            redact(seedMessage(x, b))
            seedMessage(x, a)
            withChat { unreadConversations(tokA) shouldBe 0 }
        } finally {
            cleanup(a, b)
        }
    }

    "a conversation either person left does not count" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        val (c, _) = seedUser()
        try {
            val callerLeft = conv(a, b)
            seedMessages(callerLeft, b, 2)
            setLeft(callerLeft, a)
            val partnerLeft = conv(a, c)
            seedMessages(partnerLeft, c, 2)
            setLeft(partnerLeft, c)
            withChat { unreadConversations(tokA) shouldBe 0 }
        } finally {
            cleanup(a, b, c)
        }
    }

    "the unread-conversation count agrees with the list's rows across pages" {
        val (a, tokA) = seedUser()
        val unreadPartners = List(3) { seedUser().first }
        val (read, _) = seedUser()
        val (blocked, _) = seedUser()
        val (banned, _) = seedUser(shadowBanned = true)
        val (deleted, _) = seedUser()
        try {
            unreadPartners.forEach { seedMessages(conv(a, it), it, 2) }
            val readConv = conv(a, read)
            seedMessage(readConv, read, createdAt = Instant.now().minusSeconds(60))
            setLastReadAt(readConv, a, Instant.now())
            seedMessages(conv(a, blocked), blocked, 2)
            seedBlock(blocked, a)
            seedMessages(conv(a, banned), banned, 2)
            // A soft-deleted partner is masked in the list but keeps its unread count, so it counts here too.
            seedMessages(conv(a, deleted), deleted, 2)
            softDelete(deleted)
            withChat {
                val listed = listRowsWithUnread(tokA)
                listed shouldBe 4
                unreadConversations(tokA) shouldBe listed
            }
        } finally {
            cleanup(a, *unreadPartners.toTypedArray(), read, blocked, banned, deleted)
        }
    }

    "the unread-conversation count is capped at 100" {
        val (a, tokA) = seedUser()
        val partners = List(UNREAD_COUNT_CAP + 1) { seedUser().first }
        try {
            partners.forEach { seedMessage(conv(a, it), it) }
            withChat { unreadConversations(tokA) shouldBe UNREAD_COUNT_CAP }
        } finally {
            cleanup(a, *partners.toTypedArray())
        }
    }

    "the literal unread-count path is not read as a conversation id" {
        val (a, tokA) = seedUser()
        try {
            withChat {
                val resp = countResponse(tokA)
                resp.status shouldBe HttpStatusCode.OK
                Json.parseToJsonElement(resp.bodyAsText()).jsonObject.keys shouldBe setOf("count")
            }
        } finally {
            cleanup(a)
        }
    }

    "301 unread-count calls in a row are never throttled" {
        val (a, tokA) = seedUser()
        try {
            withChat {
                repeat(301) { i ->
                    withClue("call ${i + 1}") { countResponse(tokA).status shouldBe HttpStatusCode.OK }
                }
            }
        } finally {
            cleanup(a)
        }
    }

    // ---- § Mark-conversation-read endpoint --------------------------------------------

    "marking read answers 204 with an empty body and zeroes the caller's count" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        try {
            val x = conv(a, b)
            seedMessages(x, b, 3)
            withChat {
                unreadFor(tokA, x) shouldBe 3
                val publishesBefore = realtime.invocations.size
                val emitsBefore = NoopUnreadEmitter.emitted.get()
                val resp = patchRead(tokA, x.toString())
                resp.status shouldBe HttpStatusCode.NoContent
                resp.bodyAsText() shouldBe ""
                unreadFor(tokA, x) shouldBe 0
                // No message broadcast and no notification; the read_receipt event is ChatMarkReadReceiptTest's.
                realtime.invocations.size shouldBe publishesBefore
                NoopUnreadEmitter.emitted.get() shouldBe emitsBefore
            }
        } finally {
            cleanup(a, b)
        }
    }

    "a partner message after the mark counts again and the next mark clears it" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        try {
            val x = conv(a, b)
            seedMessages(x, b, 2)
            withChat {
                patchRead(tokA, x.toString()).status shouldBe HttpStatusCode.NoContent
                seedMessage(x, b)
                unreadFor(tokA, x) shouldBe 1
                // The second mark must ADVANCE the non-NULL last_read_at, not just set it once.
                patchRead(tokA, x.toString()).status shouldBe HttpStatusCode.NoContent
                unreadFor(tokA, x) shouldBe 0
            }
        } finally {
            cleanup(a, b)
        }
    }

    "marking read is idempotent and never moves last_read_at backwards" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        try {
            val x = conv(a, b)
            val past = Instant.now().minus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MICROS)
            setLastReadAt(x, a, past)
            withChat {
                patchRead(tokA, x.toString()).status shouldBe HttpStatusCode.NoContent
                val first = lastReadAt(x, a)
                // A past value moves forward to the server clock.
                first!! shouldBeGreaterThan past
                patchRead(tokA, x.toString()).status shouldBe HttpStatusCode.NoContent
                lastReadAt(x, a)!! shouldBeGreaterThanOrEqualTo first
                // A value ahead of the server clock is kept (GREATEST), never pulled back to NOW().
                val future = Instant.now().plus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MICROS)
                setLastReadAt(x, a, future)
                patchRead(tokA, x.toString()).status shouldBe HttpStatusCode.NoContent
                lastReadAt(x, a) shouldBe future
            }
        } finally {
            cleanup(a, b)
        }
    }

    "only the caller's participant row is written" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        try {
            val x = conv(a, b)
            withChat { patchRead(tokA, x.toString()).status shouldBe HttpStatusCode.NoContent }
            lastReadAt(x, a) shouldNotBe null
            lastReadAt(x, b) shouldBe null
            lastReadAt(x, b, "receipt_read_at") shouldBe null
        } finally {
            cleanup(a, b)
        }
    }

    "marking read is allowed after a block" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        try {
            val x = conv(a, b)
            val t1 = Instant.now().minus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MICROS)
            setLastReadAt(x, a, t1, "receipt_read_at")
            // A partner message past T1, so an unblocked mark would publish.
            seedMessage(x, b, t1.plus(1, ChronoUnit.MINUTES))
            seedBlock(b, a)
            withChat { patchRead(tokA, x.toString()).status shouldBe HttpStatusCode.NoContent }
            lastReadAt(x, a) shouldNotBe null
            lastReadAt(x, a, "receipt_read_at") shouldBe t1
            realtime.receiptInvocations.none { it.first == x } shouldBe true
        } finally {
            cleanup(a, b)
        }
    }

    "a non-participant, a left participant and an unknown id all get a bodiless 404 and change nothing" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        val (c, _) = seedUser()
        val (d, _) = seedUser()
        try {
            val foreign = conv(b, c)
            val left = conv(a, d)
            setLeft(left, a)
            withChat {
                listOf(foreign.toString(), left.toString(), UUID.randomUUID().toString()).forEach { id ->
                    val resp = patchRead(tokA, id)
                    resp.status shouldBe HttpStatusCode.NotFound
                    resp.bodyAsText() shouldBe ""
                }
            }
            for (column in listOf("last_read_at", "receipt_read_at")) {
                lastReadAt(foreign, b, column) shouldBe null
                lastReadAt(foreign, c, column) shouldBe null
                lastReadAt(left, a, column) shouldBe null
                lastReadAt(left, d, column) shouldBe null
            }
            realtime.receiptInvocations.none { it.first == foreign || it.first == left } shouldBe true
        } finally {
            cleanup(a, b, c, d)
        }
    }

    "a malformed id gets 400 invalid_uuid and an unauthenticated call gets 401" {
        val (a, tokA) = seedUser()
        val (b, _) = seedUser()
        try {
            val x = conv(a, b)
            withChat {
                val bad = patchRead(tokA, "not-a-uuid")
                bad.status shouldBe HttpStatusCode.BadRequest
                Json.parseToJsonElement(bad.bodyAsText()).jsonObject["error"]!!.jsonObject["code"]!!
                    .jsonPrimitive.content shouldBe "invalid_uuid"
                patchRead(null, x.toString()).status shouldBe HttpStatusCode.Unauthorized
            }
            lastReadAt(x, a) shouldBe null
        } finally {
            cleanup(a, b)
        }
    }
})

/** Counts statements prepared on connections it hands out — pins "one query per page" (no N+1). */
internal class CountingDataSource(private val delegate: DataSource) : DataSource by delegate {
    val statements = AtomicInteger()

    /** The text of each prepared statement, in order. */
    val sql = CopyOnWriteArrayList<String>()

    override fun getConnection(): Connection = wrap(delegate.connection)

    override fun getConnection(
        username: String?,
        password: String?,
    ): Connection = wrap(delegate.getConnection(username, password))

    private fun wrap(conn: Connection): Connection =
        Proxy.newProxyInstance(Connection::class.java.classLoader, arrayOf(Connection::class.java)) { _, method, args ->
            if (method.name in STATEMENT_FACTORIES) statements.incrementAndGet()
            if (method.name == "prepareStatement") sql += args[0] as String
            try {
                method.invoke(conn, *(args ?: emptyArray()))
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        } as Connection

    private companion object {
        val STATEMENT_FACTORIES = setOf("prepareStatement", "createStatement", "prepareCall")
    }
}

internal object NoopUnreadEmitter : NotificationEmitter {
    val emitted = AtomicInteger(0)

    override fun emit(
        conn: Connection,
        recipientId: UUID,
        actorUserId: UUID?,
        type: NotificationType,
        targetType: String?,
        targetId: UUID?,
        bodyData: JsonObject,
    ): UUID? {
        emitted.incrementAndGet()
        return null
    }
}
