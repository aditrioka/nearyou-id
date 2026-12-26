package id.nearyou.app.ui.components

import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import id.nearyou.app.theme.NearYouTheme
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

private const val CONTENT = "content"

/** `mobile-design-system` § "Sheets open in 250 ms and close in 200 ms". */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h640dp-mdpi")
@OptIn(ExperimentalTestApi::class, ExperimentalMaterial3Api::class)
class NearYouBottomSheetTest {
    private fun ComposeUiTest.contentTop() = onNodeWithTag(CONTENT).fetchSemanticsNode().positionInWindow.y

    // The first frames only compose and measure the sheet, hence a few frames more than the written time.
    private val someFrames = 5 * 16L

    @Test
    fun itOpensIn250ms_andBackClosesItIn200ms() =
        runComposeUiTest {
            var open by mutableStateOf(false)
            setContent {
                NearYouTheme {
                    if (open) {
                        NearYouBottomSheet(
                            onDismiss = { open = false },
                        ) { Box(Modifier.fillMaxWidth().height(200.dp).testTag(CONTENT)) }
                    }
                }
            }
            mainClock.autoAdvance = false
            runOnUiThread {
                open = true
                // With a stopped clock nobody else tells the composition.
                Snapshot.sendApplyNotifications()
            }
            repeat(5) { mainClock.advanceTimeByFrame() }
            val start = contentTop()
            mainClock.advanceTimeBy(100)
            val underway = contentTop()
            mainClock.advanceTimeBy(150)
            val rest = contentTop()
            mainClock.advanceTimeBy(500)
            assertEquals(rest, contentTop(), "at rest")
            assertTrue(start > underway && underway > rest, "it comes from below: $start, $underway, $rest")

            runOnUiThread { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
            mainClock.advanceTimeBy(100)
            assertNotEquals(rest, contentTop(), "it leaves with a movement")
            mainClock.advanceTimeBy(100 + someFrames)
            assertTrue(onAllNodesWithTag(CONTENT).fetchSemanticsNodes().isEmpty())
            assertTrue(!open)
        }

    private fun assertTabletSheet(
        start: Float,
        width: Int,
    ) = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalTabletWindow provides true) {
                NearYouTheme { NearYouBottomSheet(onDismiss = {}) { Box(Modifier.fillMaxWidth().height(200.dp).testTag(CONTENT)) } }
            }
        }
        waitForIdle()
        val content = onNodeWithTag(CONTENT).fetchSemanticsNode()
        assertEquals(start to width, content.positionInWindow.x to content.size.width)
    }

    /** `mobile-app-scaffold` § "A tablet window shows pages in one column": 80 dp of side bar, then the middle of the rest. */
    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun onATablet_itStandsInLineWithTheColumn() = assertTabletSheet(start = 380f, width = 600)

    /** The narrowest tablet window has no room for 600 dp beside the side bar: the sheet is as narrow as the column. */
    @Test
    @Config(qualifiers = "w600dp-h960dp-mdpi")
    fun onTheNarrowestTablet_itIsNotCutOff() = assertTabletSheet(start = 80f, width = 520)
}
