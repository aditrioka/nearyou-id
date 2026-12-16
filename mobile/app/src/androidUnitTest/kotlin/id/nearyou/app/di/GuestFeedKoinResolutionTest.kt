package id.nearyou.app.di

import id.nearyou.app.auth.AuthRepository
import id.nearyou.app.auth.FakeGoogleSignInGateway
import id.nearyou.app.auth.GoogleSignInGateway
import id.nearyou.app.auth.GoogleSignInResult
import id.nearyou.app.auth.InMemoryTokenStore
import id.nearyou.app.auth.SignInOutcome
import id.nearyou.app.auth.TokenStore
import id.nearyou.app.data.consent.ConsentSnapshotStore
import id.nearyou.app.data.consent.InMemoryConsentSnapshotStore
import id.nearyou.app.data.guest.GuestFeedFlow
import id.nearyou.app.data.guest.GuestFeedRepository
import id.nearyou.app.data.guest.GuestTokenStore
import id.nearyou.app.data.guest.InMemoryGuestTokenStore
import id.nearyou.app.data.onboarding.InMemoryOnboardingStore
import id.nearyou.app.data.onboarding.OnboardingStore
import id.nearyou.app.network.HttpClientFactory
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.koin.mp.KoinPlatformTools
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The guest pieces of the real [mobileModule] (`mobile-guest-browse`), and the device stores of [AuthRepository]. */
class GuestFeedKoinResolutionTest {
    @BeforeTest
    @AfterTest
    fun stopLeakedKoin() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    private val onboardingStore = InMemoryOnboardingStore("akun_lama")

    private fun startGraph(googleResult: GoogleSignInResult = GoogleSignInResult.UserCancelled) =
        startKoin {
            modules(
                mobileModule,
                module {
                    single<TokenStore> { InMemoryTokenStore() }
                    single<ConsentSnapshotStore> { InMemoryConsentSnapshotStore() }
                    single<GoogleSignInGateway> { FakeGoogleSignInGateway(googleResult) }
                    single<GuestTokenStore> { InMemoryGuestTokenStore(closed = true) }
                    single<OnboardingStore> { onboardingStore }
                    single<HttpClient> {
                        HttpClientFactory.create(
                            installTimeouts = false,
                            apiBaseUrl = "http://test.local",
                            tokenStore = get(),
                            sessionInvalidator = get(),
                            engine =
                                MockEngine {
                                    respond(
                                        """{"access_token":"at","refresh_token":"rt","expires_in":900}""",
                                        HttpStatusCode.OK,
                                        headersOf(HttpHeaders.ContentType, "application/json"),
                                    )
                                },
                            installLogging = false,
                        )
                    }
                },
            )
        }.koin

    @Test
    fun theGuestFeedResolvesToItsRepository() {
        assertIs<GuestFeedRepository>(startGraph().get<GuestFeedFlow>())
    }

    // The store is a defaulted parameter of AuthRepository: without it a refusal is silently forgotten.
    @Test
    fun authRepositoryReadsTheDeviceGuestStore() =
        runTest {
            assertTrue(startGraph().get<AuthRepository>().isGuestBrowsingClosed())
        }

    // The same for the onboarding store: without it a sign-in would keep another account's username.
    @Test
    fun authRepositoryWritesTheDeviceOnboardingStore() =
        runTest {
            val auth = startGraph(GoogleSignInResult.Success("g-id", "Test User", null)).get<AuthRepository>()
            assertEquals(SignInOutcome.Success, auth.signInWithGoogle())
            assertNull(onboardingStore.username)
        }
}
