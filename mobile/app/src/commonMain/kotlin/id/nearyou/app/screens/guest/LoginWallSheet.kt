package id.nearyou.app.screens.guest

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.login_wall_body
import id.nearyou.resources.generated.resources.login_wall_cta_later
import id.nearyou.resources.generated.resources.login_wall_cta_login
import id.nearyou.resources.generated.resources.login_wall_title_chat
import id.nearyou.resources.generated.resources.login_wall_title_create_post
import id.nearyou.resources.generated.resources.login_wall_title_following
import id.nearyou.resources.generated.resources.login_wall_title_like
import id.nearyou.resources.generated.resources.login_wall_title_nearby
import id.nearyou.resources.generated.resources.login_wall_title_notifications
import id.nearyou.resources.generated.resources.login_wall_title_open_post
import id.nearyou.resources.generated.resources.login_wall_title_open_profile
import id.nearyou.resources.generated.resources.login_wall_title_own_profile
import id.nearyou.resources.generated.resources.login_wall_title_reply
import id.nearyou.resources.generated.resources.login_wall_title_search
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** The actions a guest cannot take; each names itself in the sheet's title. Saved as the open sheet's state. */
@Serializable
enum class GuestWallAction(
    internal val title: StringResource,
) {
    NearbyFeed(Res.string.login_wall_title_nearby),
    FollowingFeed(Res.string.login_wall_title_following),
    Like(Res.string.login_wall_title_like),
    Reply(Res.string.login_wall_title_reply),
    OpenPost(Res.string.login_wall_title_open_post),
    OpenProfile(Res.string.login_wall_title_open_profile),
    CreatePost(Res.string.login_wall_title_create_post),
    Chat(Res.string.login_wall_title_chat),
    Search(Res.string.login_wall_title_search),
    Notifications(Res.string.login_wall_title_notifications),
    OwnProfile(Res.string.login_wall_title_own_profile),
}

/**
 * The login wall (mockup frame 22). Swipe, scrim tap and system back behave like "Nanti saja". The content
 * scrolls, so both buttons stay reachable with a large font or in landscape.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LoginWallSheet(
    action: GuestWallAction,
    onLogin: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 24.dp, end = 24.dp, bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(action.title),
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(Res.string.login_wall_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 8.dp),
            )
            Button(onClick = onLogin, modifier = Modifier.fillMaxWidth().padding(top = 24.dp)) {
                Text(text = stringResource(Res.string.login_wall_cta_login))
            }
            TextButton(
                onClick = { scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() } },
                modifier = Modifier.padding(top = 8.dp),
            ) {
                Text(text = stringResource(Res.string.login_wall_cta_later))
            }
        }
    }
}
