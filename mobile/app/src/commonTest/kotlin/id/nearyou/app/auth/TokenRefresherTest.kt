package id.nearyou.app.auth

import id.nearyou.app.appeal.AppealSession
import id.nearyou.app.network.HttpClientFactory
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val PAST_EPOCH = 1_000L
private const val REFRESH_OK_BODY =
    """{"access_token":"at-new","refresh_token":"rt-new","expires_in":900}"""
private val JSON_CT = headersOf(HttpHeaders.ContentType, "application/json")
private val HTML_CT = headersOf(HttpHeaders.ContentType, "text/html")

/** Our server's refusal of a session: a `401`/`403` with its error body. A bare `401` is a proxy's answer (#677). */
internal fun MockRequestHandleScope.respondSessionRefused(
    status: HttpStatusCode = HttpStatusCode.Unauthorized,
    code: String = "token_revoked",
): HttpResponseData = respond("""{"error":{"code":"$code","message":"Token is invalid or revoked."}}""", status, JSON_CT)

/**
 * 9.2 — [TokenRefresher] single-flight (mobile-session-expiry-and-proactive-refresh, D2). Asserts:
 *  - two overlapping `refresh(client)` calls (the proactive + reactive cross-path) perform EXACTLY
 *    ONE `POST /api/v1/auth/refresh` — the second caller awaits-and-reuses the in-flight result; and
 *  - BOTH `invalidate()` call sites funnel through the refresher: a null refresh token (no POST) AND our
 *    server's refusal (POST → 401/403 with its error body → invalidate); every other answer keeps the session
 *    (#677, one test per answer); and
 *  - a cancellation of the LEADER's coroutine mid-POST does NOT poison a follower with a foreign
 *    `CancellationException`, and the in-flight slot is still cleared (audit 2026-06-10, finding 05-#16); and
 *  - a refresh that fails without a refusal or a `429` is retried once, immediately, inside the server's 30 s
 *    overlap, and a second failure keeps the token pair (#673, the staging sign-out after a cold start).
 *
 * The shipped `Auth`-plugin "Concurrent 401s … retry once" guarantee (now routed through the same
 * `TokenRefresher`) stays covered by `AuthApiClientTest`.
 */
class TokenRefresherTest {
    private fun client(
        tokenStore: TokenStore,
        sessionInvalidator: SessionInvalidator,
        handler: MockRequestHandler,
    ): HttpClient =
        HttpClientFactory.create(
            installTimeouts = false,
            apiBaseUrl = "http://test.local",
            tokenStore = tokenStore,
            sessionInvalidator = sessionInvalidator,
            engine = MockEngine(handler),
            installLogging = false,
            nowMillis = { 0L },
        )

    @Test
    fun overlappingRefreshes_issueExactlyOnePost_andBothReuseTheResult() =
        runTest {
            var refreshCalls = 0
            val store = InMemoryTokenStore(TokenPair("at-stale", "rt-Y", PAST_EPOCH))
            val invalidator = SessionInvalidator(store)
            val httpClient =
                client(store, invalidator) { request ->
                    if (request.url.encodedPath == "/api/v1/auth/refresh") {
                        refreshCalls++
                        delay(50) // widen the in-flight window so the second caller queues behind it
                        respond(REFRESH_OK_BODY, HttpStatusCode.OK, JSON_CT)
                    } else {
                        respond("[]", HttpStatusCode.OK, JSON_CT)
                    }
                }
            val refresher = TokenRefresher(store, invalidator) { 0L }

            // A proactive refresh fired INTO the in-flight window of a (concurrent) reactive refresh.
            val results =
                listOf(
                    async { refresher.refresh(httpClient) },
                    async { refresher.refresh(httpClient) },
                ).awaitAll()

            assertEquals(1, refreshCalls, "two overlapping refreshes ⇒ exactly ONE POST /api/v1/auth/refresh")
            val expected = TokenPair("at-new", "rt-new", 900_000L)
            assertTrue(results.all { it == expected }, "both callers reuse the single refresh result: $results")
            assertEquals(expected, store.read(), "the new token pair is persisted once")
        }

