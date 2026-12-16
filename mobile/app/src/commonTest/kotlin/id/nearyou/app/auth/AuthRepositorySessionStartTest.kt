package id.nearyou.app.auth

import id.nearyou.app.analytics.ConsentGatedAnalyticsTracker
import id.nearyou.app.billing.PremiumEntitlementSession
import id.nearyou.app.consent.ConsentApiClient
import id.nearyou.app.consent.ConsentReconciler
import id.nearyou.app.consent.ConsentRepository
import id.nearyou.app.consent.FakeConsentFlow
import id.nearyou.app.data.consent.ConsentSnapshot
import id.nearyou.app.data.consent.InMemoryConsentSnapshotStore
import id.nearyou.app.data.consent.V2_DEFAULT_CONSENT
import id.nearyou.app.data.onboarding.InMemoryOnboardingStore
import id.nearyou.app.diagnostics.FakeCrashReporter
import id.nearyou.app.infra.amplitude.AnalyticsTracker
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonElement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private val JSON = headersOf(HttpHeaders.ContentType, "application/json")
private val OTHER_ACCOUNT = ConsentSnapshot(analytics = true, crash = true, adsPersonalization = true)

/** Records the events that pass the consent gate. */
private class RecordingTracker : AnalyticsTracker {
    val tracked = mutableListOf<String>()

    override fun track(
        eventType: String,
        userId: String,
        eventProperties: Map<String, JsonElement>,
    ) {
        tracked += eventType
    }

    override fun identify(
        userId: String,
        userProperties: Map<String, JsonElement>,
    ) = Unit

