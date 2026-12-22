package id.nearyou.app.chat

import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.TestDb
import id.nearyou.app.auth.configureUserJwt
import id.nearyou.app.auth.jwt.JwtIssuer
import id.nearyou.app.auth.jwt.RsaKeyLoader
import id.nearyou.app.auth.jwt.TestKeys
import id.nearyou.app.config.StubRemoteConfig
import id.nearyou.app.core.domain.chat.ChatRealtimeClient
import id.nearyou.app.core.domain.ratelimit.InMemoryRateLimiter
import id.nearyou.app.guard.ContentLengthGuard
import id.nearyou.app.infra.repo.JdbcUserRepository
import id.nearyou.data.repository.NotificationDispatcher
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.sql.Date
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Seeding, route wiring and reads shared by the read-receipt suites ([ChatReadReceiptsRouteTest],
 * [ChatMarkReadReceiptTest]). Real Postgres at V51, real JWT auth, real [ChatRoutes].
 */
internal class ReadReceiptsHarness(kid: String) {
    val dataSource: HikariDataSource = TestDb.runtimePool()
    private val keys = RsaKeyLoader(TestKeys.freshEncodedPemPrivateKey(), kid = kid)
    private val jwtIssuer = JwtIssuer(keys)
    private val users = JdbcUserRepository(dataSource)
    val repository = ChatRepository(dataSource)
    val dispatches = AtomicInteger()
    private val service =
        ChatService(
            repository = repository,
            notifications = NoopUnreadEmitter,
            dispatcher = NotificationDispatcher { dispatches.incrementAndGet() },
            rateLimiter = InMemoryRateLimiter(),
            remoteConfig = StubRemoteConfig(),
            textModerator = id.nearyou.app.moderation.TestModerationFixtures.ALLOW_ONLY_MODERATOR,
            moderationQueue = id.nearyou.app.moderation.TestModerationFixtures.SHARED_QUEUE_REPO,
        )
    private val contentGuard = ContentLengthGuard(mapOf(CHAT_CONTENT_KEY to 2000))

