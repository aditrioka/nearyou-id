package id.nearyou.app.timeline

import id.nearyou.app.auth.InMemoryTokenStore
import id.nearyou.app.auth.SessionInvalidator
import id.nearyou.app.network.HttpClientFactory
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val JSON_HEADERS = headersOf("Content-Type", "application/json")

/** A 200 body whose post object uses the SHIPPED Global wire (camelCase authorUserId/authorUsername/
 *  authorDisplayName/createdAt/nextCursor; snake city_name/liked_by_viewer/reply_count) and — because
 *  Global has no spatial filter — carries NO `distanceM`. NOT the spec's stale snake_case example. */
private const val MIXED_CASE_BODY =
    """{"posts":[{"id":"p1","authorUserId":"a-1","authorUsername":"dewi.kuliner","authorDisplayName":"Dewi Lestari",""" +
        """"content":"halo",""" +
        """"city_name":"Jakarta","createdAt":"2026-05-31T10:00:00Z","liked_by_viewer":true,""" +
        """"reply_count":3}],"nextCursor":"tok"}"""

/**
 * MockEngine-backed coverage of [GlobalTimelineApiClient] (8.2): the request path carries NO spatial
 * params / first-page cursor, the `X-Session-Id` header, parsing against the SHIPPED distance-less
 * mixed-case wire, optional `nextCursor`/`upsell` tolerance, the snake_case-only negative regression
 * (guards the stale-spec assumption), and the non-2xx → result mapping.
 */
class GlobalTimelineApiClientTest {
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
    fun `fetchGlobal targets the canonical path with no spatial params and omits the first-page cursor`() =
        runTest {
            var captured: HttpRequestData? = null
            val api =
                GlobalTimelineApiClient(
                    client { request ->
                        captured = request
                        respond("""{"posts":[]}""", HttpStatusCode.OK, JSON_HEADERS)
                    },
                )
            api.fetchGlobal(sessionId = "sess-abc")

            val req = requireNotNull(captured)
            assertEquals("/api/v1/timeline/global", req.url.encodedPath)
            assertFalse(req.url.parameters.contains("lat"), "Global has no spatial filter: no lat")
            assertFalse(req.url.parameters.contains("lng"), "Global has no spatial filter: no lng")
            assertFalse(req.url.parameters.contains("radius_m"), "Global has no spatial filter: no radius_m")
            assertFalse(req.url.parameters.contains("cursor"), "first-page request must omit cursor")
        }

    @Test
    fun `X-Session-Id header is sent and equals the shared provider id and matches the well-formed regex`() =
        runTest {
            var sessionHeader: String? = null
            val id = SessionIdProvider().sessionId
            val api =
                GlobalTimelineApiClient(
                    client { request ->
                        sessionHeader = request.headers["X-Session-Id"]
                        respond("""{"posts":[]}""", HttpStatusCode.OK, JSON_HEADERS)
                    },
                )
            api.fetchGlobal(sessionId = id)

            assertEquals(id, sessionHeader)
            assertTrue(Regex("^[A-Za-z0-9-]{1,64}$").matches(requireNotNull(sessionHeader)))
        }

    @Test
    fun `a passed cursor is sent as the cursor param`() =
        runTest {
            var captured: HttpRequestData? = null
            val api =
                GlobalTimelineApiClient(
                    client { request ->
                        captured = request
                        respond("""{"posts":[]}""", HttpStatusCode.OK, JSON_HEADERS)
                    },
                )
            api.fetchGlobal(sessionId = "s", cursor = "tok-2")

            assertEquals("tok-2", requireNotNull(captured).url.parameters["cursor"])
        }

    @Test
    fun `a load-more request carries the cursor and still no spatial params`() =
        runTest {
            // The load-more page (GlobalTimelineRepository.loadMore → fetchGlobal(cursor=…)): the cursor
            // is sent AND Global stays spatial-filter-free (no lat / lng / radius_m), unlike Nearby's
            // anchor-bearing load-more.
            var captured: HttpRequestData? = null
            val api =
                GlobalTimelineApiClient(
                    client { request ->
                        captured = request
                        respond("""{"posts":[]}""", HttpStatusCode.OK, JSON_HEADERS)
                    },
                )
            api.fetchGlobal(sessionId = "s", cursor = "c1")

            val req = requireNotNull(captured)
            assertEquals("c1", req.url.parameters["cursor"], "the load-more cursor is sent")
            assertFalse(req.url.parameters.contains("lat"), "Global load-more has no spatial filter: no lat")
            assertFalse(req.url.parameters.contains("lng"), "Global load-more has no spatial filter: no lng")
            assertFalse(req.url.parameters.contains("radius_m"), "Global load-more has no spatial filter: no radius_m")
        }

