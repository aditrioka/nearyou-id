package id.nearyou.app.screens.routing

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.NavMetadataKey
import androidx.navigation3.runtime.contains
import androidx.navigation3.runtime.metadata
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SceneDecoratorStrategy
import androidx.navigation3.scene.SceneDecoratorStrategyScope
import androidx.navigation3.ui.NavDisplay
import id.nearyou.app.screens.shell.AppShellUiState
import id.nearyou.app.screens.shell.LocalShellState
import id.nearyou.app.screens.shell.Section
import id.nearyou.app.screens.shell.ShellCounts
import id.nearyou.app.screens.shell.ShellState
import id.nearyou.app.screens.shell.SideBar
import id.nearyou.app.screens.shell.SideBarWidth
import id.nearyou.app.ui.components.LocalTabletWindow
import id.nearyou.app.ui.components.PageColumn
import id.nearyou.app.ui.components.isTabletWindow

/**
 * The app's one `NavDisplay` over [backStack] with [appEntryProvider]'s route to screen mapping, and the side bar that
 * stands beside it on a tablet. `App` and the tests' `TestNavHost` both use it.
 *
 * `entryDecorators` wires (in the canonical order) `rememberSaveableStateHolderNavEntryDecorator()` (per-entry
 * `rememberSaveable` state) THEN `rememberViewModelStoreNavEntryDecorator()` (per-entry `ViewModelStore`), so a screen's
 * ViewModel is scoped to its `NavEntry`: it survives the entry going off-screen (Home while the composer is on top) and is
 * cleared only when the entry is popped. This is why returning from the composer without posting does NOT re-fetch the
 * Nearby feed; a successful post re-fetches explicitly through the HomeRoute feed reload key (#173).
 */
@Composable
internal fun AppNavHost(backStack: NavBackStack<NavKey>) {
    // Saved: beside a side bar a post can be written over another page, and Beranda hears of it only after that page.
    val postCreated = rememberSaveable { mutableStateOf(false) }
    // Once per back stack, not per recomposition: the mapping never changes.
    val entryProvider = remember(backStack) { appEntryProvider(backStack, postCreated) }
    val tablet = isTabletWindow()
    val signedIn = backStack.firstOrNull() == HomeRoute
    val counts = viewModel { ShellCounts() }
    // One per session: the next one starts on Beranda, and without the counts of the last one.
    val shell =
        key(signedIn) {
            rememberSaveable(saver = ShellState.saver(counts)) {
                if (signedIn) counts.source = null
                ShellState(counts)
            }
        }
    val twoPanes = isTwoPaneWindow() && signedIn && shell.section == Section.Pesan
    // A camera cutout at the side moves the side bar and the column as one, so no page pads for it again.
    val besideCutout =
        if (tablet) {
            Modifier
                .background(MaterialTheme.colorScheme.surface)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        } else {
            Modifier
        }

    CompositionLocalProvider(LocalTabletWindow provides tablet, LocalShellState provides shell) {
        Box(besideCutout) {
            NavDisplay(
                backStack = backStack,
                onBack = backStack::popUnlessLast,
                entryDecorators =
                    listOf(
                        rememberSaveableStateHolderNavEntryDecorator(),
                        rememberViewModelStoreNavEntryDecorator(),
                    ),
                sceneStrategies = listOf(ConversationPanesStrategy(enabled = twoPanes)),
                sceneDecoratorStrategies = remember { listOf(PageColumnStrategy()) },
                transitionSpec = { openScreen(slides = !tablet) },
                popTransitionSpec = { closeScreen(slides = !tablet) },
                predictivePopTransitionSpec = { closeScreen(slides = !tablet) },
                entryProvider = entryProvider,
            )
            // Beside the pages and not a part of one, so it stands still while a page opens.
            AnimatedVisibility(
                visible = tablet && signedIn,
                enter = fadeIn(tween(NEW_ROOT_MILLIS)),
                exit = fadeOut(tween(NEW_ROOT_MILLIS)),
            ) {
                // Remembered: after a sign-out the bar fades out as it was.
                SessionSideBar(backStack, remember { shell }, twoPanes)
            }
        }
    }
}

/** The side bar of a signed-in user (`mobile-home-tab-host` § "A side bar replaces the bottom bar on a tablet"). */
@Composable
private fun SessionSideBar(
    backStack: NavBackStack<NavKey>,
    shell: ShellState,
    twoPanes: Boolean,
) {
    val counts =
        shell.counts.source?.let { source ->
            val state by source.uiState.collectAsStateWithLifecycle()
            state
        } ?: AppShellUiState()
    // The shell reads the counts on a resume itself, but only while it is composed: alone, or beside a conversation.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val besideConversation = twoPanes && backStack.size == 2 && backStack.last() is ChatThreadRoute
        if (backStack.size > 1 && !besideConversation) shell.counts.source?.onResumed()
    }
    SideBar(
        selected = shell.section,
        onSelect = { section ->
            if (backStack.size > 1) {
                while (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
                shell.section = section
            } else if (section == shell.section) {
                shell.tapOpenSection()
            } else {
                shell.section = section
            }
        },
        onWrite = {
            val route = if (shell.section == Section.Pesan) NewMessageRoute else PostCreationRoute
            if (backStack.lastOrNull() != route) backStack.add(route)
        },
        // Not only the top page: the paywall can lie over a draft.
        enabled = backStack.none { it is PostCreationRoute || it is EditPostRoute || it is EditProfileRoute },
        showNotificationBadge = counts.showBadge,
        chatUnreadCount = counts.chatUnreadCount,
    )
}

/** Marks the entry whose stack has the side bar: the section shell. */
private object BesideSideBar : NavMetadataKey<Boolean>

/** Marks an entry that places its own content in the window: the guest home, which draws its side bar itself. */
private object WholeWindow : NavMetadataKey<Boolean>

internal val besideSideBar: Map<String, Any> = metadata { put(BesideSideBar, true) }
internal val wholeWindow: Map<String, Any> = metadata { put(WholeWindow, true) }

/** Puts every page into a [PageColumn], so no page knows about it. */
private class PageColumnStrategy : SceneDecoratorStrategy<NavKey> {
    override fun SceneDecoratorStrategyScope<NavKey>.decorateScene(scene: Scene<NavKey>): Scene<NavKey> =
        if (WholeWindow in scene.entries.last().metadata) scene else PageColumnScene(scene)
}

private data class PageColumnScene(private val scene: Scene<NavKey>) : Scene<NavKey> by scene {
    override val content: @Composable () -> Unit = {
        val hasSideBar = BesideSideBar in (scene.previousEntries + scene.entries).first().metadata
        PageColumn(sideBarWidth = if (hasSideBar) SideBarWidth else 0.dp, wide = scene is ConversationPanesScene) { scene.content() }
    }
}
