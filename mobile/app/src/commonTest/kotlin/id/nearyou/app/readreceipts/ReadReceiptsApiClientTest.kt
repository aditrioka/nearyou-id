package id.nearyou.app.readreceipts

import id.nearyou.app.auth.InMemoryTokenStore
import id.nearyou.app.auth.SessionInvalidator
import id.nearyou.app.network.HttpClientFactory
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val JSON_HEADERS = headersOf("Content-Type", "application/json")

private fun OutgoingContent.bodyText(): String = (this as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString() ?: ""

/** MockEngine-backed coverage of [ReadReceiptsApiClient]: GET parse + PATCH request/mapping (follows HideDistanceApiClientTest). */
class ReadReceiptsApiClientTest {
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
    fun fetchParsesTheSwitch() =
        runTest {
            var captured: HttpRequestData? = null
            val api =
                ReadReceiptsApiClient(
                    client { request ->
                        captured = request
                        respond("""{"readReceipts":false}""", HttpStatusCode.OK, JSON_HEADERS)
                    },
                )
            assertEquals(false, api.fetch())
            val req = requireNotNull(captured)
            assertEquals("/api/v1/user/read-receipts", req.url.encodedPath)
            assertEquals(HttpMethod.Get, req.method)
        }

    @Test
    fun fetchMapsANon200AndABadBodyToNull() =
        runTest {
            assertNull(ReadReceiptsApiClient(client { respond("", HttpStatusCode.InternalServerError) }).fetch())
            assertNull(ReadReceiptsApiClient(client { respond("""{"other":1}""", HttpStatusCode.OK, JSON_HEADERS) }).fetch())
            assertNull(ReadReceiptsApiClient(client { throw IOException("offline") }).fetch(), "a transport failure")
        }

    @Test
    fun setIssuesOnePatchCarryingTheValue() =
        runTest {
            var captured: HttpRequestData? = null
            var calls = 0
            val api =
                ReadReceiptsApiClient(
                    client { request ->
                        captured = request
                        calls++
                        respond("""{"readReceipts":false}""", HttpStatusCode.OK, JSON_HEADERS)
                    },
                )
            assertTrue(api.set(false))
            val req = requireNotNull(captured)
            assertEquals("/api/v1/user/read-receipts", req.url.encodedPath)
            assertEquals(HttpMethod.Patch, req.method)
            assertTrue(req.body.bodyText().contains("\"readReceipts\":false"))
            assertEquals(1, calls, "exactly one PATCH issued")
        }

    @Test
    fun setMapsANon200ToFalse() =
        runTest {
            assertFalse(ReadReceiptsApiClient(client { respond("", HttpStatusCode.InternalServerError) }).set(true))
            assertFalse(ReadReceiptsApiClient(client { throw IOException("offline") }).set(true), "a transport failure")
        }
}
