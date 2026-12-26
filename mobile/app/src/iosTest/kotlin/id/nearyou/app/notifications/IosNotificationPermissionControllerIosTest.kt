package id.nearyou.app.notifications

import kotlin.test.Test
import kotlin.test.assertTrue

/** `mobile-chat` § "First-message notification-permission prompt": the iPhone goes straight to the system prompt. */
class IosNotificationPermissionControllerIosTest {
    @Test
    fun asksWithoutTheRationale() = assertTrue(IosNotificationPermissionController().asksWithoutRationale)
}
