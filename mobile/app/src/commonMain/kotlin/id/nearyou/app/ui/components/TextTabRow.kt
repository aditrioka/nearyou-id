package id.nearyou.app.ui.components

import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import id.nearyou.resources.theme.feedTab

/**
 * Equally wide text tabs, 48 dp high, with the look of the feed tabs (`HomeFeedTabRow`): the tabs of a profile and of
 * the follow lists. The labels share one size and shrink together when the longest does not fit.
 */
@Composable
internal fun TextTabRow(
    labels: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    tabModifier: (Int) -> Modifier = { Modifier },
) {
    val style = MaterialTheme.typography.feedTab
    val size = rememberSharedLabelSize(labels, style.copy(fontWeight = FontWeight.Bold))
    PrimaryTabRow(
        selectedTabIndex = selected,
        modifier = modifier,
        divider = { HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest) },
    ) {
        labels.forEachIndexed { index, label ->
            Tab(
                selected = index == selected,
                onClick = { onSelect(index) },
                modifier = tabModifier(index),
                selectedContentColor = MaterialTheme.colorScheme.onSurface,
                unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                text = {
                    Text(
                        text = label,
                        autoSize = size,
                        style = style,
                        fontWeight = FontWeight.Bold.takeIf { index == selected },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
        }
    }
}
