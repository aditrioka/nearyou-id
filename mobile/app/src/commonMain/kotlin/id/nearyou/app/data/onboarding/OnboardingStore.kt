package id.nearyou.app.data.onboarding

/**
 * The username of a new account whose onboarding is not finished yet (`mobile-onboarding`), or `null` when nothing is
 * pending. An empty string means pending with an unknown username. Synchronous, because the start route is chosen
 * from it.
 */
interface OnboardingStore {
    fun pendingUsername(): String?

    /** Returns once the value survives the app being killed: `AuthRepository` stores a new session's tokens right after it. */
    fun setPendingUsername(username: String?)
}
