package id.nearyou.app.ui.components

import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * One font size for a row of equally wide items (the bottom bar, the feed tabs): the largest, up to the scaled size of
 * [style], at which every one of [labels] fits its item on one line. The floor is that size at normal font scale, or the
 * scaled size when the user chose a smaller font; a label that does not fit even there ends in an ellipsis. All items are
 * equally wide, so each arrives at the same size. Use it with `maxLines = 1` and `TextOverflow.Ellipsis`.
 */
@Composable
internal fun rememberSharedLabelSize(
    labels: List<String>,
    style: TextStyle,
): TextAutoSize =
    // Every item asks for the same measurements: keep them all, so only the first one pays.
    SharedLabelSize(labels, style, rememberTextMeasurer(cacheSize = 100))

/**
 * The labels are measured with [measurer]: a `TextAutoSize` can only lay out its own text, because `performLayout`
 * ignores the text it is given.
 */
private data class SharedLabelSize(
    val labels: List<String>,
    val style: TextStyle,
    val measurer: TextMeasurer,
) : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(
        constraints: Constraints,
        text: AnnotatedString,
    ): TextUnit {
        val scaled = style.fontSize.value
        val floor = minOf(scaled, scaled.dp.toSp().value)

        fun fits(size: Float) =
            labels.all { measurer.measure(it, style.copy(fontSize = size.sp), softWrap = false).size.width <= constraints.maxWidth }
        return (generateSequence(scaled) { it - 0.25f }.takeWhile { it > floor }.firstOrNull(::fits) ?: floor).sp
    }
}