    // post-likes § "The app shows the like count of every post it lists": a missing key means "not known", never 0.
    @Test
    fun `like_count decodes and is null when absent`() =
        runTest {
            suspend fun count(extra: String): Int? {
                val body = MIXED_CASE_BODY.replace(""""reply_count":3}""", """"reply_count":3$extra}""")
                val api = GlobalTimelineApiClient(client { respond(body, HttpStatusCode.OK, JSON_HEADERS) })
                return assertIsSuccess(api.fetchGlobal(sessionId = "s")).posts.single().likeCount
            }
            assertEquals(12, count(""","like_count":12"""))
            assertEquals(0, count(""","like_count":0"""))
            assertNull(count(""))
        }

    // content-author-premium-badge: true and false decode; an older backend without the key means no badge.
    @Test
    fun `authorIsPremium decodes and is false when absent`() =
        runTest {
            suspend fun flag(extra: String): Boolean {
                val body = MIXED_CASE_BODY.replace(""""reply_count":3}""", """"reply_count":3$extra}""")
                val api = GlobalTimelineApiClient(client { respond(body, HttpStatusCode.OK, JSON_HEADERS) })
                return assertIsSuccess(api.fetchGlobal(sessionId = "s")).posts.single().authorIsPremium
            }
            assertEquals(true, flag(""","authorIsPremium":true"""))
            assertEquals(false, flag(""","authorIsPremium":false"""))
            assertEquals(false, flag(""))
        }

    // timeline-card-edited-badge: the bare camelCase `editedAt` decodes when present; an absent key is null.
    @Test
    fun `editedAt decodes when present and is null when absent`() =
        runTest {
            val editedBody = MIXED_CASE_BODY.replace(""""reply_count":3}""", """"reply_count":3,"editedAt":"2026-05-31T11:00:00Z"}""")
            val editedApi = GlobalTimelineApiClient(client { respond(editedBody, HttpStatusCode.OK, JSON_HEADERS) })
            assertEquals("2026-05-31T11:00:00Z", assertIsSuccess(editedApi.fetchGlobal(sessionId = "s")).posts.single().editedAt)
            val plainApi = GlobalTimelineApiClient(client { respond(MIXED_CASE_BODY, HttpStatusCode.OK, JSON_HEADERS) })
            assertNull(assertIsSuccess(plainApi.fetchGlobal(sessionId = "s")).posts.single().editedAt)
        }

    @Test
    fun `full post shape parses against the shipped distance-less mixed-case wire`() =
        runTest {
            val api = GlobalTimelineApiClient(client { respond(MIXED_CASE_BODY, HttpStatusCode.OK, JSON_HEADERS) })
            val result = api.fetchGlobal(sessionId = "s")

            val body = assertIsSuccess(result)
            assertEquals(1, body.posts.size)
            val post = body.posts.first()
            assertEquals("p1", post.id)
            assertEquals("a-1", post.authorUserId)
            assertEquals("dewi.kuliner", post.authorUsername)
            assertEquals("Dewi Lestari", post.authorDisplayName)
            assertEquals("halo", post.content)
            assertEquals("Jakarta", post.cityName)
            assertEquals("2026-05-31T10:00:00Z", post.createdAt)
            assertTrue(post.likedByViewer)
            assertEquals(3, post.replyCount)
            assertEquals("tok", body.nextCursor)
            assertNull(body.upsell, "absent upsell tolerated → null")
        }

    @Test
    fun `a body that still carries coordinates parses and the DTO declares none`() =
        runTest {
            // timeline-display-only-location: an older server may still send them.
            val body = MIXED_CASE_BODY.replace(""""content":"halo",""", """"content":"halo","latitude":-6.21,"longitude":106.85,""")
            val api = GlobalTimelineApiClient(client { respond(body, HttpStatusCode.OK, JSON_HEADERS) })
            val post = assertIsSuccess(api.fetchGlobal(sessionId = "s")).posts.single()
            assertEquals(
                setOf(
                    "id",
                    "authorUserId",
                    "authorUsername",
                    "authorDisplayName",
                    "content",
                    "city_name",
                    "createdAt",
                    "liked_by_viewer",
                    "reply_count",
                ),
                Json.encodeToJsonElement(GlobalPostDto.serializer(), post).jsonObject.keys,
            )
        }

