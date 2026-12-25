package id.nearyou.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp

/** With less room than this for the content, the footer scrolls along instead of standing still. */
private val MIN_CONTENT_HEIGHT = 200.dp

/**
 * [content] that scrolls above a [footer] (a message, the page's button, its small print) that stays in view, so the
 * button can always be reached. In a low window (landscape, an open keyboard, very large text) the footer would leave
 * too little of the content to see; there the two scroll together.
 *
 * A line separates the two while the content can scroll, or always with [divided]. One `Layout` serves both cases:
 * a text field in [content] keeps its focus when the keyboard changes from one to the other.
 */
@Composable
fun ScrollWithFooter(
    footer: @Composable ColumnScope.() -> Unit,
    modifier: Modifier = Modifier,
    footerPadding: PaddingValues = PaddingValues(16.dp),
    divided: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val contentScroll = rememberScrollState()
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val window = constraints.maxHeight
        Layout(
            modifier = Modifier.verticalScroll(rememberScrollState()).fillMaxWidth(),
            content = {
                Column(modifier = Modifier.fillMaxWidth().verticalScroll(contentScroll), content = content)
                Box(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(footerPadding),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        content = footer,
                    )
                    if (divided || contentScroll.canScrollForward || contentScroll.canScrollBackward) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest)
                    }
                }
            },
        ) { (top, bottom), constraints ->
            val below = bottom.measure(constraints)
            val room = window - below.height
            val above =
                top.measure(
                    if (room >= MIN_CONTENT_HEIGHT.roundToPx()) {
                        constraints.copy(minHeight = room, maxHeight = room)
                    } else {
                        // As high as the content is. Its intrinsic height can be too low: a FlowRow counts fewer rows there.
                        Constraints.fitPrioritizingWidth(constraints.minWidth, constraints.maxWidth, 0, Int.MAX_VALUE - 1)
                    },
                )
            val total = maxOf(window, above.height + below.height)
            layout(constraints.maxWidth, total) {
                above.place(0, 0)
                below.place(0, total - below.height)
            }
        }
    }
}
