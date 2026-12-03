package id.nearyou.app.push

import id.nearyou.app.BuildConfig
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * `android-fcm-staging-config` — guards the Firebase client config wiring that FCM token acquisition depends on.
 * Push was silently dead on staging for months because no variant carried the `google-services` resources;
 * `AndroidFcmTokenProvider` swallows the missing `FirebaseApp` into a `null` token by design, so nothing else fails.
 *
 * Runs per variant: `staging` MUST carry the nearyou-staging app's `google_app_id` (the plugin generated it from
 * `src/staging/google-services.json`); `dev` / `production` ship no config, so the resource MUST be absent (the
 * plugin's WARN strategy kept the build green without generating it).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FirebaseClientConfigTest {
    @Test
    fun `the variant carries Firebase app resources only for the staging flavor`() {
        val app = RuntimeEnvironment.getApplication()
        // Looked up by name (not R.string.google_app_id) because the field only exists in staging's R.
        val id = app.resources.getIdentifier("google_app_id", "string", app.packageName)
        val googleAppId = if (id == 0) null else app.getString(id)
        if (BuildConfig.FLAVOR == "staging") {
            assertEquals(STAGING_GOOGLE_APP_ID, googleAppId)
        } else {
            assertNull(googleAppId, "flavor ${BuildConfig.FLAVOR} must not carry a google_app_id")
        }
    }

    private companion object {
        const val STAGING_GOOGLE_APP_ID = "1:27815942904:android:fafa5745e229068c42790d"
    }
}
