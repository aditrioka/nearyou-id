package id.nearyou.app.share

import android.app.Activity
import android.content.Intent
import id.nearyou.app.auth.CurrentActivityHolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** `mobile-referral` § "ReferralScreen shares the invite code through the system share menu", Android side. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AndroidTextSharerTest {
    private val holder = CurrentActivityHolder()
    private val sharer = AndroidTextSharer(holder)

    @Test
    fun share_opensTheSystemChooserOnce_withPlainText() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        holder.activity = activity

        sharer.share("halo a3f7k2mq")

        val chooser = assertNotNull(shadowOf(activity).nextStartedActivity, "the foreground Activity starts the chooser")
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val send = assertNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        assertEquals("halo a3f7k2mq", send.getStringExtra(Intent.EXTRA_TEXT))
        assertNull(shadowOf(activity).nextStartedActivity, "one share starts one chooser")
    }

    @Test
    fun share_withoutAForegroundActivity_doesNothing() {
        sharer.share("halo a3f7k2mq")

        assertNull(shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity)
    }
}
