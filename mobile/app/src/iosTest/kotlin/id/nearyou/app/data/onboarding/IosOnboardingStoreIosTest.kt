package id.nearyou.app.data.onboarding

import platform.Foundation.NSUserDefaults
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A new instance over the same `NSUserDefaults` stands in for an app restart. */
class IosOnboardingStoreIosTest {
    @BeforeTest
    @AfterTest
    fun clearDefaults() = NSUserDefaults.standardUserDefaults.removeObjectForKey("nearyou_onboarding_pending_username")

    @Test
    fun thePendingUsernameSurvivesARestartAndNullRemovesIt() {
        assertNull(IosOnboardingStore().pendingUsername())

        IosOnboardingStore().setPendingUsername("kopi_senja")
        assertEquals("kopi_senja", IosOnboardingStore().pendingUsername())

        IosOnboardingStore().setPendingUsername(null)
        assertNull(IosOnboardingStore().pendingUsername())
    }

    @Test
    fun anEmptyUsernameIsStillPending() {
        IosOnboardingStore().setPendingUsername("")
        assertEquals("", IosOnboardingStore().pendingUsername())
    }
}
