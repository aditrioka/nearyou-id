package id.nearyou.app.data.onboarding

class InMemoryOnboardingStore(var username: String? = null) : OnboardingStore {
    override fun pendingUsername(): String? = username

    override fun setPendingUsername(username: String?) {
        this.username = username
    }
}
