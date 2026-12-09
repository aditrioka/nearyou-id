package id.nearyou.app.data.profile

import id.nearyou.app.auth.InMemoryTokenStore
import id.nearyou.app.auth.SessionInvalidator
import id.nearyou.app.auth.TokenPair
import id.nearyou.app.auth.TokenStore
import id.nearyou.app.network.HttpClientFactory
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

private val JSON_HEADERS = headersOf("Content-Type", "application/json")

private const val POST_JSON =
    """{"id":"p1","authorUserId":"a1","authorUsername":"raka.jkt","authorDisplayName":"Raka","content":"halo",""" +
        """"city_name":"Jakarta Selatan","createdAt":"2026-05-31T10:00:00Z",""" +
        """"liked_by_viewer":true,"reply_count":2}"""

/**
 * MockEngine coverage of the profile list seam (`mobile-profile-post-tabs` § data seam): the status →
 * [ProfilePostsOutcome] table, the request shapes, the 403 code split, and cancellation.
 */
class ProfilePostsRepositoryTest {
    private fun repository(
        tokenStore: TokenStore = InMemoryTokenStore(),
        handler: MockRequestHandler,
    ): ProfilePostsRepository {
        val httpClient =
            HttpClientFactory.create(
                installTimeouts = false,
                apiBaseUrl = "http://test.local",
                tokenStore = tokenStore,
                sessionInvalidator = SessionInvalidator(tokenStore),
                engine = MockEngine(handler),
                installLogging = false,
                nowMillis = { 0L },
            )
        return ProfilePostsRepository(ProfilePostsApiClient(httpClient))
    }

    private fun answering(
        status: HttpStatusCode,
        body: String = "",
    ) = repository { respond(body, status, JSON_HEADERS) }

    @Test
    fun `a 200 page decodes with the Global post wire`() =
        runTest {
            var captured: HttpRequestData? = null
            val repo =
                repository { request ->
                    captured = request
                    respond("""{"posts":[$POST_JSON],"nextCursor":"c2"}""", HttpStatusCode.OK, JSON_HEADERS)
                }
            val loaded = assertIs<ProfilePostsOutcome.Loaded>(repo.loadUserPosts("u1", null))
            assertEquals(listOf("p1"), loaded.posts.map { it.id })
            assertEquals("Jakarta Selatan", loaded.posts.single().cityName)
            assertEquals(true, loaded.posts.single().likedByViewer)
            assertEquals("c2", loaded.nextCursor)
            val req = requireNotNull(captured)
            assertEquals(HttpMethod.Get, req.method)
            assertEquals("/api/v1/users/u1/posts", req.url.encodedPath)
            assertNull(req.url.parameters["cursor"], "the first page sends no cursor")
            assertNull(req.headers["X-Session-Id"], "the profile lists are not session-soft-capped")
        }

    @Test
    fun `the last page has no nextCursor`() =
        runTest {
            val loaded = assertIs<ProfilePostsOutcome.Loaded>(answering(HttpStatusCode.OK, """{"posts":[]}""").loadUserPosts("u1", null))
            assertEquals(emptyList(), loaded.posts)
            assertNull(loaded.nextCursor)
        }

    @Test
    fun `the liked read hits the self-only path with the cursor`() =
        runTest {
            val requests = mutableListOf<HttpRequestData>()
            val repo =
                repository { request ->
                    requests += request
                    respond("""{"posts":[]}""", HttpStatusCode.OK, JSON_HEADERS)
                }
            assertIs<ProfilePostsOutcome.Loaded>(repo.loadLikedPosts("c9"))
            val req = requests.single()
            assertEquals("/api/v1/user/liked-posts", req.url.encodedPath)
            assertEquals("c9", req.url.parameters["cursor"])
            assertNull(req.headers["X-Session-Id"])
        }

    @Test
    fun `the private gate and the constant not-found map to their own members`() =
        runTest {
            assertEquals(
                ProfilePostsOutcome.Private,
                answering(HttpStatusCode.Forbidden, """{"error":{"code":"profile_private"}}""").loadUserPosts("u1", null),
            )
            assertEquals(
                ProfilePostsOutcome.NotFound,
                answering(HttpStatusCode.NotFound, """{"error":{"code":"user_not_found"}}""").loadUserPosts("u1", null),
            )
        }

    @Test
    fun `an auth-boundary 403 is not the private state`() =
        runTest {
            assertEquals(
                ProfilePostsOutcome.NetworkError,
                answering(HttpStatusCode.Forbidden, """{"error":{"code":"account_banned"}}""").loadUserPosts("u1", null),
            )
            // A 403 with no parseable code is not the private state either.
            assertEquals(ProfilePostsOutcome.NetworkError, answering(HttpStatusCode.Forbidden).loadLikedPosts(null))
        }

    @Test
    fun `500 and 400 map to NetworkError and Error`() =
        runTest {
            assertEquals(ProfilePostsOutcome.NetworkError, answering(HttpStatusCode.InternalServerError).loadUserPosts("u1", "c"))
            assertEquals(
                ProfilePostsOutcome.Error,
                answering(HttpStatusCode.BadRequest, """{"error":{"code":"invalid_cursor"}}""").loadUserPosts("u1", "bad"),
            )
        }

    @Test
    fun `an unparseable 200 maps to NetworkError`() =
        runTest {
            assertEquals(ProfilePostsOutcome.NetworkError, answering(HttpStatusCode.OK, """{"items":[]}""").loadLikedPosts(null))
        }

    @Test
    fun `a terminal 401 maps to SessionExpired`() =
        runTest {
            // A token is present so the Auth plugin attempts a refresh; both the read AND the refresh answer
            // 401 → terminal 401.
            val repo =
                repository(tokenStore = InMemoryTokenStore(TokenPair("at-stale", "rt-Y", 1L))) { request ->
                    when (request.url.encodedPath) {
                        "/api/v1/auth/refresh" -> respond("", HttpStatusCode.Unauthorized, JSON_HEADERS)
                        else ->
                            respond(
                                "",
                                HttpStatusCode.Unauthorized,
                                headersOf(HttpHeaders.WWWAuthenticate, "Bearer realm=\"nearyou\""),
                            )
                    }
                }
            assertEquals(ProfilePostsOutcome.SessionExpired, repo.loadUserPosts("u1", null))
        }

    @Test
    fun `a transport failure maps to NetworkError`() =
        runTest {
            val repo = repository { throw RuntimeException("connection refused") }
            assertEquals(ProfilePostsOutcome.NetworkError, repo.loadUserPosts("u1", null))
            assertEquals(ProfilePostsOutcome.NetworkError, repo.loadLikedPosts(null))
        }

    @Test
    fun `cancellation is rethrown and never mapped`() =
        runTest {
            val repo = repository { throw CancellationException("cancelled") }
            assertFailsWith<CancellationException> { repo.loadUserPosts("u1", null) }
            assertFailsWith<CancellationException> { repo.loadLikedPosts("c") }
        }
}