    @Test
    fun leaderCancellation_doesNotPoisonAFollower_andClearsTheInFlightSlot() =
        runTest {
            // Audit 2026-06-10, finding 05-#16: when the LEADER's coroutine is cancelled mid-POST, the
            // shared deferred must NOT be completed with the leader's foreign CancellationException —
            // that would unwind a FOLLOWER whose own request was never cancelled (the original request
            // then failing without SessionInvalidator firing). The leader runs the POST under
            // NonCancellable, so the follower still observes the real rotated pair, and the in-flight
            // slot is cleared so the NEXT caller runs a fresh refresh (not a follow of a dead deferred).
            var refreshCalls = 0
            val store = InMemoryTokenStore(TokenPair("at-stale", "rt-Y", PAST_EPOCH))
            val invalidator = SessionInvalidator(store)
            val leaderEnteredPost = CompletableDeferred<Unit>()
            val httpClient =
                client(store, invalidator) { request ->
                    if (request.url.encodedPath == "/api/v1/auth/refresh") {
                        refreshCalls++
                        leaderEnteredPost.complete(Unit) // the leader now holds the single-flight
                        delay(50) // widen the in-flight window so the follower queues + we can cancel
                        respond(REFRESH_OK_BODY, HttpStatusCode.OK, JSON_CT)
                    } else {
                        respond("[]", HttpStatusCode.OK, JSON_CT)
                    }
                }
            val refresher = TokenRefresher(store, invalidator) { 0L }

            val leader = async { refresher.refresh(httpClient) }
            leaderEnteredPost.await() // leader is mid-POST, owns the deferred
            val follower = async { refresher.refresh(httpClient) }
            runCurrent() // let the follower reach await() as a follower (no second POST)
            leader.cancel() // cancel the leader's coroutine while its refresh is in flight

            val expected = TokenPair("at-new", "rt-new", 900_000L)
            assertEquals(
                expected,
                follower.await(),
                "the follower observes the real rotated pair, NOT the leader's foreign CancellationException",
            )
            assertEquals(1, refreshCalls, "the cancelled leader still completes the single POST the follower reuses")

            // The in-flight slot was cleared despite the cancellation → a subsequent refresh re-POSTs.
            assertEquals(expected, refresher.refresh(httpClient), "a later caller runs a fresh refresh")
            assertEquals(2, refreshCalls, "the in-flight slot was cleared, so the later caller is a new leader")
        }

    @Test
    fun nullRefreshToken_invalidatesWithoutPosting() =
        runTest {
            var refreshCalls = 0
            val store = InMemoryTokenStore() // empty → no refresh token
            val invalidator = SessionInvalidator(store)
            val httpClient =
                client(store, invalidator) { request ->
                    if (request.url.encodedPath == "/api/v1/auth/refresh") refreshCalls++
                    respond("[]", HttpStatusCode.OK, JSON_CT)
                }
            val refresher = TokenRefresher(store, invalidator) { 0L }

            val result = refresher.refresh(httpClient)

            assertNull(result, "a null refresh token yields no tokens")
            assertEquals(0, refreshCalls, "no POST is issued when there is no refresh token")
            assertTrue(store.clearCount >= 1, "the null-refresh-token path funnels through invalidate()")
        }

    // #677: only our own server ends the session. One test per code that `POST /api/v1/auth/refresh` refuses with.
    @Test
    fun refusal_refreshTokenInvalid_endsTheSession() = refusalEndsTheSession(HttpStatusCode.Unauthorized, "refresh_token_invalid")

    @Test
    fun refusal_tokenReuseDetected_endsTheSession() = refusalEndsTheSession(HttpStatusCode.Unauthorized, "token_reuse_detected")

    @Test
    fun refusal_tokenRevoked_endsTheSession() = refusalEndsTheSession(HttpStatusCode.Unauthorized, "token_revoked")

    @Test
    fun refusal_accountBanned_endsTheSession() = refusalEndsTheSession(HttpStatusCode.Forbidden, "account_banned")

    // A code added to the server later must not leave an older app with a dead token and a network error forever.
    @Test
    fun refusal_unknownCodeOn401_endsTheSession() = refusalEndsTheSession(HttpStatusCode.Unauthorized, "added_after_this_app")

    @Test
    fun refusal_unknownCodeOn403_endsTheSession() = refusalEndsTheSession(HttpStatusCode.Forbidden, "added_after_this_app")

    private fun refusalEndsTheSession(
        status: HttpStatusCode,
        code: String,
    ) = runTest {
        var refreshCalls = 0
        val store = InMemoryTokenStore(TokenPair("at-stale", "rt-Y", PAST_EPOCH))
        val invalidator = SessionInvalidator(store)
        val httpClient =
            client(store, invalidator) {
                refreshCalls++
                respondSessionRefused(status, code)
            }

        assertNull(TokenRefresher(store, invalidator) { 0L }.refresh(httpClient), "a refused token yields no tokens")

        assertEquals(1, refreshCalls, "a refusal is final: no retry")
        assertEquals(1, store.clearCount, "invalidated exactly once")
        assertNull(store.read(), "both access AND refresh tokens are cleared")
    }

    // The refusal of a banned account carries what the sign-in 403 carries: the sign-in screen opens on the ban.
    @Test
    fun refusal_suspension_stashesTheAppealTokenAndTheExpiry() =
        banRefusal(""","appeal_token":"appeal-1","suspended_until":"2026-07-03T00:00:00Z"""") {
            assertEquals("appeal-1", it.peek())
            assertEquals(SignInOutcome.Banned(Instant.parse("2026-07-03T00:00:00Z")), it.ban)
        }

    @Test
    fun refusal_permanentBan_stashesTheAppealTokenWithoutAnExpiry() =
        banRefusal(""","appeal_token":"appeal-1"""") {
            assertEquals(SignInOutcome.Banned(null), it.ban)
        }

