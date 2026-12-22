package id.nearyou.app.chat

import id.nearyou.app.auth.InMemoryTokenStore
import id.nearyou.app.auth.SessionInvalidator
import id.nearyou.app.network.HttpClientFactory
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val JSON_HEADERS = headersOf("Content-Type", "application/json")

/** A 200 list body using the SHIPPED nested wire (`{conversation,partner}`); snake_case created_at /
 *  last_message_at / display_name / is_premium / next_cursor. NOT a flattened shape. */
private const val LIST_BODY =
    """{"conversations":[{"conversation":{"id":"c1","created_at":"2026-06-01T10:00:00Z",""" +
        """"last_message_at":"2026-06-02T11:00:00Z"},"partner":{"id":"u2","username":"dewi.kuliner",""" +
        """"display_name":"Dewi Lestari","is_premium":true}}],"next_cursor":"tok"}"""

/**
 * MockEngine coverage of [ConversationsApiClient] (task 12.2): request shape, per-field casing pinned to
 * the SHIPPED nested wire (the Nearby D10 trap), a different-casing regression, and the create-or-return
 * status split (201 Created / 200 Returned / 403 Blocked / 400 SelfConversation / 404 RecipientNotFound).
 */
class ConversationsApiClientTest {
    private fun client(handler: MockRequestHandler): HttpClient =
        HttpClientFactory.create(
            installTimeouts = false,
            apiBaseUrl = "http://test.local",
            tokenStore = InMemoryTokenStore(),
            sessionInvalidator = SessionInvalidator(InMemoryTokenStore()),
            engine = MockEngine(handler),
            installLogging = false,
            nowMillis = { 0L },
        )

    @Test
    fun `getConversations targets the canonical path and omits the first-page cursor`() =
        runTest {
            var captured: HttpRequestData? = null
            val api =
                ConversationsApiClient(
                    client { request ->
                        captured = request
                        respond("""{"conversations":[]}""", HttpStatusCode.OK, JSON_HEADERS)
                    },
                )
            api.getConversations()
            val req = requireNotNull(captured)
            assertEquals("/api/v1/conversations", req.url.encodedPath)
            assertTrue(!req.url.parameters.contains("cursor"), "first-page request must omit cursor")
            assertTrue(!req.url.parameters.contains("q"), "a plain list request must omit q")
        }

    @Test
    fun `a search query is sent as the q param beside the cursor`() =
        runTest {
            var captured: HttpRequestData? = null
            val api =
                ConversationsApiClient(
                    client { request ->
                        captured = request
                        respond("""{"conversations":[]}""", HttpStatusCode.OK, JSON_HEADERS)
                    },
                )
            api.getConversations(query = "rina", cursor = "tok-2")
            val params = requireNotNull(captured).url.parameters
            assertEquals("rina", params["q"])
            assertEquals("tok-2", params["cursor"])
        }

    @Test
    fun `last_message parses and its absence is null`() =
        runTest {
            val conversation = """{"id":"c1","created_at":"2026-06-01T10:00:00Z","last_message_at":"2026-06-02T11:00:00Z"}"""
            val partner = """{"id":"u2","username":"dewi.kuliner","display_name":"Dewi Lestari","is_premium":false}"""
            val last = """{"content":"Oke","created_at":"2026-06-02T10:59:00Z","is_own":true,"is_redacted":false}"""
            val redacted = """{"created_at":"2026-06-02T10:59:00Z","is_own":false,"is_redacted":true}"""
            val rows =
                listOf(""","last_message":$last""", ""","last_message":$redacted""", "")
                    .joinToString(",") { """{"conversation":$conversation,"partner":$partner$it}""" }
            val api = ConversationsApiClient(client { respond("""{"conversations":[$rows]}""", HttpStatusCode.OK, JSON_HEADERS) })
            val result = api.getConversations()
            assertTrue(result is ConversationsApiResult.Success)
            assertEquals(
                listOf(
                    LastMessageDto(content = "Oke", createdAt = "2026-06-02T10:59:00Z", isOwn = true, isRedacted = false),
                    LastMessageDto(content = null, createdAt = "2026-06-02T10:59:00Z", isOwn = false, isRedacted = true),
                    null,
                ),
                result.body.conversations.map { it.lastMessage },
            )
        }

    @Test
    fun `a passed cursor is sent as the cursor param`() =
        runTest {
            var captured: HttpRequestData? = null
            val api =
                ConversationsApiClient(
                    client { request ->
                        captured = request
                        respond("""{"conversations":[]}""", HttpStatusCode.OK, JSON_HEADERS)
                    },
                )
            api.getConversations(cursor = "tok-2")
            assertEquals("tok-2", requireNotNull(captured).url.parameters["cursor"])
        }

