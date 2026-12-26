package id.nearyou.app.screens.routing

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import kotlin.test.Test
import kotlin.test.assertEquals

/** [close]: a page closes itself once, whatever its buttons or a late answer still ask for. */
class ClosePageTest {
    @Test
    fun aSecondCloseLeavesThePageBelow() {
        val stack = NavBackStack<NavKey>(HomeRoute, SettingsRoute, ReferralRoute)
        stack.close(ReferralRoute)
        stack.close(ReferralRoute)
        assertEquals(listOf(HomeRoute, SettingsRoute), stack.toList())
    }

    @Test
    fun aPageUnderAnotherStaysOpen() {
        val stack = NavBackStack<NavKey>(HomeRoute, SettingsRoute, FaqRoute)
        stack.close(SettingsRoute)
        assertEquals(listOf(HomeRoute, SettingsRoute, FaqRoute), stack.toList())
    }

    @Test
    fun theLastPageStaysOpen() {
        val stack = NavBackStack<NavKey>(AppealRoute)
        stack.close(AppealRoute)
        assertEquals(listOf<NavKey>(AppealRoute), stack.toList())
    }
}
