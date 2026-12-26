package id.nearyou.app.screens.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.dp
import id.nearyou.app.ui.components.SideBarWidth
import id.nearyou.app.ui.components.TopBarLogo
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.chat_new_message
import id.nearyou.resources.generated.resources.cta_post
import id.nearyou.resources.generated.resources.ic_action_compose
import id.nearyou.resources.generated.resources.ic_edit_square
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

const val SIDE_BAR_TAG: String = "sideBar"
const val SIDE_BAR_BUTTON_TAG: String = "sideBarButton"

private const val DISABLED_ALPHA = 0.38f

/**
 * The bar at the start edge of a tablet (`mobile-home-tab-host` § "A side bar replaces the bottom bar on a tablet"): the
 * logo, the items of [SectionBar] and one round button, which writes a message while Pesan is open and a post otherwise.
 * Not [enabled] while something is being written.
 */
@Composable
internal fun SideBar(
    selected: Section,
    onSelect: (Section) -> Unit,
    onWrite: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    showNotificationBadge: Boolean = false,
    chatUnreadCount: Int = 0,
) {
    val writesMessage = selected == Section.Pesan
    Row(
        modifier
            .width(SideBarWidth)
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.surface)
            .statusBarsPadding()
            // One group and before the page: a screen reader goes by position and would mix the items into the page.
            .semantics {
                isTraversalGroup = true
                traversalIndex = -1f
            }.testTag(SIDE_BAR_TAG),
    ) {
        Column(
            modifier = Modifier.weight(1f).fillMaxHeight().navigationBarsPadding().padding(top = 4.dp, bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) { TopBarLogo(height = 32.dp) }
            Column(
                modifier = Modifier.padding(top = 8.dp).alpha(if (enabled) 1f else DISABLED_ALPHA).selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SectionItems(
                    selected = selected,
                    onSelect = onSelect,
                    itemModifier = Modifier.size(56.dp),
                    iconSize = 28.dp,
                    enabled = enabled,
                    showNotificationBadge = showNotificationBadge,
                    chatUnreadCount = chatUnreadCount,
                )
            }
            Spacer(Modifier.weight(1f))
            FilledIconButton(
                onClick = onWrite,
                modifier = Modifier.size(56.dp).alpha(if (enabled) 1f else DISABLED_ALPHA).testTag(SIDE_BAR_BUTTON_TAG),
                enabled = enabled,
                shape = MaterialTheme.shapes.extraLarge,
                colors =
                    IconButtonDefaults.filledIconButtonColors(
                        // Named, because the default is the color around the button when only the disabled ones are given.
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        disabledContainerColor = MaterialTheme.colorScheme.primary,
                        disabledContentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
            ) {
                Icon(
                    painter = painterResource(if (writesMessage) Res.drawable.ic_edit_square else Res.drawable.ic_action_compose),
                    contentDescription = stringResource(if (writesMessage) Res.string.chat_new_message else Res.string.cta_post),
                )
            }
        }
        VerticalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest)
    }
}
