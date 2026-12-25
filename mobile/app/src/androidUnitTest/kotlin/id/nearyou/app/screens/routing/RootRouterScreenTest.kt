package id.nearyou.app.screens.routing

import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.navigation3.runtime.NavKey
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import id.nearyou.app.appeal.AppealSession
import id.nearyou.app.auth.AuthFlow
import id.nearyou.app.auth.FakeAuthFlow
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.auth.SignInOutcome
import id.nearyou.app.auth.SignUpOutcome
import id.nearyou.app.chat.ConversationsFlow
import id.nearyou.app.chat.FakeConversationsFlow
import id.nearyou.app.consent.ConsentFlow
import id.nearyou.app.consent.ConsentOutcome
import id.nearyou.app.consent.FakeConsentFlow
import id.nearyou.app.data.block.BlockSubmitter
import id.nearyou.app.data.block.FakeBlockSubmitter
import id.nearyou.app.data.consent.ConsentSnapshot
import id.nearyou.app.data.consent.ConsentSnapshotStore
import id.nearyou.app.data.consent.InMemoryConsentSnapshotStore
import id.nearyou.app.data.guest.FakeGuestFeedFlow
import id.nearyou.app.data.guest.GuestFeedFlow
import id.nearyou.app.data.like.FakeLikeFlow
import id.nearyou.app.data.like.LikeFlow
import id.nearyou.app.data.onboarding.InMemoryOnboardingStore
import id.nearyou.app.data.onboarding.OnboardingStore
import id.nearyou.app.data.post.FakePostDeleteBackend
import id.nearyou.app.data.post.PostChanges
import id.nearyou.app.data.post.PostDeleteRepository
import id.nearyou.app.data.report.FakeReportSubmitter
import id.nearyou.app.data.report.ReportSubmitter
import id.nearyou.app.location.FakeLocationPermissionController
import id.nearyou.app.location.LocationPermissionController
import id.nearyou.app.location.LocationPermissionStatus
import id.nearyou.app.notifications.FakeNotificationsFlow
import id.nearyou.app.notifications.NotificationsFlow
import id.nearyou.app.profile.FakeProfileFlow
import id.nearyou.app.profile.ProfileFlow
import id.nearyou.app.push.fakeFcmTokenRegistrar
import id.nearyou.app.screens.FakeSystemBack
import id.nearyou.app.screens.timeline.FakeSelfUserId
import id.nearyou.app.timeline.FakeNearbyTimelineFlow
import id.nearyou.app.timeline.NearbyTimelineFlow
import id.nearyou.app.timeline.NearbyTimelineOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.datetime.LocalDate
import org.junit.runner.RunWith
import org.koin.compose.KoinContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.koin.mp.KoinPlatformTools
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull

// The home marker is the name of the bottom bar's always-present Beranda item (section_home, a content description).
private const val HOME_MARKER = "Beranda"
private const val SIGNIN_MARKER = "Masuk dengan Google" // SignInScreen CTA — unique to SignIn
private const val GUEST_MARKER = "Halo dari Global" // the guest feed's fake post
private const val AGE_GATE_MARKER = "Buat akun" // AgeGateScreen CTA (cta_create_account)
private const val SESSION_EXPIRED = "Sesi kamu berakhir. Masuk lagi untuk lanjut." // signin_session_expired
private const val BACK_DESC = "Kembali" // BackNavigationIcon (cta_back)
private const val CONSENT_MARKER = "Simpan & lanjutkan" // ConsentScreen CTA (consent_cta_continue)
private const val CONSENT_SKIP = "Lewati untuk sekarang" // consent_skip
private const val LOGO_DESC = "NearYouID" // brand-logo contentDescription (app_name)
private const val ONBOARDING_MARKER = "Username kamu: @kopi_senja" // onboarding_username_title
private const val FAQ_MARKER = "Pertanyaan umum" // faq_title

