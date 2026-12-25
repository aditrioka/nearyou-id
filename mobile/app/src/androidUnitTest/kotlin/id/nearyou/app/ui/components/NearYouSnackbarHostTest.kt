package id.nearyou.app.ui.components

import android.graphics.Bitmap
import android.graphics.Bitmap.createBitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import id.nearyou.app.theme.NearYouTheme
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val MESSAGE = "Pilihan tersimpan"
private const val ACTION = "Coba lagi"

/** The one snackbar host (`mobile-design-system` § "Every snackbar is announced by TalkBack and VoiceOver"). */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class NearYouSnackbarHostTest {
    private fun ComposeUiTest.show(
        withButtons: Boolean = false,
        onResult: (SnackbarResult) -> Unit = {},
    ) {
        setContent {
            val state = remember { SnackbarHostState() }
            LaunchedEffect(Unit) { onResult(state.showSnackbar(MESSAGE, if (withButtons) ACTION else null, withButtons)) }
            NearYouTheme { NearYouSnackbarHost(state) }
        }
        waitUntil { onAllNodesWithText(MESSAGE).fetchSemanticsNodes().isNotEmpty() }
    }

    // On the text itself, not on the box around it: iOS announces nothing else.
    @Test
    fun theMessageTextItself_isAPoliteLiveRegion() =
        runComposeUiTest {
            show()
            onNodeWithText(MESSAGE, useUnmergedTree = true)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        }

    // With both buttons, since Material draws them only in its own default snackbar.
    @Test
    fun itLooksLikeTheMaterialDefault() =
        runComposeUiTest {
            var material by mutableStateOf(false)
            var view: View? = null
            setContent {
                view = LocalView.current
                val state = remember { SnackbarHostState() }
                LaunchedEffect(Unit) { state.showSnackbar(MESSAGE, ACTION, withDismissAction = true) }
                NearYouTheme { if (material) SnackbarHost(state) else NearYouSnackbarHost(state) }
            }

            fun picture(): Bitmap {
                waitUntil { onAllNodesWithText(MESSAGE).fetchSemanticsNodes().isNotEmpty() }
                mainClock.advanceTimeBy(1_000) // past the fade
                waitForIdle()
                val picture = createBitmap(view!!.width, view!!.height, Bitmap.Config.ARGB_8888)
                runOnUiThread { view!!.draw(Canvas(picture)) }
                return picture
            }

            val ours = picture()
            assertTrue(IntArray(ours.width) { ours.getPixel(it, ours.height / 2) }.distinct().size > 1, "nothing was drawn")
            material = true
            waitForIdle()
            assertTrue(ours.sameAs(picture()), "the shared host and Material's default differ")
        }

    // With an action a snackbar stays until it is answered, so only the tap can end it here and below.
    @Test
    fun theAction_isPerformed() =
        runComposeUiTest {
            var result: SnackbarResult? = null
            show(withButtons = true) { result = it }
            onNodeWithText(ACTION).performClick()
            waitForIdle()
            assertEquals(SnackbarResult.ActionPerformed, result)
        }

    @Test
    fun theCloseButton_dismisses() =
        runComposeUiTest {
            var result: SnackbarResult? = null
            show(withButtons = true) { result = it }
            onNodeWithContentDescription("Tutup").performClick()
            waitForIdle()
            assertEquals(SnackbarResult.Dismissed, result)
        }
}
