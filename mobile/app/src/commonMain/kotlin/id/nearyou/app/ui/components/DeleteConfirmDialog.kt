package id.nearyou.app.ui.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.cta_cancel
import id.nearyou.resources.generated.resources.cta_delete
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * The single shared own-content delete confirmation (an M3 [AlertDialog]) — the own-reply delete AND the
 * own-post delete (feeds + post-detail) render through it (`mobile-post-deletion`, design D7: extracted
 * from the reply dialog at its third use). An error-tinted "Hapus" confirms ([onConfirm]); "Batal" /
 * scrim / back dismiss with no request ([onDismiss]). [title] / [body] are CMP resources — no literals.
 */
@Composable
fun DeleteConfirmDialog(
    title: StringResource,
    body: StringResource,
    testTag: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(testTag),
        title = { Text(text = stringResource(title)) },
        text = { Text(text = stringResource(body)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(text = stringResource(Res.string.cta_delete), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(text = stringResource(Res.string.cta_cancel)) }
        },
    )
}
