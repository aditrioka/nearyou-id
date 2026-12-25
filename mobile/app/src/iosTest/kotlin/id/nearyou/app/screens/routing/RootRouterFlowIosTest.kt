package id.nearyou.app.screens.routing

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
import androidx.navigation3.runtime.NavKey
import id.nearyou.app.auth.AuthFlow
import id.nearyou.app.auth.FakeAuthFlow
import id.nearyou.app.data.consent.ConsentSnapshot
import id.nearyou.app.data.consent.ConsentSnapshotStore
import id.nearyou.app.data.consent.InMemoryConsentSnapshotStore
import id.nearyou.app.data.guest.FakeGuestFeedFlow
import id.nearyou.app.data.guest.GuestFeedFlow
import id.nearyou.app.data.onboarding.InMemoryOnboardingStore
import id.nearyou.app.data.onboarding.IosOnboardingStore
import id.nearyou.app.data.onboarding.OnboardingStore
import id.nearyou.app.location.FakeLocationPermissionController
import id.nearyou.app.location.LocationPermissionController
import id.nearyou.app.location.LocationPermissionStatus
import id.nearyou.app.notifications.FakeNotificationsFlow
import id.nearyou.app.notifications.NotificationsFlow
import id.nearyou.app.screens.startFlowTestKoin
import id.nearyou.app.screens.stopFlowTestKoin
import id.nearyou.app.timeline.FakeNearbyTimelineFlow
import id.nearyou.app.timeline.NearbyTimelineFlow
import id.nearyou.app.timeline.NearbyTimelineOutcome
import org.koin.compose.KoinContext
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

// "Beranda" (section_home) is on both homes, so each case also asserts the back stack.
private const val HOME_MARKER = "Beranda"
private const val GUEST_MARKER = "Halo dari Global"

/**
 * iOS counterpart to the Robolectric [RootRouterScreenTest] — the auth-gated start-destination
 * decision run natively on the iOS simulator, migrated to the Nav3 [TestNavHost] (the real
 * [appEntryProvider] over a `rememberNavBackStack` seeded with `RootRoute`). `waitUntil` is used (not
 * `waitForIdle`) because the splash `NearYouLoader` is an infinite animation that never
 * reaches global idle. See [id.nearyou.app.screens.auth.SignInFlowIosTest] for the v1-API +
 * iosTest-placement rationale.
 */
@Suppress("DEPRECATION")
@OptIn(ExperimentalTestApi::class)
class RootRouterFlowIosTest {
    private var liveBackStack: List<NavKey> = emptyList()
    private val backStack get() = liveBackStack.toList()

    private fun installKoin(
        authFlow: AuthFlow,
        onboardingStore: OnboardingStore = InMemoryOnboardingStore(),
    ) {
        startFlowTestKoin(
            module {
                single { authFlow }
                single { onboardingStore }
                // consent-rootrouter-regate (#468): the router consent-gates the authenticated branch on
                // snapshot presence — seed a completed consent so authenticated→Home keeps its meaning
                // (parity with RootRouterScreenTest; the harness default store is empty).
                single<ConsentSnapshotStore> {
                    InMemoryConsentSnapshotStore().apply {
                        write(ConsentSnapshot(analytics = false, crash = true, adsPersonalization = false))
                    }
                }
                // The unauthenticated route lands on GuestHomeScreen.
                single<GuestFeedFlow> { FakeGuestFeedFlow() }
                single { PendingSignupIdentity() }
                // Authenticated route lands on Home → NearbyTimelineScreen, which koinInjects a
                // NearbyTimelineFlow + a LocationPermissionController; a fast GRANTED fake lets the
                // route reach the feed (its top-bar title is the HOME_MARKER).
                single<NearbyTimelineFlow> {
                    FakeNearbyTimelineFlow(NearbyTimelineOutcome.Loaded(emptyList(), null, null))
                }
                single<LocationPermissionController> {
                    FakeLocationPermissionController(current = LocationPermissionStatus.GRANTED)
                }
                // The authenticated route lands on HomeRoute → AppShellScreen, whose unread badge
                // injects a NotificationsFlow (empty/0 fake — the route just needs to reach the Home
                // section, whose marker is the HOME_MARKER).
                single<NotificationsFlow> { FakeNotificationsFlow() }
            },
        )
    }

    @AfterTest
    fun tearDown() {
        stopFlowTestKoin()
        IosOnboardingStore().setPendingUsername(null)
    }

    // Authenticated state routes to HomeScreen (Nearby timeline).
    @Test
    fun authenticated_routesToHome() {
        installKoin(FakeAuthFlow(authenticated = true))
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(RootRoute, onBackStack = { liveBackStack = it }) } }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithContentDescription(HOME_MARKER).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(listOf<NavKey>(HomeRoute), backStack)
        }
    }

    // Unauthenticated state routes to the guest home.
    @Test
    fun unauthenticated_routesToGuestHome() {
        installKoin(FakeAuthFlow(authenticated = false))
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(RootRoute, onBackStack = { liveBackStack = it }) } }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText(GUEST_MARKER).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(listOf<NavKey>(GuestHomeRoute), backStack)
        }
    }

    // mobile-onboarding: the real iOS store, so a new instance over the same defaults stands in for a relaunch.
    @Test
    fun relaunchDuringOnboarding_returnsToTheUsernamePage_andMulaiEndsIt() {
        IosOnboardingStore().setPendingUsername("kopi_senja")
        installKoin(FakeAuthFlow(authenticated = true), IosOnboardingStore())
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(RootRoute, onBackStack = { liveBackStack = it }) } }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText("Username kamu: @kopi_senja").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(listOf<NavKey>(OnboardingRoute), backStack)
            listOf("Lihat yang terjadi di sekitarmu", "Lokasimu tetap samar", "Ngobrol langsung 1:1").forEach { title ->
                onNodeWithText("Lanjut").performClick()
                mainClock.advanceTimeBy(400) // past the double-tap pause, so the next tap counts
                waitForIdle()
                onNodeWithText(title).assertIsDisplayed()
            }
            onNodeWithText("Mulai").performClick()
            waitUntil(timeoutMillis = 5_000) { backStack == listOf<NavKey>(HomeRoute) }
        }
        assertNull(IosOnboardingStore().pendingUsername())
    }

    @Test
    fun consentAfterASignUp_opensOnboarding() {
        installKoin(FakeAuthFlow(authenticated = true), InMemoryOnboardingStore("kopi_senja"))
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(ConsentRoute, onBackStack = { liveBackStack = it }) } }
            waitForIdle()
            onNodeWithText("Simpan & lanjutkan").performScrollTo().performClick()
            waitUntil(timeoutMillis = 5_000) { backStack == listOf<NavKey>(OnboardingRoute) }
            onNodeWithText("Username kamu: @kopi_senja").assertIsDisplayed()
        }
    }
}
