package id.nearyou.app.di

import id.nearyou.app.auth.AuthRepository
import id.nearyou.app.auth.FakeGoogleSignInGateway
import id.nearyou.app.auth.GoogleSignInGateway
import id.nearyou.app.auth.GoogleSignInResult
import id.nearyou.app.auth.InMemoryTokenStore
import id.nearyou.app.auth.TokenStore
import id.nearyou.app.data.consent.ConsentSnapshotStore
import id.nearyou.app.data.consent.InMemoryConsentSnapshotStore
import id.nearyou.app.data.guest.GuestFeedFlow
import id.nearyou.app.data.guest.GuestFeedRepository
import id.nearyou.app.data.guest.GuestTokenStore
import id.nearyou.app.data.guest.InMemoryGuestTokenStore
import kotlinx.coroutines.test.runTest
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.koin.mp.KoinPlatformTools
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The guest pieces of the real [mobileModule] (`mobile-guest-browse`). */
class GuestFeedKoinResolutionTest {
    @BeforeTest
    @AfterTest
    fun stopLeakedKoin() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    private fun startGraph() =
        startKoin {
            modules(
                mobileModule,
                module {
                    single<TokenStore> { InMemoryTokenStore() }
                    single<ConsentSnapshotStore> { InMemoryConsentSnapshotStore() }
                    single<GoogleSignInGateway> { FakeGoogleSignInGateway(GoogleSignInResult.UserCancelled) }
                    single<GuestTokenStore> { InMemoryGuestTokenStore(closed = true) }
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
}
