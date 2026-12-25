package id.nearyou.app.notifications

import id.nearyou.app.auth.InMemoryTokenStore
import id.nearyou.app.auth.SessionInvalidator
import id.nearyou.app.chat.ConversationsApiClient
import id.nearyou.app.network.HttpClientFactory
import id.nearyou.app.post.PostTargetResolution
import id.nearyou.app.post.SinglePostApiClient
import id.nearyou.app.profile.ProfileApiClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

private val JSON_HEADERS = headersOf("Content-Type", "application/json")

// UUID-shaped so the "never in the diagnostic" substring checks are meaningful.
private const val CONV_ID = "0f3c1d2e-4a5b-4c6d-8e7f-901234567890"
private const val PARTNER_ID = "1a2b3c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d"
private const val REPLY_ID = "9e8d7c6b-5a49-4382-9172-6a5b4c3d2e1f"
private const val POST_ID = "2b3c4d5e-6f7a-4b8c-9d0e-1f2a3b4c5d6e"

private fun itemJson(id: String): String =
    """{"id":"$id","type":"post_liked","actor_user_id":"a-$id","target_type":"post","target_id":"t-$id",""" +
        """"body_data":{"post_excerpt":"halo"},"created_at":"2026-05-31T10:00:00Z","read_at":null}"""

/**
 * MockEngine-backed coverage of [NotificationsRepository] (§7): the HTTP status → [NotificationsOutcome]
 * mapping with no generic fallthrough (design D8), the no-PII-in-diagnostic discipline, and the mark-read
 * / mark-all-read / unread-count pass-throughs.
 */
class NotificationsRepositoryTest {
    private fun repository(
        log: (String) -> Unit = {},
        handler: MockRequestHandler,
    ): NotificationsRepository {
        val httpClient =
            HttpClientFactory.create(
                installTimeouts = false,
                apiBaseUrl = "http://test.local",
                tokenStore = InMemoryTokenStore(),
                sessionInvalidator = SessionInvalidator(InMemoryTokenStore()),
                engine = MockEngine(handler),
                installLogging = false,
                nowMillis = { 0L },
            )
        return NotificationsRepository(
            apiClient = NotificationsApiClient(httpClient),
            // The deep-link resolution clients share the one MockEngine client (the by-id reads below use it).
            singlePostApiClient = SinglePostApiClient(httpClient),
            profileApiClient = ProfileApiClient(httpClient),
            conversationsApiClient = ConversationsApiClient(httpClient),
            diagnosticLog = log,
        )
    }

    // #286: the push-tap / notification chat route resolves the partner via user-profile-read, which carries the
    // Premium flag the thread header badge renders.
    @Test
    fun `resolvePartner maps the profile read to the display identity with the Premium flag`() =
        runTest {
            val body =
                """{"userId":"u1","username":"budi","displayName":"Budi","followerCount":0,"followingCount":0,""" +
                    """"isSelf":false,"followedByViewer":false,"isPremium":true}"""
            val repo = repository { respond(body, HttpStatusCode.OK, JSON_HEADERS) }

            assertEquals(PartnerResolution.Resolved("budi", "Budi", isPremium = true), repo.resolvePartner("u1"))
        }

    // notification-reply-and-redaction-deep-link: the production seam behind the reply-target + redacted-chat
    // deep-links (the VM / screen / push tests only drive FakeNotificationsFlow).
    @Test
    fun `resolveConversationPartner reads the conversation by id and maps the partner display identity`() =
        runTest {
            val paths = mutableListOf<String>()
            val body =
                """{"conversation":{"id":"$CONV_ID","created_at":"2026-05-31T10:00:00Z","last_message_at":null},""" +
                    """"partner":{"id":"$PARTNER_ID","username":"dewi.kuliner","display_name":"Dewi Lestari","is_premium":true}}"""
            val repo =
                repository { request ->
                    paths += request.url.encodedPath
                    respond(body, HttpStatusCode.OK, JSON_HEADERS)
                }

            assertEquals(
                PartnerResolution.Resolved("dewi.kuliner", "Dewi Lestari", isPremium = true),
                repo.resolveConversationPartner(CONV_ID),
            )
            assertEquals(listOf("/api/v1/conversations/$CONV_ID"), paths, "one conversation read, no /api/v1/users/ fetch")
        }

