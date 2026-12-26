package id.nearyou.app.screens.auth

import id.nearyou.app.appeal.AppealSession
import id.nearyou.app.auth.FakeAuthFlow
import id.nearyou.app.auth.SignInOutcome
import id.nearyou.app.screens.routing.PendingReturnDestination
import id.nearyou.app.screens.routing.PendingSignupIdentity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * Unit coverage of [SignInViewModel] (audit 05-#5 migration): the single-`stateIn` uiState delegates to
 * the pure [signInUiState]; the resolved outcome survives a fresh `uiState` read (the config-change
 * proxy); the in-flight guard launches exactly one ceremony; and the no-account path stashes the
 * identity BEFORE the age-gate one-shot then clears the consumed outcome. Mirrors
 * `UsernameCustomizationViewModelTest`: an [UnconfinedTestDispatcher] installed as `Main` + a
 * `backgroundScope` collector to activate the `WhileSubscribed` share so `uiState.value` reflects state.
 */
private val SUSPENDED_UNTIL = Instant.parse("2026-07-03T00:00:00Z")

@OptIn(ExperimentalCoroutinesApi::class)
class SignInViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()

    @BeforeTest
    fun setMainDispatcher() {
        Dispatchers.setMain(dispatcher)
    }

    @AfterTest
    fun resetMainDispatcher() {
        Dispatchers.resetMain()
    }

    private fun vm(
        authFlow: FakeAuthFlow = FakeAuthFlow(),
        pendingSignupIdentity: PendingSignupIdentity = PendingSignupIdentity(),
        pendingReturnDestination: PendingReturnDestination = PendingReturnDestination(),
        appealSession: AppealSession = AppealSession(),
    ): SignInViewModel = SignInViewModel(authFlow, pendingSignupIdentity, pendingReturnDestination, appealSession)

    @Test
    fun uiState_delegatesToSignInUiState() =
        runTest(dispatcher) {
            val viewModel = vm(authFlow = FakeAuthFlow(outcome = SignInOutcome.NetworkError))
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            assertEquals(signInUiState(null, false).ctaLabel, viewModel.uiState.value.ctaLabel)
            assertEquals(signInUiState(null, false).errorBanner, viewModel.uiState.value.errorBanner)
            viewModel.onSignInClick()
            advanceUntilIdle()
            // NetworkError → RETRY label + NETWORK banner, exactly what signInUiState(NetworkError, false) maps.
            assertEquals(SignInCtaLabel.RETRY, viewModel.uiState.value.ctaLabel)
            assertEquals(SignInErrorBanner.NETWORK, viewModel.uiState.value.errorBanner)
            assertFalse(viewModel.uiState.value.showAppealEntry)
        }

    @Test
    fun outcome_survivesAFreshUiStateRead() =
        runTest(dispatcher) {
            // Config-change proxy: the entry-scoped VM retains the resolved outcome; a fresh collector
            // (modeling a recreated composition) still observes the RETRY/NETWORK state, never a reset.
            val viewModel = vm(authFlow = FakeAuthFlow(outcome = SignInOutcome.NetworkError))
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            viewModel.onSignInClick()
            advanceUntilIdle()
            assertEquals(SignInCtaLabel.RETRY, viewModel.uiState.value.ctaLabel)
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            assertEquals(SignInCtaLabel.RETRY, viewModel.uiState.value.ctaLabel)
            assertEquals(SignInErrorBanner.NETWORK, viewModel.uiState.value.errorBanner)
        }

    @Test
    fun doubleTap_launchesExactlyOneCeremony() =
        runTest(dispatcher) {
            val gate = CompletableDeferred<Unit>()
            val fake = FakeAuthFlow(outcome = SignInOutcome.Success, gate = gate)
            val viewModel = vm(authFlow = fake)
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            viewModel.onSignInClick() // suspends at the gate — inFlight = true
            advanceUntilIdle()
            assertEquals(SignInCtaLabel.LOADING, viewModel.uiState.value.ctaLabel)
            assertFalse(viewModel.uiState.value.ctaEnabled)
            viewModel.onSignInClick() // guarded by the in-flight flag — no second ceremony
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(1, fake.signInInvocationCount)
        }

    @Test
    fun noAccount_stashesIdentityBeforeNav_andClearsConsumedOutcome() =
        runTest(dispatcher) {
            val holder = PendingSignupIdentity()
            val viewModel = vm(authFlow = FakeAuthFlow(outcome = SignInOutcome.NoAccount("g-id")), pendingSignupIdentity = holder)
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            viewModel.onSignInClick()
            advanceUntilIdle()
            assertEquals("g-id", holder.peek(), "the verified id_token is stashed before navigation")
            assertEquals(SignInNavTarget.AgeGate, viewModel.uiState.value.navigation)
            viewModel.onNavigationHandled()
            assertNull(viewModel.uiState.value.navigation, "the one-shot clears")
            // The consumed outcome is cleared → a back-nav to a retained SignInRoute shows the clean initial
            // CTA and cannot re-raise the age-gate one-shot.
            assertEquals(SignInCtaLabel.GOOGLE, viewModel.uiState.value.ctaLabel)
        }

    @Test
    fun suspensionBanned_surfacesTheAppealEntry_withoutNavigating() =
        runTest(dispatcher) {
            // `showAppealEntry` is a VM-owned field (computed in toUiState, NOT in the pure signInUiState),
            // so it needs VM-level coverage. appeal-sign-in-ban-distinction: a SUSPENSION (non-null
            // suspended_until) surfaces the appeal entry, keeps the user on the screen (no navigation),
            // shows the SUSPENDED banner, and keeps the CTA enabled for a re-check (#648).
            val viewModel =
                vm(authFlow = FakeAuthFlow(outcome = SignInOutcome.Banned(Instant.parse("2026-07-03T00:00:00Z"))))
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            viewModel.onSignInClick()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.showAppealEntry, "a suspension surfaces the appeal entry")
            assertNull(viewModel.uiState.value.navigation, "Banned does not navigate")
            assertEquals(SignInErrorBanner.SUSPENDED, viewModel.uiState.value.errorBanner)
            assertTrue(viewModel.uiState.value.ctaEnabled, "Banned keeps the CTA enabled for a re-check (#648)")
        }

    /** A banned sign-in (a suspension by default; [suspendedUntil] = null is a permanent ban) whose 403 stashed
     *  [token] in [session] (what `AuthRepository` does), then opens the appeal. */
    private fun TestScope.suspendedThenAppealOpened(
        session: AppealSession,
        token: String?,
        suspendedUntil: Instant? = SUSPENDED_UNTIL,
        authFlow: FakeAuthFlow = FakeAuthFlow(outcome = SignInOutcome.Banned(suspendedUntil)),
    ): SignInViewModel {
        val viewModel = vm(authFlow = authFlow, appealSession = session)
        backgroundScope.launch { viewModel.uiState.collect {} }
        advanceUntilIdle()
        token?.let(session::set)
        viewModel.onSignInClick()
        advanceUntilIdle()
        viewModel.onAppealOpened()
        advanceUntilIdle()
        return viewModel
    }

    @Test
    fun aSessionEndedByABan_opensOnTheBanAndTheAppealEntry() =
        runTest(dispatcher) {
            // The refused refresh stashed the token and the re-route marked the entry as involuntary.
            val session = AppealSession().apply { set("appeal-tok", SUSPENDED_UNTIL) }
            val viewModel = vm(pendingReturnDestination = PendingReturnDestination().apply { capture(null) }, appealSession = session)
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            assertEquals(SignInErrorBanner.SUSPENDED, viewModel.uiState.value.errorBanner)
            assertTrue(viewModel.uiState.value.showAppealEntry)
            assertFalse(viewModel.uiState.value.sessionExpired, "the ban is the reason: no second notice")
            assertTrue(viewModel.onAppealOpened())

            session.clear() // the appeal flow ended in re-sign-in
            advanceUntilIdle()
            viewModel.assertUsableCleanSignIn()
            assertTrue(viewModel.uiState.value.sessionExpired)
        }

    @Test
    fun aSessionEndedByAPermanentBan_opensOnThePermanentCopy() =
        runTest(dispatcher) {
            val session = AppealSession().apply { set("appeal-tok", suspendedUntil = null) }
            val viewModel = vm(pendingReturnDestination = PendingReturnDestination().apply { capture(null) }, appealSession = session)
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            assertEquals(SignInErrorBanner.BANNED, viewModel.uiState.value.errorBanner)
            assertTrue(viewModel.uiState.value.showAppealEntry)
            assertFalse(viewModel.uiState.value.sessionExpired)
        }

    private fun SignInViewModel.assertUsableCleanSignIn() {
        assertTrue(uiState.value.ctaEnabled, "the initial-state CTA is enabled")
        assertFalse(uiState.value.showAppealEntry, "no stale appeal entry")
        assertNull(uiState.value.errorBanner, "no stale banned banner")
        assertNull(uiState.value.navigation)
    }

    @Test
    fun aBackFromTheAppeal_keepsTheBannedState_andTheCtaReChecksTheAccount() =
        runTest(dispatcher) {
            // #648: the token is still held after a plain back, so the kept SignInRoute entry still shows the
            // suspension + appeal entry, and the CTA is enabled. Here the ban was escalated meanwhile: the
            // re-check's fresh 403 (which re-sets the token in AuthRepository) shows the permanent-ban copy.
            val session = AppealSession()
            val fake = FakeAuthFlow(outcome = SignInOutcome.Banned(SUSPENDED_UNTIL))
            val viewModel = suspendedThenAppealOpened(session, token = "appeal-tok", authFlow = fake)
            assertEquals(SignInErrorBanner.SUSPENDED, viewModel.uiState.value.errorBanner)
            assertTrue(viewModel.uiState.value.ctaEnabled, "the banned CTA is usable after the back")
            assertTrue(viewModel.uiState.value.showAppealEntry, "the appeal entry is still offered")

            fake.outcome = SignInOutcome.Banned(suspendedUntil = null)
            session.set("appeal-tok-2")
            viewModel.onSignInClick()
            advanceUntilIdle()

            assertEquals(2, fake.signInInvocationCount, "the tap re-ran sign-in")
            assertEquals(SignInErrorBanner.BANNED, viewModel.uiState.value.errorBanner, "the escalation refreshes the copy")
            assertTrue(viewModel.uiState.value.showAppealEntry, "the fresh token keeps the banned outcome")
            assertTrue(viewModel.uiState.value.ctaEnabled)
            assertNull(viewModel.uiState.value.navigation, "still banned: no navigation")
        }

    /** A banned VM (suspension unless [suspendedUntil] is null) whose next re-check returns [next]. */
    private fun TestScope.bannedThenReChecked(
        next: SignInOutcome,
        suspendedUntil: Instant? = SUSPENDED_UNTIL,
    ): SignInViewModel {
        val fake = FakeAuthFlow(outcome = SignInOutcome.Banned(suspendedUntil))
        val viewModel = vm(authFlow = fake)
        backgroundScope.launch { viewModel.uiState.collect {} }
        viewModel.onSignInClick()
        advanceUntilIdle()
        fake.outcome = next
        viewModel.onSignInClick()
        advanceUntilIdle()
        assertEquals(2, fake.signInInvocationCount, "the banned CTA re-ran sign-in")
        return viewModel
    }

    @Test
    fun aReCheckInFlight_hidesTheBannerAndTheAppealEntry() =
        runTest(dispatcher) {
            val fake = FakeAuthFlow(outcome = SignInOutcome.Banned(SUSPENDED_UNTIL))
            val viewModel = vm(authFlow = fake)
            backgroundScope.launch { viewModel.uiState.collect {} }
            viewModel.onSignInClick()
            advanceUntilIdle()
            val gate = CompletableDeferred<Unit>()
            fake.gate = gate
            // A Cancelled result keeps the banned state only if the in-flight appeal click below left the
            // banned outcome alone, so this discriminates a guard that runs after clearBannedOutcome().
            fake.outcome = SignInOutcome.Cancelled
            viewModel.onSignInClick()
            advanceUntilIdle()
            assertEquals(SignInCtaLabel.LOADING, viewModel.uiState.value.ctaLabel)
            assertFalse(viewModel.uiState.value.ctaEnabled, "in flight: the CTA is disabled")
            assertNull(viewModel.uiState.value.errorBanner, "in flight: no banner")
            assertFalse(viewModel.uiState.value.showAppealEntry, "in flight: the appeal cannot be opened")
            assertFalse(viewModel.onAppealOpened(), "in flight: a same-frame or a11y appeal click is refused")
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(SignInErrorBanner.SUSPENDED, viewModel.uiState.value.errorBanner)
            assertTrue(viewModel.uiState.value.showAppealEntry)
        }

    @Test
    fun aReCheckAfterTheSuspensionExpired_navigatesHome() =
        runTest(dispatcher) {
            // The suspension-expiry worker lifted the suspension, so /signin now answers 200.
            val viewModel = bannedThenReChecked(SignInOutcome.Success)
            assertEquals(SignInNavTarget.Home, viewModel.uiState.value.navigation)
            assertFalse(viewModel.uiState.value.showAppealEntry)
        }

    @Test
    fun aReCheckAfterAnAdminUnban_navigatesHome() =
        runTest(dispatcher) {
            // An admin lifted a permanent ban, so /signin now answers 200.
            val viewModel = bannedThenReChecked(SignInOutcome.Success, suspendedUntil = null)
            assertEquals(SignInNavTarget.Home, viewModel.uiState.value.navigation)
            assertFalse(viewModel.uiState.value.showAppealEntry)
        }

    @Test
    fun aReCheckSuccess_dropsTheHeldTokenMidFlight_andGoesHome() =
        runTest(dispatcher) {
            // The real order (#648): the repository clears the held appeal token BEFORE it returns Success,
            // so the token drop (which consumes the banned outcome) lands while the re-check is in flight.
            val session = AppealSession()
            val fake = FakeAuthFlow(outcome = SignInOutcome.Banned(SUSPENDED_UNTIL))
            val viewModel = vm(authFlow = fake, appealSession = session)
            backgroundScope.launch { viewModel.uiState.collect {} }
            session.set("appeal-tok-1")
            viewModel.onSignInClick()
            advanceUntilIdle()
            val gate = CompletableDeferred<Unit>()
            fake.gate = gate
            fake.outcome = SignInOutcome.Success
            viewModel.onSignInClick()
            advanceUntilIdle()
            session.clear()
            advanceUntilIdle()
            assertEquals(SignInCtaLabel.LOADING, viewModel.uiState.value.ctaLabel, "the drop does not end the re-check")
            assertNull(viewModel.uiState.value.errorBanner)
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(SignInNavTarget.Home, viewModel.uiState.value.navigation)
            assertNull(viewModel.uiState.value.errorBanner, "no stale ban on the way Home")
        }

    @Test
    fun aCancelledReCheck_keepsTheBannedState() =
        runTest(dispatcher) {
            // Dismissing the account picker re-checked nothing: the banned banner + appeal entry stay.
            val viewModel = bannedThenReChecked(SignInOutcome.Cancelled)
            assertEquals(SignInErrorBanner.SUSPENDED, viewModel.uiState.value.errorBanner)
            assertTrue(viewModel.uiState.value.showAppealEntry)
            assertTrue(viewModel.uiState.value.ctaEnabled)
            assertNull(viewModel.uiState.value.navigation)
        }

    @Test
    fun aCancelledFirstAttempt_staysOnTheInitialScreen() =
        runTest(dispatcher) {
            // The D3 keep applies only to a held Banned outcome: a plain cancel still shows the initial screen.
            val viewModel = vm(authFlow = FakeAuthFlow(outcome = SignInOutcome.Cancelled))
            backgroundScope.launch { viewModel.uiState.collect {} }
            viewModel.onSignInClick()
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.errorBanner)
            assertFalse(viewModel.uiState.value.showAppealEntry)
            assertEquals(SignInCtaLabel.GOOGLE, viewModel.uiState.value.ctaLabel)
            assertTrue(viewModel.uiState.value.ctaEnabled)
            assertNull(viewModel.uiState.value.navigation)
        }

    @Test
    fun aCancelledReCheck_keepsThePermanentBannedState() =
        runTest(dispatcher) {
            val viewModel = bannedThenReChecked(SignInOutcome.Cancelled, suspendedUntil = null)
            assertEquals(SignInErrorBanner.BANNED, viewModel.uiState.value.errorBanner)
            assertTrue(viewModel.uiState.value.showAppealEntry)
            assertNull(viewModel.uiState.value.navigation)
        }

    @Test
    fun aRateLimitedReCheck_showsTheRateLimitedState() =
        runTest(dispatcher) {
            val viewModel = bannedThenReChecked(SignInOutcome.RateLimited(retryAfterSeconds = 30))
            assertEquals(SignInErrorBanner.RATE_LIMITED, viewModel.uiState.value.errorBanner)
            assertEquals(SignInCtaLabel.RETRY, viewModel.uiState.value.ctaLabel)
            assertNull(viewModel.uiState.value.navigation)
        }

    @Test
    fun theAppealDroppingItsToken_consumesTheBannedOutcome_soTheReSignInShowsAUsableCta() =
        runTest(dispatcher) {
            // #581: the appeal's re-sign-in is replaceAll(SignInRoute), which keeps THIS entry's ViewModel (same
            // content key). Its exits drop the token (a rejected one, or an approved decision), which consumes
            // the banned outcome, so the re-sign-in lands on the clean initial CTA, not the stale ban.
            val session = AppealSession()
            val viewModel = suspendedThenAppealOpened(session, token = "appeal-tok")
            session.clear()
            advanceUntilIdle()
            viewModel.assertUsableCleanSignIn()
        }

    @Test
    fun openingTheAppealWithNoTokenHeld_consumesTheBannedOutcomeAtOnce() =
        runTest(dispatcher) {
            // A 403 without an appeal token: the appeal can only re-route to re-sign-in and no drop will follow.
            suspendedThenAppealOpened(AppealSession(), token = null).assertUsableCleanSignIn()
        }

    @Test
    fun permanentBanned_surfacesTheAppealEntry_withoutNavigating() =
        runTest(dispatcher) {
            // mobile-permanent-ban-appeal (#503): a PERMANENT ban (null suspended_until — also the safe degrade
            // for an absent/unparseable one) keeps the BANNED banner AND now surfaces the appeal entry, still on
            // the screen, CTA enabled for a re-check (#648).
            val viewModel = vm(authFlow = FakeAuthFlow(outcome = SignInOutcome.Banned(suspendedUntil = null)))
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            viewModel.onSignInClick()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.showAppealEntry, "a permanent ban surfaces the appeal entry")
            assertNull(viewModel.uiState.value.navigation, "Banned does not navigate")
            assertEquals(SignInErrorBanner.BANNED, viewModel.uiState.value.errorBanner)
            assertTrue(viewModel.uiState.value.ctaEnabled, "Banned keeps the CTA enabled for a re-check (#648)")
        }

    @Test
    fun permanentBan_openingTheAppealWithNoTokenHeld_consumesTheBannedOutcomeAtOnce() =
        runTest(dispatcher) {
            // mobile-appeal "Permanent-ban entry with no appeal token routes to re-sign-in" (VM half): with no token
            // the appeal can only redirect to re-sign-in, so the permanent-ban outcome is consumed immediately.
            suspendedThenAppealOpened(AppealSession(), token = null, suspendedUntil = null).assertUsableCleanSignIn()
        }

    @Test
    fun permanentBan_theAppealDroppingItsToken_consumesTheBannedOutcome() =
        runTest(dispatcher) {
            // #581 parity for a permanent ban: a back keeps the BANNED state + entry while the token is held; the
            // appeal's re-sign-in exits drop the token, which consumes the outcome.
            val session = AppealSession()
            val viewModel = suspendedThenAppealOpened(session, token = "appeal-tok", suspendedUntil = null)
            assertEquals(SignInErrorBanner.BANNED, viewModel.uiState.value.errorBanner)
            assertTrue(viewModel.uiState.value.showAppealEntry, "the appeal entry is still offered")
            session.clear()
            advanceUntilIdle()
            viewModel.assertUsableCleanSignIn()
        }

    @Test
    fun success_raisesHomeOneShot() =
        runTest(dispatcher) {
            val viewModel = vm(authFlow = FakeAuthFlow(outcome = SignInOutcome.Success))
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            viewModel.onSignInClick()
            advanceUntilIdle()
            assertEquals(SignInNavTarget.Home, viewModel.uiState.value.navigation)
            // #503: the entry gate is `outcome is Banned`, not `outcome != null`; a kept Success shows no entry.
            assertFalse(viewModel.uiState.value.showAppealEntry)
            viewModel.onNavigationHandled()
            assertNull(viewModel.uiState.value.navigation)
        }

    @Test
    fun sessionExpired_capturedOnceFromInvoluntaryReturn() =
        runTest(dispatcher) {
            val involuntary = PendingReturnDestination().apply { capture(null) }
            val viewModel = vm(pendingReturnDestination = involuntary)
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.sessionExpired, "an involuntary re-route shows the session-expired notice")
        }
}
