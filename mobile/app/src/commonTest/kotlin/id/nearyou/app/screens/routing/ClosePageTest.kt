package id.nearyou.app.screens.routing

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [close]: a page closes itself once, whatever its buttons or a late answer still ask for. */
class ClosePageTest {
    @Test
    fun aSecondCloseLeavesThePageBelow() {
        val stack = NavBackStack<NavKey>(HomeRoute, SettingsRoute, ReferralRoute)
        assertTrue(stack.close(ReferralRoute))
        assertFalse(stack.close(ReferralRoute))
        assertEquals(listOf(HomeRoute, SettingsRoute), stack.toList())
    }

    @Test
    fun aPageUnderAnotherStaysOpen() {
        val stack = NavBackStack<NavKey>(HomeRoute, SettingsRoute, FaqRoute)
        assertFalse(stack.close(SettingsRoute))
        assertEquals(listOf(HomeRoute, SettingsRoute, FaqRoute), stack.toList())
    }

    @Test
    fun theLastPageStaysOpen() {
        val stack = NavBackStack<NavKey>(AppealRoute)
        assertFalse(stack.close(AppealRoute))
        assertEquals(listOf<NavKey>(AppealRoute), stack.toList())
    }
}