    /** A fixed past base, micro-truncated so seeded timestamps round-trip exactly (CI is micro-precise). */
    val t0: Instant = Instant.now().minus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MICROS)

    fun at(minutes: Long): Instant = t0.plus(minutes, ChronoUnit.MINUTES)

    fun exec(
        sql: String,
        vararg args: Any?,
    ) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                args.forEachIndexed { i, a -> ps.setObject(i + 1, if (a is Instant) Timestamp.from(a) else a) }
                ps.executeUpdate()
            }
        }
    }

    fun seedUser(shadowBanned: Boolean = false): Pair<UUID, String> {
        val id = UUID.randomUUID()
        val short = id.toString().replace("-", "").take(8)
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "INSERT INTO users (id, username, display_name, date_of_birth, invite_code_prefix, is_shadow_banned) " +
                    "VALUES (?, ?, 'Receipt Tester', ?, ?, ?)",
            ).use { ps ->
                ps.setObject(1, id)
                ps.setString(2, "rc_$short")
                ps.setDate(3, Date.valueOf(LocalDate.of(1990, 1, 1)))
                ps.setString(4, "c${short.take(7)}")
                ps.setBoolean(5, shadowBanned)
                ps.executeUpdate()
            }
        }
        return id to jwtIssuer.issueAccessToken(id, tokenVersion = 0)
    }

    fun conv(
        a: UUID,
        b: UUID,
    ): UUID = repository.findOrCreate1to1(a, b).conversation.id

    /** A message at [createdAt] (default: the database clock). */
    fun message(
        conversationId: UUID,
        senderId: UUID,
        createdAt: Instant? = null,
    ): UUID {
        val id = UUID.randomUUID()
        exec(
            "INSERT INTO chat_messages (id, conversation_id, sender_id, content, created_at) VALUES (?, ?, ?, 'm', COALESCE(?, NOW()))",
            id,
            conversationId,
            senderId,
            createdAt,
        )
        exec("UPDATE conversations SET last_message_at = NOW() WHERE id = ?", conversationId)
        return id
    }

    fun setCursor(
        conversationId: UUID,
        userId: UUID,
        ts: Instant?,
        column: String = "receipt_read_at",
    ) = exec("UPDATE conversation_participants SET $column = ? WHERE conversation_id = ? AND user_id = ?", ts, conversationId, userId)

    fun cursor(
        conversationId: UUID,
        userId: UUID,
        column: String = "receipt_read_at",
    ): Instant? =
        dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT $column FROM conversation_participants WHERE conversation_id = ? AND user_id = ?").use { ps ->
                ps.setObject(1, conversationId)
                ps.setObject(2, userId)
                ps.executeQuery().use { rs ->
                    check(rs.next())
                    rs.getTimestamp(1)?.toInstant()
                }
            }
        }

    fun setSwitch(
        userId: UUID,
        on: Boolean,
    ) = exec("UPDATE users SET read_receipts_enabled = ? WHERE id = ?", on, userId)

    fun setShadowBanned(
        userId: UUID,
        banned: Boolean,
    ) = exec("UPDATE users SET is_shadow_banned = ? WHERE id = ?", banned, userId)

    fun setDeleted(userId: UUID) = exec("UPDATE users SET deleted_at = NOW() WHERE id = ?", userId)

    fun setLeft(
        conversationId: UUID,
        userId: UUID,
    ) = exec("UPDATE conversation_participants SET left_at = NOW() WHERE conversation_id = ? AND user_id = ?", conversationId, userId)

    fun block(
        blocker: UUID,
        blocked: UUID,
    ) = exec("INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?)", blocker, blocked)

    fun unblock(
        blocker: UUID,
        blocked: UUID,
    ) = exec("DELETE FROM user_blocks WHERE blocker_id = ? AND blocked_id = ?", blocker, blocked)

    fun notificationCount(vararg userIds: UUID): Int =
        dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT COUNT(*) FROM notifications WHERE user_id = ANY(?)").use { ps ->
                ps.setArray(1, conn.createArrayOf("uuid", userIds.toList().toTypedArray()))
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.getInt(1)
                }
            }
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
                "DELETE FROM conversations c WHERE c.created_by = ANY(?) " +
                    "OR EXISTS (SELECT 1 FROM conversation_participants cp WHERE cp.conversation_id = c.id AND cp.user_id = ANY(?))",
            ).use { ps ->
                ps.setArray(1, ids)
                ps.setArray(2, ids)
                ps.executeUpdate()
            }
            conn.prepareStatement("DELETE FROM users WHERE id = ANY(?)").use { ps ->
                ps.setArray(1, ids)
                ps.executeUpdate()
            }
        }
    }

    suspend fun withChat(
        realtime: ChatRealtimeClient = FakeChatRealtimeClient(),
        block: suspend ApplicationTestBuilder.() -> Unit,
    ) {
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

    suspend fun ApplicationTestBuilder.listRaw(
        token: String,
        conversationId: UUID,
        query: String = "",
    ): String =
        client.get("/api/v1/chat/$conversationId/messages$query") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }.also { it.status shouldBe HttpStatusCode.OK }.bodyAsText()

    suspend fun ApplicationTestBuilder.list(
        token: String,
        conversationId: UUID,
        query: String = "",
    ): JsonObject = Json.parseToJsonElement(listRaw(token, conversationId, query)).jsonObject

    /** `partner_read_through`, or null when the key is absent. */
    suspend fun ApplicationTestBuilder.readThrough(
        token: String,
        conversationId: UUID,
    ): String? = list(token, conversationId)["partner_read_through"]?.jsonPrimitive?.content

    suspend fun ApplicationTestBuilder.markRead(
        token: String,
        conversationId: UUID,
    ): HttpResponse =
        client.patch("/api/v1/chat/$conversationId/read") { header(HttpHeaders.Authorization, "Bearer $token") }
            .also { it.status shouldBe HttpStatusCode.NoContent }

    /** The `created_at` string of message [id] exactly as the message list renders it. */
    fun JsonObject.createdAtOf(id: UUID): String =
        this["messages"]!!.jsonArray.map { it.jsonObject }
            .single { it["id"]!!.jsonPrimitive.content == id.toString() }["created_at"]!!.jsonPrimitive.content
}

