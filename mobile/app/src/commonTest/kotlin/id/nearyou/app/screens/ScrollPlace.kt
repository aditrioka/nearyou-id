package id.nearyou.app.screens

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction

/** The text that names a row in a scroll test, such as `GLOBAL_12`. */
private val rowName = Regex("[A-Z]+_\\d+")

/** Where a list is scrolled to: the first named row whose name is still in view, and how far below the list's top it is. */
data class ScrollPlace(
    val row: String,
    val offset: Float,
)

/** The [ScrollPlace] of the list tagged [listTag]; its rows carry a name matching `[A-Z]+_\d+`. */
@OptIn(ExperimentalTestApi::class)
fun ComposeUiTest.placeOf(listTag: String): ScrollPlace {
    val top = onNodeWithTag(listTag).fetchSemanticsNode().positionInRoot.y
    return onAllNodes(hasAnyAncestor(hasTestTag(listTag)), useUnmergedTree = true)
        .fetchSemanticsNodes()
        .filter { it.positionInRoot.y + it.size.height > top }
        .mapNotNull { node ->
            val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty()
            texts.firstNotNullOfOrNull { rowName.find(it.text) }?.let { ScrollPlace(it.value, node.positionInRoot.y - top) }
        }
        .minByOrNull { it.offset } ?: error("no named row of $listTag is in view")
}

/** Scrolls the list tagged [listTag] a little past the top of item [index] and returns where it is now. */
@OptIn(ExperimentalTestApi::class)
fun ComposeUiTest.scrollInto(
    listTag: String,
    index: Int,
): ScrollPlace {
    onNodeWithTag(listTag).performScrollToIndex(index)
    onNodeWithTag(listTag).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 5f) }
    waitForIdle()
    return placeOf(listTag)
}

/** Whether the list tagged [listTag] is at its very top. */
@OptIn(ExperimentalTestApi::class)
fun ComposeUiTest.isAtTop(listTag: String): Boolean =
    onNodeWithTag(listTag).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value() == 0f