    // An older server sends no token, and then a suspension cannot be told from a permanent ban.
    @Test
    fun refusal_banWithoutAnAppealToken_isAPlainSessionEnd() = banRefusal("") { assertNull(it.ban) }

    private fun banRefusal(
        extra: String,
        check: (AppealSession) -> Unit,
    ) = runTest {
        val appeal = AppealSession()
        // The sign-in screen reads the ban once, when the ended session opens it: the ban is there before the end.
        var banAtTheEnd: SignInOutcome.Banned? = null
        val tokens = InMemoryTokenStore(TokenPair("at-stale", "rt-Y", PAST_EPOCH))
        val store =
            object : TokenStore by tokens {
                override suspend fun clear() {
                    banAtTheEnd = appeal.ban
                    tokens.clear()
                }
            }
        val invalidator = SessionInvalidator(store)
        val httpClient =
            client(store, invalidator) {
                respond("""{"error":{"code":"account_banned"}$extra}""", HttpStatusCode.Forbidden, JSON_CT)
            }

        assertNull(TokenRefresher(store, invalidator, appeal) { 0L }.refresh(httpClient))

        assertEquals(1, tokens.clearCount, "the session ends in every case")
        assertEquals(appeal.ban, banAtTheEnd)
        check(appeal)
    }

    // #677: an answer that is not our server's refusal says nothing about the session. The JSON ones are sent as
    // application/json: without that header nothing is decoded, and the test would pass for the wrong reason.
    @Test
    fun proxyHtml403_keepsTheSession() = answerKeepsTheSession(HttpStatusCode.Forbidden, "<html>Attention Required!</html>", HTML_CT)

    @Test
    fun proxyHtml401_keepsTheSession() = answerKeepsTheSession(HttpStatusCode.Unauthorized, "<html>Unauthorized</html>", HTML_CT)

    @Test
    fun empty401_keepsTheSession() = answerKeepsTheSession(HttpStatusCode.Unauthorized, "", JSON_CT)

    @Test
    fun cloudflareJson403_keepsTheSession() =
        answerKeepsTheSession(HttpStatusCode.Forbidden, """{"title":"Error 1020","status":403,"error_code":1020}""")

    // Google's front end sends a NUMBER as the code. Reading it as text would sign the user out.
    @Test
    fun googleJson403WithANumericCode_keepsTheSession() =
        answerKeepsTheSession(HttpStatusCode.Forbidden, """{"error":{"code":403,"message":"..."}}""")

    @Test
    fun json401WithoutACode_keepsTheSession() = answerKeepsTheSession(HttpStatusCode.Unauthorized, """{"error":{"message":"no code"}}""")

    @Test
    fun json401WithAnEmptyCode_keepsTheSession() =
        answerKeepsTheSession(HttpStatusCode.Unauthorized, """{"error":{"code":"","message":"empty"}}""")

    @Test
    fun notFound404_keepsTheSession() = answerKeepsTheSession(HttpStatusCode.NotFound, "")

    @Test
    fun methodNotAllowed405_keepsTheSession() = answerKeepsTheSession(HttpStatusCode.MethodNotAllowed, "")

    @Test
    fun requestTimeout408_keepsTheSession() = answerKeepsTheSession(HttpStatusCode.RequestTimeout, "")

    @Test
    fun redirect302_keepsTheSession() =
        answerKeepsTheSession(HttpStatusCode.Found, "", headersOf(HttpHeaders.Location, "http://test.local/elsewhere"))

    @Test
    fun invalidRequest400_keepsTheSession() = answerKeepsTheSession(HttpStatusCode.BadRequest, """{"error":{"code":"invalid_request"}}""")

    @Test
    fun payloadTooLarge413_keepsTheSession() =
        answerKeepsTheSession(HttpStatusCode.PayloadTooLarge, """{"error":{"code":"payload_too_large"}}""")

    @Test
    fun internalError500_keepsTheSession() =
        answerKeepsTheSession(HttpStatusCode.InternalServerError, """{"error":{"code":"internal_error"}}""")

    @Test
    fun html200_keepsTheSession() = answerKeepsTheSession(HttpStatusCode.OK, "<html>Welcome</html>", HTML_CT)

    private fun answerKeepsTheSession(
        status: HttpStatusCode,
        body: String,
        headers: Headers = JSON_CT,
    ) = runTest {
        var refreshCalls = 0
        val original = TokenPair("at-stale", "rt-Y", PAST_EPOCH)
        val store = InMemoryTokenStore(original)
        val invalidator = SessionInvalidator(store)
        val httpClient =
            client(store, invalidator) {
                refreshCalls++
                respond(body, status, headers)
            }

        assertFailsWith<IOException> { TokenRefresher(store, invalidator) { 0L }.refresh(httpClient) }

        assertEquals(2, refreshCalls, "one immediate retry, no retry loop")
        assertEquals(0, store.clearCount, "not a sign-out")
        assertEquals(original, store.read(), "the token pair is kept")
    }

