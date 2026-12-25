package id.nearyou.app.ui.components

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.SheetState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** The easing of the app's own movements: screens, sheets and hiding bars. */
val NearYouEasing: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

private const val SHEET_OPEN_MILLIS = 250
private const val SHEET_CLOSE_MILLIS = 200

/**
 * The app's bottom sheet: the Material one with the app's timing (`mobile-design-system` § "Sheets open in 250 ms and
 * close in 200 ms"). Drag down, a tap outside and system back call [onDismiss] after the closing movement; to close it
 * from a button, hide [sheetState] first.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun NearYouBottomSheet(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    content: @Composable ColumnScope.() -> Unit,
) {
    MaterialTheme(motionScheme = SheetMotion) {
        // On a tablet in line with the page that opened it. The sheet is centered in the window, the page beside the side bar.
        // ponytail: assumes a page in one column with a side bar, as every page with a sheet is; else pass the place down.
        val tablet = LocalTabletWindow.current
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            modifier = if (tablet) modifier.offset(x = SideBarWidth / 2) else modifier,
            sheetState = sheetState,
            sheetMaxWidth = if (tablet) PageColumnWidth else BottomSheetDefaults.SheetMaxWidth,
            content = content,
        )
    }
}

/** Material sheets have no timing parameter; they open with the default spatial spec and close with the fast effects one. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private object SheetMotion : MotionScheme by MotionScheme.standard() {
    override fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> = tween(SHEET_OPEN_MILLIS, easing = NearYouEasing)

    override fun <T> fastEffectsSpec(): FiniteAnimationSpec<T> = tween(SHEET_CLOSE_MILLIS, easing = NearYouEasing)
}
