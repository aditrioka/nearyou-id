package id.nearyou.app.push

import id.nearyou.app.notifications.FakeNotificationPermissionController
import id.nearyou.app.notifications.NotificationPermissionStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** `mobile-fcm-token-registration` § "iOS acquires a token only with notification permission, and never asks for it". */
@OptIn(ExperimentalCoroutinesApi::class)
class IosFcmTokenProviderIosTest {
    // The test occupies the main thread, so the real main dispatcher would never run.
    @BeforeTest
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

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