    @Test
    fun unreadableSuccess_neverQuotesTheTokensInTheFailure() =
        runTest {
            val store = InMemoryTokenStore(TokenPair("at-stale", "rt-Y", PAST_EPOCH))
            val invalidator = SessionInvalidator(store)
            val httpClient =
                client(store, invalidator) {
                    // A wrong type: kotlinx quotes the whole input in this error.
                    respond(
                        """{"access_token":"at-SENTINEL","refresh_token":"rt-SENTINEL","expires_in":"soon"}""",
                        HttpStatusCode.OK,
                        JSON_CT,
                    )
                }

            val failure = assertFailsWith<IOException> { TokenRefresher(store, invalidator) { 0L }.refresh(httpClient) }

            val messages = generateSequence<Throwable>(failure) { it.cause }.map { it.toString() }.toList()
            assertTrue(messages.none { "SENTINEL" in it }, "the failure quotes the response body")
        }

    @Test
    fun proxy403_isTheSameForEveryCallerOfOneRefresh() =
        runTest {
            var refreshCalls = 0
            val original = TokenPair("at-stale", "rt-Y", PAST_EPOCH)
            val store = InMemoryTokenStore(original)
            val invalidator = SessionInvalidator(store)
            val httpClient =
                client(store, invalidator) {
                    refreshCalls++
                    delay(50) // widen the in-flight window so the second caller queues as a follower
                    respond("<html></html>", HttpStatusCode.Forbidden, HTML_CT)
                }
            val refresher = TokenRefresher(store, invalidator) { 0L }

            val results = List(2) { async { runCatching { refresher.refresh(httpClient) } } }.awaitAll()

            assertTrue(results.all { it.exceptionOrNull() is IOException }, "leader and follower both fail: $results")
            assertEquals(2, refreshCalls, "one shared refresh with one immediate retry")
            assertEquals(0, store.clearCount)
            assertEquals(original, store.read(), "the token pair is kept")
        }

    @Test
    fun proxy403ThenSuccess_keepsTheRetriedPair() =
        runTest {
            var refreshCalls = 0
            val store = InMemoryTokenStore(TokenPair("at-stale", "rt-Y", PAST_EPOCH))
            val invalidator = SessionInvalidator(store)
            val httpClient =
                client(store, invalidator) {
                    if (++refreshCalls == 1) {
                        respond("<html></html>", HttpStatusCode.Forbidden, HTML_CT)
                    } else {
                        respond(REFRESH_OK_BODY, HttpStatusCode.OK, JSON_CT)
                    }
                }

            assertEquals("rt-new", TokenRefresher(store, invalidator) { 0L }.refresh(httpClient)?.refreshToken)
            assertEquals("rt-new", store.read()?.refreshToken, "the retry's pair is persisted")
            assertEquals(0, store.clearCount)
        }

    @Test
    fun proxy403ThenRefusal_invalidatesOnce() =
        runTest {
            var refreshCalls = 0
            val store = InMemoryTokenStore(TokenPair("at-stale", "rt-revoked", PAST_EPOCH))
            val invalidator = SessionInvalidator(store)
            val httpClient =
                client(store, invalidator) {
                    if (++refreshCalls == 1) respond("<html></html>", HttpStatusCode.Forbidden, HTML_CT) else respondSessionRefused()
                }

            assertNull(TokenRefresher(store, invalidator) { 0L }.refresh(httpClient), "a refusal on the retry is still a refusal")
            assertEquals(2, refreshCalls)
            assertEquals(1, store.clearCount, "invalidated exactly once")
        }

    // A logout or a sign-in does not wait for a refresh in flight. Its late answer must not undo either.
    @Test
    fun answerAfterALogout_doesNotSignTheUserBackIn() =
        runTest {
            val store = InMemoryTokenStore(TokenPair("at-stale", "rt-Y", PAST_EPOCH))
            val invalidator = SessionInvalidator(store)
            val httpClient =
                client(store, invalidator) {
                    store.clear() // "Keluar" lands while the POST is running
                    respond(REFRESH_OK_BODY, HttpStatusCode.OK, JSON_CT)
                }

            assertNull(TokenRefresher(store, invalidator) { 0L }.refresh(httpClient))
            assertNull(store.read(), "the user stays signed out")
        }

    @Test
    fun refusalAfterANewSignIn_keepsTheNewSession() =
        runTest {
            val newer = TokenPair("at-other", "rt-other", PAST_EPOCH)
            val store = InMemoryTokenStore(TokenPair("at-stale", "rt-Y", PAST_EPOCH))
            val invalidator = SessionInvalidator(store)
            val httpClient =
                client(store, invalidator) {
                    store.write(newer) // logged out and signed in as someone else while the POST is running
                    respondSessionRefused()
                }

            assertNull(TokenRefresher(store, invalidator) { 0L }.refresh(httpClient))
            assertEquals(newer, store.read(), "a refusal of the old token never ends the new session")
            assertEquals(0, store.clearCount)
        }

