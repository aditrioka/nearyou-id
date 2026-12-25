package id.nearyou.app.di

import id.nearyou.app.ads.FakeAdProvider
import id.nearyou.app.auth.FakeGoogleSignInGateway
import id.nearyou.app.auth.GoogleSignInGateway
import id.nearyou.app.auth.GoogleSignInResult
import id.nearyou.app.auth.InMemoryTokenStore
import id.nearyou.app.auth.TokenStore
import id.nearyou.app.data.consent.ConsentSnapshotStore
import id.nearyou.app.data.consent.InMemoryConsentSnapshotStore
import id.nearyou.app.data.post.PostChanges
import id.nearyou.app.data.post.PostDeleteRepository
import id.nearyou.app.infra.admob.AdProvider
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

/**
 * mobile-post-deletion — the session-deleted set is an app-wide fact only if every surface shares ONE
 * [PostDeleteRepository]. A `factory` binding would give each screen its own set: every cross-surface
 * scenario would break in production while the hand-wired VM tests still pass. This pins the `single`.
 */
class PostDeleteKoinResolutionTest {
    @BeforeTest
    fun ensureNoLeakedKoinState() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    @Test
    fun mobileModule_bindsPostDeleteRepository_andPostChanges_asSingles() {
        val stubPlatform =
            module {
                single<TokenStore> { InMemoryTokenStore() }
                single<ConsentSnapshotStore> { InMemoryConsentSnapshotStore() }
                single<GoogleSignInGateway> { FakeGoogleSignInGateway(GoogleSignInResult.UserCancelled) }
                single<AdProvider> { FakeAdProvider() }
                single<LocationProvider>(named("deviceLocation")) { StubLocationProvider() }
                single<LocationPermissionController> { FakeLocationPermissionController() }
            }
        val koin = startKoin { modules(mobileModule, stubPlatform) }.koin

        assertSame(koin.get<PostDeleteRepository>(), koin.get<PostDeleteRepository>(), "one shared delete seam")
        assertSame(koin.get<PostChanges>(), koin.get<PostChanges>(), "one record of post changes, for the same reason")
    }
}
