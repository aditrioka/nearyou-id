package id.nearyou.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The smaller side of a tablet window: Android's `sw600dp`, for the app's own window. */
private val TabletSmallestSide = 600.dp

internal val PageColumnWidth = 600.dp

/** The width of the side bar with its line. */
internal val SideBarWidth: Dp = 80.dp

const val PAGE_COLUMN_TAG: String = "pageColumn"

/**
 * Whether the app draws its tablet layout: the side bar and [PageColumn] (`mobile-app-scaffold` § "A tablet window shows
 * pages in one column"). Set by the navigation host; false for a screen that a test hosts alone.
 */
val LocalTabletWindow: ProvidableCompositionLocal<Boolean> = compositionLocalOf { false }

/** Both sides count: a phone in landscape is wide enough, but too low for a side bar. */
@Composable
internal fun isTabletWindow(): Boolean {
    val window = LocalWindowInfo.current.containerSize
    return with(LocalDensity.current) { minOf(window.width, window.height).toDp() } >= TabletSmallestSide
}

/**
 * The place of a page: the whole window on a phone, on a tablet one column in the middle of the room beside the side bar
 * ([sideBarWidth], 0 without one). The column has a line on both sides where there is a side bar. A [wide] page takes all
 * the room instead.
 */
@Composable
internal fun PageColumn(
    sideBarWidth: Dp,
    wide: Boolean = false,
    content: @Composable () -> Unit,
) {
    val tablet = LocalTabletWindow.current
    val surface = MaterialTheme.colorScheme.surface
    val line = MaterialTheme.colorScheme.surfaceContainerHighest
    val statusBar = WindowInsets.statusBars
    // The same two boxes in every window, so a page keeps its state when the window changes.
    Box(
        modifier = if (tablet) Modifier.fillMaxSize().background(surface).padding(start = sideBarWidth) else Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(
            modifier =
                (if (tablet && !wide) Modifier.widthIn(max = PageColumnWidth) else Modifier)
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .testTag(PAGE_COLUMN_TAG)
                    .drawBehind {
                        if (!tablet || wide || sideBarWidth == 0.dp) return@drawBehind
                        val stroke = 1.dp.toPx()
                        val top = statusBar.getTop(this).toFloat()
                        for (x in listOf(-stroke / 2, size.width + stroke / 2)) {
                            drawLine(line, Offset(x, top), Offset(x, size.height), stroke)
                        }
                    },
        ) {
            content()
        }
    }
}