    // The platform stores answer null for "cannot be read just now" too (Keystore, Keychain). That is not a logout.
    @Test
    fun storeThatCannotBeReadOnce_isNotALogout() =
        runTest {
            listOf(1, 2).forEach { failingRead ->
                val delegate = InMemoryTokenStore(TokenPair("at-stale", "rt-Y", PAST_EPOCH))
                var reads = 0
                val store =
                    object : TokenStore by delegate {
                        override suspend fun read(): TokenPair? = if (++reads == failingRead) null else delegate.read()
                    }
                val invalidator = SessionInvalidator(store)
                val httpClient = client(delegate, invalidator) { respond(REFRESH_OK_BODY, HttpStatusCode.OK, JSON_CT) }

                assertNotNull(TokenRefresher(store, invalidator) { 0L }.refresh(httpClient), "null on read $failingRead")
                assertEquals("rt-new", delegate.read()?.refreshToken, "the rotated pair is written")
                assertEquals(0, delegate.clearCount)
            }
        }

    @Test
    fun rateLimitedRefresh_throwsTransient_keepsTokens_andDoesNotInvalidate() =
        runTest {
            // auth-endpoint-rate-limits: a 429 is NOT a rejected refresh token. It must throw a
            // transient signal (NOT return null) and must NOT invalidate — the token pair is kept.
            var refreshCalls = 0
            val original = TokenPair("at-stale", "rt-Y", PAST_EPOCH)
            val store = InMemoryTokenStore(original)
            val invalidator = SessionInvalidator(store)
            val httpClient =
                client(store, invalidator) { request ->
                    if (request.url.encodedPath == "/api/v1/auth/refresh") {
                        refreshCalls++
                        respond(
                            """{"error":{"code":"rate_limited"}}""",
                            HttpStatusCode.TooManyRequests,
                            headersOf(
                                HttpHeaders.RetryAfter to listOf("90"),
                                HttpHeaders.ContentType to listOf("application/json"),
                            ),
                        )
                    } else {
                        respond("[]", HttpStatusCode.OK, JSON_CT)
                    }
                }
            val refresher = TokenRefresher(store, invalidator) { 0L }

            val ex = assertFailsWith<RefreshRateLimitedException> { refresher.refresh(httpClient) }

            assertEquals(90L, ex.retryAfterSeconds, "the Retry-After hint is carried")
            assertEquals(1, refreshCalls, "the refresh POST is attempted once")
            assertEquals(0, store.clearCount, "a 429 must NOT invalidate the session")
            assertEquals(original, store.read(), "the token pair is preserved on a 429")
        }

    @Test
    fun rateLimitedRefresh_propagatesToFollowers_withoutLoggingAnyoneOut() =
        runTest {
            // The single-flight follower must observe the SAME transient (a thrown exception), not a
            // null — a null would log the follower out, the precise CGNAT failure the change prevents.
            var refreshCalls = 0
            val original = TokenPair("at-stale", "rt-Y", PAST_EPOCH)
            val store = InMemoryTokenStore(original)
            val invalidator = SessionInvalidator(store)
            val httpClient =
                client(store, invalidator) { request ->
                    if (request.url.encodedPath == "/api/v1/auth/refresh") {
                        refreshCalls++
                        delay(50) // widen the in-flight window so the second caller queues as a follower
                        respond(
                            """{"error":{"code":"rate_limited"}}""",
                            HttpStatusCode.TooManyRequests,
                            headersOf(
                                HttpHeaders.RetryAfter to listOf("30"),
                                HttpHeaders.ContentType to listOf("application/json"),
                            ),
                        )
                    } else {
                        respond("[]", HttpStatusCode.OK, JSON_CT)
                    }
                }
            val refresher = TokenRefresher(store, invalidator) { 0L }

            val results =
                listOf(
                    async { runCatching { refresher.refresh(httpClient) } },
                    async { runCatching { refresher.refresh(httpClient) } },
                ).awaitAll()

            assertEquals(1, refreshCalls, "two overlapping 429 refreshes ⇒ exactly ONE POST")
            assertTrue(
                results.all { it.exceptionOrNull() is RefreshRateLimitedException },
                "leader AND follower both observe the transient (not a null-driven logout): $results",
            )
            assertEquals(0, store.clearCount, "neither the leader nor the follower is logged out")
            assertEquals(original, store.read(), "the token pair is preserved for both")
        }

    // #595 — the shared client's post-refresh-401 guard reports through invalidateRejected (design D3):
    // single-flight with the refresh mutex, and only for the access token the store still holds.
    @Test
    fun invalidateRejected_currentToken_invalidatesExactlyOnce() =
        runTest {
            val store = InMemoryTokenStore(TokenPair("at-X", "rt-X", PAST_EPOCH))
            val refresher = TokenRefresher(store, SessionInvalidator(store)) { 0L }

            refresher.invalidateRejected("at-X")
            refresher.invalidateRejected("at-X") // a sibling request's rejected retry, arriving second

            assertEquals(1, store.clearCount, "the first rejection invalidates; the second no longer matches the store")
            assertNull(store.read(), "the rejected pair is cleared")
        }

