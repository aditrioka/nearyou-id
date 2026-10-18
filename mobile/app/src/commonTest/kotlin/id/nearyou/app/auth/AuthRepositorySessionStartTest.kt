package id.nearyou.app.auth

import id.nearyou.app.billing.PremiumEntitlementSession
import id.nearyou.app.consent.ConsentReconciler
import id.nearyou.app.consent.FakeConsentFlow
import id.nearyou.app.data.consent.ConsentSnapshot
import id.nearyou.app.data.consent.InMemoryConsentSnapshotStore
import id.nearyou.app.data.consent.V2_DEFAULT_CONSENT
import id.nearyou.app.diagnostics.FakeCrashReporter
import id.nearyou.app.network.HttpClientFactory
import id.nearyou.app.screens.paywall.FakePurchaseController
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val JSON = headersOf(HttpHeaders.ContentType, "application/json")
private val OTHER_ACCOUNT = ConsentSnapshot(analytics = true, crash = true, adsPersonalization = true)

/**
 * `consent-read-reconcile` — what a NEW session does in `AuthRepository`: drop the shared client's cached
 * bearer (found-while) and the previous account's consent mirror; on sign-in, reconcile the mirror from the
 * server (bounded, concurrent with the billing bind, before the crash user is set); on sign-up, no reconcile.
 */
class AuthRepositorySessionStartTest {
    private class Harness(
        fetched: ConsentSnapshot? = null,
        fetchGate: CompletableDeferred<Unit>? = null,
        premiumLogInGate: CompletableDeferred<Unit>? = null,
        accessToken: String = SUB_USER_123_JWT,
    ) {
        val tokenStore = InMemoryTokenStore()
        val consentStore = InMemoryConsentSnapshotStore()
        val consentFlow = FakeConsentFlow(fetched = fetched, fetchGate = fetchGate)
        val crashReporter = FakeCrashReporter()
        val events = mutableListOf<String>()
        val authorizations = mutableListOf<String?>()
        val client: HttpClient =
            HttpClientFactory.create(
                installTimeouts = false,
                apiBaseUrl = "http://test.local",
                tokenStore = tokenStore,
                sessionInvalidator = SessionInvalidator(tokenStore),
                engine =
                    MockEngine { request ->
                        val path = request.url.encodedPath
                        when {
                            path.endsWith("/auth/signin") || path.endsWith("/auth/signup") ->
                                respond(
                                    """{"access_token":"$accessToken","refresh_token":"rt-new","expires_in":900}""",
                                    if (path.endsWith("/signup")) HttpStatusCode.Created else HttpStatusCode.OK,
                                    JSON,
                                )
                            else -> {
                                authorizations += request.headers[HttpHeaders.Authorization]
                                respond("{}", HttpStatusCode.OK, JSON)
                            }
                        }
                    },
                installLogging = false,
                nowMillis = { 0L },
            )
        val repo =
            AuthRepository(
                googleSignIn = FakeGoogleSignInGateway(GoogleSignInResult.Success("g-id", "Test User", null)),
                authApiClient = AuthApiClient(client) { 0L },
                tokenStore = tokenStore,
                sessionInvalidator = SessionInvalidator(tokenStore),
                crashReporter = crashReporter,
                premiumEntitlement =
                    premiumLogInGate?.let { gate ->
                        PremiumEntitlementSession(
                            TokenStoreSelfUserIdProvider(tokenStore),
                            FakePurchaseController().apply { logInGate = gate },
                        )
                    },
                consentReconciler =
                    ConsentReconciler(consentFlow, consentStore) { crash ->
                        events += "apply:$crash user=${crashReporter.lastUserId}"
                    },
            )
    }

    @Test
    fun signIn_writesTheServerConsent_andAppliesTheCrashDecline() =
        runTest {
            val server = ConsentSnapshot(analytics = false, crash = false, adsPersonalization = false)
            val h = Harness(fetched = server)
            assertEquals(SignInOutcome.Success, h.repo.signInWithGoogle())
            assertEquals(server, h.consentStore.read())
            assertEquals(listOf("apply:false user=null"), h.events)
        }

    @Test
    fun signIn_replacesASnapshotLeftByAnotherAccount() =
        runTest {
            val server = ConsentSnapshot(analytics = false, crash = false, adsPersonalization = true)
            val h = Harness(fetched = server).apply { consentStore.write(OTHER_ACCOUNT) }
            h.repo.signInWithGoogle()
            assertEquals(server, h.consentStore.read())
        }

