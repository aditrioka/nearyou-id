package id.nearyou.app.post

import id.nearyou.app.auth.InMemoryTokenStore
import id.nearyou.app.auth.SessionInvalidator
import id.nearyou.app.network.HttpClientFactory
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private val JSON_HEADERS = headersOf("Content-Type", "application/json")

// The deployed SinglePostResponse wire: bare camelCase id/authorUsername/authorDisplayName/content/createdAt,
// and @SerialName snake_case city_name / liked_by_viewer / reply_count (verified vs SinglePostRoutes.kt).
private const val MIXED_CASE_BODY =
    """{"id":"p1","authorUsername":"budi","authorDisplayName":"Budi","content":"halo dunia",""" +
        """"createdAt":"2026-05-31T10:00:00Z","city_name":"Jakarta","liked_by_viewer":true,"reply_count":5,""" +
        """"imageUrl":"https://img.example.test/p1.jpg"}"""

// The WRONG shape: the three snake fields written as bare camelCase keys. With @SerialName snake the
// camelCase keys are ignored (ignoreUnknownKeys) and the required snake keys are absent → the parse fails.
private const val ALL_CAMEL_CASE_BODY =
    """{"id":"p1","authorUsername":"budi","authorDisplayName":"Budi","content":"halo dunia",""" +
        """"createdAt":"2026-05-31T10:00:00Z","cityName":"Jakarta","likedByViewer":true,"replyCount":5}"""

/**
 * MockEngine-backed coverage of [SinglePostApiClient.fetchFullPost] (the `single-post-read` full projection
 * the notification deep-link consumes, `mobile-notifications-deep-link-targets` task 6.1): the
 * `GET /api/v1/posts/{id}` path + method, the deployed MIXED-case parse (the three `@SerialName` snake
 * fields), the all-camelCase regression guard (the snake fields do NOT bind from camelCase keys → the parse
 * fails → `Unavailable`), the `404` / `5xx` / transport → `Unavailable` mapping, cancellation rethrow, and
 * that the minimal [SinglePostApiClient.fetchPost] projection is undisturbed.
 */
class SinglePostApiClientTest {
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
    fun `fetchFullPost targets GET api v1 posts id and parses the mixed-case wire`() =
        runTest {
            var captured: HttpRequestData? = null
            val api =
                SinglePostApiClient(
                    client { request ->
                        captured = request
                        respond(MIXED_CASE_BODY, HttpStatusCode.OK, JSON_HEADERS)
                    },
                )

            val result = api.fetchFullPost("p1")

            val req = requireNotNull(captured)
            assertEquals(HttpMethod.Get, req.method)
            assertEquals("/api/v1/posts/p1", req.url.encodedPath)
            assertTrue(result is SinglePostFullResult.Success, "expected Success, got $result")
            val post = result.post
            assertEquals("p1", post.id)
            assertEquals("budi", post.authorUsername)
            assertEquals("Budi", post.authorDisplayName)
            assertEquals("halo dunia", post.content)
            assertEquals("2026-05-31T10:00:00Z", post.createdAt)
            // The three snake_case fields bound from their @SerialName keys (the load-bearing assertion).
            assertEquals("Jakarta", post.cityName)
            assertTrue(post.likedByViewer)
            assertEquals(5, post.replyCount)
            // #388: the bare-camelCase imageUrl binds (omitted for text-only → the null default).
            assertEquals("https://img.example.test/p1.jpg", post.imageUrl)
        }

    @Test
    fun `fetchFullPost reads authorIsPremium and defaults to false`() =
        runTest {
            suspend fun flag(extra: String): Boolean {
                val body = MIXED_CASE_BODY.dropLast(1) + extra + "}"
                val api = SinglePostApiClient(client { respond(body, HttpStatusCode.OK, JSON_HEADERS) })
                return (api.fetchFullPost("p1") as SinglePostFullResult.Success).post.authorIsPremium
            }
            assertEquals(true, flag(""","authorIsPremium":true"""))
            assertEquals(false, flag(""","authorIsPremium":false"""))
            assertEquals(false, flag(""))
        }

    @Test
    fun `fetchFullPost reads like_count and hands it to the by-id target`() =
        runTest {
            suspend fun count(extra: String): Int? {
                val body = MIXED_CASE_BODY.dropLast(1) + extra + "}"
                val api = SinglePostApiClient(client { respond(body, HttpStatusCode.OK, JSON_HEADERS) })
                return (api.fetchFullPost("p1").toPostTargetResolution() as PostTargetResolution.Resolved).likeCount
            }
            assertEquals(12, count(""","like_count":12"""))
            assertEquals(0, count(""","like_count":0"""))
            assertEquals(null, count(""))
        }