    @Test
    fun `resolveConversationPartner maps 404 and transport failure to Unavailable with an id-free diagnostic`() =
        runTest {
            val logs = mutableListOf<String>()
            val notFound = repository(log = { logs.add(it) }) { respond("", HttpStatusCode.NotFound) }
            assertEquals(PartnerResolution.Unavailable, notFound.resolveConversationPartner(CONV_ID))
            val transport = repository(log = { logs.add(it) }) { throw RuntimeException("refused") }
            assertEquals(PartnerResolution.Unavailable, transport.resolveConversationPartner(CONV_ID))

            assertEquals(
                listOf(
                    "notifications_conversation_unavailable: status=404",
                    "notifications_conversation_unavailable: outcome=NetworkError",
                ),
                logs,
            )
            assertFalse(logs.joinToString().contains(CONV_ID), "no conversation id in the diagnostic: $logs")
        }

    @Test
    fun `resolveReplyParent reads the reply's parent post and maps it like a post target`() =
        runTest {
            val paths = mutableListOf<String>()
            val body =
                """{"id":"$POST_ID","authorUsername":"budi","authorDisplayName":"Budi","content":"halo dunia",""" +
                    """"createdAt":"2026-05-31T10:00:00Z","city_name":"Jakarta","liked_by_viewer":true,"reply_count":5,"like_count":12,""" +
                    """"imageUrl":null,"authorIsPremium":true}"""
            val repo =
                repository { request ->
                    paths += request.url.encodedPath
                    respond(body, HttpStatusCode.OK, JSON_HEADERS)
                }

            assertEquals(
                PostTargetResolution.Resolved(
                    postId = POST_ID,
                    authorUsername = "budi",
                    authorDisplayName = "Budi",
                    content = "halo dunia",
                    cityName = "Jakarta",
                    createdAtIso = "2026-05-31T10:00:00Z",
                    likedByViewer = true,
                    replyCount = 5,
                    likeCount = 12,
                    imageUrl = null,
                    authorIsPremium = true,
                ),
                repo.resolveReplyParent(REPLY_ID),
            )
            assertEquals(listOf("/api/v1/replies/$REPLY_ID/post"), paths, "the reply read, not the post read")
        }

    @Test
    fun `resolveReplyParent maps 404 to Unavailable with an id-free diagnostic`() =
        runTest {
            val logs = mutableListOf<String>()
            val repo =
                repository(log = { logs.add(it) }) {
                    respond("""{"error":{"code":"post_not_found"}}""", HttpStatusCode.NotFound, JSON_HEADERS)
                }

            assertEquals(PostTargetResolution.Unavailable, repo.resolveReplyParent(REPLY_ID))
            assertEquals(listOf("notifications_reply_target_unavailable"), logs)
            assertFalse(logs.joinToString().contains(REPLY_ID), "no reply id in the diagnostic: $logs")
        }

    @Test
    fun `first-page request targets notifications with no cursor`() =
        runTest {
            var captured: HttpRequestData? = null
            val repo =
                repository { request ->
                    captured = request
                    respond("""{"items":[]}""", HttpStatusCode.OK, JSON_HEADERS)
                }
            repo.loadFirstPage()

            val req = requireNotNull(captured)
            assertEquals("/api/v1/notifications", req.url.encodedPath)
            assertFalse(req.url.parameters.contains("cursor"), "first page omits cursor")
        }

