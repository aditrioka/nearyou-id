package id.nearyou.app.ui.components

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember

/**
 * How often the bottom-nav item of the section that is already open was tapped (`mobile-home-tab-host` § "A tap on the
 * open section scrolls it to the top"). `AppShellScreen` provides it, `HomeScreen` only to its open feed tab. Null means
 * that no tap can mean this list: a screen pushed over the shell, the guest home, a feed tab that is not the open one.
 */
val LocalOpenSectionTaps: ProvidableCompositionLocal<Int?> = compositionLocalOf { null }

/**
 * Scrolls the list to its top on each new [LocalOpenSectionTaps] tap. The first value a list sees is only recorded, so a
 * list that is composed later, or a feed tab that becomes the open one, does not scroll because of an earlier tap.
 */
@Composable
fun ScrollToTopOnSectionTap(listState: LazyListState) {
    val taps = LocalOpenSectionTaps.current
    val seenTaps = remember { mutableStateOf(taps) }
    LaunchedEffect(taps) {
        val tapped = taps != null && seenTaps.value != null && taps != seenTaps.value
        seenTaps.value = taps
        if (tapped) listState.animateScrollToItem(0)
    }
}