/**
 * `chat-read-receipts` § "The message list carries how far your own messages were read, and nothing more" (one test
 * per scenario), `chat-conversations` § List-messages ("The list carries…" / "The list omits…"), and the plan of the
 * `partner_read_through` query.
 */
@Tags("database")
class ChatReadReceiptsRouteTest : StringSpec({

    val h = ReadReceiptsHarness("test-chat-read-receipts")
    autoClose(h.dataSource)

    /** A sent M1 (t+1) and M2 (t+3); B's shared cursor at t+2; both switches on. */
    fun firstScenario(): Fixture {
        val (a, tokA) = h.seedUser()
        val (b, tokB) = h.seedUser()
        val x = h.conv(a, b)
        val m1 = h.message(x, a, h.at(1))
        val m2 = h.message(x, a, h.at(3))
        h.setCursor(x, b, h.at(2))
        return Fixture(a, tokA, b, tokB, x, m1, m2)
    }

    "Both switches on returns the newest read own message" {
        val f = firstScenario()
        try {
            h.withChat {
                with(h) {
                    val body = list(f.tokA, f.x)
                    body["partner_read_through"]!!.jsonPrimitive.content shouldBe body.createdAtOf(f.m1)
                    body["partner_read_through"]!!.jsonPrimitive.content shouldBe h.at(1).toString()
                }
            }
        } finally {
            h.cleanup(f.a, f.b)
        }
    }

    "A cursor exactly on an own message counts it as read" {
        val f = firstScenario()
        try {
            h.setCursor(f.x, f.b, h.at(1)) // exactly M1's created_at
            h.withChat {
                with(h) { list(f.tokA, f.x)["partner_read_through"]!!.jsonPrimitive.content shouldBe h.at(1).toString() }
            }
        } finally {
            h.cleanup(f.a, f.b)
        }
    }

    "The list carries the partner read-through when receipts apply" {
        val f = firstScenario()
        try {
            h.withChat {
                with(h) {
                    val raw = listRaw(f.tokA, f.x)
                    val body = Json.parseToJsonElement(raw).jsonObject
                    body["partner_read_through"]!!.jsonPrimitive.content shouldBe body.createdAtOf(f.m1)
                    raw shouldNotContain "last_read_at"
                    raw shouldNotContain "receipt_read_at"
                }
            }
        } finally {
            h.cleanup(f.a, f.b)
        }
    }

    "The list omits the field when no receipt applies" {
        val f = firstScenario()
        try {
            h.setSwitch(f.b, false)
            h.withChat {
                with(h) {
                    val body = list(f.tokA, f.x)
                    body.containsKey("messages") shouldBe true
                    body.containsKey("partner_read_through") shouldBe false
                }
            }
        } finally {
            h.cleanup(f.a, f.b)
        }
    }

    "Either switch off removes the value in both directions" {
        val f = firstScenario()
        try {
            h.withChat {
                with(h) {
                    h.setSwitch(f.b, false)
                    readThrough(f.tokA, f.x) shouldBe null
                    h.setSwitch(f.b, true)
                    h.setSwitch(f.a, false)
                    readThrough(f.tokA, f.x) shouldBe null
                }
            }
        } finally {
            h.cleanup(f.a, f.b)
        }
    }

    "Turning the switch back on shows the cursor again" {
        val f = firstScenario()
        try {
            h.withChat {
                with(h) {
                    h.setSwitch(f.b, false)
                    readThrough(f.tokA, f.x) shouldBe null
                    h.setSwitch(f.b, true)
                    readThrough(f.tokA, f.x) shouldBe h.at(1).toString()
                }
            }
        } finally {
            h.cleanup(f.a, f.b)
        }
    }

    "A shadow-banned partner gives no receipt" {
        val f = firstScenario()
        try {
            h.setShadowBanned(f.b, true)
            h.withChat { with(h) { readThrough(f.tokA, f.x) shouldBe null } }
        } finally {
            h.cleanup(f.a, f.b)
        }
    }

    "A deleted partner gives no receipt" {
        val f = firstScenario()
        try {
            h.setDeleted(f.b)
            h.withChat { with(h) { readThrough(f.tokA, f.x) shouldBe null } }
        } finally {
            h.cleanup(f.a, f.b)
        }
    }

    "A partner who left gives no receipt" {
        val f = firstScenario()
        try {
            h.setLeft(f.x, f.b)
            h.withChat { with(h) { readThrough(f.tokA, f.x) shouldBe null } }
        } finally {
            h.cleanup(f.a, f.b)
        }
    }

    "A block hides the receipt in both directions" {
        // A's cursor covers B's P1, B's covers A's M1; then each block direction in turn.
        for (aBlocksB in listOf(true, false)) {
            val f = firstScenario()
            try {
                h.message(f.x, f.b, h.at(4))
                h.setCursor(f.x, f.a, h.at(5))
                h.withChat {
                    with(h) {
                        // Control: both see a value before the block.
                        readThrough(f.tokA, f.x) shouldBe h.at(1).toString()
                        readThrough(f.tokB, f.x) shouldBe h.at(4).toString()
                        if (aBlocksB) h.block(f.a, f.b) else h.block(f.b, f.a)
                        withClue("aBlocksB=$aBlocksB") {
                            readThrough(f.tokA, f.x) shouldBe null
                            readThrough(f.tokB, f.x) shouldBe null
                        }
                    }
                }
            } finally {
                h.cleanup(f.a, f.b)
            }
        }
    }

    "After an unblock the ticks earned before the block come back" {
        val f = firstScenario()
        try {
            h.withChat {
                with(h) {
                    h.block(f.a, f.b)
                    // B reads during the block: the shared cursor stays at t+2, so M2 never shows.
                    markRead(f.tokB, f.x)
                    h.cursor(f.x, f.b) shouldBe h.at(2)
                    h.unblock(f.a, f.b)
                    readThrough(f.tokA, f.x) shouldBe h.at(1).toString()
                }
            }
        } finally {
            h.cleanup(f.a, f.b)
        }
    }

    "A shadow-banned reader's reads show after the ban is lifted" {
        val (a, tokA) = h.seedUser()
        val (b, tokB) = h.seedUser(shadowBanned = true)
        try {
            val x = h.conv(a, b)
            h.message(x, a, h.at(1))
            h.withChat {
                with(h) {
                    markRead(tokB, x)
                    readThrough(tokA, x) shouldBe null
                    h.setShadowBanned(b, false)
                    readThrough(tokA, x) shouldBe h.at(1).toString()
                }
            }
        } finally {
            h.cleanup(a, b)
        }
    }

    "A shadow-banned caller still sees the partner's receipts" {
        val f = firstScenario()
        try {
            h.setShadowBanned(f.a, true)
            h.withChat { with(h) { readThrough(f.tokA, f.x) shouldBe h.at(1).toString() } }
        } finally {
            h.cleanup(f.a, f.b)
        }
    }

    "No read own message means no value" {
        // (1) B's cursor is earlier than every message A sent; (2) B's cursor is NULL; (3) A sent nothing.
        val f = firstScenario()
        val (c, tokC) = h.seedUser()
        val (d, _) = h.seedUser()
        try {
            val empty = h.conv(c, d)
            h.setCursor(empty, d, h.at(10))
            h.message(empty, d, h.at(1))
            h.withChat {
                with(h) {
                    h.setCursor(f.x, f.b, h.at(0))
                    readThrough(f.tokA, f.x) shouldBe null
                    h.setCursor(f.x, f.b, null)
                    readThrough(f.tokA, f.x) shouldBe null
                    readThrough(tokC, empty) shouldBe null
                }
            }
        } finally {
            h.cleanup(f.a, f.b, c, d)
        }
    }

    "Every page carries the same value" {
        val f = firstScenario()
        try {
            h.withChat {
                with(h) {
                    val first = list(f.tokA, f.x, "?limit=1")
                    first["messages"]!!.jsonArray.size shouldBe 1
                    val next = first["next_cursor"]!!.jsonPrimitive.content
                    val older = list(f.tokA, f.x, "?limit=1&cursor=$next")
                    older.createdAtOf(f.m1) shouldBe h.at(1).toString()
                    first["partner_read_through"]!!.jsonPrimitive.content shouldBe h.at(1).toString()
                    older["partner_read_through"]!!.jsonPrimitive.content shouldBe h.at(1).toString()
                }
            }
        } finally {
            h.cleanup(f.a, f.b)
        }
    }

    "The partner's cursors never leave the server" {
        val (a, tokA) = h.seedUser()
        val (b, tokB) = h.seedUser()
        try {
            val x = h.conv(a, b)
            h.message(x, a, h.at(1))
            h.message(x, b, h.at(2))
            val realtime = FakeChatRealtimeClient()
            h.withChat(realtime) {
                with(h) {
                    markRead(tokA, x)
                    markRead(tokB, x)
                    val cursors =
                        listOf(a, b).flatMap { u -> listOf("last_read_at", "receipt_read_at").map { h.cursor(x, u, it).toString() } }
                    val sent =
                        client.post("/api/v1/chat/$x/messages") {
                            header(HttpHeaders.Authorization, "Bearer $tokA")
                            contentType(ContentType.Application.Json)
                            setBody("""{"content":"halo"}""")
                        }
                    sent.status shouldBe HttpStatusCode.Created
                    val bodies =
                        mapOf(
                            "message list" to listRaw(tokA, x),
                            "conversation list" to
                                client.get("/api/v1/conversations") { header(HttpHeaders.Authorization, "Bearer $tokA") }.bodyAsText(),
                            "by-id read" to
                                client.get("/api/v1/conversations/$x") { header(HttpHeaders.Authorization, "Bearer $tokA") }.bodyAsText(),
                            "send response" to sent.bodyAsText(),
                            "chat_message broadcast" to realtime.invocations.toString(),
                            "read_receipt broadcast" to realtime.receiptInvocations.toString(),
                        )
                    realtime.receiptInvocations.size shouldBe 2
                    for ((name, body) in bodies) {
                        withClue(name) {
                            body shouldNotContain "last_read_at"
                            body shouldNotContain "receipt_read_at"
                            body shouldNotContain "lastReadAt"
                            body shouldNotContain "receiptReadAt"
                            cursors.forEach { body shouldNotContain it }
                            if (name == "message list") {
                                body shouldContain "partner_read_through"
                            } else {
                                body shouldNotContain "partner_read_through"
                            }
                        }
                    }
                }
            }
        } finally {
            h.cleanup(a, b)
        }
    }

    "the partner_read_through query never plans a sequential scan of chat_messages" {
        TestDb.migratorConnection().use { conn ->
            conn.autoCommit = false
            try {
                conn.createStatement().use { it.execute("SET LOCAL enable_seqscan = off") }
                val plan = StringBuilder()
                conn.prepareStatement("EXPLAIN ${ChatRepository.SQL_PARTNER_READ_THROUGH}").use { ps ->
                    val viewer = UUID.randomUUID()
                    ps.setObject(1, viewer)
                    ps.setObject(2, UUID.randomUUID())
                    for (i in 3..6) ps.setObject(i, viewer)
                    ps.executeQuery().use { rs -> while (rs.next()) plan.appendLine(rs.getString(1)) }
                }
                withClue(plan.toString()) {
                    plan.lines().none { it.contains("Seq Scan on chat_messages") } shouldBe true
                    plan.lines().any { it.contains("chat_messages_conv_idx") || it.contains("chat_messages_sender_idx") } shouldBe true
                }
            } finally {
                conn.rollback()
                conn.autoCommit = true
            }
        }
    }
})

internal data class Fixture(
    val a: UUID,
    val tokA: String,
    val b: UUID,
    val tokB: String,
    val x: UUID,
    val m1: UUID,
    val m2: UUID,
)
