package id.nearyou.app.auth

import kotlinx.coroutines.CompletableDeferred
import kotlinx.datetime.LocalDate

/**
 * Test-only [AuthFlow] for screen + ViewModel tests. Returns a pre-programmed [SignInOutcome] /
 * [SignUpOutcome] and tracks invocation counts so tests can assert (non-)entry: the banned-CTA
 * re-check scenarios assert the sign-in ceremony IS re-entered (#648), and the Mobile #4
 * age-gate tests assert `signUpWithGoogle` is NOT auto-fired on screen entry (spec § "Entering
 * AgeGateScreen does not re-invoke the Google ceremony"). `isAuthenticated()` returns
 * [authenticated], which a test can change to model a session stored mid-sign-in.
 *
 * Pass [gate] to make `signInWithGoogle`/`signUpWithGoogle` SUSPEND until it completes — so a
 * ViewModel's single-in-flight guard can be exercised deterministically (a second tap while one is
 * pending at the gate must NOT increment the invocation count). Defaulted `null` = no suspension, so
 * existing call sites are unaffected. [outcome] and [gate] are settable between taps, so a test can
 * model the account changing server-side before a re-check (#648).
 */
class FakeAuthFlow(
    var outcome: SignInOutcome = SignInOutcome.Success,
    private val signUpOutcome: SignUpOutcome = SignUpOutcome.Success,
    var authenticated: Boolean = false,
    var gate: CompletableDeferred<Unit>? = null,
    var guestBrowsingClosed: Boolean = false,
) : AuthFlow {
    var signInInvocationCount: Int = 0
        private set

    var signUpInvocationCount: Int = 0
        private set

    /** The invite code passed to the most recent `signUpWithGoogle` (mobile-referral); null when omitted. */
    var lastInviteCode: String? = null
        private set

    /** The date of birth passed to the most recent `signUpWithGoogle`. */
    var lastDateOfBirth: LocalDate? = null
        private set

    override suspend fun signInWithGoogle(): SignInOutcome {
        signInInvocationCount++
        gate?.await()
        return outcome
    }

    override suspend fun signUpWithGoogle(
        idToken: String,
        dateOfBirth: LocalDate,
        inviteCode: String?,
    ): SignUpOutcome {
        signUpInvocationCount++
        lastInviteCode = inviteCode
        lastDateOfBirth = dateOfBirth
        gate?.await()
        return signUpOutcome
    }

    override suspend fun isAuthenticated(): Boolean = authenticated

    override suspend fun isGuestBrowsingClosed(): Boolean = guestBrowsingClosed

    /** The `fcmToken` of each [revokeSession] call (a voluntary logout's server revoke). */
    val revokeSessionCalls: MutableList<String?> = mutableListOf()

    override suspend fun revokeSession(fcmToken: String?) {
        revokeSessionCalls += fcmToken
    }
}
