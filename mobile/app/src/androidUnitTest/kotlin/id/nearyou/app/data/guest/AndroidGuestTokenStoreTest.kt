package id.nearyou.app.data.guest

import android.content.Context
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A new instance over the same preferences stands in for an app restart. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AndroidGuestTokenStoreTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun theTokenSurvivesARestart_andNullRemovesIt() =
        runTest {
            assertNull(AndroidGuestTokenStore(context).read())

            AndroidGuestTokenStore(context).write("token-1")
            assertEquals("token-1", AndroidGuestTokenStore(context).read())

            AndroidGuestTokenStore(context).write(null)
            assertNull(AndroidGuestTokenStore(context).read())
        }

    @Test
    fun theClosedFlagSurvivesARestart_andATokenWrite() =
        runTest {
            assertFalse(AndroidGuestTokenStore(context).isClosed())

            AndroidGuestTokenStore(context).setClosed(true)
            AndroidGuestTokenStore(context).write(null)
            assertTrue(AndroidGuestTokenStore(context).isClosed())

            AndroidGuestTokenStore(context).setClosed(false)
            assertFalse(AndroidGuestTokenStore(context).isClosed())
        }
}