    @Test
    fun invalidateRejected_supersededOrEmptyStore_isNoOp() =
        runTest {
            val newer = TokenPair("at-newer", "rt-newer", PAST_EPOCH)
            val store = InMemoryTokenStore(newer)
            TokenRefresher(store, SessionInvalidator(store)) { 0L }.invalidateRejected("at-X")
            val empty = InMemoryTokenStore()
            TokenRefresher(empty, SessionInvalidator(empty)) { 0L }.invalidateRejected("at-X")

            assertEquals(newer, store.read(), "a newer session survives a superseded token's rejection")
            assertEquals(0, store.clearCount + empty.clearCount, "neither store is invalidated")
        }

    @Test
    fun invalidateRejected_duringARotatingRefresh_defersToIt_andKeepsTheNewPair() =
        runTest {
            val store = InMemoryTokenStore(TokenPair("at-X", "rt-X", PAST_EPOCH))
            val invalidator = SessionInvalidator(store)
            val leaderEnteredPost = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val httpClient =
                client(store, invalidator) {
                    leaderEnteredPost.complete(Unit)
                    release.await()
                    respond(REFRESH_OK_BODY, HttpStatusCode.OK, JSON_CT)
                }
            val refresher = TokenRefresher(store, invalidator) { 0L }

            val leader = async { refresher.refresh(httpClient) }
            leaderEnteredPost.await()
            val rejection = async { refresher.invalidateRejected("at-X") }
            runCurrent()
            assertFalse(rejection.isCompleted, "the rejection waits for the in-flight refresh")
            release.complete(Unit)
            leader.await()
            rejection.await()

            assertEquals(0, store.clearCount, "the rotated pair supersedes the rejected token")
            assertEquals(TokenPair("at-new", "rt-new", 900_000L), store.read())
        }

    @Test
    fun invalidateRejected_duringAFailingRefresh_stillInvalidates() =
        runTest {
            val store = InMemoryTokenStore(TokenPair("at-X", "rt-X", PAST_EPOCH))
            val invalidator = SessionInvalidator(store)
            val leaderEnteredPost = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val httpClient =
                client(store, invalidator) {
                    leaderEnteredPost.complete(Unit)
                    release.await()
                    throw RuntimeException("connection reset")
                }
            val refresher = TokenRefresher(store, invalidator) { 0L }

            val leader = async { runCatching { refresher.refresh(httpClient) } }
            leaderEnteredPost.await()
            val rejection = async { refresher.invalidateRejected("at-X") }
            runCurrent()
            assertFalse(rejection.isCompleted, "waits for the in-flight refresh to decide first")
            assertEquals(0, store.clearCount)
            release.complete(Unit)

            assertTrue(leader.await().isFailure, "the in-flight refresh hit a transport failure")
            rejection.await()
            assertEquals(1, store.clearCount, "the store still holds the rejected token, so the session is invalidated")
            assertNull(store.read())
        }

    @Test
    fun invalidateRejected_concurrentCallersOnASuspendingStore_invalidateOnce() =
        runTest {
            // The production store suspends on every read/clear. Without the refresh mutex, two rejected retries
            // would both read the matching token before either cleared it, and invalidate twice.
            val backing = InMemoryTokenStore(TokenPair("at-X", "rt-X", PAST_EPOCH))
            val store =
                object : TokenStore by backing {
                    override suspend fun read(): TokenPair? = backing.read().also { yield() }

                    override suspend fun clear() {
                        yield()
                        backing.clear()
                    }
                }
            val refresher = TokenRefresher(store, SessionInvalidator(store)) { 0L }

            listOf(
                async { refresher.invalidateRejected("at-X") },
                async { refresher.invalidateRejected("at-X") },
            ).awaitAll()

            assertEquals(1, backing.clearCount, "the check-then-clear is atomic under the refresh mutex")
        }

    @Test
    fun invalidateRejected_duringARefreshCancelledByTeardown_doesNotHang() =
        runTest {
            // The round-trip itself throws a CancellationException (client/engine closed). Before #595's review the
            // leader rethrew it without completing the shared deferred, so every follower and waiter hung forever,
            // and the leader's own caller saw a foreign cancellation instead of an outcome.
            val store = InMemoryTokenStore(TokenPair("at-X", "rt-X", PAST_EPOCH))
            val invalidator = SessionInvalidator(store)
            val leaderEnteredPost = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val httpClient =
                client(store, invalidator) {
                    leaderEnteredPost.complete(Unit)
                    release.await()
                    throw CancellationException("engine closed")
                }
            val refresher = TokenRefresher(store, invalidator) { 0L }

            val leader = async { runCatching { refresher.refresh(httpClient) } }
            leaderEnteredPost.await()
            val follower = async { runCatching { refresher.refresh(httpClient) } }
            val rejection = async { refresher.invalidateRejected("at-X") }
            runCurrent()
            assertFalse(rejection.isCompleted, "waits for the in-flight refresh to decide first")
            assertEquals(0, store.clearCount)
            release.complete(Unit)

            val leaderError = leader.await().exceptionOrNull()
            assertTrue(
                leaderError is IllegalStateException && leaderError !is CancellationException,
                "the leader's caller gets a transport-style error, not a foreign cancellation: $leaderError",
            )
            val followerResult = withContext(Dispatchers.Default) { withTimeoutOrNull(10_000) { follower.await() } }
            val followerError = assertNotNull(followerResult, "a follower must not hang").exceptionOrNull()
            assertTrue(followerError is IllegalStateException && followerError !is CancellationException, "$followerError")
            val settled = withContext(Dispatchers.Default) { withTimeoutOrNull(10_000) { rejection.await() } }
            assertNotNull(settled, "invalidateRejected must not hang on a refresh cancelled mid-round-trip")
            assertEquals(1, store.clearCount, "the store still holds the rejected token, so the session is invalidated")
        }

