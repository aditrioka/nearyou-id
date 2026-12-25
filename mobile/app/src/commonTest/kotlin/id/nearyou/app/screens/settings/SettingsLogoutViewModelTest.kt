package id.nearyou.app.screens.settings

import id.nearyou.app.appeal.AppealSession
import id.nearyou.app.auth.AuthApiClient
import id.nearyou.app.auth.AuthRepository
import id.nearyou.app.auth.FakeGoogleSignInGateway
import id.nearyou.app.auth.InMemoryTokenStore
import id.nearyou.app.auth.SUB_USER_123_JWT
import id.nearyou.app.auth.SessionInvalidator
import id.nearyou.app.auth.TokenPair
import id.nearyou.app.auth.TokenRefresher
import id.nearyou.app.auth.TokenStore
import id.nearyou.app.auth.TokenStoreSelfUserIdProvider
import id.nearyou.app.auth.respondSessionRefused
import id.nearyou.app.billing.PremiumEntitlementSession
import id.nearyou.app.diagnostics.FakeCrashReporter
import id.nearyou.app.network.HttpClientFactory
import id.nearyou.app.push.FakeFcmTokenProvider
import id.nearyou.app.screens.paywall.FakePurchaseController
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.post
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** Comfortably unexpired so the Auth plugin attaches the Bearer without a proactive refresh. */
private const val FUTURE_EPOCH = Long.MAX_VALUE / 2