    @Test
    fun `upsell soft and hard parse`() =
        runTest {
            val softApi =
                GlobalTimelineApiClient(
                    client { respond("""{"posts":[],"upsell":{"soft":true}}""", HttpStatusCode.OK, JSON_HEADERS) },
                )
            assertEquals(true, assertIsSuccess(softApi.fetchGlobal(sessionId = "s")).upsell?.soft)

            val hardApi =
                GlobalTimelineApiClient(
                    client { respond("""{"posts":[],"nextCursor":null,"upsell":{"hard":true}}""", HttpStatusCode.OK, JSON_HEADERS) },
                )
            val hardBody = assertIsSuccess(hardApi.fetchGlobal(sessionId = "s"))
            assertTrue(hardBody.posts.isEmpty())
            assertEquals(true, hardBody.upsell?.hard)
        }

    @Test
    fun `empty city_name parses to empty string`() =
        runTest {
            val body =
                """{"posts":[{"id":"p1","authorUserId":"a","authorUsername":"u","authorDisplayName":"D",""" +
                    """"content":"c",""" +
                    """"city_name":"","createdAt":"t","liked_by_viewer":false,"reply_count":0}]}"""
            val api = GlobalTimelineApiClient(client { respond(body, HttpStatusCode.OK, JSON_HEADERS) })
            assertEquals("", assertIsSuccess(api.fetchGlobal(sessionId = "s")).posts.first().cityName)
        }

    // ---- Negative regression: the shipped wire is mixed-case, NOT the spec's snake_case example. ----

    @Test
    fun `snake_case-only post body fails to parse camelCase wire binding is required`() {
        val json =
            Json {
                ignoreUnknownKeys = true
                explicitNulls = false
            }
        // author_user_id / author_username / author_display_name / created_at are snake_case (the
        // stale spec JSON shape); the REQUIRED camelCase fields are then absent → decoding throws. A
        // fixture MUST use the shipped mixed-case keys, so regenerating the DTO from a stale spec
        // example cannot silently slip in.
        val snakePost =
            """{"id":"p1","author_user_id":"a","author_username":"u","author_display_name":"D",""" +
                """"content":"c",""" +
                """"city_name":"X","created_at":"t","liked_by_viewer":false,"reply_count":0}"""
        assertFailsWithSerialization { json.decodeFromString(GlobalPostDto.serializer(), snakePost) }
    }

    @Test
    fun `snake_case next_cursor does NOT populate the camelCase nextCursor`() {
        val json =
            Json {
                ignoreUnknownKeys = true
                explicitNulls = false
            }
        val parsed = json.decodeFromString(GlobalResponseDto.serializer(), """{"posts":[],"next_cursor":"tok"}""")
        assertNull(parsed.nextCursor, "snake_case next_cursor must be ignored (shipped wire is camelCase nextCursor)")
    }

    // ---- Non-2xx / transport mapping (the repository keys outcome on these). ----

    @Test
    fun `non-2xx maps to HttpError carrying the status`() =
        runTest {
            val api400 =
                GlobalTimelineApiClient(
                    client { respond("""{"error":{"code":"invalid_cursor"}}""", HttpStatusCode.BadRequest, JSON_HEADERS) },
                )
            assertEquals(400, assertIsHttpError(api400.fetchGlobal(sessionId = "s")).status)

            val api500 = GlobalTimelineApiClient(client { respond("", HttpStatusCode.InternalServerError, JSON_HEADERS) })
            assertEquals(500, assertIsHttpError(api500.fetchGlobal(sessionId = "s")).status)
        }

    @Test
    fun `transport failure maps to NetworkError`() =
        runTest {
            val api = GlobalTimelineApiClient(client { throw RuntimeException("connection refused") })
            assertTrue(api.fetchGlobal(sessionId = "s") is GlobalApiResult.NetworkError)
        }
}

private fun assertIsSuccess(result: GlobalApiResult): GlobalResponseDto {
    assertTrue(result is GlobalApiResult.Success, "expected Success, was $result")
    return result.body
}

private fun assertIsHttpError(result: GlobalApiResult): GlobalApiResult.HttpError {
    assertTrue(result is GlobalApiResult.HttpError, "expected HttpError, was $result")
    return result
}

private inline fun assertFailsWithSerialization(block: () -> Unit) {
    try {
        block()
    } catch (_: SerializationException) {
        return
    }
    throw AssertionError("expected a SerializationException (snake_case body must not decode against the camelCase wire)")
}