    @Test
    fun `nested conversation row parses field-by-field against the shipped wire`() =
        runTest {
            val api = ConversationsApiClient(client { respond(LIST_BODY, HttpStatusCode.OK, JSON_HEADERS) })
            val result = api.getConversations()
            assertTrue(result is ConversationsApiResult.Success)
            val item = result.body.conversations.single()
            assertEquals("c1", item.conversation.id)
            assertEquals("2026-06-01T10:00:00Z", item.conversation.createdAt)
            assertEquals("2026-06-02T11:00:00Z", item.conversation.lastMessageAt)
            assertEquals("u2", item.partner.id)
            assertEquals("dewi.kuliner", item.partner.username)
            assertEquals("Dewi Lestari", item.partner.displayName)
            assertEquals(true, item.partner.isPremium)
            assertEquals("tok", result.body.nextCursor)
        }

    @Test
    fun `null last_message_at parses for a brand-new conversation`() =
        runTest {
            val body =
                """{"conversations":[{"conversation":{"id":"c1","created_at":"t","last_message_at":null},""" +
                    """"partner":{"id":"u2","username":"u","display_name":"D","is_premium":false}}]}"""
            val api = ConversationsApiClient(client { respond(body, HttpStatusCode.OK, JSON_HEADERS) })
            val result = api.getConversations()
            assertTrue(result is ConversationsApiResult.Success)
            assertNull(result.body.conversations.single().conversation.lastMessageAt)
        }

    @Test
    fun `unread_count parses per item and defaults to zero when absent`() =
        runTest {
            val body =
                """{"conversations":[{"conversation":{"id":"c1","created_at":"t","last_message_at":"t"},""" +
                    """"partner":{"id":"u2","username":"u","display_name":"D","is_premium":false},"unread_count":4},""" +
                    """{"conversation":{"id":"c2","created_at":"t","last_message_at":"t"},""" +
                    """"partner":{"id":"u3","username":"v","display_name":"E","is_premium":false}}]}"""
            val api = ConversationsApiClient(client { respond(body, HttpStatusCode.OK, JSON_HEADERS) })
            val result = api.getConversations()
            assertTrue(result is ConversationsApiResult.Success)
            assertEquals(listOf(4, 0), result.body.conversations.map { it.unreadCount })
        }

    @Test
    fun `a camelCase body does NOT populate the snake_case partner fields`() {
        val json =
            Json {
                ignoreUnknownKeys = true
                explicitNulls = false
            }
        // displayName / isPremium camelCase (NOT the shipped snake_case) → the required display_name is
        // absent → decoding throws (the casing pin guards against a stale-spec DTO).
        val camel =
            """{"id":"u2","username":"u","displayName":"D","isPremium":true}"""
        assertFailsWithSerialization { json.decodeFromString(PartnerProfileDto.serializer(), camel) }
    }

    @Test
    fun `createOrReturn sends recipient_user_id and parses 201 Created`() =
        runTest {
            var body: String? = null
            val api =
                ConversationsApiClient(
                    client { request ->
                        body = request.body.bodyText()
                        respond(
                            """{"conversation":{"id":"c9","created_at":"t"},"participants":[]}""",
                            HttpStatusCode.Created,
                            JSON_HEADERS,
                        )
                    },
                )
            val result = api.createOrReturnConversation("u2")
            assertTrue(result is CreateConversationApiResult.Created)
            assertEquals("c9", result.body.conversation.id)
            assertTrue(requireNotNull(body).contains("recipient_user_id"))
        }

    @Test
    fun `createOrReturn maps 200 to Returned and 403 400 404 to distinct members`() =
        runTest {
            suspend fun call(status: HttpStatusCode): CreateConversationApiResult =
                ConversationsApiClient(
                    client {
                        respond(
                            """{"conversation":{"id":"c1","created_at":"t"},"participants":[]}""",
                            status,
                            JSON_HEADERS,
                        )
                    },
                ).createOrReturnConversation("u2")

            assertTrue(call(HttpStatusCode.OK) is CreateConversationApiResult.Returned)
            assertTrue(call(HttpStatusCode.Forbidden) is CreateConversationApiResult.Blocked)
            assertTrue(call(HttpStatusCode.BadRequest) is CreateConversationApiResult.SelfConversation)
            assertTrue(call(HttpStatusCode.NotFound) is CreateConversationApiResult.RecipientNotFound)
        }

