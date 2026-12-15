package id.nearyou.app.data.guest

import kotlinx.coroutines.test.runTest
import platform.Foundation.NSUserDefaults
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A new instance over the same `NSUserDefaults` stands in for an app restart. */
class IosGuestTokenStoreIosTest {
    @AfterTest
    fun clearDefaults() {
        NSUserDefaults.standardUserDefaults.removeObjectForKey("nearyou_guest_token")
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
}