    override fun flush() = Unit
}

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
        // Route the reconcile through the real ConsentRepository over [client] (so its GET's bearer is observable).
        realConsentRead: Boolean = false,
        // The crash gate throws (a crash-SDK init failure) — sign-in must still succeed.
        crashApplyThrows: Boolean = false,
        // The `username` of the sign-up body; null leaves the key out (an older backend).
        username: String? = "kopi_senja",
    ) {
        val consentStore = InMemoryConsentSnapshotStore()
        val onboardingStore = InMemoryOnboardingStore()

        /** The pending onboarding username as each token write saw it. */
        val pendingAtTokenWrite = mutableListOf<String?>()

        /** The consent mirror as each token write saw it — pins "clear the mirror BEFORE persisting the tokens". */
        val mirrorAtTokenWrite = mutableListOf<ConsentSnapshot?>()
        private val tokens = InMemoryTokenStore()
        val tokenStore: TokenStore =
            object : TokenStore by tokens {
                override suspend fun write(tokens: TokenPair) {
                    mirrorAtTokenWrite += consentStore.read()
                    pendingAtTokenWrite += onboardingStore.username
                    this@Harness.tokens.write(tokens)
                }
            }
        val consentFlow = FakeConsentFlow(fetched = fetched, fetchGate = fetchGate)
        val crashReporter = FakeCrashReporter()
        val analyticsDelegate = RecordingTracker()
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
                            path.endsWith("/auth/signin") || path.endsWith("/auth/signup") -> {
                                val signUp = path.endsWith("/signup")
                                val handle = username?.takeIf { signUp }?.let { ""","username":"$it"""" }.orEmpty()
                                respond(
                                    """{"access_token":"$accessToken","refresh_token":"rt-new","expires_in":900$handle}""",
                                    if (signUp) HttpStatusCode.Created else HttpStatusCode.OK,
                                    JSON,
                                )
                            }
                            path.endsWith("/user/consent") -> {
                                authorizations += request.headers[HttpHeaders.Authorization]
                                respond("""{"analytics":false,"crash":false,"ads_personalization":true}""", HttpStatusCode.OK, JSON)
                            }
                            else -> {
                                authorizations += request.headers[HttpHeaders.Authorization]
                                respond("{}", HttpStatusCode.OK, JSON)
                            }
                        }
                    },
                installLogging = false,
                nowMillis = { 0L },
            )
        val purchaseController = premiumLogInGate?.let { gate -> FakePurchaseController().apply { logInGate = gate } }
        val repo =
            AuthRepository(
                googleSignIn = FakeGoogleSignInGateway(GoogleSignInResult.Success("g-id", "Test User", null)),
                authApiClient = AuthApiClient(client) { 0L },
                tokenStore = tokenStore,
                sessionInvalidator = SessionInvalidator(tokenStore),
                crashReporter = crashReporter,
                analytics = ConsentGatedAnalyticsTracker(analyticsDelegate, consentStore),
                premiumEntitlement =
                    purchaseController?.let { PremiumEntitlementSession(TokenStoreSelfUserIdProvider(tokenStore), it) },
                consentReconciler =
                    ConsentReconciler(
                        if (realConsentRead) ConsentRepository(ConsentApiClient(client)) else consentFlow,
                        consentStore,
                    ) { crash ->
                        events += "apply:$crash user=${crashReporter.lastUserId}"
                        if (crashApplyThrows) error("crash SDK init failed")
                    },
                onboardingStore = onboardingStore,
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
            val h =
                Harness(fetchGate = CompletableDeferred(), premiumLogInGate = CompletableDeferred())
                    .apply { consentStore.write(OTHER_ACCOUNT) }
            val started = testScheduler.currentTime
            assertEquals(SignInOutcome.Success, h.repo.signInWithGoogle())
            val elapsed = testScheduler.currentTime - started
            // Both bounds hang: concurrent → exactly one 3 s budget (sequential would be 6 s; no bound would never return).
            assertEquals(CONSENT_RECONCILE_TIMEOUT.inWholeMilliseconds, elapsed)
            assertEquals(listOf("user-123"), checkNotNull(h.purchaseController).loggedInIds, "the billing bind really ran (and hung)")
            assertEquals("user-123", h.crashReporter.lastUserId, "setUser still runs after a timed-out reconcile")
            assertNull(h.consentStore.read(), "the foreign mirror was cleared and nothing replaced it")
        }

    @Test
    fun signIn_survivesAReconcileThatThrows_andStillBindsBilling() =
        runTest {
            val h =
                Harness(
                    fetched = ConsentSnapshot(analytics = false, crash = false, adsPersonalization = false),
                    premiumLogInGate = CompletableDeferred<Unit>().apply { complete(Unit) },
                    crashApplyThrows = true,
                )
            assertEquals(SignInOutcome.Success, h.repo.signInWithGoogle())
            assertEquals(listOf("user-123"), checkNotNull(h.purchaseController).loggedInIds)
            assertEquals("user-123", h.crashReporter.lastUserId)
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
    fun signUp_clearsTheMirrorBeforeSignupCompleted_soAForeignAnalyticsConsentNeverTracksIt() =
        runTest {
            // The previous account consented to analytics; the new account has not consented to anything yet.
            val h = Harness().apply { consentStore.write(OTHER_ACCOUNT) }
            assertEquals(SignUpOutcome.Success, h.repo.signUpWithGoogle("g-id", LocalDate(1990, 1, 1)))
            assertEquals(emptyList(), h.analyticsDelegate.tracked)
        }

    @Test
    fun signUp_clearsTheMirror_andIssuesNoConsentRead() =
        runTest {
            val h = Harness(fetched = ConsentSnapshot(analytics = false, crash = false, adsPersonalization = true))
            h.consentStore.write(OTHER_ACCOUNT)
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

    @Test
    fun aNewSession_clearsTheMirrorBeforePersistingTheTokens() =
        runTest {
            // A process death between the two steps must never leave the new tokens beside a foreign mirror.
            val signIn = Harness().apply { consentStore.write(OTHER_ACCOUNT) }
            signIn.repo.signInWithGoogle()
            val signUp = Harness().apply { consentStore.write(OTHER_ACCOUNT) }
            signUp.repo.signUpWithGoogle("g-id", LocalDate(1990, 1, 1))
            assertEquals(listOf<ConsentSnapshot?>(null), signIn.mirrorAtTokenWrite)
            assertEquals(listOf<ConsentSnapshot?>(null), signUp.mirrorAtTokenWrite)
        }

    // ---- mobile-onboarding § "Onboarding runs once after a sign-up, on the device that signed up" ----

    @Test
    fun signUp_storesThePendingUsernameBeforePersistingTheTokens() =
        runTest {
            val h = Harness()
            assertEquals(SignUpOutcome.Success, h.repo.signUpWithGoogle("g-id", LocalDate(1990, 1, 1)))
            assertEquals(listOf<String?>("kopi_senja"), h.pendingAtTokenWrite)
            assertEquals("kopi_senja", h.onboardingStore.username)
        }

    @Test
    fun signUp_withoutAUsernameInTheBody_succeedsWithAnEmptyPendingUsername() =
        runTest {
            val h = Harness(username = null)
            assertEquals(SignUpOutcome.Success, h.repo.signUpWithGoogle("g-id", LocalDate(1990, 1, 1)))
            assertEquals("rt-new", h.tokenStore.read()?.refreshToken)
            assertEquals("", h.onboardingStore.username)
        }

    @Test
    fun signIn_removesAnotherAccountsPendingUsernameBeforePersistingTheTokens() =
        runTest {
            val h = Harness().apply { onboardingStore.username = "akun_lain" }
            assertEquals(SignInOutcome.Success, h.repo.signInWithGoogle())
            assertEquals(listOf<String?>(null), h.pendingAtTokenWrite)
            assertNull(h.onboardingStore.username)
        }

    @Test
    fun theSignInConsentRead_carriesTheNewAccountsToken() =
        runTest {
            // The read most exposed to the stale-bearer leak: it is the new session's first authenticated request.
            val h = Harness(accessToken = "at-B", realConsentRead = true)
            h.tokenStore.write(TokenPair("at-A", "rt-A", Long.MAX_VALUE))
            h.client.get("/api/v1/anything") // caches at-A
            h.tokenStore.clear() // a store-only wipe: the cached at-A survives it
            // Real time: the MockEngine answers on another thread, which runTest's virtual clock would race past the
            // 3 s reconcile bound.
            assertEquals(SignInOutcome.Success, withContext(Dispatchers.Default) { h.repo.signInWithGoogle() })
            assertEquals(listOf<String?>("Bearer at-A", "Bearer at-B"), h.authorizations)
            assertEquals(ConsentSnapshot(analytics = false, crash = false, adsPersonalization = true), h.consentStore.read())
        }
}
