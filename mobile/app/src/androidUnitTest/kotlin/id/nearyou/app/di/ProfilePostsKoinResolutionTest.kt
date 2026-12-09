package id.nearyou.app.di

import id.nearyou.app.auth.InMemoryTokenStore
import id.nearyou.app.auth.TokenStore
import id.nearyou.app.data.profile.ProfilePostsFlow
import id.nearyou.app.data.profile.ProfilePostsRepository
import id.nearyou.app.location.FakeLocationPermissionController
import id.nearyou.app.location.LocationPermissionController
import id.nearyou.app.timeline.LocationProvider
import id.nearyou.app.timeline.StubLocationProvider
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.koin.mp.KoinPlatformTools
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * `profile-post-tabs` 3.5 (the `LikeFlowKoinResolutionTest` precedent): the real [mobileModule] resolves
 * [ProfilePostsFlow] to the [ProfilePostsRepository] singleton, so a wiring miss fails here rather than at the
 * first profile open. Not a `*ScreenTest`, so it also runs in the Release variant.
 */
class ProfilePostsKoinResolutionTest {
    @BeforeTest
    fun ensureNoLeakedKoinState() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    @Test
    fun mobileModule_bindsProfilePostsFlow_toTheRepositorySingleton() {
        val stubPlatform =
            module {
                single<TokenStore> { InMemoryTokenStore() }
                single<LocationProvider>(named("deviceLocation")) { StubLocationProvider() }
                single<LocationPermissionController> { FakeLocationPermissionController() }
            }
        val koin = startKoin { modules(mobileModule, stubPlatform) }.koin

        val flow = koin.get<ProfilePostsFlow>()
        assertTrue(flow is ProfilePostsRepository, "ProfilePostsFlow must bind to ProfilePostsRepository")
        assertSame(koin.get<ProfilePostsRepository>(), flow, "one repository singleton behind the seam")
    }
}
