package id.nearyou.app.screens.guest

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import id.nearyou.app.ui.components.ListCenteredMessageState
import id.nearyou.app.ui.components.ListLoadingState
import id.nearyou.app.ui.components.ListStateButton
import id.nearyou.app.ui.components.PostFeedList
import id.nearyou.app.ui.components.feedArea
import id.nearyou.app.ui.components.sidewaysSwipeIsNoTap
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.cta_retry
import id.nearyou.resources.generated.resources.guest_feed_empty
import id.nearyou.resources.generated.resources.guest_feed_login_for_more
import id.nearyou.resources.generated.resources.guest_feed_network_limited
import id.nearyou.resources.generated.resources.ic_cloud_off
import id.nearyou.resources.generated.resources.ic_globe
import id.nearyou.resources.generated.resources.login_wall_cta_login
import id.nearyou.resources.generated.resources.signin_error_network
import id.nearyou.resources.generated.resources.timeline_limit_hard
import id.nearyou.resources.generated.resources.timeline_loading
import org.jetbrains.compose.resources.DrawableResource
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
        modifier =
            Modifier
                .feedArea(showsPosts = uiState is GuestFeedUiState.Content || uiState == GuestFeedUiState.Loading)
                .sidewaysSwipeIsNoTap(),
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
                        // Centered (mockup frame 21), but always 8 dp clear of the composer button above the list, which
                        // is 56 dp wide with a 16 dp margin. A narrow screen moves the button to the left before it wraps.
                        val shift = with(LocalDensity.current) { 64.dp.roundToPx() }
                        ListStateButton(
                            text = stringResource(Res.string.guest_feed_login_for_more),
                            onClick = onLogin,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, top = 16.dp, end = 80.dp, bottom = 16.dp)
                                    .wrapContentWidth({ width, space, _ -> minOf((space + shift - width) / 2, space - width) }),
                        )
                    },
                )
            GuestFeedUiState.Empty -> GuestFeedMessage(stringResource(Res.string.guest_feed_empty), Res.drawable.ic_globe, onLogin)
            GuestFeedUiState.LimitReached ->
                GuestFeedMessage(
                    stringResource(Res.string.timeline_limit_hard),
                    Res.drawable.ic_globe,
                    onLogin,
                )
            GuestFeedUiState.NetworkLimited ->
                GuestFeedMessage(
                    stringResource(Res.string.guest_feed_network_limited),
                    Res.drawable.ic_cloud_off,
                    onLogin,
                    onRetry = onReload,
                )
            GuestFeedUiState.Error ->
                GuestFeedMessage(
                    stringResource(Res.string.signin_error_network),
                    Res.drawable.ic_cloud_off,
                    onLogin,
                    onRetry = onReload,
                )
        }
    }
}

/** A state without posts: the message, the login button and, where a new try can help, a retry button. */
@Composable
private fun GuestFeedMessage(
    message: String,
    icon: DrawableResource,
    onLogin: () -> Unit,
    onRetry: (() -> Unit)? = null,
) {
    ListCenteredMessageState(message = message, testTag = GUEST_FEED_LIST_TAG, icon = icon) {
        ListStateButton(text = stringResource(Res.string.login_wall_cta_login), onClick = onLogin)
        if (onRetry != null) {
            TextButton(onClick = onRetry) { Text(text = stringResource(Res.string.cta_retry), fontWeight = FontWeight.Bold) }
        }
    }
}
