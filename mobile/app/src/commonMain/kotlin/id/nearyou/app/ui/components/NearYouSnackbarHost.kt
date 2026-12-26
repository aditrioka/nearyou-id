package id.nearyou.app.ui.components

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * The one snackbar host (`mobile-design-system` § "Every snackbar is announced by TalkBack and VoiceOver"). It is
 * Material's host and Material's default look, with the live region on the message itself: Material puts it on a box
 * around the snackbar, which has no label, and Compose for iOS announces only a node that has one.
 */
@Composable
fun NearYouSnackbarHost(
    hostState: SnackbarHostState,
    modifier: Modifier = Modifier,
) {
    SnackbarHost(hostState, modifier) { data ->
        Snackbar(
            modifier = Modifier.padding(12.dp),
            action =
                data.visuals.actionLabel?.let { label ->
                    {
                        TextButton(
                            onClick = data::performAction,
                            colors = ButtonDefaults.textButtonColors(contentColor = SnackbarDefaults.actionColor),
                        ) { Text(label) }
                    }
                },
            dismissAction = if (data.visuals.withDismissAction) ({ CloseNavigationIcon(onClick = data::dismiss) }) else null,
        ) {
            Text(data.visuals.message, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
}
