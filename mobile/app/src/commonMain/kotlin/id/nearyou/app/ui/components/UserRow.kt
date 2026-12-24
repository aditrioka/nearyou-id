package id.nearyou.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.post_card_handle
import id.nearyou.resources.theme.rowMeta
import org.jetbrains.compose.resources.stringResource

/**
 * One person in a list (`mobile-design-system` § "One user row for every list of people"): letter avatar, bold display
 * name (+ the Premium badge when [isPremium]) over `@username`, and a line below. The whole row is the tap target; with
 * [onClick] null (a list whose rows open nothing) only the [trailing] end control is. A user id is never passed in, so
 * it can never be rendered.
 */
@Composable
fun UserRow(
    displayName: String,
    username: String,
    isPremium: Boolean,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Column(modifier = modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            LetterAvatar(displayName = displayName, username = username)
            Column(modifier = Modifier.weight(1f)) {
                AuthorNameLine(displayName = displayName, isPremium = isPremium)
                Text(
                    text = stringResource(Res.string.post_card_handle, username),
                    style = MaterialTheme.typography.rowMeta,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            trailing()
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest)
    }
}