    @Test
    fun `ChatRepository createOrReturn collapses 201 and 200 to Ready and maps each failure status`() =
        runTest {
            // profile-send-message: the repository seam the profile "Kirim pesan" caller consumes — new (201)
            // and existing (200) must be indistinguishable to the caller; each failure status is distinct.
            suspend fun outcome(status: HttpStatusCode): CreateConversationOutcome {
                val http =
                    client {
                        respond("""{"conversation":{"id":"c7","created_at":"t"},"participants":[]}""", status, JSON_HEADERS)
                    }
                return ChatRepository(ChatMessagesApiClient(http), ConversationsApiClient(http)).createOrReturn("u2")
            }

            assertEquals(CreateConversationOutcome.Ready("c7"), outcome(HttpStatusCode.Created))
            assertEquals(CreateConversationOutcome.Ready("c7"), outcome(HttpStatusCode.OK))
            assertEquals(CreateConversationOutcome.Blocked, outcome(HttpStatusCode.Forbidden))
            assertEquals(CreateConversationOutcome.SelfConversation, outcome(HttpStatusCode.BadRequest))
            assertEquals(CreateConversationOutcome.RecipientNotFound, outcome(HttpStatusCode.NotFound))
            assertEquals(CreateConversationOutcome.SessionExpired, outcome(HttpStatusCode.Unauthorized))
            assertEquals(CreateConversationOutcome.NetworkError, outcome(HttpStatusCode.ServiceUnavailable))
            assertEquals(CreateConversationOutcome.Error, outcome(HttpStatusCode.Conflict))
            // Transport failure → the ApiClient's NetworkError → the repository's NetworkError.
            val refused = client { throw RuntimeException("refused") }
            assertEquals(
                CreateConversationOutcome.NetworkError,
                ChatRepository(ChatMessagesApiClient(refused), ConversationsApiClient(refused)).createOrReturn("u2"),
            )
        }

    // notification-reply-and-redaction-deep-link task 7.4: the by-id read returns ONE nested list item.
    @Test
    fun `getConversation targets the by-id path and parses the nested item`() =
        runTest {
            var captured: HttpRequestData? = null
            val body =
                """{"conversation":{"id":"c1","created_at":"2026-06-01T10:00:00Z","last_message_at":null},""" +
                    """"partner":{"id":"u2","username":"dewi.kuliner","display_name":"Dewi Lestari","is_premium":true}}"""
            val api =
                ConversationsApiClient(
                    client { request ->
                        captured = request
                        respond(body, HttpStatusCode.OK, JSON_HEADERS)
                    },
                )

            val result = api.getConversation("c1")

            assertEquals("/api/v1/conversations/c1", requireNotNull(captured).url.encodedPath)
            assertTrue(result is ConversationByIdResult.Success, "expected Success, got $result")
            assertEquals("c1", result.body.conversation.id)
            assertNull(result.body.conversation.lastMessageAt)
            assertEquals("dewi.kuliner", result.body.partner.username)
            assertEquals("Dewi Lestari", result.body.partner.displayName)
            assertEquals(true, result.body.partner.isPremium)
        }

    @Test
    fun `getConversation maps 404 a malformed body and transport failure to Unavailable`() =
        runTest {
            val notFound = ConversationsApiClient(client { respond("", HttpStatusCode.NotFound) })
            val malformed = ConversationsApiClient(client { respond("not json", HttpStatusCode.OK, JSON_HEADERS) })
            val transport = ConversationsApiClient(client { throw RuntimeException("refused") })
            assertEquals(ConversationByIdResult.Unavailable(status = 404), notFound.getConversation("c1"))
            assertEquals(ConversationByIdResult.Unavailable(status = null), malformed.getConversation("c1"))
            assertEquals(ConversationByIdResult.Unavailable(status = null), transport.getConversation("c1"))
        }

    @Test
    fun `getUnreadConversationCount reads the count from the unread-count path`() =
        runTest {
            var captured: HttpRequestData? = null
            val api =
                ConversationsApiClient(
                    client { request ->
                        captured = request
                        respond("""{"count":7}""", HttpStatusCode.OK, JSON_HEADERS)
                    },
                )
            assertEquals(7, api.getUnreadConversationCount())
            assertEquals("/api/v1/conversations/unread-count", requireNotNull(captured).url.encodedPath)
        }

    @Test
    fun `getUnreadConversationCount is null on 401 500 an undecodable body and a transport failure`() =
        runTest {
            for (status in listOf(HttpStatusCode.Unauthorized, HttpStatusCode.InternalServerError)) {
                assertNull(ConversationsApiClient(client { respond("", status) }).getUnreadConversationCount(), "status $status")
            }
            assertNull(
                ConversationsApiClient(client { respond("not json", HttpStatusCode.OK, JSON_HEADERS) }).getUnreadConversationCount(),
            )
            assertNull(ConversationsApiClient(client { throw RuntimeException("refused") }).getUnreadConversationCount())
        }

    @Test
    fun `transport failure maps to NetworkError`() =
        runTest {
            val api = ConversationsApiClient(client { throw RuntimeException("refused") })
            assertTrue(api.getConversations() is ConversationsApiResult.NetworkError)
        }
}

private fun OutgoingContent.bodyText(): String = (this as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString() ?: ""

private inline fun assertFailsWithSerialization(block: () -> Unit) {
    try {
        block()
    } catch (_: SerializationException) {
        return
    }
    throw AssertionError("expected a SerializationException for a mismatched-casing body")
}
