package id.nearyou.app.data.guest

import id.nearyou.app.network.HttpClientFactory
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val SESSION_PATH = "/api/v1/guest/session"
private const val FEED_PATH = "/api/v1/guest/timeline/global"
private const val FEED_BODY =
    """{"posts":[{"id":"p1","authorUsername":"dewi.kuliner","authorDisplayName":"Dewi Lestari","content":"c",""" +
        """"city_name":"Jakarta","createdAt":"2026-12-01T10:00:00Z","reply_count":2}]}"""

/** `mobile-guest-browse` § "Guest token lifecycle on the device", through the real unauthenticated client. */
class GuestFeedRepositoryTest {
    private val requests = mutableListOf<HttpRequestData>()
    private val logs = mutableListOf<String>()

    // The server's answers; each test overrides what it is about.
    private var issued = 0
    private var session: MockRequestHandleScope.() -> HttpResponseData = {
        json("""{"guest_token":"token-${++issued}","expires_in":86400}""")
    }
    private var feed: MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { json(FEED_BODY) }

    private fun MockRequestHandleScope.json(
        body: String,
        status: HttpStatusCode = HttpStatusCode.OK,
    ) = respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))

    private fun repository(store: GuestTokenStore) =
        GuestFeedRepository(
            apiClient =
                GuestApiClient(
                    HttpClientFactory.createUnauthenticated(
                        apiBaseUrl = "http://test.local",
                        engine =
                            MockEngine { request ->
                                requests += request
                                if (request.url.encodedPath == SESSION_PATH) session() else feed(request)
                            },
                        installLogging = false,
                        installTimeouts = false,
                    ),
                ),
            tokenStore = store,
            diagnosticLog = { logs += it },
        )

    private fun paths() = requests.map { it.url.encodedPath }

    private fun HttpRequestData.authorization() = headers[HttpHeaders.Authorization]

    @Test
    fun `token is requested once and reused`() =
        runTest {
            val store = InMemoryGuestTokenStore()
            val repository = repository(store)

            val first = assertIs<GuestFeedOutcome.Loaded>(repository.load())
            repository.load()

            assertEquals(listOf("p1"), first.posts.map { it.id })
            assertEquals(listOf(SESSION_PATH, FEED_PATH, FEED_PATH), paths())
            assertEquals(HttpMethod.Post, requests[0].method)
            assertNull(requests[0].authorization(), "the session request carries no credential")
            assertEquals(listOf<String?>("Guest token-1", "Guest token-1"), requests.drop(1).map { it.authorization() })
            assertEquals("token-1", store.token)
        }

    @Test
    fun `authorIsPremium decodes and is false when absent`() =
        runTest {
            suspend fun flag(extra: String): Boolean {
                feed = { json(FEED_BODY.replace(""""reply_count":2}""", """"reply_count":2$extra}""")) }
                return assertIs<GuestFeedOutcome.Loaded>(repository(InMemoryGuestTokenStore("kept")).load()).posts.single().authorIsPremium
            }
            assertEquals(true, flag(""","authorIsPremium":true"""))
            assertEquals(false, flag(""","authorIsPremium":false"""))
            assertEquals(false, flag(""))
        }

    @Test
    fun `like_count decodes and is null when absent`() =
        runTest {
            suspend fun count(extra: String): Int? {
                feed = { json(FEED_BODY.replace(""""reply_count":2}""", """"reply_count":2$extra}""")) }
                return assertIs<GuestFeedOutcome.Loaded>(repository(InMemoryGuestTokenStore("kept")).load()).posts.single().likeCount
            }
            assertEquals(12, count(""","like_count":12"""))
            assertEquals(0, count(""","like_count":0"""))
            assertNull(count(""))
        }

    @Test
    fun `a stored token skips issuance`() =
        runTest {
            assertIs<GuestFeedOutcome.Loaded>(repository(InMemoryGuestTokenStore("kept")).load())

            assertEquals(listOf(FEED_PATH), paths())
            assertEquals("Guest kept", requests.single().authorization())
        }

    @Test
    fun `an expired stored token is replaced once`() =
        runTest {
            val store = InMemoryGuestTokenStore("expired")
            feed = { if (it.authorization() == "Guest expired") json("{}", HttpStatusCode.Unauthorized) else json(FEED_BODY) }

            assertIs<GuestFeedOutcome.Loaded>(repository(store).load())

            assertEquals(listOf(FEED_PATH, SESSION_PATH, FEED_PATH), paths())
            assertEquals("Guest token-1", requests.last().authorization())
            assertEquals("token-1", store.token)
        }

    @Test
    fun `repeated 401 stops after one session and two feed requests`() =
        runTest {
            feed = { json("{}", HttpStatusCode.Unauthorized) }

            assertEquals(GuestFeedOutcome.Error, repository(InMemoryGuestTokenStore("expired")).load())

            assertEquals(listOf(FEED_PATH, SESSION_PATH, FEED_PATH), paths())
        }

    @Test
    fun `a refused token request makes no feed request`() =
        runTest {
            session = { json("{}", HttpStatusCode.TooManyRequests) }

            assertEquals(GuestFeedOutcome.NetworkLimited, repository(InMemoryGuestTokenStore()).load())

            assertEquals(listOf(SESSION_PATH), paths())
        }

    @Test
    fun `an expired token on a limited network is dropped`() =
        runTest {
            val store = InMemoryGuestTokenStore("expired")
            feed = { json("{}", HttpStatusCode.Unauthorized) }
            session = { json("{}", HttpStatusCode.TooManyRequests) }

            assertEquals(GuestFeedOutcome.NetworkLimited, repository(store).load())

            assertNull(store.token)
        }

    @Test
    fun `the hourly cap maps to LimitReached`() =
        runTest {
            feed = { json("""{"posts":[],"upsell":{"hard":true}}""") }

            assertEquals(GuestFeedOutcome.LimitReached, repository(InMemoryGuestTokenStore("t")).load())
        }

    @Test
    fun `every other failure maps to Error and logs no token`() =
        runTest {
            val store = InMemoryGuestTokenStore("stored-token")
            feed = { json("{}", HttpStatusCode.InternalServerError) }
            assertEquals(GuestFeedOutcome.Error, repository(store).load())
            feed = { json("not json") }
            assertEquals(GuestFeedOutcome.Error, repository(store).load())
            feed = { throw RuntimeException("connection refused for stored-token") }
            assertEquals(GuestFeedOutcome.Error, repository(store).load())
            session = { json("{}", HttpStatusCode.ServiceUnavailable) }
            assertEquals(GuestFeedOutcome.Error, repository(InMemoryGuestTokenStore()).load())

            assertEquals(4, logs.size)
            assertTrue(logs.any { it.contains("500") } && logs.any { it.contains("503") }, "a status is logged: $logs")
            assertFalse(logs.any { it.contains("stored-token") }, "no token in the log: $logs")
            assertEquals("stored-token", store.token, "only a 401 drops the token")
        }
}