    @Test
    fun `fetchFullPost does NOT bind the snake fields from all-camelCase keys - regression guard`() =
        runTest {
            val api = SinglePostApiClient(client { respond(ALL_CAMEL_CASE_BODY, HttpStatusCode.OK, JSON_HEADERS) })

            // A regression to an all-camelCase DTO would parse this body to a Success with cityName=""/
            // likedByViewer=false/replyCount=0; the required snake keys being absent makes the parse fail →
            // Unavailable. This is what stops the silent-mis-parse bug from reappearing.
            assertEquals(SinglePostFullResult.Unavailable, api.fetchFullPost("p1"))
        }

    @Test
    fun `fetchFullPost maps 404 to Unavailable`() =
        runTest {
            val api = SinglePostApiClient(client { respondError(HttpStatusCode.NotFound) })
            assertEquals(SinglePostFullResult.Unavailable, api.fetchFullPost("p1"))
        }

    @Test
    fun `fetchFullPost maps 500 to Unavailable`() =
        runTest {
            val api = SinglePostApiClient(client { respondError(HttpStatusCode.InternalServerError) })
            assertEquals(SinglePostFullResult.Unavailable, api.fetchFullPost("p1"))
        }

    @Test
    fun `fetchFullPost maps a malformed 200 body to Unavailable`() =
        runTest {
            val api = SinglePostApiClient(client { respond("not json", HttpStatusCode.OK, JSON_HEADERS) })
            assertEquals(SinglePostFullResult.Unavailable, api.fetchFullPost("p1"))
        }

    @Test
    fun `cancellation mid-fetchFullPost propagates rather than mapping to Unavailable`() =
        runTest {
            val api =
                SinglePostApiClient(
                    client {
                        delay(60_000) // never completes within the job's lifetime
                        respond(MIXED_CASE_BODY, HttpStatusCode.OK, JSON_HEADERS)
                    },
                )
            var completed = false
            val job =
                launch {
                    api.fetchFullPost("p1")
                    completed = true
                }
            delay(100)
            job.cancel()
            job.join()

            assertTrue(job.isCancelled, "the in-flight fetchFullPost job is cancelled, not hung")
            assertFalse(completed, "fetchFullPost did not silently complete with Unavailable after cancellation")
        }

    // notification-reply-and-redaction-deep-link task 7.4: the reply → parent read shares the full-projection
    // decode path (one private helper), so the same mixed-case parse + Unavailable mapping hold.
    @Test
    fun `fetchReplyParentPost targets GET api v1 replies id post and parses the mixed-case wire`() =
        runTest {
            var captured: HttpRequestData? = null
            val api =
                SinglePostApiClient(
                    client { request ->
                        captured = request
                        respond(MIXED_CASE_BODY, HttpStatusCode.OK, JSON_HEADERS)
                    },
                )

            val result = api.fetchReplyParentPost("r1")

            val req = requireNotNull(captured)
            assertEquals(HttpMethod.Get, req.method)
            assertEquals("/api/v1/replies/r1/post", req.url.encodedPath)
            assertTrue(result is SinglePostFullResult.Success, "expected Success, got $result")
            assertEquals("p1", result.post.id, "the body is the PARENT post")
            assertEquals("Jakarta", result.post.cityName)
            assertTrue(result.post.likedByViewer)
            assertEquals(5, result.post.replyCount)
        }

    @Test
    fun `fetchReplyParentPost maps 404 500 and transport failure to Unavailable`() =
        runTest {
            val notFound = SinglePostApiClient(client { respondError(HttpStatusCode.NotFound) })
            val serverError = SinglePostApiClient(client { respondError(HttpStatusCode.InternalServerError) })
            val transport = SinglePostApiClient(client { throw RuntimeException("refused") })
            assertEquals(SinglePostFullResult.Unavailable, notFound.fetchReplyParentPost("r1"))
            assertEquals(SinglePostFullResult.Unavailable, serverError.fetchReplyParentPost("r1"))
            assertEquals(SinglePostFullResult.Unavailable, transport.fetchReplyParentPost("r1"))
        }

    @Test
    fun `the minimal fetchPost projection is undisturbed`() =
        runTest {
            // The post-detail freshness fetch still parses its minimal projection (content / editedAt /
            // isAuthor / city_name) — the full-projection addition did not change it.
            val api =
                SinglePostApiClient(
                    client {
                        respond(
                            """{"content":"teks baru","editedAt":"2026-06-01T00:00:00Z","isAuthor":true,"city_name":"Bandung"}""",
                            HttpStatusCode.OK,
                            JSON_HEADERS,
                        )
                    },
                )
            val result = api.fetchPost("p1")
            assertTrue(result is SinglePostApiResult.Success, "expected Success, got $result")
            assertEquals("teks baru", result.post.content)
            assertEquals("2026-06-01T00:00:00Z", result.post.editedAt)
            assertTrue(result.post.isAuthor)
            assertEquals("Bandung", result.post.cityName)
        }
}
