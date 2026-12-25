package id.nearyou.app

import android.app.Application
import android.os.Looper
import org.robolectric.Shadows.shadowOf
import org.robolectric.TestLifecycleApplication
import java.lang.reflect.Method

/**
 * The application of every Robolectric test (`robolectric.properties`): runs what a test left on the main looper.
 *
 * Robolectric empties the looper between tests, but Compose's main dispatcher lives as long as the JVM and only
 * posts when it believes nothing is posted yet. One test that writes Compose state and ends without idling the looper
 * would lose that post, and no later test in the JVM would hear of a state change made outside a composition.
 */
class LooperDrainingApplication :
    Application(),
    TestLifecycleApplication {
    override fun beforeTest(method: Method) = Unit

    override fun prepareTest(test: Any) = Unit

    override fun afterTest(method: Method) = shadowOf(Looper.getMainLooper()).idle()
}
