package id.nearyou.app.notifications

import kotlin.test.Test
import kotlin.test.assertEquals

/** `mobile-push-message-handling` § "The signal counts arrivals as state". */
class NotificationArrivalSignalTest {
    @Test
    fun countsArrivalsAsState() {
        val signal = NotificationArrivalSignal()
        assertEquals(0L, signal.arrivals.value)

        repeat(3) { signal.onPushReceived() }

        assertEquals(3L, signal.arrivals.value)
    }
}
