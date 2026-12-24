package id.nearyou.app.screens.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import id.nearyou.app.ui.components.LetterAvatar
import id.nearyou.app.ui.components.PostIdentityText
import id.nearyou.resources.theme.rowText

/**
 * One search result: the flat post row of the feeds without its city, distance and actions, which the search wire does not
 * carry. It shares [LetterAvatar] and [PostIdentityText] with the feed row, so the two cannot drift. PII discipline: the
 * `author_id` UUID and the `rank` score are absent from [SearchHit], so they structurally cannot be rendered. The whole row
 * is the single tap target → [onOpen]. While the tap's by-id read is in flight ([isResolving], #255) a small spinner marks
 * the row — an action affordance (the `NotificationsScreen` row idiom), not a list loading indicator.
 */
@Composable
fun SearchResultCard(
    hit: SearchHit,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    isResolving: Boolean = false,
) {
    Column(modifier = modifier.fillMaxWidth().clickable(onClick = onOpen)) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            LetterAvatar(
                displayName = hit.authorDisplayName,
                username = hit.authorUsername,
                // The name says it already, and VoiceOver reads at most five texts of the row.
                modifier = Modifier.clearAndSetSemantics {},
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    PostIdentityText(
                        displayName = hit.authorDisplayName,
                        username = hit.authorUsername,
                        createdAtIso = hit.createdAt,
                        modifier = Modifier.weight(1f),
                        authorIsPremium = hit.authorIsPremium,
                    )
                    if (isResolving) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp).testTag(SEARCH_RESULT_RESOLVING_TAG),
                        )
                    }
                }
                Text(
                    text = hit.content,
                    style = MaterialTheme.typography.rowText,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(top = 1.dp),
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest)
    }
}
