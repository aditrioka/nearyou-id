package id.nearyou.app.screens.auth

import id.nearyou.app.auth.SignInOutcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

/**
 * Exhaustive coverage of [signInUiState] — the pure Decision-7 result→UI-state mapping that
 * `SignInScreen` renders. Covers the CTA-label / CTA-enabled / error-banner projection for
 * every outcome (§6.7 c/d-state/e/g) without a Compose UI runner.
 *
 * PII-absence (§6.7 i "No error-state UI renders Google email or displayName") is structural:
 * [SignInErrorBanner] is an enum of static message keys, so an error banner can never carry
 * the Google `email` / `displayName` from `GoogleSignInResult.Success`.
 */
class SignInUiStateTest {
    @Test
    fun `initial state shows the Google CTA enabled no banner`() {
        val state = signInUiState(outcome = null, inFlight = false)
        assertEquals(SignInCtaLabel.GOOGLE, state.ctaLabel)
        assertEquals(true, state.ctaEnabled)
        assertNull(state.errorBanner)
    }

    @Test
    fun `in-flight shows the loading label disabled no banner`() {
        val state = signInUiState(outcome = null, inFlight = true)
        assertEquals(SignInCtaLabel.LOADING, state.ctaLabel)
        assertEquals(false, state.ctaEnabled)
        assertNull(state.errorBanner)
    }

    @Test
    fun `in-flight wins even if a prior outcome is set`() {
        val state = signInUiState(outcome = SignInOutcome.NetworkError, inFlight = true)
        assertEquals(SignInCtaLabel.LOADING, state.ctaLabel)
        assertEquals(false, state.ctaEnabled)
    }

    @Test
    fun `NoAccount shows no banner Mobile 4 navigates to AgeGateScreen Google label enabled`() {
        // Mobile #4: 404 navigates to AgeGateScreen instead of showing the retired
        // signin_error_no_account banner — like Success, it's a transient navigation trigger.
        val state = signInUiState(SignInOutcome.NoAccount("g-id"), inFlight = false)
        assertEquals(SignInCtaLabel.GOOGLE, state.ctaLabel)
        assertEquals(true, state.ctaEnabled)
        assertNull(state.errorBanner)
    }

    @Test
    fun `permanent Banned shows the banned banner AND keeps the CTA enabled for a re-check`() {
        // appeal-sign-in-ban-distinction: a null suspended_until ⇒ permanent ban → BANNED banner.
        // signin-banned-cta-recheck (#648): the CTA stays enabled — a tap re-checks the account.
        val state = signInUiState(SignInOutcome.Banned(suspendedUntil = null), inFlight = false)
        assertEquals(SignInCtaLabel.GOOGLE, state.ctaLabel)
        assertEquals(true, state.ctaEnabled, "a banned CTA re-checks the account")
        assertEquals(SignInErrorBanner.BANNED, state.errorBanner)
    }

    @Test
    fun `suspension Banned shows the suspended banner AND keeps the CTA enabled for a re-check`() {
        // appeal-sign-in-ban-distinction: a non-null suspended_until ⇒ suspension → SUSPENDED banner
        // (which pairs with the appeal entry); the CTA stays enabled (#648).
        val state = signInUiState(SignInOutcome.Banned(Instant.parse("2026-07-03T00:00:00Z")), inFlight = false)
        assertEquals(SignInCtaLabel.GOOGLE, state.ctaLabel)
        assertEquals(true, state.ctaEnabled, "a suspended CTA re-checks the account")
        assertEquals(SignInErrorBanner.SUSPENDED, state.errorBanner)
    }

    @Test
    fun `a re-check in flight from the banned state shows the loading label disabled and no banner`() {
        val state = signInUiState(SignInOutcome.Banned(suspendedUntil = null), inFlight = true)
        assertEquals(SignInCtaLabel.LOADING, state.ctaLabel)
        assertEquals(false, state.ctaEnabled)
        assertNull(state.errorBanner)
    }

    @Test
    fun `NetworkError shows the retry label and network banner enabled`() {
        val state = signInUiState(SignInOutcome.NetworkError, inFlight = false)
        assertEquals(SignInCtaLabel.RETRY, state.ctaLabel)
        assertEquals(true, state.ctaEnabled)
        assertEquals(SignInErrorBanner.NETWORK, state.errorBanner)
    }

    @Test
    fun `terminal InvalidIdToken keeps the initial Google label enabled with the token banner`() {
        val state = signInUiState(SignInOutcome.InvalidIdToken, inFlight = false)
        assertEquals(SignInCtaLabel.GOOGLE, state.ctaLabel, "CTA returns to initial label after terminal 401")
        assertEquals(true, state.ctaEnabled)
        assertEquals(SignInErrorBanner.TOKEN_INVALID, state.errorBanner)
    }

    @Test
    fun `Cancelled returns to the initial CTA-visible state with no banner`() {
        val state = signInUiState(SignInOutcome.Cancelled, inFlight = false)
        assertEquals(SignInCtaLabel.GOOGLE, state.ctaLabel)
        assertEquals(true, state.ctaEnabled)
        assertNull(state.errorBanner, "cancellation is not an error — no banner")
    }

    @Test
    fun `Success has no banner navigation handles the transition`() {
        val state = signInUiState(SignInOutcome.Success, inFlight = false)
        assertNull(state.errorBanner)
    }

    @Test
    fun `RateLimited shows the retry label and the rate-limited banner enabled`() {
        // auth-endpoint-rate-limits: a 429 is a defined state with its own banner — not NETWORK.
        val state = signInUiState(SignInOutcome.RateLimited(retryAfterSeconds = 60L), inFlight = false)
        assertEquals(SignInCtaLabel.RETRY, state.ctaLabel)
        assertEquals(true, state.ctaEnabled)
        assertEquals(SignInErrorBanner.RATE_LIMITED, state.errorBanner)
    }
}
