package id.nearyou.app.ui.components

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.delay
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The bars' offset for each scroll (`mobile-home-tab-host` § "The bars hide while a feed is read"), in px of a 100 px range. */
class HidingBarsTest {
    private class FrameClock(
        private val scope: TestScope,
    ) : MonotonicFrameClock {
        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R {
            delay(16)
            return onFrame(scope.currentTime * 1_000_000)
        }
    }

    private fun TestScope.bars(extra: CoroutineContext = EmptyCoroutineContext) =
        HidingBars(backgroundScope + FrameClock(this) + extra, range = 100f)

    private var listCanGoDown = true

    /** The finger moves by [dy] (negative = the list goes down). Returns what is left for the list. */
    private fun HidingBars.scroll(dy: Float): Float =
        dy - connection { listCanGoDown }.onPreScroll(Offset(0f, dy), NestedScrollSource.UserInput).y

    private suspend fun HidingBars.lift() = connection { listCanGoDown }.onPostFling(Velocity.Zero, Velocity.Zero)

    @Test
    fun theyFollowTheFinger_andTheListMovesOnlyAfterThem() =
        runTest {
            val bars = bars()
            assertEquals(0f, bars.scroll(-30f))
            assertEquals(30f, bars.hidden)
            assertEquals(-50f, bars.scroll(-120f))
            assertEquals(100f, bars.hidden)
            assertEquals(0f, bars.scroll(40f), "they come back before the list moves")
            assertEquals(60f, bars.hidden)
            assertEquals(20f, bars.scroll(80f))
            assertEquals(0f, bars.hidden)
        }

    @Test
    fun theyReturnWhenTheListThatMovedThemIsGone_notWithAnother() =
        runTest {
            val bars = bars()
            val list = bars.connection { true }
            list.onPreScroll(Offset(0f, -100f), NestedScrollSource.UserInput)
            bars.onListGone(bars.connection { true })
            advanceTimeBy(300)
            assertEquals(100f, bars.hidden)
            bars.onListGone(list)
            advanceTimeBy(300)
            assertEquals(0f, bars.hidden)
        }

    @Test
    fun halfHidden_theyFinishInTheDirectionOfTheLastScroll() =
        runTest {
            val bars = bars()
            bars.scroll(-20f)
            bars.lift()
            advanceTimeBy(100)
            assertTrue(bars.hidden > 20f && bars.hidden < 100f, "on the way: ${bars.hidden}")
            advanceTimeBy(150)
            assertEquals(100f, bars.hidden)
            bars.scroll(20f)
            bars.lift()
            advanceTimeBy(250)
            assertEquals(0f, bars.hidden)
        }

    @Test
    fun aNewScroll_stopsTheMovement() =
        runTest {
            val bars = bars()
            bars.scroll(-20f)
            bars.lift()
            advanceTimeBy(60)
            bars.scroll(-1f)
            val here = bars.hidden
            advanceTimeBy(300)
            assertEquals(here, bars.hidden)
        }

    @Test
    fun aListThatCannotGoDown_leavesThem_butStillBringsThemBack() =
        runTest {
            val bars = bars()
            listCanGoDown = false
            assertEquals(-30f, bars.scroll(-30f))
            assertEquals(0f, bars.hidden)
            listCanGoDown = true
            bars.scroll(-100f)
            listCanGoDown = false
            bars.scroll(40f)
            assertEquals(60f, bars.hidden)
        }

    @Test
    fun aScreenReader_bringsThemBack_andKeepsThem() =
        runTest {
            val bars = bars()
            bars.scroll(-100f)
            bars.canHide = false
            advanceTimeBy(250)
            assertEquals(0f, bars.hidden)
            assertEquals(-50f, bars.scroll(-50f))
            assertEquals(0f, bars.hidden)
        }

    @Test
    fun withReducedMotion_theyFinishAtOnce() =
        runTest {
            val still =
                object : MotionDurationScale {
                    override val scaleFactor = 0f
                }
            val bars = bars(still)
            bars.scroll(-20f)
            bars.lift()
            advanceTimeBy(20)
            assertEquals(100f, bars.hidden)
        }
}
