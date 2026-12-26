package id.nearyou.app.auth

import id.nearyou.app.appeal.AppealSession
import id.nearyou.app.network.HttpClientFactory
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.IOException
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

private const val FUTURE_EPOCH = 9_999_999_999_000L
private const val PAST_EPOCH = 1_000L
private const val SIGNIN_OK_BODY =
    """{"access_token":"at-new","refresh_token":"rt-new","expires_in":900}"""

private fun OutgoingContent.bodyText(): String = (this as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString() ?: ""

private fun bearerOf(request: HttpRequestData): String? = request.headers[HttpHeaders.Authorization]

/**
 * Captures every log line so the Authorization-sanitization scenario (5.8g) can assert
 * against emitted output.
 */
private class CapturingLogger : Logger {
    val messages = mutableListOf<String>()

    override fun log(message: String) {
        messages.add(message)
    }
}

private object NoopLogger : Logger {
    override fun log(message: String) = Unit
}

/**
 * MockEngine-backed coverage of the shared `HttpClient` + `AuthApiClient`, mapping the spec
 * scenarios under `openspec/specs/mobile-auth-signin/spec.md` § "Ktor HTTP client attaches
 * Bearer token and handles 401 refresh".
 */
class AuthApiClientTest {
    private fun client(
        tokenStore: TokenStore,
        installLogging: Boolean = false,
        logger: Logger = NoopLogger,
        sessionInvalidator: SessionInvalidator = SessionInvalidator(tokenStore),
        appealSession: AppealSession = AppealSession(),
        handler: MockRequestHandler,
    ): HttpClient =
        HttpClientFactory.create(
            installTimeouts = false,
            apiBaseUrl = "http://test.local",
            tokenStore = tokenStore,
            sessionInvalidator = sessionInvalidator,
            engine = MockEngine(handler),
            installLogging = installLogging,
            logger = logger,
            tokenRefresher = TokenRefresher(tokenStore, sessionInvalidator, appealSession) { 0L },
        )

    // (a) signin request body shape — {provider, id_token} with NO device_fingerprint_hash.
    @Test
    fun `signin request body carries provider and id_token but not device_fingerprint_hash`() =
        runTest {
            var capturedBody = ""
            var capturedPath = ""
            val store = InMemoryTokenStore()
            val httpClient =
                client(store) { request ->
                    capturedPath = request.url.encodedPath
                    capturedBody = request.body.bodyText()
                    respond(
                        content = SIGNIN_OK_BODY,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
            val result = AuthApiClient(httpClient) { 0L }.signIn("test-google-id-token")

            assertTrue(result is SignInApiResult.Success)
            // Canonical unified-provider endpoint — NOT the menu's `/signin/google` shorthand
            // (spec scenario "Sign-in API call targets the canonical endpoint path").
            assertEquals("/api/v1/auth/signin", capturedPath)
            val parsed = Json.parseToJsonElement(capturedBody)
            assertTrue(capturedBody.contains("\"provider\""), "body: $capturedBody")
            assertTrue(capturedBody.contains("google"))
            assertTrue(capturedBody.contains("test-google-id-token"))
            // Pin the literal snake_case wire KEY, not just the value. This is the exact gap that
            // let the camelCase backend bug ship: the assertion previously passed unchanged against
            // {"idToken":...}. Mirrors backend AuthWireFormatTest; closes the mobile request side.
            assertTrue(capturedBody.contains("\"id_token\""), "wire key must be id_token: $capturedBody")
            assertFalse(capturedBody.contains("idToken"), "must NOT use camelCase idToken: $capturedBody")
            assertFalse(capturedBody.contains("device_fingerprint_hash"), "body must omit fingerprint: $capturedBody")
            // sanity: it parses as a JSON object
            assertTrue(parsed.toString().isNotEmpty())
        }

    // (a2) Wire-format pin — the mobile auth DTOs (de)serialize snake_case, mirroring the backend
    // AuthWireFormatTest. Guards the mobile side of the camelCase-vs-snake_case contract that
    // shipped a 400 on the first real-device sign-in (request `id_token`, refresh `refresh_token`,
    // response `access_token`/`refresh_token`/`expires_in`). MockEngine round-trips alone do NOT
    // catch a wire mismatch (they use the same DTOs both ways) — this asserts the literal keys.
    @Test
    fun `auth DTOs use snake_case wire field names`() {
        val signIn = Json.encodeToString(SignInRequest.serializer(), SignInRequest(provider = "google", idToken = "tok"))
        assertTrue(signIn.contains("\"id_token\""), signIn)
        assertFalse(signIn.contains("idToken"), signIn)
        val refresh = Json.encodeToString(RefreshRequest.serializer(), RefreshRequest(refreshToken = "rt"))
        assertTrue(refresh.contains("\"refresh_token\""), refresh)
        assertFalse(refresh.contains("refreshToken"), refresh)
        val resp = Json.decodeFromString(SignInResponse.serializer(), SIGNIN_OK_BODY)
        assertEquals("at-new", resp.accessToken)
        assertEquals("rt-new", resp.refreshToken)
        assertEquals(900, resp.expiresIn)
    }

    // (b) bearer-token attachment on subsequent (authenticated) requests.
    @Test
    fun `bearer token from store is attached to outbound requests`() =
        runTest {
            var observedAuth: String? = null
            val store = InMemoryTokenStore(TokenPair("at-X", "rt-Y", FUTURE_EPOCH))
            val httpClient =
                client(store) { request ->
                    observedAuth = bearerOf(request)
                    respond("[]", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                }
            httpClient.get("/api/v1/posts")

            assertEquals("Bearer at-X", observedAuth)
        }

    // (c) 401 → refresh → retry happy path.
    @Test
    fun `401 triggers single refresh then retries original request with new token`() =
        runTest {
            var refreshCalls = 0
            val authHeadersSeen = mutableListOf<String?>()
            val store = InMemoryTokenStore(TokenPair("at-stale", "rt-Y", PAST_EPOCH))
            val httpClient =
                client(store) { request ->
                    when (request.url.encodedPath) {
                        "/api/v1/auth/refresh" -> {
                            refreshCalls++
                            respond(SIGNIN_OK_BODY, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                        }
                        else -> {
                            val auth = bearerOf(request)
                            authHeadersSeen.add(auth)
                            if (auth == "Bearer at-stale") {
                                respond(
                                    "",
                                    HttpStatusCode.Unauthorized,
                                    headersOf(HttpHeaders.WWWAuthenticate, "Bearer realm=\"nearyou\""),
                                )
                            } else {
                                respond("[]", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                            }
                        }
                    }
                }
            val response: HttpResponse = httpClient.get("/api/v1/posts")

            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals(1, refreshCalls)
            assertTrue(authHeadersSeen.contains("Bearer at-stale"), "stale token sent first")
            assertTrue(authHeadersSeen.contains("Bearer at-new"), "fresh token sent on retry")
            assertEquals(TokenPair("at-new", "rt-new", 900_000L), store.read())
            assertEquals(0, store.clearCount, "a 401 → refresh → 200 never invalidates the session (#595 guard)")
        }

    // (d) 401 → refresh-fails (refresh 401) → terminal 401 + store cleared (both tokens).
    @Test
    fun `refresh failure surfaces terminal 401 and clears the whole token pair`() =
        runTest {
            val store = InMemoryTokenStore(TokenPair("at-stale", "rt-revoked", PAST_EPOCH))
            var refreshAuth: String? = "unset"
            val httpClient =
                client(store) { request ->
                    when (request.url.encodedPath) {
                        "/api/v1/auth/refresh" -> {
                            refreshAuth = bearerOf(request)
                            respond(
                                """{"error":{"code":"token_reuse_detected"}}""",
                                HttpStatusCode.Unauthorized,
                                headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        }
                        else ->
                            respond(
                                "",
                                HttpStatusCode.Unauthorized,
                                headersOf(HttpHeaders.WWWAuthenticate, "Bearer realm=\"nearyou\""),
                            )
                    }
                }
            val response: HttpResponse = httpClient.get("/api/v1/posts")

            assertEquals(HttpStatusCode.Unauthorized, response.status)
            // The circuit-breaker-tagged refresh POST must carry no bearer: the post-refresh guard keys on one, and
            // invalidating from inside the refresh leader would deadlock on its own in-flight deferred.
            assertNull(refreshAuth, "the refresh POST is sent without an Authorization header")
            assertEquals(1, store.clearCount, "invalidated exactly once: the post-refresh guard adds no second one")
            assertNull(store.read(), "both access AND refresh tokens cleared")
        }

    // (d2) #673: a 5xx on the refresh (and on its one retry) is not a rejected refresh token. The GET fails as a network
    // error and the session is kept. HttpRequestRetry runs the GET three times, each run one refresh round of two POSTs.
    @Test
    fun `refresh answering 5xx keeps the session and fails the request as a network error`() =
        runTest {
            val original = TokenPair("at-stale", "rt-Y", PAST_EPOCH)
            val store = InMemoryTokenStore(original)
            var refreshPosts = 0
            var gets = 0
            val httpClient =
                client(store) { request ->
                    if (request.url.encodedPath == "/api/v1/auth/refresh") {
                        refreshPosts++
                        respond("unavailable", HttpStatusCode.ServiceUnavailable)
                    } else {
                        gets++
                        respond("", HttpStatusCode.Unauthorized, headersOf(HttpHeaders.WWWAuthenticate, "Bearer realm=\"nearyou\""))
                    }
                }

            assertFailsWith<IOException> { httpClient.get("/api/v1/posts") }

            assertEquals(0, store.clearCount, "a 5xx on the refresh is never a sign-out")
            assertEquals(original, store.read(), "the token pair is kept")
            assertEquals(3, gets, "HttpRequestRetry runs the GET three times")
            assertEquals(6, refreshPosts, "each run is one refresh round: the POST plus its one retry")
        }

    // (d3) #677: a proxy's 403 on the refresh is not a sign-out either, and the same client recovers once it stops.
    @Test
    fun `refresh answered by a proxy 403 keeps the session and the next request recovers`() =
        runTest {
            val original = TokenPair("at-stale", "rt-Y", PAST_EPOCH)
            val store = InMemoryTokenStore(original)
            var blocked = true
            var refreshPosts = 0
            var gets = 0
            val httpClient =
                client(store) { request ->
                    when {
                        request.url.encodedPath == "/api/v1/auth/refresh" -> {
                            refreshPosts++
                            if (blocked) {
                                respond("<html></html>", HttpStatusCode.Forbidden, headersOf(HttpHeaders.ContentType, "text/html"))
                            } else {
                                assertTrue(request.body.bodyText().contains("rt-Y"), "the kept refresh token is sent")
                                respond(SIGNIN_OK_BODY, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                            }
                        }
                        bearerOf(request) == "Bearer at-new" ->
                            respond("[]", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                        else -> {
                            gets++
                            respondSessionRefused()
                        }
                    }
                }

            assertFailsWith<IOException> { httpClient.get("/api/v1/posts") }
            assertEquals(original, store.read(), "the token pair is kept")
            assertEquals(3, gets, "HttpRequestRetry runs the GET three times")
            assertEquals(6, refreshPosts, "each run is one refresh round: the POST plus its one retry")

            blocked = false
            assertEquals(HttpStatusCode.OK, httpClient.get("/api/v1/posts").status, "the same request recovers")
            assertEquals(0, store.clearCount, "the session was never invalidated")
            assertEquals("rt-new", store.read()?.refreshToken)
        }

    // (e) network failure surfaces as SignInApiResult.NetworkError (no token write).
    @Test
    fun `network failure during signin maps to NetworkError`() =
        runTest {
            val store = InMemoryTokenStore()
            val httpClient =
                client(store) { throw RuntimeException("connection refused") }
            val result = AuthApiClient(httpClient) { 0L }.signIn("g-id")

            assertTrue(result is SignInApiResult.NetworkError)
            assertNull(store.read())
        }

    // (f) 3 concurrent 401s during in-flight refresh → exactly ONE refresh, all retry 200.
    @Test
    fun `concurrent 401s queue behind a single refresh`() =
        runTest {
            var refreshCalls = 0
            val store = InMemoryTokenStore(TokenPair("at-stale", "rt-Y", PAST_EPOCH))
            val httpClient =
                client(store) { request ->
                    when (request.url.encodedPath) {
                        "/api/v1/auth/refresh" -> {
                            refreshCalls++
                            delay(10) // widen the in-flight window so the other two queue
                            respond(SIGNIN_OK_BODY, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                        }
                        else ->
                            if (bearerOf(request) == "Bearer at-stale") {
                                respond("", HttpStatusCode.Unauthorized, headersOf(HttpHeaders.WWWAuthenticate, "Bearer"))
                            } else {
                                respond("[]", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                            }
                    }
                }
            val responses =
                listOf("/api/v1/posts", "/api/v1/timeline", "/api/v1/profile")
                    .map { path -> async { httpClient.get(path) } }
                    .awaitAll()

            assertEquals(1, refreshCalls, "exactly one refresh for three concurrent 401s")
            assertTrue(responses.all { it.status == HttpStatusCode.OK }, "all three retried to 200")
            assertEquals(0, store.clearCount, "the session stays signed in")
        }

    // (f2) #595 — refresh OK but the retry with the fresh token still 401s (user deleted / token_version bumped
    // between the refresh and the retry) → terminal 401 AND the session is invalidated exactly once.
    @Test
    fun `retry rejected after a successful refresh invalidates the session once`() =
        runTest {
            var refreshCalls = 0
            val authHeadersSeen = mutableListOf<String?>()
            val store = InMemoryTokenStore(TokenPair("at-stale", "rt-Y", PAST_EPOCH))
            val invalidator = SessionInvalidator(store)
            val httpClient =
                client(store, sessionInvalidator = invalidator) { request ->
                    when (request.url.encodedPath) {
                        "/api/v1/auth/refresh" -> {
                            refreshCalls++
                            respond(SIGNIN_OK_BODY, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                        }
                        else -> {
                            authHeadersSeen.add(bearerOf(request))
                            respondSessionRefused()
                        }
                    }
                }
            val response = httpClient.get("/api/v1/posts")

            assertEquals(HttpStatusCode.Unauthorized, response.status, "the caller still gets the terminal 401")
            assertEquals("token_revoked", response.bodyOrNull<BackendErrorBody>()?.error?.code, "readable again after the guard read it")
            assertEquals(1, refreshCalls)
            assertEquals(listOf<String?>("Bearer at-stale", "Bearer at-new"), authHeadersSeen, "the retry carried the fresh token")
            assertEquals(1, store.clearCount, "invalidated exactly once")
            assertNull(store.read(), "the fresh-but-rejected pair is cleared")
            assertNotNull(withTimeoutOrNull(1_000) { invalidator.sessionExpired.first() }, "the re-route signal fires")
        }

    // (f2b) #677 — the same, but the 401 on the retry comes from a proxy: a network error, never a 401 handed to the
    // caller (repositories read that as terminal). Not rerun either: each rerun would be one more refresh on our server.
    @Test
    fun `proxy 401 on the retry after a successful refresh keeps the session and refreshes once`() =
        runTest {
            var refreshCalls = 0
            var gets = 0
            val store = InMemoryTokenStore(TokenPair("at-stale", "rt-Y", PAST_EPOCH))
            val httpClient =
                client(store) { request ->
                    if (request.url.encodedPath == "/api/v1/auth/refresh") {
                        refreshCalls++
                        respond(SIGNIN_OK_BODY, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                    } else {
                        gets++
                        respond("<html></html>", HttpStatusCode.Unauthorized, headersOf(HttpHeaders.ContentType, "text/html"))
                    }
                }

            assertFailsWith<IOException> { httpClient.get("/api/v1/posts") }

            assertEquals(1, refreshCalls, "one failing GET is one refresh")
            assertEquals(2, gets, "the request and its one retry with the fresh token")
            assertEquals(0, store.clearCount, "a proxy's 401 is not a sign-out")
            assertEquals("rt-new", store.read()?.refreshToken, "the refreshed pair is kept")
        }

    // (f3) #595 — three concurrent requests, one refresh, every retry rejected → ONE invalidation, not three.
    @Test
    fun `concurrent retries rejected after one refresh invalidate the session once`() =
        runTest {
            var refreshCalls = 0
            val store = InMemoryTokenStore(TokenPair("at-stale", "rt-Y", PAST_EPOCH))
            val invalidator = SessionInvalidator(store)
            val httpClient =
                client(store, sessionInvalidator = invalidator) { request ->
                    when (request.url.encodedPath) {
                        "/api/v1/auth/refresh" -> {
                            refreshCalls++
                            delay(10) // widen the in-flight window so the other two queue
                            respond(SIGNIN_OK_BODY, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                        }
                        else -> respondSessionRefused()
                    }
                }
            val responses =
                listOf("/api/v1/posts", "/api/v1/timeline", "/api/v1/profile")
                    .map { path -> async { httpClient.get(path) } }
                    .awaitAll()

            assertEquals(1, refreshCalls, "exactly one refresh for three concurrent 401s")
            assertTrue(responses.all { it.status == HttpStatusCode.Unauthorized }, "all three callers get the terminal 401")
            assertEquals(1, store.clearCount, "one invalidation for the whole burst")
            assertNull(store.read())
            assertNotNull(withTimeoutOrNull(1_000) { invalidator.sessionExpired.first() }, "the re-route signal fires")
        }

    // (f4) #595 — a newer session (a new sign-in or refresh) replaced the token before the rejected retry landed:
    // the stale rejection must not end the newer session.
    @Test
    fun `retry rejected for a superseded token does not end the newer session`() =
        runTest {
            val newer = TokenPair("at-other", "rt-other", FUTURE_EPOCH)
            val store = InMemoryTokenStore(TokenPair("at-stale", "rt-Y", PAST_EPOCH))
            val httpClient =
                client(store) { request ->
                    when {
                        request.url.encodedPath == "/api/v1/auth/refresh" ->
                            respond(SIGNIN_OK_BODY, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                        bearerOf(request) == "Bearer at-new" -> {
                            store.write(newer) // e.g. a new sign-in landed while this retry was in flight
                            respondSessionRefused()
                        }
                        else -> respondSessionRefused()
                    }
                }
            val response = httpClient.get("/api/v1/posts")

            assertEquals(HttpStatusCode.Unauthorized, response.status)
            assertEquals(0, store.clearCount, "the superseded token's rejection does not invalidate")
            assertEquals(newer, store.read(), "the newer session is kept")
        }

    // (f5) The account was banned while the app is in use: the access token has not expired, but every request gets
    // 403 account_banned. One refresh for the whole burst; its refusal ends the session once and carries the reason.
    @Test
    fun `banned account during use ends the session once with the reason`() =
        runTest {
            var refreshCalls = 0
            val store = InMemoryTokenStore(TokenPair("at-valid", "rt-Y", FUTURE_EPOCH))
            val invalidator = SessionInvalidator(store)
            val appeal = AppealSession()
            val httpClient =
                client(store, sessionInvalidator = invalidator, appealSession = appeal) { request ->
                    if (request.url.encodedPath == "/api/v1/auth/refresh") {
                        refreshCalls++
                        delay(10) // widen the in-flight window so the other two join it
                        respond(
                            """{"error":{"code":"account_banned"},"appeal_token":"appeal-1","suspended_until":"2026-07-03T00:00:00Z"}""",
                            HttpStatusCode.Forbidden,
                            headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    } else {
                        respondSessionRefused(HttpStatusCode.Forbidden, "account_banned")
                    }
                }
            val responses =
                listOf("/api/v1/posts", "/api/v1/timeline", "/api/v1/profile")
                    .map { path -> async { httpClient.get(path) } }
                    .awaitAll()
            httpClient.get("/api/v1/late") // sent with the cached token after the session ended

            assertTrue(responses.all { it.status == HttpStatusCode.Forbidden }, "every caller still gets its 403")
            assertEquals(1, refreshCalls, "one refresh, also for the late answer")
            assertEquals(1, store.clearCount, "the session ends once")
            assertEquals("appeal-1", appeal.peek())
            assertEquals(SignInOutcome.Banned(Instant.parse("2026-07-03T00:00:00Z")), appeal.ban)
            assertNotNull(withTimeoutOrNull(1_000) { invalidator.sessionExpired.first() }, "the re-route signal fires")
        }

    // (f6) Every other 403 is the caller's own (a block, a Premium gate): no refresh, and the body is still readable.
    @Test
    fun `other 403 answers do not touch the session`() =
        runTest {
            var refreshCalls = 0
            val store = InMemoryTokenStore(TokenPair("at-valid", "rt-Y", FUTURE_EPOCH))
            val httpClient =
                client(store) { request ->
                    if (request.url.encodedPath == "/api/v1/auth/refresh") refreshCalls++
                    respondSessionRefused(HttpStatusCode.Forbidden, "premium_required")
                }

            val response = httpClient.get("/api/v1/posts")

            assertEquals("premium_required", response.bodyOrNull<BackendErrorBody>()?.error?.code)
            assertEquals(0, refreshCalls)
            assertEquals(0, store.clearCount)
        }

    // (f7) The refresh that would bring the reason fails: the session stays and the caller gets its 403, not a rerun.
    @Test
    fun `banned account with a failing refresh keeps the session`() =
        runTest {
            var gets = 0
            var refreshCalls = 0
            val store = InMemoryTokenStore(TokenPair("at-valid", "rt-Y", FUTURE_EPOCH))
            val httpClient =
                client(store) { request ->
                    if (request.url.encodedPath == "/api/v1/auth/refresh") {
                        refreshCalls++
                        throw IOException("offline")
                    }
                    gets++
                    respondSessionRefused(HttpStatusCode.Forbidden, "account_banned")
                }

            assertEquals(HttpStatusCode.Forbidden, httpClient.get("/api/v1/posts").status)
            assertEquals(1, gets, "the GET is not rerun")
            assertEquals(2, refreshCalls, "one refresh: the POST plus its one retry")
            assertEquals(0, store.clearCount)
        }

    // (f8) A new sign-in replaced the session before the 403 of the banned one landed: the new one is not touched.
    @Test
    fun `late ban answer for a superseded token does not touch the newer session`() =
        runTest {
            val newer = TokenPair("at-other", "rt-other", FUTURE_EPOCH)
            var refreshCalls = 0
            val store = InMemoryTokenStore(TokenPair("at-valid", "rt-Y", FUTURE_EPOCH))
            val appeal = AppealSession()
            val httpClient =
                client(store, appealSession = appeal) { request ->
                    if (request.url.encodedPath == "/api/v1/auth/refresh") refreshCalls++
                    store.write(newer)
                    respondSessionRefused(HttpStatusCode.Forbidden, "account_banned")
                }

            assertEquals(HttpStatusCode.Forbidden, httpClient.get("/api/v1/posts").status)
            assertEquals(0, refreshCalls)
            assertEquals(newer, store.read())
            assertNull(appeal.ban)
        }

    // (f9) The ban was lifted before the refresh landed: the session goes on with the new token.
    @Test
    fun `refresh that is not refused keeps the session and uses the new token`() =
        runTest {
            val sent = mutableListOf<String?>()
            val store = InMemoryTokenStore(TokenPair("at-valid", "rt-Y", FUTURE_EPOCH))
            val httpClient =
                client(store) { request ->
                    if (request.url.encodedPath == "/api/v1/auth/refresh") {
                        respond(SIGNIN_OK_BODY, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                    } else {
                        sent += bearerOf(request)
                        if (sent.size == 1) respondSessionRefused(HttpStatusCode.Forbidden, "account_banned") else respond("")
                    }
                }

            assertEquals(HttpStatusCode.Forbidden, httpClient.get("/api/v1/posts").status)
            assertEquals(HttpStatusCode.OK, httpClient.get("/api/v1/posts").status)

            assertEquals(listOf<String?>("Bearer at-valid", "Bearer at-new"), sent)
            assertEquals(0, store.clearCount)
        }

    // (g) Logging plugin sanitizes the Authorization header.
    @Test
    fun `logging plugin masks the Authorization header value`() =
        runTest {
            val capturing = CapturingLogger()
            val store = InMemoryTokenStore(TokenPair("at-loggable-SENTINEL", "rt-Y", FUTURE_EPOCH))
            val httpClient =
                client(store, installLogging = true, logger = capturing) {
                    respond("[]", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                }
            httpClient.get("/api/v1/posts")

            val joined = capturing.messages.joinToString("\n")
            assertFalse(joined.contains("at-loggable-SENTINEL"), "raw token must never be logged:\n$joined")
            assertTrue(joined.contains("***"), "Authorization value must be masked to ***:\n$joined")
        }

    // (h) app-backgrounded mid-/signin → cancellation propagates (NOT swallowed as NetworkError),
    //     so the caller is never stuck on a permanent "Sedang masuk…" splash.
    @Test
    fun `cancellation mid-signin propagates rather than mapping to NetworkError`() =
        runTest {
            val store = InMemoryTokenStore()
            val httpClient =
                client(store) {
                    delay(60_000) // request never completes within the job's lifetime
                    respond(SIGNIN_OK_BODY, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                }
            val api = AuthApiClient(httpClient) { 0L }

            var completed = false
            val job =
                launch {
                    api.signIn("g-id")
                    completed = true
                }
            // Let signIn dispatch + suspend on the delayed response, then cancel (background-out).
            delay(100)
            job.cancel()
            job.join()

            assertTrue(job.isCancelled, "the in-flight signIn job is cancelled, not hung")
            assertFalse(completed, "signIn did not silently complete with a NetworkError after cancellation")
        }

    // (i) auth-endpoint-rate-limits: a 429 carries the parsed Retry-After seconds on HttpError.
    @Test
    fun `signin 429 parses the Retry-After header onto HttpError`() =
        runTest {
            val store = InMemoryTokenStore()
            val httpClient =
                client(store) {
                    respond(
                        """{"error":{"code":"rate_limited"}}""",
                        HttpStatusCode.TooManyRequests,
                        headersOf(
                            HttpHeaders.RetryAfter to listOf("120"),
                            HttpHeaders.ContentType to listOf("application/json"),
                        ),
                    )
                }
            val result = AuthApiClient(httpClient) { 0L }.signIn("g-id")

            val err = assertIs<SignInApiResult.HttpError>(result)
            assertEquals(429, err.status)
            assertEquals(120L, err.retryAfterSeconds)
        }

    // (i2) an absent / unparseable Retry-After header → null retryAfterSeconds (no crash).
    @Test
    fun `signin 429 with no Retry-After header yields null retryAfterSeconds`() =
        runTest {
            val store = InMemoryTokenStore()
            val httpClient =
                client(store) {
                    respond(
                        """{"error":{"code":"rate_limited"}}""",
                        HttpStatusCode.TooManyRequests,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
            val result = AuthApiClient(httpClient) { 0L }.signIn("g-id")

            val err = assertIs<SignInApiResult.HttpError>(result)
            assertEquals(429, err.status)
            assertNull(err.retryAfterSeconds)
        }
}