/**
 * Routing coverage of `RootRouterScreen` via the Robolectric CMP UI runner (§6.8 a/b/c/f), migrated
 * from the Voyager `Navigator(Screen())` harness to the Nav3 [TestNavHost] (the real
 * [appEntryProvider] over a `rememberNavBackStack` seeded with `RootRoute`): the router replaces
 * itself at launch via `backStack.replaceAll(HomeRoute/GuestHomeRoute/ConsentRoute)`, and the visible
 * destination post-route is asserted (`mobile-auth-signin` § "RootRouterScreen routes based on token
 * presence" + `mobile-analytics-consent` § the consent re-gate).
 * Uses `waitUntil` (not `waitForIdle`) because the splash `NearYouLoader` is an infinite
 * animation that never reaches global idle.
 *
 * Koin is started BEFORE `runComposeUiTest` (the composition's `koinInject` captures the scope
 * eagerly). `@Suppress("DEPRECATION")`: see `SignInScreenTest` for why `KoinContext` is retained.
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@OptIn(ExperimentalTestApi::class)
class RootRouterScreenTest {
    // "Beranda" is on both homes, so the guest-home cases assert the back stack.
    private var liveBackStack: MutableList<NavKey> = mutableListOf()
    private val backStack get() = liveBackStack.toList()
    private val systemBack = FakeSystemBack()

    private fun installKoin(
        authFlow: AuthFlow,
        // consent-rootrouter-regate (#199): the router consent-gates the authenticated branch on
        // snapshot presence. Default = snapshot present (a completed consent), so the pre-existing
        // authenticated→Home coverage keeps its meaning; pass an empty store for the re-gate case.
        consentSnapshotStore: ConsentSnapshotStore =
            InMemoryConsentSnapshotStore().apply {
                write(ConsentSnapshot(analytics = false, crash = true, adsPersonalization = false))
            },
        consentFlow: FakeConsentFlow = FakeConsentFlow(),
        onboardingStore: OnboardingStore = InMemoryOnboardingStore(),
    ) {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        startKoin {
            modules(
                module {
                    single { authFlow }
                    single { consentSnapshotStore }
                    single { onboardingStore }
                    // The re-gated route lands on ConsentScreen, which koinInjects a ConsentFlow.
                    single<ConsentFlow> { consentFlow }
                    // SignInScreen koinInjects a
                    // PendingSignupIdentity (the in-memory id_token holder) + a PendingReturnDestination
                    // (the involuntary-entry flag / return-destination holder, D5).
                    single { PendingSignupIdentity() }
                    single { PendingReturnDestination() }
                    single { AppealSession() }
                    // The authenticated route lands on Home → NearbyTimelineScreen, which koinInjects a
                    // NearbyTimelineFlow and loads on entry — provide a fast fake so the route completes.
                    single<NearbyTimelineFlow> { FakeNearbyTimelineFlow(NearbyTimelineOutcome.Loaded(emptyList(), null, null)) }
                    single<GuestFeedFlow> { FakeGuestFeedFlow() }
                    single<LikeFlow> { FakeLikeFlow() }
                    // timeline-card-report-kebab: the feed screens koinInject the report seam.
                    single<ReportSubmitter> { FakeReportSubmitter() }
                    single<BlockSubmitter> { FakeBlockSubmitter() }
                    single<PostDeleteRepository> { FakePostDeleteBackend().repository }
                    single { PostChanges() }
                    // mobile-nearby-radius-slider: NearbyTimelineScreen now resolves the self-profile read.
                    single<ProfileFlow> { FakeProfileFlow() }
                    single<SelfUserIdProvider> { FakeSelfUserId() }
                    // mobile-location-permission-flow: the Nearby surface is gated on a
                    // LocationPermissionController. Bind a GRANTED fake (not strictly required now that the
                    // marker is the shell's Beranda label, but keeps the Home section fully composable).
                    single<LocationPermissionController> {
                        FakeLocationPermissionController(current = LocationPermissionStatus.GRANTED)
                    }
                    // The authenticated route lands on HomeRoute → AppShellScreen, whose unread badge
                    // injects a NotificationsFlow (empty/0 fake) and whose bottom-nav renders the
                    // HOME_MARKER ("Beranda") section label the route assertions key on.
                    single<ConversationsFlow> { FakeConversationsFlow() }
                    single<NotificationsFlow> { FakeNotificationsFlow() }
                    single { fakeFcmTokenRegistrar() }
                },
            )
        }
    }

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    // 6.8a (+ d/e) — authenticated state (with a completed-consent snapshot, the installKoin
    // default) routes to HomeScreen (`mobile-analytics-consent` § "A token-bearing user with a
    // consent snapshot routes to Home unchanged").
    @Test
    fun authenticated_routesToHome() {
        val consentFlow = FakeConsentFlow()
        installKoin(FakeAuthFlow(authenticated = true), consentFlow = consentFlow)
        runComposeUiTest {
            hostRouter(RootRoute)
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithContentDescription(HOME_MARKER).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(listOf<NavKey>(HomeRoute), backStack)
        }
        // consent-read-reconcile: the router decides on the device snapshot alone — it never reads the server.
        assertEquals(0, consentFlow.fetchInvocationCount)
    }

    // consent-rootrouter-regate (#199) — authenticated but no consent snapshot (force-quit at
    // ConsentScreen / post-failure skip / reinstall) is re-gated to ConsentRoute, not Home
    // (`mobile-analytics-consent` § "A token-bearing user without a consent snapshot is re-gated
    // to ConsentRoute").
    @Test
    fun authenticated_withoutConsentSnapshot_reGatesToConsent() {
        val store = InMemoryConsentSnapshotStore()
        // consent-read-reconcile: the re-gated ConsentScreen shows the server's stored (non-default) consent…
        val consentFlow = FakeConsentFlow(fetched = ConsentSnapshot(analytics = true, crash = false, adsPersonalization = true))
        installKoin(
            FakeAuthFlow(authenticated = true),
            // Empty store — read() == null, the never-completed-consent state.
            consentSnapshotStore = store,
            consentFlow = consentFlow,
        )
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(RootRoute) } }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText(CONSENT_MARKER).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText(CONSENT_MARKER).assertExists()
            onNodeWithContentDescription(HOME_MARKER).assertDoesNotExist()
            onNodeWithText(SIGNIN_MARKER).assertDoesNotExist()
            waitUntil(timeoutMillis = 5_000) { consentFlow.fetchInvocationCount == 1 }
            waitForIdle()
            val switches = onAllNodes(isToggleable())
            switches[0].assertIsOn()
            switches[1].assertIsOff()
            switches[2].assertIsOn()
        }
        // …but the read alone never satisfies the gate: nothing is persisted until a confirmed submit.
        assertNull(store.read())
    }

    // mobile-onboarding: a new account whose onboarding was not finished, on a cold start.
    @Test
    fun authenticated_withAPendingOnboarding_opensIt() {
        installKoin(FakeAuthFlow(authenticated = true), onboardingStore = InMemoryOnboardingStore("kopi_senja"))
        runComposeUiTest {
            hostRouter(RootRoute)
            waitForText(ONBOARDING_MARKER)
            assertEquals(listOf<NavKey>(OnboardingRoute), backStack)
        }
    }

    // …and on a guest home that was restored with a session.
    @Test
    fun restoredGuestHome_withAPendingOnboarding_opensIt() {
        installKoin(FakeAuthFlow(authenticated = true), onboardingStore = InMemoryOnboardingStore("kopi_senja"))
        runComposeUiTest {
            hostRouter(GuestHomeRoute)
            waitForText(ONBOARDING_MARKER)
            waitForBackStack(OnboardingRoute)
        }
    }

    // The session ended during onboarding: its username is not shown to whoever opens the app next.
    @Test
    fun unauthenticated_withAPendingOnboarding_routesToGuestHome() {
        installKoin(FakeAuthFlow(authenticated = false), onboardingStore = InMemoryOnboardingStore("kopi_senja"))
        runComposeUiTest {
            hostRouter(RootRoute)
            waitForText(GUEST_MARKER)
            assertEquals(listOf<NavKey>(GuestHomeRoute), backStack)
            onNodeWithText(ONBOARDING_MARKER).assertDoesNotExist()
        }
    }

    @Test
    fun consentThenOnboarding_mulaiOpensHomeAndEndsIt() {
        val store = InMemoryOnboardingStore("kopi_senja")
        installKoin(FakeAuthFlow(authenticated = true), InMemoryConsentSnapshotStore(), onboardingStore = store)
        runComposeUiTest {
            hostRouter(RootRoute)
            waitForText(CONSENT_MARKER)
            assertEquals(listOf<NavKey>(ConsentRoute), backStack)
            onNodeWithText(CONSENT_MARKER).performScrollTo().performClick()
            waitForText(ONBOARDING_MARKER)
            assertEquals(listOf<NavKey>(OnboardingRoute), backStack)
            repeat(3) {
                onNodeWithText("Lanjut").performClick()
                waitForIdle()
            }
            assertEquals("kopi_senja", store.username)
            onNodeWithText("Mulai").performClick()
            waitForBackStack(HomeRoute)
            assertNull(store.username)
        }
    }

    @Test
    fun consentSkippedAfterAFailure_alsoOpensOnboarding() {
        installKoin(
            FakeAuthFlow(authenticated = true),
            InMemoryConsentSnapshotStore(),
            consentFlow = FakeConsentFlow(outcome = ConsentOutcome.RetryableError),
            onboardingStore = InMemoryOnboardingStore("kopi_senja"),
        )
        runComposeUiTest {
            hostRouter(ConsentRoute)
            onNodeWithText(CONSENT_MARKER).performScrollTo().performClick()
            waitForText(CONSENT_SKIP)
            onNodeWithText(CONSENT_SKIP).performScrollTo().performClick()
            waitForBackStack(OnboardingRoute)
        }
    }

    // A re-gated user who already finished onboarding, or never had one on this device.
    @Test
    fun consent_withoutAPendingOnboarding_opensHome() {
        installKoin(FakeAuthFlow(authenticated = true), InMemoryConsentSnapshotStore())
        runComposeUiTest {
            hostRouter(ConsentRoute)
            onNodeWithText(CONSENT_MARKER).performScrollTo().performClick()
            waitForBackStack(HomeRoute)
        }
    }

    @Test
    fun aLateTapOnLewati_changesNothing() {
        val store = InMemoryOnboardingStore("kopi_senja")
        installKoin(FakeAuthFlow(authenticated = true), onboardingStore = store)
        runComposeUiTest {
            hostRouter(OnboardingRoute)
            onNodeWithText("Lanjut").performClick()
            waitForIdle()
            val skip = onNodeWithText("Lewati").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            runOnUiThread { skip() }
            waitForBackStack(HomeRoute)
            assertNull(store.username)
            runOnUiThread {
                liveBackStack.add(FaqRoute)
                skip()
            }
            waitForText(FAQ_MARKER)
            assertEquals(listOf(HomeRoute, FaqRoute), backStack)
        }
    }

    // A back stack restored after the store was emptied: no username, and it can still be finished.
    @Test
    fun restoredOnboarding_withNothingStored_canBeFinished() {
        installKoin(FakeAuthFlow(authenticated = true))
        runComposeUiTest {
            hostRouter(OnboardingRoute)
            onNodeWithText("Yang perlu kamu tahu").assertExists()
            onNodeWithText("Username kamu", substring = true).assertDoesNotExist()
            onNodeWithText("Lanjut").performClick()
            waitForIdle()
            onNodeWithText("Lewati").performClick()
            waitForBackStack(HomeRoute)
        }
    }

    private fun ComposeUiTest.hostRouter(vararg start: NavKey) {
        setContent {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides systemBack) {
                KoinContext { TestNavHost(*start, onBackStack = { liveBackStack = it }) }
            }
        }
    }

    private fun ComposeUiTest.waitForText(text: String) =
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    // A wait on plain state has to run the main looper itself (docs/11 § 2.7).
    private fun ComposeUiTest.waitForBackStack(only: NavKey) =
        waitUntil(timeoutMillis = 5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            backStack == listOf(only)
        }

    // 6.8b + 6.8f — unauthenticated (incl. post-Banned restart: store cleared ⇒ read()==null
    // ⇒ isAuthenticated()==false) routes to the guest home. The empty consent store shows that this branch
    // never runs the consent check.
    @Test
    fun unauthenticated_routesToGuestHome_withoutAConsentCheck() {
        installKoin(FakeAuthFlow(authenticated = false), consentSnapshotStore = InMemoryConsentSnapshotStore())
        runComposeUiTest {
            hostRouter(RootRoute)
            waitForText(GUEST_MARKER)
            assertEquals(listOf<NavKey>(GuestHomeRoute), backStack)
        }
    }

    // mobile-guest-browse § "A refused sign-up closes guest browsing on the device".
    @Test
    fun unauthenticated_afterARefusedSignUp_routesToSignIn() {
        installKoin(FakeAuthFlow(authenticated = false, guestBrowsingClosed = true))
        runComposeUiTest {
            hostRouter(RootRoute)
            waitForText(SIGNIN_MARKER)
            waitForBackStack(SignInRoute)
            onNodeWithContentDescription(BACK_DESC).assertDoesNotExist()
        }
    }

    // mobile-auth-signin § "opening sign-in from the guest home shows no session-expired notice": on Android the
    // process, and the holder in it, can outlive the Activity that left the sign-in screen.
    @Test
    fun signInFromTheGuestHome_afterAnEarlierExpiry_showsNoNotice() = startAfterAnEarlierExpiry(refused = false)

    @Test
    fun startOnSignIn_afterAnEarlierExpiry_showsNoNotice() = startAfterAnEarlierExpiry(refused = true)

    private fun startAfterAnEarlierExpiry(refused: Boolean) {
        installKoin(FakeAuthFlow(authenticated = false, guestBrowsingClosed = refused))
        val pendingReturn = KoinPlatformTools.defaultContext().get().get<PendingReturnDestination>()
        pendingReturn.capture(HomeRoute)
        runComposeUiTest {
            hostRouter(RootRoute)
            if (!refused) {
                waitForText(GUEST_MARKER)
                runOnUiThread { liveBackStack.add(SignInRoute) }
            }
            waitForText(SIGNIN_MARKER)
            onNodeWithText(SESSION_EXPIRED).assertDoesNotExist()
            assertNull(pendingReturn.peek())
        }
    }

    @Test
    fun backFromTheAgeGate_afterARefusedSignUp_leavesSignInAsTheOnlyEntry() = backFromTheAgeGate(refused = true, arrow = false)

    @Test
    fun arrowOfTheAgeGate_afterARefusedSignUp_leavesSignInAsTheOnlyEntry() = backFromTheAgeGate(refused = true, arrow = true)

    @Test
    fun backFromTheAgeGate_withoutARefusal_keepsTheGuestHomeBelow() = backFromTheAgeGate(refused = false, arrow = false)

    @Test
    fun arrowOfTheAgeGate_withoutARefusal_keepsTheGuestHomeBelow() = backFromTheAgeGate(refused = false, arrow = true)

    // The refusal was answered only after the user had already gone back to the guest home.
    @Test
    fun guestHome_whileBrowsingIsClosed_movesToSignIn() {
        installKoin(FakeAuthFlow(authenticated = false, guestBrowsingClosed = true))
        runComposeUiTest {
            hostRouter(GuestHomeRoute)
            waitForBackStack(SignInRoute)
        }
    }

    // A second back pops the sign-in screen while its check is still reading; the check then must not remove the
    // guest home, the only entry left (NavDisplay throws on an empty stack).
    @Test
    fun backWhileTheRefusalIsRead_neverEmptiesTheStack() {
        val closed = CompletableDeferred<Boolean>()
        installKoin(
            object : AuthFlow by FakeAuthFlow(authenticated = false) {
                override suspend fun isGuestBrowsingClosed() = closed.await()
            },
        )
        runComposeUiTest {
            hostRouter(GuestHomeRoute, SignInRoute)
            waitForText(SIGNIN_MARKER)
            mainClock.autoAdvance = false
            runOnUiThread { liveBackStack.removeLastOrNull() }
            repeat(2) { mainClock.advanceTimeByFrame() }
            runOnUiThread { closed.complete(true) }
            mainClock.autoAdvance = true
            waitForBackStack(SignInRoute)
        }
    }

    @Test
    fun backFromAFrameThatStillHadTheGuestHomeBelow_keepsSignIn() {
        installKoin(FakeAuthFlow(authenticated = false))
        runComposeUiTest {
            hostRouter(GuestHomeRoute, SignInRoute)
            waitForText(SIGNIN_MARKER)
            val back = onNodeWithContentDescription(BACK_DESC).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            runOnUiThread {
                liveBackStack.remove(GuestHomeRoute)
                back()
            }
            waitForBackStack(SignInRoute)
        }
    }

    // mobile-age-gate § "Arrow and system back do the same" and § "Back after a refusal".
    private fun backFromTheAgeGate(
        refused: Boolean,
        arrow: Boolean,
    ) {
        val authFlow = FakeAuthFlow(outcome = SignInOutcome.NoAccount("g-id"), authenticated = false)
        installKoin(authFlow)
        val identity = KoinPlatformTools.defaultContext().get().get<PendingSignupIdentity>()
        runComposeUiTest {
            hostRouter(GuestHomeRoute, SignInRoute)
            waitForText(SIGNIN_MARKER)
            onNodeWithText(SIGNIN_MARKER).performClick()
            waitForText(AGE_GATE_MARKER)
            assertEquals(listOf(GuestHomeRoute, SignInRoute, AgeGateRoute), backStack)

            // The refusal lands here, after the sign-in screen has already been shown once.
            authFlow.guestBrowsingClosed = refused
            assertEquals("g-id", identity.peek())
            if (arrow) onNodeWithContentDescription(BACK_DESC).performClick() else runOnUiThread { systemBack.back() }
            waitForText(SIGNIN_MARKER)
            if (refused) {
                waitForBackStack(SignInRoute)
                waitForIdle()
                onNodeWithContentDescription(BACK_DESC).assertDoesNotExist()
            } else {
                waitForIdle()
                assertEquals(listOf(GuestHomeRoute, SignInRoute), backStack)
                onNodeWithContentDescription(BACK_DESC).assertExists()
            }
        }
        assertNull(identity.peek(), "going back must forget the Google token")
    }

    // Both pops land before a redraw, so the SignInRoute entry never sees the first one.
    @Test
    fun twoQuickBacksFromTheAgeGate_forgetTheGoogleToken() {
        installKoin(FakeAuthFlow(outcome = SignInOutcome.NoAccount("g-id"), authenticated = false))
        val identity = KoinPlatformTools.defaultContext().get().get<PendingSignupIdentity>()
        runComposeUiTest {
            hostRouter(GuestHomeRoute, SignInRoute)
            waitForText(SIGNIN_MARKER)
            onNodeWithText(SIGNIN_MARKER).performClick()
            waitForText(AGE_GATE_MARKER)
            runOnUiThread { repeat(2) { liveBackStack.removeLastOrNull() } }
            waitForBackStack(GuestHomeRoute)
            waitForIdle()
        }
        assertNull(identity.peek(), "going back must forget the Google token")
    }

    // mobile-age-gate § "Back waits for a running sign-up".
    @Test
    @Config(qualifiers = "w411dp-h914dp-mdpi")
    fun backDuringTheSignUp_staysUntilTheAnswer_thenOpensConsent() {
        val authFlow = FakeAuthFlow(outcome = SignInOutcome.NoAccount("g-id"), authenticated = false)
        installKoin(authFlow, consentSnapshotStore = InMemoryConsentSnapshotStore())
        runComposeUiTest {
            hostRouter(GuestHomeRoute, SignInRoute)
            waitForText(SIGNIN_MARKER)
            onNodeWithText(SIGNIN_MARKER).performClick()
            waitForText(AGE_GATE_MARKER)
            onNodeWithText("Tanggal lahir").performClick()
            onNodeWithText("1998").performClick()
            // The calendar opens in the current month, and every month has a first day.
            onNodeWithText(" 1, 1998", substring = true).performClick()
            onNodeWithText("Lanjut").performClick()
            authFlow.gate = CompletableDeferred()
            onNodeWithText(AGE_GATE_MARKER).performClick()
            waitForText("Sedang membuat akun…")

            runOnUiThread { systemBack.back() }
            waitForIdle()
            assertEquals(listOf(GuestHomeRoute, SignInRoute, AgeGateRoute), backStack)
            authFlow.gate!!.complete(Unit)
            waitForBackStack(ConsentRoute)
        }
        assertEquals(0, systemBack.leftTheApp)
    }

    // mobile-onboarding § "Going back just after the account was created".
    @Test
    fun backFromTheAgeGate_afterTheSessionWasStored_opensConsent() {
        val authFlow = FakeAuthFlow(outcome = SignInOutcome.NoAccount("g-id"), authenticated = false)
        val onboardingStore = InMemoryOnboardingStore("kopi_senja")
        installKoin(authFlow, consentSnapshotStore = InMemoryConsentSnapshotStore(), onboardingStore = onboardingStore)
        val pendingReturn = KoinPlatformTools.defaultContext().get().get<PendingReturnDestination>()
        pendingReturn.capture(HomeRoute)
        runComposeUiTest {
            hostRouter(SignInRoute)
            waitForText(SIGNIN_MARKER)
            onNodeWithText(SIGNIN_MARKER).performClick()
            waitForText(AGE_GATE_MARKER)
            authFlow.authenticated = true
            runOnUiThread { liveBackStack.removeLastOrNull() }
            waitForBackStack(ConsentRoute)
        }
        assertEquals("kopi_senja", onboardingStore.username)
        assertFalse(pendingReturn.wasInvoluntary())
    }

    // mobile-auth-signin § "a new account does not inherit the destination", through the real age gate.
    @Test
    fun signUpAfterAnExpiry_opensConsentAndForgetsTheOldDestination() {
        installKoin(FakeAuthFlow(outcome = SignInOutcome.NoAccount("g-id")), consentSnapshotStore = InMemoryConsentSnapshotStore())
        val pendingReturn = KoinPlatformTools.defaultContext().get().get<PendingReturnDestination>()
        pendingReturn.capture(SettingsRoute)
        runComposeUiTest {
            hostRouter(SignInRoute)
            waitForText(SIGNIN_MARKER)
            onNodeWithText(SIGNIN_MARKER).performClick()
            waitForText(AGE_GATE_MARKER)
            onNodeWithText("Pilih tanggal lahir").performClick()
            onNodeWithContentDescription("Ketik tanggal").performClick()
            onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput("01151995")
            onNodeWithText("Lanjut").performClick()
            onNodeWithText("Buat akun").performClick()
            waitForBackStack(ConsentRoute)
        }
        assertNull(pendingReturn.peek())
        assertFalse(pendingReturn.wasInvoluntary())
    }

    // mobile-auth-signin § "Recreating the screen during a sign-in does not interrupt it": a sign-in stores its
    // session seconds before it finishes. A new key rebuilds the host while its ViewModels live on, like a rotation.
    @Test
    fun recreationDuringASignIn_letsItFinish() {
        val authFlow = FakeAuthFlow(authenticated = false, gate = CompletableDeferred())
        installKoin(authFlow, consentSnapshotStore = InMemoryConsentSnapshotStore())
        var recreations by mutableStateOf(0)
        runComposeUiTest {
            setContent { KoinContext { key(recreations) { TestNavHost(SignInRoute, onBackStack = { liveBackStack = it }) } } }
            waitForText(SIGNIN_MARKER)
            onNodeWithText(SIGNIN_MARKER).performClick()
            waitUntil(timeoutMillis = 5_000) { authFlow.signInInvocationCount == 1 }
            authFlow.authenticated = true
            val before = liveBackStack
            recreations++
            waitForIdle()
            assertNotSame(before, liveBackStack)
            assertEquals(listOf<NavKey>(SignInRoute), backStack)
            authFlow.gate!!.complete(Unit)
            waitForBackStack(HomeRoute)
        }
        assertEquals(1, authFlow.signInInvocationCount)
    }

    // mobile-guest-browse § "The guest home never shows for a stored session": the app was killed after the
    // session was stored but before it navigated.
    @Test
    fun restoredGuestHome_withAStoredSession_movesToHome() {
        installKoin(FakeAuthFlow(authenticated = true))
        runComposeUiTest {
            hostRouter(GuestHomeRoute)
            waitForBackStack(HomeRoute)
        }
    }

    // …or the user went back in the last step of a sign-in.
    @Test
    fun backFromASignInThatStoredItsSession_movesToHome() {
        val authFlow = FakeAuthFlow(authenticated = false, gate = CompletableDeferred())
        installKoin(authFlow)
        runComposeUiTest {
            hostRouter(GuestHomeRoute, SignInRoute)
            waitForText(SIGNIN_MARKER)
            onNodeWithText(SIGNIN_MARKER).performClick()
            waitUntil(timeoutMillis = 5_000) { authFlow.signInInvocationCount == 1 }
            authFlow.authenticated = true
            onNodeWithContentDescription(BACK_DESC).performClick()
            waitForBackStack(HomeRoute)
        }
    }

    // A real sign-in clears the consent snapshot before it stores the session, and refills it afterwards.
    @Test
    fun backFromASignInWhoseConsentIsNotReadYet_movesToConsent() {
        val authFlow = FakeAuthFlow(authenticated = false, gate = CompletableDeferred())
        installKoin(authFlow, consentSnapshotStore = InMemoryConsentSnapshotStore())
        runComposeUiTest {
            hostRouter(GuestHomeRoute, SignInRoute)
            waitForText(SIGNIN_MARKER)
            onNodeWithText(SIGNIN_MARKER).performClick()
            waitUntil(timeoutMillis = 5_000) { authFlow.signInInvocationCount == 1 }
            authFlow.authenticated = true
            onNodeWithContentDescription(BACK_DESC).performClick()
            waitForBackStack(ConsentRoute)
        }
    }

    @Test
    fun twoBackTapsInOneFrame_leaveTheGuestHome() {
        installKoin(FakeAuthFlow(authenticated = false))
        runComposeUiTest {
            hostRouter(GuestHomeRoute, SignInRoute)
            waitForText(SIGNIN_MARKER)
            val back = onNodeWithContentDescription(BACK_DESC).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            runOnUiThread {
                back()
                back()
            }
            waitForBackStack(GuestHomeRoute)
        }
    }

    @Test
    fun backFromAnUnfinishedSignIn_staysOnTheGuestHome() {
        val authFlow = FakeAuthFlow(authenticated = false, gate = CompletableDeferred())
        installKoin(authFlow)
        runComposeUiTest {
            hostRouter(GuestHomeRoute, SignInRoute)
            waitForText(SIGNIN_MARKER)
            onNodeWithText(SIGNIN_MARKER).performClick()
            waitUntil(timeoutMillis = 5_000) { authFlow.signInInvocationCount == 1 }
            onNodeWithContentDescription(BACK_DESC).performClick()
            waitForText(GUEST_MARKER)
            waitForIdle()
            assertEquals(listOf<NavKey>(GuestHomeRoute), backStack)
        }
    }

    @Test
    fun signInAsTheOnlyEntry_hasNoBackControl() {
        installKoin(FakeAuthFlow(authenticated = false))
        runComposeUiTest {
            hostRouter(SignInRoute)
            waitForText(SIGNIN_MARKER)
            onNodeWithContentDescription(BACK_DESC).assertDoesNotExist()
        }
    }

    // mobile-age-gate § "Restored back stack on AgeGateRoute with absent identity": the identity died with the
    // process, so the age gate hands over to sign-in, the only entry.
    @Test
    fun restoredAgeGateWithoutAnIdentity_leavesSignInAsTheOnlyEntry() {
        installKoin(FakeAuthFlow(authenticated = false))
        runComposeUiTest {
            hostRouter(GuestHomeRoute, SignInRoute, AgeGateRoute)
            waitForBackStack(SignInRoute)
            waitForText(SIGNIN_MARKER)
            onNodeWithContentDescription(BACK_DESC).assertDoesNotExist()
        }
    }

    // 6.8c — splash (the branded NearYouLoader) renders while the token read is in flight; no
    // routing decision is made before it completes.
    @Test
    fun inFlightCheck_rendersSplashNotEitherDestination() {
        // isAuthenticated never completes → the LaunchedEffect stays suspended → splash holds.
        val neverCompletes =
            object : AuthFlow {
                private val gate = CompletableDeferred<Boolean>()

                override suspend fun signInWithGoogle() = SignInOutcome.Cancelled

                override suspend fun signUpWithGoogle(
                    idToken: String,
                    dateOfBirth: LocalDate,
                    inviteCode: String?,
                ) = SignUpOutcome.Cancelled

                override suspend fun isAuthenticated(): Boolean = gate.await()

                override suspend fun isGuestBrowsingClosed() = false

                override suspend fun revokeSession(fcmToken: String?) = Unit
            }
        installKoin(neverCompletes)
        runComposeUiTest {
            // Freeze the clock so the infinite loader animation does not advance.
            mainClock.autoAdvance = false
            setContent { KoinContext { TestNavHost(RootRoute) } }

            onNodeWithContentDescription(LOGO_DESC).assertExists()
            onNodeWithContentDescription(HOME_MARKER).assertDoesNotExist()
            onNodeWithText(SIGNIN_MARKER).assertDoesNotExist()
        }
    }
}