/**
 * Unit coverage of [SettingsViewModel.confirmLogout]'s server-revoke path (`mobile-settings` delta,
 * logout-revocation). Pins: the `POST /api/v1/auth/logout` is issued BEFORE the token wipe (with the
 * stored refresh token + the device FCM token; the store is still populated at request time); a null
 * FCM token omits the `fcm_token` key; a failing call still wipes + raises [SettingsViewModel.loggedOut]
 * (best-effort contract); no wired auth seam degrades to the client-side-only wipe. The revoke goes through
 * the real [AuthRepository] (the `AuthFlow` seam — #542: the VM no longer talks to [AuthApiClient] directly)
 * over a MockEngine client, so the request-shape assertions stay end-to-end. The cancel
 * path issues no request structurally — the screen's cancel affordance never invokes `confirmLogout`
 * (covered by `SettingsScreenTest`'s cancel test).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsLogoutViewModelTest {
    @BeforeTest
    fun setMainDispatcher() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun resetMainDispatcher() {
        Dispatchers.resetMain()
    }

    private fun client(
        store: InMemoryTokenStore,
        handler: MockRequestHandler,
    ): HttpClient =
        HttpClientFactory.create(
            apiBaseUrl = "http://test.local",
            tokenStore = store,
            sessionInvalidator = SessionInvalidator(store),
            engine = MockEngine(handler),
            installLogging = false,
            nowMillis = { 0L },
        )

    /** The production revoke path: the real repository over the MockEngine [http] client. */
    private fun authFlow(
        store: InMemoryTokenStore,
        http: HttpClient,
    ): AuthRepository = AuthRepository(FakeGoogleSignInGateway(), AuthApiClient(http), store, SessionInvalidator(store))

    @Test
    fun confirmLogout_postsRefreshAndFcmTokenBeforeTheWipe() =
        runTest {
            val store = InMemoryTokenStore(TokenPair("at", "rt-1", FUTURE_EPOCH))
            var requestPath: String? = null
            var requestBody: String? = null
            var storePopulatedAtRequestTime = false
            val http =
                client(store) { request ->
                    requestPath = request.url.encodedPath
                    requestBody = (request.body as TextContent).text
                    storePopulatedAtRequestTime = store.read() != null
                    respond("", HttpStatusCode.NoContent, headersOf())
                }
            val vm =
                SettingsViewModel(
                    tokenStore = store,
                    authFlow = authFlow(store, http),
                    fcmTokenProvider = FakeFcmTokenProvider(token = "fcm-A"),
                )

            vm.confirmLogout()
            vm.loggedOut.first { it }

            assertEquals("/api/v1/auth/logout", requestPath)
            assertTrue(storePopulatedAtRequestTime, "the revoke must be issued BEFORE the wipe (Bearer still stored)")
            assertTrue(requestBody!!.contains("\"refresh_token\":\"rt-1\""), "body was: $requestBody")
            assertTrue(requestBody!!.contains("\"fcm_token\":\"fcm-A\""), "body was: $requestBody")
            assertNull(store.read(), "the wipe must still happen after the call")
        }

    @Test
    fun confirmLogout_withoutAnFcmTokenOmitsTheKey() =
        runTest {
            val store = InMemoryTokenStore(TokenPair("at", "rt-2", FUTURE_EPOCH))
            var requestBody: String? = null
            val http =
                client(store) { request ->
                    requestBody = (request.body as TextContent).text
                    respond("", HttpStatusCode.NoContent, headersOf())
                }
            val vm =
                SettingsViewModel(
                    tokenStore = store,
                    authFlow = authFlow(store, http),
                    fcmTokenProvider = FakeFcmTokenProvider(token = null),
                )

            vm.confirmLogout()
            vm.loggedOut.first { it }

            assertTrue(requestBody!!.contains("\"refresh_token\":\"rt-2\""), "body was: $requestBody")
            assertFalse(requestBody!!.contains("fcm_token"), "null FCM token must omit the key; body was: $requestBody")
            assertNull(store.read())
        }

    @Test
    fun confirmLogout_stillWipesAndRoutesWhenTheServerCallFails() =
        runTest {
            val store = InMemoryTokenStore(TokenPair("at", "rt-3", FUTURE_EPOCH))
            val http = client(store) { throw RuntimeException("network down") }
            val vm =
                SettingsViewModel(
                    tokenStore = store,
                    authFlow = authFlow(store, http),
                    fcmTokenProvider = FakeFcmTokenProvider(token = "fcm-B"),
                )

            vm.confirmLogout()
            vm.loggedOut.first { it }

            assertNull(store.read(), "offline logout must still wipe locally")
        }

    // #677: with an expired access token and a proxy blocking the refresh, the session is kept, so "Keluar" is the way out.
    @Test
    fun confirmLogout_worksWhileAProxyBlocksTheRefresh() =
        runTest {
            val store = InMemoryTokenStore(TokenPair("at-expired", "rt-8", FUTURE_EPOCH))
            var refreshPosts = 0
            val http =
                client(store) { request ->
                    if (request.url.encodedPath == "/api/v1/auth/refresh") {
                        refreshPosts++
                        respond("<html></html>", HttpStatusCode.Forbidden, headersOf(HttpHeaders.ContentType, "text/html"))
                    } else {
                        respondSessionRefused()
                    }
                }
            val vm = SettingsViewModel(tokenStore = store, authFlow = authFlow(store, http))

            vm.confirmLogout()
            vm.loggedOut.first { it }

            assertNull(store.read(), "the device is signed out although the server call never succeeded")
            assertEquals(2, refreshPosts, "one refresh round: the POST plus its one retry")
            assertEquals(1, store.clearCount, "cleared by the logout alone, not by an invalidation before it")
        }

    // A banned account signs out like any other. Its 403 starts no refresh, so nothing ends the session before the
    // wipe, and the sign-in screen gets neither "session expired" nor the ban.
    @Test
    fun confirmLogout_ofABannedAccountStartsNoRefresh() =
        runTest {
            val (paths, stashed) = logOutWhileBanned { respondSessionRefused(HttpStatusCode.Forbidden, "account_banned") }

            assertEquals(listOf("/api/v1/auth/logout"), paths)
            assertFalse(stashed)
        }

    // With an expired access token the refresh comes first, and its refusal brings an appeal token.
    @Test
    fun confirmLogout_ofABannedAccountKeepsNoAppealToken() =
        runTest {
            val (paths, stashed) = logOutWhileBanned { respondSessionRefused() }

            assertEquals(listOf("/api/v1/auth/logout", "/api/v1/auth/refresh"), paths)
            assertTrue(stashed)
        }

    /** The requests that a logout made, and whether the session was ended with an appeal token held. */
    private suspend fun logOutWhileBanned(answerToLogout: MockRequestHandleScope.() -> HttpResponseData): Pair<List<String>, Boolean> {
        val paths = mutableListOf<String>()
        var stashed = false
        val appeal = AppealSession()
        val tokens = InMemoryTokenStore(TokenPair("at", "rt-9", FUTURE_EPOCH))
        val store =
            object : TokenStore by tokens {
                override suspend fun clear() {
                    stashed = stashed || appeal.peek() != null
                    tokens.clear()
                }
            }
        val invalidator = SessionInvalidator(store)
        val http =
            HttpClientFactory.create(
                apiBaseUrl = "http://test.local",
                tokenStore = store,
                sessionInvalidator = invalidator,
                engine =
                    MockEngine { request ->
                        paths += request.url.encodedPath
                        if (request.url.encodedPath == "/api/v1/auth/refresh") {
                            respond(
                                """{"error":{"code":"account_banned"},"appeal_token":"appeal-1"}""",
                                HttpStatusCode.Forbidden,
                                headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        } else {
                            answerToLogout()
                        }
                    },
                installLogging = false,
                nowMillis = { 0L },
                tokenRefresher = TokenRefresher(store, invalidator, appeal) { 0L },
            )
        val auth = AuthRepository(FakeGoogleSignInGateway(), AuthApiClient(http), store, invalidator, appealSession = appeal)
        val vm = SettingsViewModel(tokenStore = store, authFlow = auth)

        vm.confirmLogout()
        vm.loggedOut.first { it }

        assertNull(store.read())
        assertNull(appeal.peek())
        return paths to stashed
    }

    // premium-entitlement-lifecycle: voluntary logout unbinds the RevenueCat identity, even when the server
    // revoke fails (the wipe is unconditional).
    @Test
    fun confirmLogout_logsRevenueCatOutAfterTheWipe() =
        runTest {
            val store = InMemoryTokenStore(TokenPair(SUB_USER_123_JWT, "rt-5", FUTURE_EPOCH))
            val controller = FakePurchaseController()
            val session = PremiumEntitlementSession(TokenStoreSelfUserIdProvider(store), controller)
            session.syncIdentity() // bound as user-123
            val http = client(store) { throw RuntimeException("network down") }
            val vm =
                SettingsViewModel(
                    tokenStore = store,
                    authFlow = authFlow(store, http),
                    fcmTokenProvider = FakeFcmTokenProvider(token = null),
                    premiumEntitlement = session,
                )

            vm.confirmLogout()
            vm.loggedOut.first { it }
            assertNull(store.read())
            // #558: the RevenueCat logOut runs AFTER the loggedOut flip (intentional, see SettingsViewModel), on
            // the MockEngine's thread, so await it. Real-time bound: runTest's virtual clock would fire it at once.
            withContext(Dispatchers.Default) { withTimeout(5.seconds) { controller.logOutCalled.await() } }

            assertEquals(1, controller.logOutCount)
        }

    // #492: the voluntary "Keluar" wipe clears the crash-reporter user too (not only the involuntary
    // SessionInvalidator path), even when the server revoke fails.
    @Test
    fun confirmLogout_clearsTheCrashReporterUser() =
        runTest {
            val store = InMemoryTokenStore(TokenPair("at", "rt-6", FUTURE_EPOCH))
            val crash = FakeCrashReporter()
            val http = client(store) { throw RuntimeException("network down") }
            val vm = SettingsViewModel(tokenStore = store, authFlow = authFlow(store, http), crashReporter = crash)

            vm.confirmLogout()
            vm.loggedOut.first { it }

            assertNull(store.read())
            assertEquals(1, crash.clearUserCount)
        }

    @Test
    fun confirmLogout_withNoWiredApiDegradesToTheClientSideWipe() =
        runTest {
            val store = InMemoryTokenStore(TokenPair("at", "rt-4", FUTURE_EPOCH))
            val vm = SettingsViewModel(tokenStore = store)

            vm.confirmLogout()
            vm.loggedOut.first { it }

            assertNull(store.read())
        }

    @Test
    fun revokeSession_withNoStoredTokenIssuesNoRequest() =
        runTest {
            val store = InMemoryTokenStore()
            var requests = 0
            val http =
                client(store) {
                    requests++
                    respond("", HttpStatusCode.NoContent, headersOf())
                }

            authFlow(store, http).revokeSession(fcmToken = "fcm-C")

            assertEquals(0, requests, "nothing to revoke without a stored refresh token")
        }

    // consent-read-reconcile: logout does not bump token_version, so the cached signed-out token must not ride
    // the next request (the next account's sign-in POST included).
    @Test
    fun confirmLogout_dropsTheCachedBearer_soTheNextRequestCarriesNoSignedOutToken() =
        runTest {
            val store = InMemoryTokenStore(TokenPair("at-A", "rt-7", FUTURE_EPOCH))
            val authorizations = mutableListOf<String?>()
            val http =
                client(store) { request ->
                    authorizations += request.headers[HttpHeaders.Authorization]
                    respond("", HttpStatusCode.NoContent, headersOf())
                }
            val vm = SettingsViewModel(tokenStore = store, authFlow = authFlow(store, http))

            vm.confirmLogout()
            vm.loggedOut.first { it }
            http.post("/api/v1/auth/signin")

            assertEquals(listOf<String?>("Bearer at-A", null), authorizations)
        }
}