    /**
     * #673, the staging sign-out. The first refresh lands on a Cloud Run cold start: the server rotates the token, but
     * answers 16 s in, after the client's 15 s request timeout. Before #673 the client kept the rotated token, and its next
     * refresh, 22 min later, was reuse detection: the family was revoked and the user signed out everywhere.
     */
    @Test
    fun refreshAnsweredAfterTheTimeout_isRetriedInsideTheOverlap_soTheNextRefreshIsNotReuse() =
        runTest {
            val server = RotatingRefreshServer(backgroundScope, now = { testScheduler.currentTime }, readyAt = 16_000)
            val store = InMemoryTokenStore(TokenPair("at-0", server.issue(), PAST_EPOCH))
            val invalidator = SessionInvalidator(store)
            val refresher = TokenRefresher(store, invalidator) { testScheduler.currentTime }
            // The real factory, so the production 15 s HttpTimeout applies; the engine runs on virtual time.
            val httpClient =
                HttpClientFactory.create(
                    apiBaseUrl = "http://test.local",
                    tokenStore = store,
                    sessionInvalidator = invalidator,
                    engine =
                        MockEngine(
                            MockEngineConfig().apply {
                                dispatcher = StandardTestDispatcher(testScheduler)
                                addHandler { request -> with(server) { handle(request) } }
                            },
                        ),
                    installLogging = false,
                    tokenRefresher = refresher,
                )

            // Two overlapping callers, like the proactive and the reactive refresh at one resume on the phone.
            val firstRound = List(2) { async { runCatching { refresher.refresh(httpClient) } } }.awaitAll()
            val postsInFirstRound = server.refreshPosts
            delay(22.minutes)
            val later = refresher.refresh(httpClient)

            assertFalse(server.familyRevoked, "the replay after the overlap revoked the refresh-token family")
            assertNotNull(later, "the refresh 22 min later is accepted")
            assertEquals(0, store.clearCount, "the session is never invalidated")
            assertTrue(firstRound.all { it.getOrNull() != null }, "both callers get the retried pair: $firstRound")
            assertEquals(firstRound[0].getOrNull(), firstRound[1].getOrNull(), "the follower gets the leader's pair")
            assertEquals(2, postsInFirstRound, "one shared refresh: the lost POST plus one retry, not one per caller")
            assertEquals(listOf(0L, 15_000L), server.postTimes.take(2), "the retry goes out the moment the timeout fires")
            assertEquals(later.refreshToken, store.read()?.refreshToken, "the latest pair is the stored one")
        }

    @Test
    fun serverErrorOnRefresh_isRetriedOnce_andTheRetriedPairIsKept() =
        runTest {
            var refreshCalls = 0
            val store = InMemoryTokenStore(TokenPair("at-stale", "rt-Y", PAST_EPOCH))
            val invalidator = SessionInvalidator(store)
            val httpClient =
                client(store, invalidator) {
                    refreshCalls++
                    if (refreshCalls == 1) {
                        respond("""{"error":{"code":"unavailable"}}""", HttpStatusCode.ServiceUnavailable, JSON_CT)
                    } else {
                        respond(REFRESH_OK_BODY, HttpStatusCode.OK, JSON_CT)
                    }
                }
            val refresher = TokenRefresher(store, invalidator) { 0L }

            val result = refresher.refresh(httpClient)

            assertEquals("rt-new", result?.refreshToken, "the retry's pair is returned")
            assertEquals("rt-new", store.read()?.refreshToken, "and persisted")
            assertEquals(2, refreshCalls)
            assertEquals(0, store.clearCount, "a 503 is never a sign-out")
        }

    @Test
    fun serverErrorTwice_propagates_keepsTokens_andDoesNotInvalidate() =
        runTest {
            var refreshCalls = 0
            val original = TokenPair("at-stale", "rt-Y", PAST_EPOCH)
            val store = InMemoryTokenStore(original)
            val invalidator = SessionInvalidator(store)
            val httpClient =
                client(store, invalidator) {
                    refreshCalls++
                    delay(50) // widen the in-flight window so the second caller queues as a follower
                    respond("bad gateway", HttpStatusCode.BadGateway)
                }
            val refresher = TokenRefresher(store, invalidator) { 0L }

            val results = List(2) { async { runCatching { refresher.refresh(httpClient) } } }.awaitAll()

            assertTrue(results.all { it.exceptionOrNull() is IOException }, "leader and follower both fail: $results")
            assertEquals(2, refreshCalls, "one shared refresh with one immediate retry, no retry loop")
            assertEquals(0, store.clearCount, "a 502 used to sign this device out")
            assertEquals(original, store.read(), "the token pair is kept")
        }

