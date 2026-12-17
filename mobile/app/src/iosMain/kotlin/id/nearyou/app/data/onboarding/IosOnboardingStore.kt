package id.nearyou.app.data.onboarding

import platform.Foundation.NSUserDefaults

/** iOS [OnboardingStore]: standard `NSUserDefaults`. */
class IosOnboardingStore : OnboardingStore {
    private val defaults = NSUserDefaults.standardUserDefaults

    override fun pendingUsername(): String? = defaults.stringForKey(KEY_USERNAME)

    override fun setPendingUsername(username: String?) {
        if (username == null) defaults.removeObjectForKey(KEY_USERNAME) else defaults.setObject(username, forKey = KEY_USERNAME)
    }

    private companion object {
        const val KEY_USERNAME = "nearyou_onboarding_pending_username"
    }
}
