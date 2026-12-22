package id.nearyou.app.data.profile

import id.nearyou.app.auth.InMemoryTokenStore
import id.nearyou.app.auth.SessionInvalidator
import id.nearyou.app.network.HttpClientFactory
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private val JSON_HEADERS = headersOf("Content-Type", "application/json")

/** `profile-edit` D5 — MockEngine coverage of the status → [ProfileEditOutcome] table. */
class ProfileEditRepositoryTest {
    private fun repository(handler: MockRequestHandler): ProfileEditRepository {
        val tokenStore = InMemoryTokenStore()
        val client =
            HttpClientFactory.create(
                installTimeouts = false,
                apiBaseUrl = "http://test.local",
                tokenStore = tokenStore,
                sessionInvalidator = SessionInvalidator(tokenStore),
                engine = MockEngine(handler),
                installLogging = false,
                nowMillis = { 0L },
            )
        return ProfileEditRepository(ProfileEditApiClient(client))
    }

    @Test
    fun `request is a camelCase PATCH and a blank bio is sent as null`() =
        runTest {
            var captured: HttpRequestData? = null
            val repo =
                repository { request ->
                    captured = request
                    respond("""{"displayName":"Raka"}""", HttpStatusCode.OK, JSON_HEADERS)
                }
            repo.save("Raka", "")
            assertEquals(HttpMethod.Patch, captured?.method)
            assertEquals("/api/v1/user/profile", captured?.url?.encodedPath)
            val body = Json.parseToJsonElement((captured?.body as TextContent).text).jsonObject
            assertEquals("Raka", body["displayName"]?.jsonPrimitive?.content)
            assertTrue(body["bio"] == null || body["bio"] == JsonNull, "no non-null bio")
        }

    @Test
    fun `a non-blank bio is sent`() =
        runTest {
            var captured: HttpRequestData? = null
            val repo =
                repository { request ->
                    captured = request
                    respond("""{"displayName":"Raka","bio":"Penyuka kopi"}""", HttpStatusCode.OK, JSON_HEADERS)
                }
            assertEquals(ProfileEditOutcome.Saved("Raka", "Penyuka kopi"), repo.save("Raka", "Penyuka kopi"))
            val body = Json.parseToJsonElement((captured?.body as TextContent).text).jsonObject
            assertEquals("Penyuka kopi", body["bio"]?.jsonPrimitive?.content)
        }

    @Test
    fun `statuses map to exactly one outcome`() =
        runTest {
            suspend fun outcomeFor(handler: MockRequestHandler) = repository(handler).save("Raka", "x")

            assertEquals(
                ProfileEditOutcome.Saved("Raka", null),
                outcomeFor { respond("""{"displayName":"Raka"}""", HttpStatusCode.OK, JSON_HEADERS) },
            )
            assertEquals(
                ProfileEditOutcome.Moderated,
                outcomeFor {
                    respond("""{"error":{"code":"content_moderated_profanity"}}""", HttpStatusCode.BadRequest, JSON_HEADERS)
                },
            )
            assertEquals(
                ProfileEditOutcome.NameReserved,
                outcomeFor {
                    respond("""{"error":{"code":"display_name_reserved"}}""", HttpStatusCode.BadRequest, JSON_HEADERS)
                },
            )
            assertEquals(
                ProfileEditOutcome.Invalid,
                outcomeFor { respond("""{"error":{"code":"content_too_long"}}""", HttpStatusCode.BadRequest, JSON_HEADERS) },
            )
            assertEquals(ProfileEditOutcome.Invalid, outcomeFor { respond("", HttpStatusCode.PayloadTooLarge) })
            assertEquals(
                ProfileEditOutcome.RateLimited,
                outcomeFor { respond("""{"error":{"code":"rate_limited"}}""", HttpStatusCode.TooManyRequests, JSON_HEADERS) },
            )
            assertEquals(ProfileEditOutcome.NetworkError, outcomeFor { respond("", HttpStatusCode.InternalServerError) })
            assertEquals(ProfileEditOutcome.NetworkError, outcomeFor { throw RuntimeException("connection refused") })
        }

    @Test
    fun `an unparseable 200 is a NetworkError and not Saved`() =
        runTest {
            val repo = repository { respond("not json", HttpStatusCode.OK, JSON_HEADERS) }
            assertEquals(ProfileEditOutcome.NetworkError, repo.save("Raka", ""))
        }
}
