package id.nearyou.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import id.nearyou.app.theme.NearYouTheme
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Asserts that every one of [names] in [content] is one line and that all are drawn at one shared size, then hands the
 * layouts and that size (in sp at [fontScale]; more than one can match, since glyph widths round) to [check]. [normalSize]
 * is the style's size. The caller needs native graphics: Robolectric's default text has no real widths.
 */
@Suppress("DEPRECATION")
@OptIn(ExperimentalTestApi::class)
internal fun assertSharedLabels(
    names: List<String>,
    normalSize: Float,
    width: Dp,
    fontScale: Float,
    content: @Composable () -> Unit,
    check: (labels: List<TextLayoutResult>, sizes: List<Float>) -> Unit,
) = runComposeUiTest {
    setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            NearYouTheme { Box(Modifier.width(width)) { content() } }
        }
    }
    val layouts =
        names.map { name ->
            val results = mutableListOf<TextLayoutResult>()
            val label = onNode(hasText(name), useUnmergedTree = true).fetchSemanticsNode()
            label.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
            results.first()
        }
    assertEquals(names, layouts.map { it.layoutInput.text.text }, "each item draws its own label")
    layouts.forEach { assertEquals(1, it.lineCount, it.layoutInput.text.text) }
    // The semantics layout reports the style before auto-size, so the size is found by measuring: the quarter-sp steps at
    // which every whole label is exactly as wide as it was drawn.
    val whole = layouts.filterNot { it.isLineEllipsized(0) }
    val sizes =
        generateSequence(normalSize) { it - 0.25f }.takeWhile { it >= normalSize / 2 }
            .filter { size -> whole.all { abs(it.lineWidth() - it.lineWidthAt(size)) < 0.01f } }.toList()
    assertTrue(whole.isNotEmpty() && sizes.isNotEmpty(), "one size for all: ${whole.map { it.lineWidth() }}")
    check(layouts, sizes)
}

private fun TextLayoutResult.lineWidthAt(size: Float): Float =
    with(layoutInput) {
        // Within the drawn constraints: a centered line rounds its edges.
        TextMeasurer(fontFamilyResolver, density, layoutDirection)
            .measure(text, style.copy(fontSize = size.sp), constraints = constraints)
            .lineWidth()
    }

private fun TextLayoutResult.lineWidth(): Float = getLineRight(0) - getLineLeft(0)
