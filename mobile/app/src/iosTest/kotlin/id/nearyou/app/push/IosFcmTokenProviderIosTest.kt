package id.nearyou.app.push

import id.nearyou.app.notifications.FakeNotificationPermissionController
import id.nearyou.app.notifications.NotificationPermissionStatus
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** `mobile-fcm-token-registration` § "iOS acquires a token only with notification permission, and never asks for it". */
class IosFcmTokenProviderIosTest {
    @Test
    fun withoutPermission_thereIsNoToken_andNothingIsAsked() =
        runTest {
            listOf(NotificationPermissionStatus.NOT_DETERMINED, NotificationPermissionStatus.DENIED).forEach { status ->
                val permission = FakeNotificationPermissionController(status)
                assertNull(IosFcmTokenProvider(permission).currentToken())
                assertEquals(0, permission.requestCount)
            }
        }
}
