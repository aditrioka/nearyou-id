package id.nearyou.app.screens.routing

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import kotlin.test.Test
import kotlin.test.assertEquals

/** `chat-thread-header-menu` § "Lihat profil returns to the profile the thread came from": [openProfile]. */
class OpenProfileTest {
    private val thread = ChatThreadRoute(conversationId = "c1", partnerUsername = "dewi", partnerDisplayName = "Dewi")

    @Test
    fun lihatProfilReturnsToTheProfileTheThreadCameFrom() {
        val fromProfile = NavBackStack<NavKey>(HomeRoute, ProfileRoute("p1"), thread)
        fromProfile.openProfile("p1")
        assertEquals(listOf(HomeRoute, ProfileRoute("p1")), fromProfile.toList())

        // From the Pesan section: the shell is the only entry under the thread.
        val fromList = NavBackStack<NavKey>(HomeRoute, thread)
        fromList.openProfile("p1")
        assertEquals(listOf(HomeRoute, thread, ProfileRoute("p1")), fromList.toList())
    }

    @Test
    fun anotherProfileUnderTheThreadIsNotPoppedTo() {
        val stack = NavBackStack<NavKey>(HomeRoute, ProfileRoute("p2"), thread)
        stack.openProfile("p1")
        assertEquals(listOf(HomeRoute, ProfileRoute("p2"), thread, ProfileRoute("p1")), stack.toList())
    }
}
