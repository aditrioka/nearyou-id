package id.nearyou.app.ui.components

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember

/**
 * Keeps a viewer who is AT the top of a newest-first list pinned to the top when a data change prepends items
 * (mobile-design-system § "A list stays pinned to the top when items are prepended"). `LazyColumn`
 * otherwise keeps the old first item's key in view, so a new item lands just above the viewport (#559 feeds,
 * STG-45 notifications). A scrolled-down viewer keeps their position.
 *
 * Call it in the list's composable with the key of the first data item. The [SideEffect] runs after this
 * composition applies the new items but BEFORE the remeasure that would re-anchor on the old first key, so
 * "was at the top" still reads the pre-change scroll position.
 */
@Composable
fun PinToTopOnPrepend(
    listState: LazyListState,
    firstKey: Any?,
) {
    val seenFirstKey = remember { mutableStateOf(firstKey) }
    SideEffect {
        if (firstKey != seenFirstKey.value) {
            if (listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0) {
                listState.requestScrollToItem(0)
            }
            seenFirstKey.value = firstKey
        }
    }
}
