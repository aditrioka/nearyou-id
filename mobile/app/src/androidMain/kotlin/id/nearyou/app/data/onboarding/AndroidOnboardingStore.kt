package id.nearyou.app.data.onboarding

import android.content.Context

/** Android [OnboardingStore]: private `SharedPreferences`. */
class AndroidOnboardingStore(context: Context) : OnboardingStore {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun pendingUsername(): String? = prefs.getString(KEY_USERNAME, null)

    override fun setPendingUsername(username: String?) {
        // commit, not apply: it must be on disk before the new session's tokens are. putString(null) removes the key.
        prefs.edit().putString(KEY_USERNAME, username).commit()
    }

    private companion object {
        const val PREFS_NAME = "nearyou_onboarding"
        const val KEY_USERNAME = "pending_username"
    }
}
