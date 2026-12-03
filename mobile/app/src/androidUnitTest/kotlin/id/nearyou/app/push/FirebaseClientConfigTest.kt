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
        // Sanity: the by-name lookup resolves a string every flavor has, so the nulls below are not vacuous.
        assertEquals("NearYouID", generatedString("app_name"))
        val googleAppId = generatedString("google_app_id")
        // FCM's sender id: token issuance fails without it even when google_app_id is present.
        val senderId = generatedString("gcm_defaultSenderId")
        if (BuildConfig.FLAVOR == "staging") {
            assertEquals(STAGING_GOOGLE_APP_ID, googleAppId)
            assertEquals(STAGING_SENDER_ID, senderId)
        } else {
            assertNull(googleAppId, "flavor ${BuildConfig.FLAVOR} must not carry a google_app_id")
            assertNull(senderId, "flavor ${BuildConfig.FLAVOR} must not carry a gcm_defaultSenderId")
        }
    }

    // Looked up by name (not R.string.*) because the fields only exist in staging's R.
    private fun generatedString(name: String): String? {
        val app = RuntimeEnvironment.getApplication()
        val id = app.resources.getIdentifier(name, "string", app.packageName)
        return if (id == 0) null else app.getString(id)
    }

    private companion object {
        const val STAGING_GOOGLE_APP_ID = "1:27815942904:android:fafa5745e229068c42790d"
        const val STAGING_SENDER_ID = "27815942904"
    }
}
