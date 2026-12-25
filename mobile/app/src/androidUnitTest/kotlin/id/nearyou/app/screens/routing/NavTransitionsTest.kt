package id.nearyou.app.screens.routing

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.NavDisplay
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val HOME = "home"
private const val DETAIL = "detail"
private const val SIGN_IN = "signIn"

/** `mobile-app-scaffold` § "Screens open and close with a short directional motion". */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h640dp-mdpi")
@OptIn(ExperimentalTestApi::class)
class NavTransitionsTest {
    private val stack = mutableStateListOf(HOME)

    private fun onHost(
        slides: Boolean = true,
        block: ComposeUiTest.() -> Unit,
    ) = runComposeUiTest {
        setContent {
            NavDisplay(
                backStack = stack,
                transitionSpec = { openScreen(slides) },
                popTransitionSpec = { closeScreen(slides) },
                entryProvider = { key -> NavEntry(key) { Box(Modifier.fillMaxSize().testTag(key)) } },
            )
        }
        waitForIdle()
        mainClock.autoAdvance = false
        block()
    }

    private fun ComposeUiTest.x(screen: String) = onNodeWithTag(screen).fetchSemanticsNode().positionInRoot.x

    private fun ComposeUiTest.screens() = listOf(HOME, DETAIL, SIGN_IN).filter { onAllNodesWithTag(it).fetchSemanticsNodes().isNotEmpty() }

    /** Changes the stack; a few frames pass before the animation starts. */
    private fun ComposeUiTest.change(action: () -> Unit) {
        runOnUiThread {
            action()
            // With a stopped clock nobody else tells the composition.
            Snapshot.sendApplyNotifications()
        }
        repeat(3) { mainClock.advanceTimeByFrame() }
    }

    private fun ComposeUiTest.assertUnderway(screen: String) = assertTrue(x(screen) > 0f && x(screen) < 360f, "$screen at ${x(screen)}")

    @Test
    fun aPushedScreenSlidesInOverTheOldOne_andSlidesOutAgain() =
        onHost {
            change { stack += DETAIL }
            mainClock.advanceTimeBy(48)
            assertUnderway(DETAIL)
            assertEquals(0f, x(HOME), "the screen below stays in its place")
            mainClock.advanceTimeBy(250)
            assertEquals(listOf(DETAIL), screens())
            assertEquals(0f, x(DETAIL))

            change { stack.removeAt(stack.lastIndex) }
            mainClock.advanceTimeBy(48)
            assertUnderway(DETAIL)
            assertEquals(0f, x(HOME))
            mainClock.advanceTimeBy(220)
            assertEquals(listOf(HOME), screens())
        }

    // Android 14 and 15 report how far the finger is only to an app that asks. Robolectric ignores the flag, so this reads the file.
    @Test
    fun theAppAsksForTheProgressOfTheBackGesture() {
        val manifest = File("src/androidMain/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:enableOnBackInvokedCallback=\"true\""))
    }

    @Test
    fun aNewRootFades() =
        onHost {
            change { stack += DETAIL }
            mainClock.advanceTimeBy(500)
            change {
                stack.clear()
                stack += SIGN_IN
            }
            repeat(6) {
                mainClock.advanceTimeByFrame()
                assertEquals(0f, x(SIGN_IN))
            }
            assertEquals(listOf(DETAIL, SIGN_IN), screens(), "still fading")
            mainClock.advanceTimeBy(200)
            assertEquals(listOf(SIGN_IN), screens())
        }

    @Test
    fun onATablet_aScreenFadesInAndOutOverTheOldOne() =
        onHost(slides = false) {
            for (step in listOf({ stack += DETAIL }, { stack.removeAt(stack.lastIndex) })) {
                change { step() }
                repeat(6) {
                    mainClock.advanceTimeByFrame()
                    assertEquals(listOf(0f, 0f), listOf(HOME, DETAIL).map { x(it) }, "both stay in their place")
                }
                mainClock.advanceTimeBy(200)
                assertEquals(listOf(stack.last()), screens())
            }
        }
}
