package id.nearyou.app.ui.components

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.offset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val SETTLE_MILLIS = 200

/**
 * The bars that make room while a feed is read (`mobile-home-tab-host` § "The bars hide while a feed is read"): one
 * offset in px, from 0 (shown) to [range] (hidden), that the logo bar, the feed tabs and the bottom bar all read.
 *
 * A scroll moves the bars first and the list after that, so a feed's kept position does not depend on them. Material's
 * own scroll behaviors settle by how much is hidden and know one bar, hence this class.
 */
@Stable
class HidingBars(
    private val scope: CoroutineScope,
    val range: Float,
) {
    var hidden: Float by mutableFloatStateOf(0f)
        private set

    /** How much of the two top bars is on the screen, in px. */
    internal val shown: Float get() = range - hidden

    /** False while a screen reader is on: a bar that is gone cannot be found by swiping. */
    var canHide: Boolean = true
        set(value) {
            field = value
            if (!value) show()
        }

    private var hiding = false
    private var movement: Job? = null
    private var mover: NestedScrollConnection? = null

    /** Brings the bars back with a movement. */
    fun show() = moveTo(0f)

    /** Brings the bars back at once: another section opens. */
    fun reset() {
        movement?.cancel()
        hidden = 0f
    }

    private fun moveTo(target: Float) {
        movement?.cancel()
        if (hidden == target) return
        movement =
            scope.launch {
                animate(hidden, target, animationSpec = tween(SETTLE_MILLIS, easing = NearYouEasing)) { value, _ -> hidden = value }
            }
    }

    /** The list of [connection] is gone. Only the one that moved the bars brings them back: a swipe shows a second feed. */
    fun onListGone(connection: NestedScrollConnection) {
        if (mover === connection) show()
    }

    /** Connects a list. [canScrollDown] keeps the bars when the list has nothing more to show. */
    fun connection(canScrollDown: () -> Boolean): NestedScrollConnection =
        object : NestedScrollConnection {
            override fun onPreScroll(
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                mover = this
                val dy = available.y
                if (dy == 0f || !canHide) return Offset.Zero
                movement?.cancel()
                hiding = dy < 0
                if (hiding && !canScrollDown()) return Offset.Zero
                val before = hidden
                hidden = (before - dy).coerceIn(0f, range)
                return Offset(0f, before - hidden)
            }

            override suspend fun onPostFling(
                consumed: Velocity,
                available: Velocity,
            ): Velocity {
                if (hidden > 0f && hidden < range) moveTo(if (hiding) range else 0f)
                return Velocity.Zero
            }
        }
}

/** Set around the feeds of Beranda and of the guest home only: the same list on a profile leaves the bars alone. */
val LocalHidingBars: ProvidableCompositionLocal<HidingBars?> = compositionLocalOf { null }

@Composable
fun rememberHidingBars(): HidingBars {
    val scope = rememberCoroutineScope()
    val range = with(LocalDensity.current) { (BarHeight * 2).toPx() }
    val bars = remember(scope, range) { HidingBars(scope, range) }
    val screenReaderOn = rememberScreenReaderOn()
    LaunchedEffect(bars, screenReaderOn) { bars.canHide = !screenReaderOn }
    return bars
}

/**
 * Lets this list move the bars of [LocalHidingBars], if there are any. They come back when the list goes. Use it together
 * with [behindHidingBars].
 *
 * The list keeps its place on the screen and lies behind the part of the top bars that is shown. A list that moved with the
 * bars would be flung at twice the speed of the finger: Compose 1.11 adds the list's own movement to positions that
 * already have it (`DragGestureNode.sendDragEvent`).
 */
@Composable
internal fun Modifier.movesHidingBars(listState: LazyListState): Modifier {
    val bars = LocalHidingBars.current ?: return this
    val connection = remember(bars, listState) { bars.connection { listState.canScrollForward } }
    DisposableEffect(bars, connection) { onDispose { bars.onListGone(connection) } }
    return clipToBounds()
        .nestedScroll(connection)
        .layout { measurable, constraints ->
            val behind = bars.shown.roundToInt()
            val list = measurable.measure(constraints.offset(vertical = behind))
            layout(list.width, list.height - behind) { list.place(0, -behind) }
        }
}

/** This content padding plus the part of the list that lies behind the bars, for a list that [movesHidingBars]. */
@Composable
internal fun PaddingValues.behindHidingBars(): PaddingValues {
    val bars = LocalHidingBars.current ?: return this
    val density = LocalDensity.current
    return remember(this, bars, density) { BehindHidingBars(this, bars, density) }
}

/** The list reads this while it measures, so a scroll does not recompose. */
private class BehindHidingBars(
    private val padding: PaddingValues,
    private val bars: HidingBars,
    private val density: Density,
) : PaddingValues by padding {
    override fun calculateTopPadding(): Dp = padding.calculateTopPadding() + with(density) { bars.shown.toDp() }
}

/** The bar moves up and out by [hiddenPx] and gives that height to its neighbour. */
fun Modifier.hidesUpwards(hiddenPx: () -> Float): Modifier = hides(upwards = true) { hiddenPx() }

/** The bottom bar moves down and out over the same scroll distance as the two top bars together, whatever its height. */
fun Modifier.hidesDownwards(bars: HidingBars): Modifier = hides(upwards = false) { height -> height * bars.hidden / bars.range }

private fun Modifier.hides(
    upwards: Boolean,
    hiddenPx: (height: Int) -> Float,
): Modifier =
    clipToBounds().layout { measurable, constraints ->
        val bar = measurable.measure(constraints)
        val hidden = hiddenPx(bar.height).roundToInt().coerceIn(0, bar.height)
        layout(bar.width, bar.height - hidden) { bar.place(0, if (upwards) -hidden else 0) }
    }
