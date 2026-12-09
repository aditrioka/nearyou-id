package id.nearyou.app.notifications

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * How many notification pushes this process has received — the app-wide fact the shell's unread badge
 * re-reads on (`mobile-push-message-handling`, `mobile-notifications-live-unread-badge`). A Koin `single`
 * holding a `StateFlow` (docs/11 §2.3 "an app-wide fact"), never a Channel/SharedFlow event bus: a collector
 * that is busy re-reading the count sees only the latest value, so a burst of pushes conflates for free.
 *
 * The Android push handler calls [onPushReceived] for every typed push; iOS records nothing until its push
 * lane is live (#258). Carries no payload — no actor, target or preview data ever reaches it.
 */
class NotificationArrivalSignal {
    private val _arrivals = MutableStateFlow(0L)
    val arrivals: StateFlow<Long> = _arrivals.asStateFlow()

    /** Thread-safe: FCM delivers on a background thread. */
    fun onPushReceived() {
        _arrivals.update { it + 1 }
    }
}
