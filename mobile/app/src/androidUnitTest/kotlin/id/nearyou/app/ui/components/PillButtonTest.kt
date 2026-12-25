package id.nearyou.app.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import id.nearyou.app.theme.NearYouTheme
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val TAG = "pill"

/** The one small text button (`mobile-design-system` § "Small actions share one pill button"). */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class PillButtonTest {
    private fun ComposeUiTest.showButton(
        fontScale: Float = 1f,
        filled: Boolean = false,
    ) = setContent {
        DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(fontScale)) {
            NearYouTheme { Row { PillButton("Mengikuti", onClick = {}, modifier = Modifier.testTag(TAG), filled = filled) } }
        }
    }

    private fun ComposeUiTest.labelLayout(text: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        val label = onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
        label.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        return layouts.single()
    }

    @Test
    fun atTheNormalTextSize_itIs36High_withAFullTouchTarget() =
        runComposeUiTest {
            showButton()
            val target = onNodeWithTag(TAG).assertHeightIsEqualTo(36.dp).fetchSemanticsNode().touchBoundsInRoot
            assertTrue(target.height >= 48f && target.width >= 48f, "$target")
        }

    @Test
    fun atTheLargestTextSize_theLabelIsWhole() =
        runComposeUiTest {
            showButton(fontScale = 2f)
            val label = labelLayout("Mengikuti")
            assertEquals(1, label.lineCount)
            assertTrue(label.size.width >= label.multiParagraph.maxIntrinsicWidth, "${label.size}")
            assertFalse(label.didOverflowHeight)
            assertTrue(onNodeWithTag(TAG).getUnclippedBoundsInRoot().height.value >= label.size.height)
        }

    @Test
    fun itIsFilledInPrimary_orOutlinedWithDarkText() {
        for (filled in listOf(true, false)) {
            runComposeUiTest {
                var expected = Color.Unspecified
                setContent {
                    NearYouTheme {
                        expected = with(MaterialTheme.colorScheme) { if (filled) onPrimary else onSurface }
                        PillButton("Ikuti", onClick = {}, filled = filled)
                    }
                }
                assertEquals(expected, labelLayout("Ikuti").layoutInput.style.color)
            }
        }
    }
}
