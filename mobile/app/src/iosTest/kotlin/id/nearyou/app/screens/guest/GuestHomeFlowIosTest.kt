package id.nearyou.app.screens.guest

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.navigation3.runtime.NavKey
import id.nearyou.app.auth.AuthFlow
import id.nearyou.app.auth.FakeAuthFlow
import id.nearyou.app.data.guest.FakeGuestFeedFlow
import id.nearyou.app.data.guest.GuestFeedFlow
import id.nearyou.app.screens.routing.GuestHomeRoute
import id.nearyou.app.screens.routing.PendingReturnDestination
import id.nearyou.app.screens.routing.PendingSignupIdentity
import id.nearyou.app.screens.routing.SignInRoute
import id.nearyou.app.screens.routing.TestNavHost
import id.nearyou.app.screens.startFlowTestKoin
import id.nearyou.app.screens.stopFlowTestKoin
import org.koin.compose.KoinContext
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** iOS counterpart of `GuestHomeScreenTest`: the whole guest round trip on the simulator. */
@Suppress("DEPRECATION")
@OptIn(ExperimentalTestApi::class)
class GuestHomeFlowIosTest {
    @AfterTest
    fun tearDown() = stopFlowTestKoin()

    @Test
    fun aGatedTapOpensTheSheetThenSignInAndBackKeepsTheFeed() {
        val flow = FakeGuestFeedFlow()
        var backStack: List<NavKey> = emptyList()
        startFlowTestKoin(
            module {
                single<AuthFlow> { FakeAuthFlow(authenticated = false) }
                single<GuestFeedFlow> { flow }
                single { PendingSignupIdentity() }
                single { PendingReturnDestination() }
            },
        )
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(GuestHomeRoute, onBackStack = { backStack = it }) } }
            waitForIdle()
            onNodeWithText("Halo dari Global").performClick()
            waitForIdle()
            onNodeWithText("Masuk untuk membuka postingan").assertExists()
            onNodeWithText("Nanti saja").performClick()
            waitForIdle()
            onNodeWithText("Masuk untuk membuka postingan").assertDoesNotExist()

            onNodeWithText("Sekitar").performClick()
            waitForIdle()
            onNodeWithText("Masuk").performClick()
            waitForIdle()
            assertEquals(listOf(GuestHomeRoute, SignInRoute), backStack.toList())

            onNodeWithContentDescription("Kembali").performClick()
            waitForIdle()
            onNodeWithText("Halo dari Global").assertExists()
            assertEquals(listOf<NavKey>(GuestHomeRoute), backStack.toList())
            assertEquals(1, flow.loadCount)
        }
    }
}
