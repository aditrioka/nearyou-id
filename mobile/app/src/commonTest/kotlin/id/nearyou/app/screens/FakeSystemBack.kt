package id.nearyou.app.screens

import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner

/**
 * Stands in for the window's back handling: provide it as `LocalNavigationEventDispatcherOwner` and call [back] on the UI
 * thread. A back that no handler on the screen takes leaves the app ([leftTheApp]).
 */
class FakeSystemBack : NavigationEventDispatcherOwner {
    private val input = DirectNavigationEventInput()

    var leftTheApp = 0
        private set

    override val navigationEventDispatcher = NavigationEventDispatcher { leftTheApp++ }.apply { addInput(input) }

    fun back() = input.backCompleted()
}
