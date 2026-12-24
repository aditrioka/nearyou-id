package id.nearyou.app.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.abs

/**
 * A finger that moved sideways and lifts over a row is not a tap on that row. Only the lift is taken, and only when no list,
 * pager or slider used the movement: taking the drag itself would stop a slanted thumb movement from scrolling the list.
 */
internal fun Modifier.sidewaysSwipeIsNoTap(): Modifier =
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var sideways = false
            do {
                val finger =
                    awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                sideways = sideways || abs(finger.position.x - down.position.x) > viewConfiguration.touchSlop
                if (sideways && finger.changedToUp()) finger.consume()
                val used = awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }
            } while (!used && finger.pressed)
        }
    }
