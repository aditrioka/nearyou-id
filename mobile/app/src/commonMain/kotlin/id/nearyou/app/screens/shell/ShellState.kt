package id.nearyou.app.screens.shell

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel

/**
 * What the section shell and the side bar of a tablet share (`mobile-home-tab-host` § "A side bar replaces the bottom bar
 * on a tablet"). The navigation host owns it, because the shell is not composed while another page is open.
 */
@Stable
class ShellState(
    internal val counts: ShellCounts = ShellCounts(),
    section: Section = Section.Home,
) {
    /** The open section, also while a page lies over it. */
    var section: Section by mutableStateOf(section)

    /** Taps on the item of the section that is already open: its list scrolls to the top. */
    var openSectionTaps: Int by mutableIntStateOf(0)
        private set

    fun tapOpenSection() {
        openSectionTaps++
    }

    companion object {
        /** By name: the hash of an enum differs per process. */
        fun saver(counts: ShellCounts = ShellCounts()): Saver<ShellState, String> =
            Saver(save = { it.section.name }, restore = { ShellState(counts, Section.valueOf(it)) })
    }
}

/**
 * Where the side bar finds the unread counts: the ViewModel of the shell, which the shell puts here. A ViewModel itself, so
 * the way to it survives a rotation with a page open.
 *
 * ponytail: a new process does not have it until the shell is composed. Restored straight into an open page, the side bar
 * shows no badge before that page is closed. Saving the counts would close the gap.
 */
class ShellCounts : ViewModel() {
    var source: AppShellViewModel? by mutableStateOf(null)
}

/** Null where a test hosts the shell alone: it then keeps its own state. */
internal val LocalShellState: ProvidableCompositionLocal<ShellState?> = compositionLocalOf { null }
