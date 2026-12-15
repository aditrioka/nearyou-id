package id.nearyou.app.screens.guest

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import id.nearyou.app.ui.components.ListLoadingState
import id.nearyou.app.ui.components.ListMessageContent
import id.nearyou.app.ui.components.ListScrollableState
import id.nearyou.app.ui.components.PostFeedList
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.cta_retry
import id.nearyou.resources.generated.resources.guest_feed_empty
import id.nearyou.resources.generated.resources.guest_feed_login_for_more
import id.nearyou.resources.generated.resources.guest_feed_network_limited
import id.nearyou.resources.generated.resources.login_wall_cta_login
import id.nearyou.resources.generated.resources.signin_error_network
import id.nearyou.resources.generated.resources.timeline_limit_hard
import id.nearyou.resources.generated.resources.timeline_loading
import org.jetbrains.compose.resources.stringResource

/** Test tag on the scrollable of every guest feed state. */
const val GUEST_FEED_LIST_TAG: String = "guestFeedList"

/** Test tag on each guest post card. */
const val GUEST_POST_CARD_TAG: String = "guestPostCard"

/** The guest feed under the guest shell's padding: one of six states, each pull-to-refreshable. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GuestFeed(
    uiState: GuestFeedUiState,
    isRefreshing: Boolean,
    onReload: () -> Unit,
    onGatedAction: (GuestWallAction) -> Unit,
    onLogin: () -> Unit,
) {
    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onReload,
        // There is no tab pager here to take a sideways swipe, so without this it counts as a tap on the card under it.
        modifier = Modifier.fillMaxSize().draggable(rememberDraggableState {}, Orientation.Horizontal),
    ) {
        when (uiState) {
            GuestFeedUiState.Loading ->
                ListLoadingState(
                    message = stringResource(Res.string.timeline_loading),
                    testTag = GUEST_FEED_LIST_TAG,
                    showSkeleton = true,
                )
            is GuestFeedUiState.Content ->
                PostFeedList(
                    posts = uiState.posts,
                    keyOf = { it.id },
                    cardModelOf = { it },
                    // One page only: there is nothing to load after it.
                    isLoadingMore = false,
                    loadMoreError = false,
                    onLoadMore = {},
                    onRetryLoadMore = {},
                    onOpenPost = { onGatedAction(GuestWallAction.OpenPost) },
                    onToggleLike = { onGatedAction(GuestWallAction.Like) },
                    onReplyShortcut = { onGatedAction(GuestWallAction.Reply) },
                    onOpenProfile = { onGatedAction(GuestWallAction.OpenProfile) },
                    listTag = GUEST_FEED_LIST_TAG,
                    cardTag = GUEST_POST_CARD_TAG,
                    footer = {
                        Button(onClick = onLogin, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                            Text(text = stringResource(Res.string.guest_feed_login_for_more), textAlign = TextAlign.Center)
                        }
                    },
                )
            GuestFeedUiState.Empty -> GuestFeedMessage(stringResource(Res.string.guest_feed_empty), onLogin)
            GuestFeedUiState.LimitReached -> GuestFeedMessage(stringResource(Res.string.timeline_limit_hard), onLogin)
            GuestFeedUiState.NetworkLimited ->
                GuestFeedMessage(stringResource(Res.string.guest_feed_network_limited), onLogin, onRetry = onReload)
            GuestFeedUiState.Error -> GuestFeedMessage(stringResource(Res.string.signin_error_network), onLogin, onRetry = onReload)
        }
    }
}

/** A state without posts: the message, the login button and, where a new try can help, a retry button. */
@Composable
private fun GuestFeedMessage(
    message: String,
    onLogin: () -> Unit,
    onRetry: (() -> Unit)? = null,
) {
    ListScrollableState(testTag = GUEST_FEED_LIST_TAG) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            ListMessageContent(message = message)
            Button(onClick = onLogin) { Text(text = stringResource(Res.string.login_wall_cta_login)) }
            if (onRetry != null) {
                TextButton(onClick = onRetry) { Text(text = stringResource(Res.string.cta_retry)) }
            }
        }
    }
}
