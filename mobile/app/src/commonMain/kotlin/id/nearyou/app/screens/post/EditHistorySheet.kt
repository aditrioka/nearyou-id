package id.nearyou.app.screens.post

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import id.nearyou.app.post.EditHistoryOutcome
import id.nearyou.app.post.EditVersionDto
import id.nearyou.app.post.PostEditFlow
import id.nearyou.app.ui.components.ListErrorContent
import id.nearyou.app.ui.components.ListLoadingContent
import id.nearyou.app.ui.components.ListMessageContent
import id.nearyou.app.ui.components.NearYouBottomSheet
import id.nearyou.app.ui.components.localDateLabel
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.loading
import id.nearyou.resources.generated.resources.post_edit_history_empty
import id.nearyou.resources.generated.resources.post_edit_history_title
import id.nearyou.resources.theme.rowMeta
import id.nearyou.resources.theme.rowText
import id.nearyou.resources.theme.topBarTitle
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

/** Test tag on the "Riwayat edit" sheet. */
const val EDIT_HISTORY_SHEET_TAG: String = "editHistorySheet"

/**
 * The screen-local "Riwayat edit" modal (the `mobile-post-editing` history surface, design D3): the shared bottom sheet
 * over post-detail (NOT a NavKey; the back stack holds screen-level destinations only). Loads
 * `GET /api/v1/posts/{postId}/edits` via [PostEditFlow.loadHistory] and renders the chronological "Versi ke-N" versions
 * (content + version label + edit time ONLY — never a location, matching the endpoint's no-location contract). States:
 * loading / loaded list / empty / error+retry. System back, a drag down and a tap outside call [onDismiss].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditHistorySheet(
    postId: String,
    onDismiss: () -> Unit,
) {
    val flow = koinInject<PostEditFlow>()
    var outcome by remember { mutableStateOf<EditHistoryOutcome?>(null) }
    var retryKey by remember { mutableStateOf(0) }
    // Keyed load — the retry simply bumps the key to re-run (mirrors the post-detail replies retry).
    LaunchedEffect(postId, retryKey) {
        outcome = null
        outcome = flow.loadHistory(postId)
    }

    NearYouBottomSheet(onDismiss = onDismiss, modifier = Modifier.testTag(EDIT_HISTORY_SHEET_TAG)) {
        Text(
            text = stringResource(Res.string.post_edit_history_title),
            style = MaterialTheme.typography.topBarTitle,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp).semantics { heading() },
        )
        when (val current = outcome) {
            null ->
                ListLoadingContent(
                    message = stringResource(Res.string.loading),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                )
            is EditHistoryOutcome.Loaded ->
                if (current.versions.isEmpty()) {
                    ListMessageContent(message = stringResource(Res.string.post_edit_history_empty), modifier = Modifier.fillMaxWidth())
                } else {
                    LazyColumn {
                        items(
                            items = current.versions,
                            key = { it.versionLabel },
                            contentType = { "edit_version" },
                        ) { version -> VersionRow(version) }
                    }
                }
            EditHistoryOutcome.Network -> ListErrorContent(onRetry = { retryKey++ }, modifier = Modifier.fillMaxWidth())
        }
    }
}

/** One history version: the "Versi ke-N" label (rendered verbatim from the wire) and the edit date over the content.
 *  NO location is shown (the wire carries none — the spatial-fuzzing invariant). */
@Composable
private fun VersionRow(version: EditVersionDto) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = version.versionLabel,
                    style = MaterialTheme.typography.rowText,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = localDateLabel(version.editedAt),
                    style = MaterialTheme.typography.rowMeta,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = version.content,
                style = MaterialTheme.typography.rowText,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(top = 1.dp),
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest)
    }
}