    @Test
    fun `200 maps to Loaded carrying items and cursor`() =
        runTest {
            val body = """{"items":[${itemJson("n1")},${itemJson("n2")},${itemJson("n3")}],"next_cursor":"tok"}"""
            val repo = repository { respond(body, HttpStatusCode.OK, JSON_HEADERS) }

            val outcome = repo.loadFirstPage()
            assertIs<NotificationsOutcome.Loaded>(outcome)
            assertEquals(3, outcome.items.size)
            assertEquals("tok", outcome.nextCursor)
        }

    @Test
    fun `5xx maps to NetworkError`() =
        runTest {
            val repo = repository { respond("", HttpStatusCode.InternalServerError, JSON_HEADERS) }
            assertEquals(NotificationsOutcome.NetworkError, repo.loadFirstPage())
        }

    @Test
    fun `transport IO failure maps to NetworkError`() =
        runTest {
            val repo = repository { throw RuntimeException("connection refused") }
            assertEquals(NotificationsOutcome.NetworkError, repo.loadFirstPage())
        }

    @Test
    fun `400 maps to retryable Error with a logged diagnostic`() =
        runTest {
            val logs = mutableListOf<String>()
            val repo =
                repository(log = { logs.add(it) }) {
                    respond("""{"error":{"code":"invalid_cursor"}}""", HttpStatusCode.BadRequest, JSON_HEADERS)
                }

            assertEquals(NotificationsOutcome.Error, repo.loadFirstPage())
            assertTrue(logs.any { it.contains("400") }, "a diagnostic must be emitted on 400 (not a silent no-op): $logs")
        }

    @Test
    fun `error diagnostics carry no PII or response body`() =
        runTest {
            val logs = mutableListOf<String>()
            // A 400 body deliberately stuffed with PII-shaped values + a stale key — none may be logged.
            val piiBody =
                """{"error":{"code":"invalid_cursor"},"actor_user_id":"PII-ACTOR-UUID",""" +
                    """"target_id":"PII-TARGET-UUID","body_data":{"post_excerpt":"SECRET"}}"""
            val repo = repository(log = { logs.add(it) }) { respond(piiBody, HttpStatusCode.BadRequest, JSON_HEADERS) }
            repo.loadFirstPage()

            val joined = logs.joinToString("\n")
            assertTrue(logs.isNotEmpty(), "a diagnostic is emitted")
            assertFalse(joined.contains("PII-ACTOR-UUID"), "no actor_user_id in the diagnostic: $joined")
            assertFalse(joined.contains("PII-TARGET-UUID"), "no target_id in the diagnostic: $joined")
            assertFalse(joined.contains("SECRET"), "no body_data / response body in the diagnostic: $joined")
            assertTrue(joined.contains("400"), "the diagnostic carries the HTTP status only")
        }

    @Test
    fun `markRead pass-through maps 204 to Acknowledged 404 to NotFound and 500 to Failed`() =
        runTest {
            assertEquals(
                MarkReadResult.Acknowledged,
                repository { respond("", HttpStatusCode.NoContent) }.markRead("n1"),
            )
            assertEquals(
                MarkReadResult.NotFound,
                repository {
                    respond("""{"error":{"code":"not_found"}}""", HttpStatusCode.NotFound, JSON_HEADERS)
                }.markRead("n1"),
            )
            assertEquals(
                MarkReadResult.Failed,
                repository { respond("", HttpStatusCode.InternalServerError) }.markRead("n1"),
            )
        }

    @Test
    fun `markAllRead pass-through parses marked_read`() =
        runTest {
            val outcome =
                repository { respond("""{"marked_read":2}""", HttpStatusCode.OK, JSON_HEADERS) }.markAllRead()
            assertEquals(2, assertIs<MarkAllReadResult.Success>(outcome).markedRead)
        }

    @Test
    fun `unreadCount pass-through returns the count or null`() =
        runTest {
            assertEquals(5L, repository { respond("""{"count":5}""", HttpStatusCode.OK, JSON_HEADERS) }.unreadCount())
            assertEquals(null, repository { respond("", HttpStatusCode.InternalServerError) }.unreadCount())
        }
}
