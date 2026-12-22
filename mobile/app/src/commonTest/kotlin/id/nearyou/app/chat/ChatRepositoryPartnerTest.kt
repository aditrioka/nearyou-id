package id.nearyou.app.chat

import id.nearyou.app.auth.InMemoryTokenStore
import id.nearyou.app.auth.SessionInvalidator
import id.nearyou.app.network.HttpClientFactory
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

private val JSON = headersOf("Content-Type", "application/json")

private fun byIdBody(cityField: String) =
    """{"conversation":{"id":"c1","created_at":"2026-06-01T10:00:00Z"},""" +
        """"partner":{"id":"u2","username":"dewi","display_name":"Dewi Lestari","is_premium":true$cityField},""" +
        """"unread_count":0}"""

/** `chat-thread-header-menu` § "The partner read maps the by-id body": [ChatRepository.loadPartner] over MockEngine. */
class ChatRepositoryPartnerTest {
    private fun repository(handler: MockRequestHandler): ChatRepository {
        val client: HttpClient =
            HttpClientFactory.create(
                installTimeouts = false,
                apiBaseUrl = "http://test.local",
                tokenStore = InMemoryTokenStore(),
                sessionInvalidator = SessionInvalidator(InMemoryTokenStore()),
                engine = MockEngine(handler),
                installLogging = false,
                nowMillis = { 0L },
            )
        return ChatRepository(ChatMessagesApiClient(client), ConversationsApiClient(client))
    }

    @Test
    fun `The partner read maps the by-id body`() =
        runTest {
            var call = 0
            val paths = mutableListOf<String>()
            val repository =
                repository { request ->
                    paths += request.url.encodedPath
                    when (call++) {
                        0 -> respond(byIdBody(""","location_city":"Jakarta Selatan""""), HttpStatusCode.OK, JSON)
                        1 -> respond(byIdBody(""), HttpStatusCode.OK, JSON)
                        2 -> respond("", HttpStatusCode.NotFound)
                        else -> throw IllegalStateException("connection reset")
                    }
                }

            val outcomes = List(4) { repository.loadPartner("c1") }

            // The shared client retries a GET that throws twice more (HttpClientFactory, docs/11 § 2.6): 3 + 3 calls.
            assertEquals(List(6) { "/api/v1/conversations/c1" }, paths)
            assertEquals(
                ThreadPartnerOutcome.Loaded(ThreadPartner("u2", "dewi", "Dewi Lestari", true, "Jakarta Selatan")),
                outcomes[0],
            )
            assertEquals(ThreadPartnerOutcome.Loaded(ThreadPartner("u2", "dewi", "Dewi Lestari", true, null)), outcomes[1])
            assertEquals(ThreadPartnerOutcome.Unavailable, outcomes[2])
            assertEquals(ThreadPartnerOutcome.Unavailable, outcomes[3])
        }

    @Test
    fun `An empty 200 body is Unavailable`() =
        runTest {
            val repository = repository { respond("{}", HttpStatusCode.OK, JSON) }
            assertEquals(ThreadPartnerOutcome.Unavailable, repository.loadPartner("c1"))
        }
}
