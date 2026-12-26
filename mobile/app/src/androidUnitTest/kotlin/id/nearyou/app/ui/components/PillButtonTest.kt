package id.nearyou.app.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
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
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.sp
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
private const val BAR = "bar"

/** Text on an iPhone grows in step with the setting. On Android, Compose lets text that is large already grow less. */
private class IphoneDensity(
    override val fontScale: Float,
) : Density {
    override val density = 1f

    override fun TextUnit.toDp(): Dp = Dp(value * fontScale)

    override fun Dp.toSp(): TextUnit = (value / fontScale).sp
}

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
    fun inATopBar_atTheLargestTextSizes_theWholeButtonIsInTheBar() {
        for (largest in listOf(IphoneDensity(fontScale = 1.8f), Density(density = 1f, fontScale = 2f))) {
            runComposeUiTest {
                setContent {
                    CompositionLocalProvider(LocalDensity provides largest) {
                        NearYouTheme {
                            NearYouTopBar(
                                modifier = Modifier.testTag(BAR),
                                actions = { PillButton("Posting", onClick = {}, modifier = Modifier.testTag(TAG), filled = true) },
                            ) {}
                        }
                    }
                }
                val bar = onNodeWithTag(BAR).getUnclippedBoundsInRoot()
                val button = onNodeWithTag(TAG).getUnclippedBoundsInRoot()
                assertTrue(button.top > bar.top && button.bottom < bar.bottom, "${largest.fontScale}: $button in $bar")
                val label = labelLayout("Posting")
                assertFalse(label.didOverflowHeight)
                assertTrue(button.height.value >= label.size.height, "${largest.fontScale}: ${label.size} in $button")
            }
        }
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
