package id.nearyou.app.data.onboarding

import android.content.Context
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A new instance over the same preferences stands in for an app restart. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AndroidOnboardingStoreTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    private fun fileText() = File(context.dataDir, "shared_prefs/nearyou_onboarding.xml").takeIf { it.exists() }?.readText().orEmpty()

    @Test
    fun thePendingUsernameSurvivesARestart_andNullRemovesIt() {
        assertNull(AndroidOnboardingStore(context).pendingUsername())

        AndroidOnboardingStore(context).setPendingUsername("kopi_senja")
        assertEquals("kopi_senja", AndroidOnboardingStore(context).pendingUsername())

        AndroidOnboardingStore(context).setPendingUsername(null)
        assertNull(AndroidOnboardingStore(context).pendingUsername())
    }

    @Test
    fun anEmptyUsernameIsStillPending() {
        AndroidOnboardingStore(context).setPendingUsername("")
        assertEquals("", AndroidOnboardingStore(context).pendingUsername())
    }

    // Preferences are cached per process, so only the file shows a write that a process death would lose.
    @Test
    fun writeAndRemovalAreOnDiskWhenTheCallReturns() {
        AndroidOnboardingStore(context).setPendingUsername("kopi_senja")
        assertTrue(fileText().contains("kopi_senja"))

        AndroidOnboardingStore(context).setPendingUsername(null)
        assertFalse(fileText().contains("kopi_senja"))
    }
}
