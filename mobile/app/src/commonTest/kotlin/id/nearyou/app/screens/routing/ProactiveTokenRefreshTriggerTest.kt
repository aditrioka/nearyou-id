package id.nearyou.app.screens.routing

import id.nearyou.app.auth.InMemoryTokenStore
import id.nearyou.app.auth.SessionInvalidator
import id.nearyou.app.auth.TokenPair
import id.nearyou.app.auth.TokenRefresher
import id.nearyou.app.auth.TokenStore
import id.nearyou.app.auth.respondSessionRefused
import id.nearyou.app.network.HttpClientFactory
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

private const val NOW = 1_000_000L
private const val REFRESH_OK_BODY =
    """{"access_token":"at-new","refresh_token":"rt-new","expires_in":900}"""
private val JSON_CT = headersOf(HttpHeaders.ContentType, "application/json")

/**
 * 9.3 — [ProactiveTokenRefreshTrigger] window logic (mobile-session-expiry-and-proactive-refresh, D3).
 * Drives the expiry comparison with the injected `nowMillis` seam (precedent `AuthApiClient.kt:93`)
 * plus a call-counting MockEngine: `<5 min` to expiry on resume ⇒ one non-blocking refresh; `>5 min`
 * ⇒ none; no stored token ⇒ none; a rejected refresh token ⇒ `invalidate()` (store cleared) → the
 * reliable re-route. The shared single-flight is covered by `TokenRefresherTest`.
 */
class ProactiveTokenRefreshTriggerTest {
    private fun trigger(
        store: TokenStore,
        refreshAnswer: MockRequestHandleScope.() -> HttpResponseData = { respond(REFRESH_OK_BODY, HttpStatusCode.OK, JSON_CT) },
        onRefresh: () -> Unit = {},
    ): ProactiveTokenRefreshTrigger {
        val invalidator = SessionInvalidator(store)
        val client =
            HttpClientFactory.create(
                installTimeouts = false,
                apiBaseUrl = "http://test.local",
                tokenStore = store,
                sessionInvalidator = invalidator,
                engine =
                    MockEngine { request ->
                        if (request.url.encodedPath == "/api/v1/auth/refresh") {
                            onRefresh()
                            refreshAnswer()
                        } else {
                            respond("[]", HttpStatusCode.OK, JSON_CT)
                        }
                    },
                installLogging = false,
                nowMillis = { NOW },
            )
        val refresher = TokenRefresher(store, invalidator) { NOW }
        return ProactiveTokenRefreshTrigger(store, refresher, client) { NOW }
    }

    @Test
    fun withinExpiryWindow_refreshesOnce() =
        runTest {
            var calls = 0
            // 4 min to expiry → inside the 5-min window.
            val store = InMemoryTokenStore(TokenPair("at", "rt", NOW + 4L * 60 * 1000))
            trigger(store, onRefresh = { calls++ }).onResume()
            assertEquals(1, calls, "<5 min to expiry ⇒ exactly one proactive POST /api/v1/auth/refresh")
        }

    @Test
    fun outsideExpiryWindow_doesNotRefresh() =
        runTest {
            var calls = 0
            // 10 min to expiry → outside the 5-min window.
            val store = InMemoryTokenStore(TokenPair("at", "rt", NOW + 10L * 60 * 1000))
            trigger(store, onRefresh = { calls++ }).onResume()
            assertEquals(0, calls, ">5 min to expiry ⇒ no proactive refresh")
        }

    @Test
    fun noStoredToken_doesNotRefresh() =
        runTest {
            var calls = 0
            trigger(InMemoryTokenStore(), onRefresh = { calls++ }).onResume()
            assertEquals(0, calls, "not signed in ⇒ nothing to refresh")
        }

    @Test
    fun rejectedRefreshToken_invalidatesAndReRoutes() =
        runTest {
            var calls = 0
            // 1 min to expiry (inside the window); the refresh endpoint rejects the refresh token.
            val store = InMemoryTokenStore(TokenPair("at", "rt", NOW + 60L * 1000))
            trigger(store, refreshAnswer = { respondSessionRefused() }, onRefresh = { calls++ }).onResume()
            assertEquals(1, calls, "within window ⇒ the proactive refresh is attempted")
            assertNull(store.read(), "a rejected refresh token funnels through invalidate() → store cleared (re-route)")
        }

    // #677: the proactive path follows the reactive one. `ProactiveRefreshEffect` swallows the failure.
    @Test
    fun proxy403_keepsTheSession_andTheNextResumeRefreshesAgain() =
        runTest {
            var calls = 0
            val original = TokenPair("at", "rt", NOW + 60L * 1000)
            val store = InMemoryTokenStore(original)
            val trigger =
                trigger(
                    store,
                    // The first resume's POST and its one retry are blocked; the next resume gets through.
                    refreshAnswer = {
                        if (calls <= 2) {
                            respond("<html></html>", HttpStatusCode.Forbidden, headersOf(HttpHeaders.ContentType, "text/html"))
                        } else {
                            respond(REFRESH_OK_BODY, HttpStatusCode.OK, JSON_CT)
                        }
                    },
                    onRefresh = { calls++ },
                )

            assertFailsWith<IOException> { trigger.onResume() }
            assertEquals(2, calls, "the POST and its one retry")
            assertEquals(original, store.read(), "the token pair is kept")

            trigger.onResume()
            assertEquals(3, calls)
            assertEquals("rt-new", store.read()?.refreshToken, "the next resume recovers")
            assertEquals(0, store.clearCount, "the session was never invalidated")
        }

    @Test
    fun afterProactiveRefresh_nextRequestAttachesTheNewAccessToken() =
        runTest {
            // 2026-06-10 audit, finding 05-#4: the Auth plugin caches BearerTokens
            // from loadTokens, so a PROACTIVE refresh (which writes the store but
            // never runs the plugin's own refreshTokens path) left requests
            // attaching the STALE access token — defeating the preemptive goal.
            // The trigger now clears the provider cache; this pins it end-to-end.
            val store = InMemoryTokenStore(TokenPair("at-old", "rt-old", NOW + 60L * 1000))
            val invalidator = SessionInvalidator(store)
            val seenAuthHeaders = mutableListOf<String?>()
            val client =
                HttpClientFactory.create(
                    installTimeouts = false,
                    apiBaseUrl = "http://test.local",
                    tokenStore = store,
                    sessionInvalidator = invalidator,
                    engine =
                        MockEngine { request ->
                            if (request.url.encodedPath == "/api/v1/auth/refresh") {
                                respond(REFRESH_OK_BODY, HttpStatusCode.OK, JSON_CT)
                            } else {
                                seenAuthHeaders += request.headers[HttpHeaders.Authorization]
                                respond("[]", HttpStatusCode.OK, JSON_CT)
                            }
                        },
                    installLogging = false,
                    nowMillis = { NOW },
                )
            val refresher = TokenRefresher(store, invalidator) { NOW }
            val trigger = ProactiveTokenRefreshTrigger(store, refresher, client) { NOW }

            // Prime the plugin's token cache with the OLD pair via a first request.
            client.get("http://test.local/api/v1/anything")
            // Proactive refresh on resume rotates the stored pair to at-new/rt-new.
            trigger.onResume()
            // The NEXT request must attach the NEW access token, not the cached old one.
            client.get("http://test.local/api/v1/anything")

            assertEquals("Bearer at-old", seenAuthHeaders.first(), "pre-refresh request uses the original token")
            assertEquals(
                "Bearer at-new",
                seenAuthHeaders.last(),
                "post-proactive-refresh request attaches the ROTATED token (plugin cache cleared)",
            )
        }
}