    @Test
    fun signIn_leavesAV2DefaultAccountReGatePending() =
        runTest {
            val h = Harness(fetched = V2_DEFAULT_CONSENT).apply { consentStore.write(OTHER_ACCOUNT) }
            h.repo.signInWithGoogle()
            assertNull(h.consentStore.read(), "cleared at session start, the V2 default not written")
            assertEquals(listOf("apply:true user=null"), h.events)
        }

    @Test
    fun signIn_withAnUnavailableRead_stillSucceeds_andLeavesNoForeignSnapshot() =
        runTest {
            val h = Harness(fetched = null).apply { consentStore.write(OTHER_ACCOUNT) }
            assertEquals(SignInOutcome.Success, h.repo.signInWithGoogle())
            assertNull(h.consentStore.read())
            assertEquals(emptyList(), h.events)
        }

    @Test
    fun signIn_abandonsAHungReadAtTheTimeout_concurrentlyWithAHungBillingBind() =
        runTest {
            val h = Harness(fetchGate = CompletableDeferred(), premiumLogInGate = CompletableDeferred())
            val started = testScheduler.currentTime
            assertEquals(SignInOutcome.Success, h.repo.signInWithGoogle())
            val elapsed = testScheduler.currentTime - started
            assertTrue(elapsed <= CONSENT_RECONCILE_TIMEOUT.inWholeMilliseconds, "both bounds run concurrently (3 s, not 6 s): $elapsed")
            assertNull(h.consentStore.read())
        }

    @Test
    fun signIn_setsTheCrashUserAfterTheReconcile() =
        runTest {
            val h = Harness(fetched = ConsentSnapshot(analytics = true, crash = true, adsPersonalization = false))
            h.repo.signInWithGoogle()
            assertEquals(listOf("apply:true user=null"), h.events, "consent applied before setUser")
            assertEquals("user-123", h.crashReporter.lastUserId)
        }

    @Test
    fun signUp_clearsTheMirror_andIssuesNoConsentRead() =
        runTest {
            val h = Harness(fetched = V2_DEFAULT_CONSENT).apply { consentStore.write(OTHER_ACCOUNT) }
            assertEquals(SignUpOutcome.Success, h.repo.signUpWithGoogle("g-id", LocalDate(1990, 1, 1)))
            assertNull(h.consentStore.read())
            assertEquals(0, h.consentFlow.fetchInvocationCount)
        }

    // ---- found-while: a new session must not ride the previous session's cached bearer ----

    @Test
    fun afterLogoutAndANewSignIn_requestsCarryTheNewAccountsToken() =
        runTest {
            val h = Harness(accessToken = "at-B")
            h.tokenStore.write(TokenPair("at-A", "rt-A", Long.MAX_VALUE))
            h.client.get("/api/v1/anything") // caches at-A in the bearer plugin
            h.tokenStore.clear() // logout wipe
            assertEquals(SignInOutcome.Success, h.repo.signInWithGoogle())
            h.client.get("/api/v1/anything")
            assertEquals(listOf<String?>("Bearer at-A", "Bearer at-B"), h.authorizations)
        }

    @Test
    fun afterLogoutAndASignUp_requestsCarryTheNewAccountsToken() =
        runTest {
            val h = Harness(accessToken = "at-B")
            h.tokenStore.write(TokenPair("at-A", "rt-A", Long.MAX_VALUE))
            h.client.get("/api/v1/anything")
            h.tokenStore.clear()
            assertEquals(SignUpOutcome.Success, h.repo.signUpWithGoogle("g-id", LocalDate(1990, 1, 1)))
            h.client.get("/api/v1/anything")
            assertEquals(listOf<String?>("Bearer at-A", "Bearer at-B"), h.authorizations)
        }

    @Test
    fun withoutTheClear_theBearerPluginKeepsThePreviousToken() =
        runTest {
            // Control: pins the plugin behavior the clear exists for — a store change alone is not picked up.
            val h = Harness()
            h.tokenStore.write(TokenPair("at-A", "rt-A", Long.MAX_VALUE))
            h.client.get("/api/v1/anything")
            h.tokenStore.write(TokenPair("at-B", "rt-B", Long.MAX_VALUE))
            h.client.get("/api/v1/anything")
            assertEquals(listOf<String?>("Bearer at-A", "Bearer at-A"), h.authorizations)
        }
}
