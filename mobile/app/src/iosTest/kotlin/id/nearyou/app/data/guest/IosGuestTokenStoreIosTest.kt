package id.nearyou.app.data.guest

import kotlinx.coroutines.test.runTest
import platform.Foundation.NSUserDefaults
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A new instance over the same `NSUserDefaults` stands in for an app restart. */
class IosGuestTokenStoreIosTest {
    @AfterTest
    fun clearDefaults() {
        NSUserDefaults.standardUserDefaults.removeObjectForKey("nearyou_guest_token")
        NSUserDefaults.standardUserDefaults.removeObjectForKey("nearyou_guest_closed")
    }

    @Test
    fun theTokenSurvivesARestartAndNullRemovesIt() =
        runTest {
            clearDefaults()
            assertNull(IosGuestTokenStore().read())

            IosGuestTokenStore().write("token-1")
            assertEquals("token-1", IosGuestTokenStore().read())

            IosGuestTokenStore().write(null)
            assertNull(IosGuestTokenStore().read())
        }

    @Test
    fun theClosedFlagSurvivesARestartAndATokenWrite() =
        runTest {
            clearDefaults()
            assertFalse(IosGuestTokenStore().isClosed())

            IosGuestTokenStore().setClosed(true)
            IosGuestTokenStore().write(null)
            assertTrue(IosGuestTokenStore().isClosed())

            IosGuestTokenStore().setClosed(false)
            assertFalse(IosGuestTokenStore().isClosed())
        }
}
