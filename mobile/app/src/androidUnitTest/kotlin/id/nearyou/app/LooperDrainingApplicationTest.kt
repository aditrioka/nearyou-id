package id.nearyou.app

import android.os.Looper
import androidx.compose.ui.platform.AndroidUiDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.FixMethodOrder
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertTrue

/** The order matters: the second test runs in the JVM the first one left behind. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class LooperDrainingApplicationTest {
    @Test
    fun test1_endsWithWorkOnComposesMainDispatcher() {
        CoroutineScope(AndroidUiDispatcher.Main).launch { }
    }

    @Test
    fun test2_composesMainDispatcherStillRuns() {
        var ran = false
        CoroutineScope(AndroidUiDispatcher.Main).launch { ran = true }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(ran, "an earlier test left Compose's main dispatcher stuck")
    }
}