    @Test
    fun transitFailureThenRejection_invalidatesOnce() =
        runTest {
            var refreshCalls = 0
            val store = InMemoryTokenStore(TokenPair("at-stale", "rt-revoked", PAST_EPOCH))
            val invalidator = SessionInvalidator(store)
            val httpClient =
                client(store, invalidator) {
                    if (++refreshCalls == 1) throw IOException("connection reset")
                    respond("""{"error":{"code":"refresh_token_invalid"}}""", HttpStatusCode.Unauthorized, JSON_CT)
                }
            val refresher = TokenRefresher(store, invalidator) { 0L }

            assertNull(refresher.refresh(httpClient), "a rejection on the retry is still a rejection")
            assertEquals(2, refreshCalls)
            assertEquals(1, store.clearCount, "invalidated exactly once")
            assertNull(store.read())
        }

    @Test
    fun transitFailureThenRateLimit_throwsRateLimited_andKeepsTokens() =
        runTest {
            var refreshCalls = 0
            val original = TokenPair("at-stale", "rt-Y", PAST_EPOCH)
            val store = InMemoryTokenStore(original)
            val invalidator = SessionInvalidator(store)
            val httpClient =
                client(store, invalidator) {
                    if (++refreshCalls == 1) throw IOException("connection reset")
                    respond("""{"error":{"code":"rate_limited"}}""", HttpStatusCode.TooManyRequests, JSON_CT)
                }
            val refresher = TokenRefresher(store, invalidator) { 0L }

            assertFailsWith<RefreshRateLimitedException> { refresher.refresh(httpClient) }
            assertEquals(2, refreshCalls, "the 429 on the retry is not retried again")
            assertEquals(0, store.clearCount)
            assertEquals(original, store.read())
        }

    @Test
    fun refreshFailingInTransitTwice_propagates_keepsTokens_andPostsTwice() =
        runTest {
            var refreshCalls = 0
            val original = TokenPair("at-stale", "rt-Y", PAST_EPOCH)
            val store = InMemoryTokenStore(original)
            val invalidator = SessionInvalidator(store)
            val httpClient =
                client(store, invalidator) {
                    refreshCalls++
                    throw IOException("connection reset")
                }
            val refresher = TokenRefresher(store, invalidator) { 0L }

            assertFailsWith<IOException> { refresher.refresh(httpClient) }

            assertEquals(2, refreshCalls, "one immediate retry, no retry loop")
            assertEquals(0, store.clearCount, "a transport failure never invalidates")
            assertEquals(original, store.read(), "the token pair is kept")
        }
}

/**
 * A refresh endpoint with `RefreshTokenService.rotate`'s rule: a used token is accepted again within the 30 s overlap;
 * a later replay is reuse, which revokes the whole family. The server's work runs in [serverScope], so a client that
 * times out does not undo a rotation (as on Cloud Run). Requests wait until [readyAt] (a cold start).
 */
private class RotatingRefreshServer(
    private val serverScope: CoroutineScope,
    private val now: () -> Long,
    private val readyAt: Long,
) {
    private var serial = 0
    private val usedAt = mutableMapOf<String, Long?>()

    var familyRevoked = false
        private set

    /** The virtual time of each refresh POST. */
    val postTimes = mutableListOf<Long>()

    val refreshPosts get() = postTimes.size

    fun issue(): String = "rt-${++serial}".also { usedAt[it] = null }

    suspend fun MockRequestHandleScope.handle(request: HttpRequestData): HttpResponseData {
        postTimes += now()
        val token = REFRESH_TOKEN_FIELD.find((request.body as TextContent).text)!!.groupValues[1]
        val issued =
            serverScope
                .async {
                    delay(readyAt - now())
                    rotate(token)
                }.await()
        return if (issued == null) {
            respond("""{"error":{"code":"token_reuse_detected"}}""", HttpStatusCode.Unauthorized, JSON_CT)
        } else {
            respond("""{"access_token":"at-$issued","refresh_token":"$issued","expires_in":900}""", HttpStatusCode.OK, JSON_CT)
        }
    }

    private fun rotate(token: String): String? {
        if (familyRevoked || token !in usedAt) return null
        val used = usedAt[token]
        if (used != null && now() - used > OVERLAP_MILLIS) {
            familyRevoked = true
            return null
        }
        usedAt[token] = now()
        return issue()
    }

    private companion object {
        const val OVERLAP_MILLIS = 30_000L
        val REFRESH_TOKEN_FIELD = Regex(""""refresh_token":"([^"]+)"""")
    }
}
