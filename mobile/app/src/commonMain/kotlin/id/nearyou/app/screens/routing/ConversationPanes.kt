package id.nearyou.app.screens.routing

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.NavMetadataKey
import androidx.navigation3.runtime.contains
import androidx.navigation3.runtime.metadata
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.scene.SceneStrategyScope
import id.nearyou.app.ui.components.ListCenteredMessageState
import id.nearyou.app.ui.components.isTabletWindow
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.chat_pane_empty
import id.nearyou.resources.generated.resources.ic_chat_bubble
import org.jetbrains.compose.resources.stringResource

const val CONVERSATION_PANE_EMPTY_TAG: String = "conversationPaneEmpty"

private val ListWidth = 400.dp

/** True for the section shell and the thread while they stand side by side. Read by [appEntryProvider] only. */
internal val LocalConversationPanes = compositionLocalOf { false }

/** A tablet window of at least 840 dp, Material's limit for two panes. */
@Composable
internal fun isTwoPaneWindow(): Boolean =
    isTabletWindow() && with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() } >= 840.dp

/** Marks the entry that may stand beside the list: a chat thread. */
private object BesideConversations : NavMetadataKey<Boolean>

internal val besideConversations: Map<String, Any> = metadata { put(BesideConversations, true) }

/**
 * Pesan in two columns (`mobile-chat` § "Pesan shows the list and the conversation side by side on a wide tablet"): the
 * section shell, and at its right the thread directly above it or a hint. Everything else stays a page of its own. A data
 * class, because the scenes are calculated again only for a strategy that is not equal.
 */
internal data class ConversationPanesStrategy(
    private val enabled: Boolean,
) : SceneStrategy<NavKey> {
    override fun SceneStrategyScope<NavKey>.calculateScene(entries: List<NavEntry<NavKey>>): Scene<NavKey>? {
        val thread = entries.getOrNull(1)
        val fits = entries.size == 1 || (entries.size == 2 && thread != null && BesideConversations in thread.metadata)
        return if (enabled && fits) ConversationPanesScene(entries.first(), thread) else null
    }
}

internal data class ConversationPanesScene(
    private val shell: NavEntry<NavKey>,
    private val thread: NavEntry<NavKey>?,
) : Scene<NavKey> {
    /** The key of the shell's own scene, so opening a thread or another section is no transition. */
    override val key: Any = shell.contentKey
    override val entries: List<NavEntry<NavKey>> = listOfNotNull(shell, thread)
    override val previousEntries: List<NavEntry<NavKey>> = if (thread == null) emptyList() else listOf(shell)
    override val content: @Composable () -> Unit = {
        CompositionLocalProvider(LocalConversationPanes provides true) {
            // Each pane is one group: a screen reader goes by position and would read a row of the list, then a message.
            Row {
                Box(Modifier.width(ListWidth).semantics { isTraversalGroup = true }) { shell.Content() }
                VerticalDivider(Modifier.statusBarsPadding(), color = MaterialTheme.colorScheme.surfaceContainerHighest)
                Box(Modifier.weight(1f).semantics { isTraversalGroup = true }) {
                    thread?.Content() ?: ListCenteredMessageState(
                        message = stringResource(Res.string.chat_pane_empty),
                        testTag = CONVERSATION_PANE_EMPTY_TAG,
                        icon = Res.drawable.ic_chat_bubble,
                    )
                }
            }
        }
    }
}
