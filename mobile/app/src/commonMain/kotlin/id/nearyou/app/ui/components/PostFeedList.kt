package id.nearyou.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/**
 * Bottom clearance for the shell's overlaid composer FAB (56 dp + 16 margin + breathing room), so the last card's
 * actions never sit under it at scroll end (2026-06-10 audit, 06 low).
 */
internal val FEED_BOTTOM_CLEARANCE = 88.dp

/**
 * The place of a feed. On a tablet the posts ([showsPosts], also the grey ones while loading) run on behind the system
 * navigation area; a message with its buttons stays above it. On a phone the bottom bar has taken that area.
 */
internal fun Modifier.feedArea(showsPosts: Boolean): Modifier = if (showsPosts) fillMaxSize() else fillMaxSize().navigationBarsPadding()

/**
 * The ONE shared timeline **feed list** (`ui/components/`, audit 05-#11) — collapses the verbatim-twin
 * `PostList` private composables the Nearby / Global / Following feeds each carried. Renders a paginated
 * `LazyColumn` (tagged [listTag]): the soft read-limit banner as the first item when [softLimitUpsell] is
 * non-null (it is the banner's "Aktifkan Premium" action), then a [PostCard] per [posts] entry (projected
 * via [cardModelOf], tagged [cardTag]), then the canonical [LoadMoreFooter] as the terminal item. The
 * scroll-end detector ([LoadMoreOnScrollEnd]) drives [onLoadMore]; the footer's spinner/retry are mutually
 * exclusive with the initial-load skeleton (which lives in a separate non-`Content` state). Bottom content
 * padding clears the shell's overlaid composer FAB.
 *
 * Generic over the feed's PII-free post type [T] so every callback ([onOpenPost] / [onToggleLike] /
 * [onReplyShortcut] / [onOpenProfile]) carries the original post — the host resolves the author UUID off
 * the raw outcome, never off the [PostCardModel] (which structurally cannot hold it). [keyOf] supplies the
 * stable list key (docs/11 § 2.4) and [cardModelOf] the display projection.
 *
 * mobile-admob-ads-foundation: when [adFrequency] is non-null AND [adSlot] is supplied, a native-ad slot is
 * interleaved after every [adFrequency] posts via [interleaveNativeAds] (the canonical list seam carries
 * ads — no second list pattern, design D5). Callers with ads OFF pass `adFrequency = null` and behave
 * identically to before (every entry is a post).
 *
 * A viewer AT the top stays pinned to the top when posts are prepended (a refresh, or the reload after their
 * own post — #173, mobile-design-system § "A list stays pinned to the top when items are prepended", via [PinToTopOnPrepend]).
 * LazyColumn otherwise keeps the old first item's key in view, hiding the new post just above the viewport.
 * A scrolled-down viewer keeps their position.
 *
 * profile-post-tabs: the optional [header] slot renders items BEFORE the posts, so a host whose header must
 * scroll with the list (the profile's header, tab row and in-list state body) stays on this one list. Null for
 * the feeds (unchanged).
 *
 * guest-global-browse: the optional [footer] slot renders one item after the load-more footer (the guest feed's
 * login button).
 */
@Composable
fun <T> PostFeedList(
    posts: List<T>,
    keyOf: (T) -> String,
    cardModelOf: (T) -> PostCardModel,
    isLoadingMore: Boolean,
    loadMoreError: Boolean,
    onLoadMore: () -> Unit,
    onRetryLoadMore: () -> Unit,
    onOpenPost: (T) -> Unit,
    onToggleLike: (T) -> Unit,
    onReplyShortcut: (T) -> Unit,
    onOpenProfile: (T) -> Unit,
    listTag: String,
    cardTag: String,
    modifier: Modifier = Modifier,
    isRefreshing: Boolean = false,
    softLimitUpsell: (() -> Unit)? = null,
    adFrequency: Int? = null,
    adSlot: (@Composable (slotKey: String) -> Unit)? = null,
    // timeline-card-report-kebab / timeline-card-block-kebab: the per-item kebab actions — each null
    // hides its own menu item; both null hides the card kebab (own posts / hosts without the actions).
    // One parameter per action carries eligibility AND the callback (design D2).
    reportActionOf: (T) -> (() -> Unit)? = { null },
    blockActionOf: (T) -> (() -> Unit)? = { null },
    deleteActionOf: (T) -> (() -> Unit)? = { null },
    // mobile-post-card-send-message: the per-item "kirim pesan" action (null = no send affordance — own
    // posts, an unresolved self id, or no ChatFlow bound). Same shape as the kebab actions above.
    sendMessageActionOf: (T) -> (() -> Unit)? = { null },
    header: (LazyListScope.() -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
    // The profile shows the name in its bar by the list's position, and centers a state below its header.
    listState: LazyListState = rememberLazyListState(),
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
) {
    LoadMoreOnScrollEnd(listState = listState, isRefreshing = isRefreshing, onLoadMore = onLoadMore)
    PinToTopOnPrepend(listState = listState, firstKey = posts.firstOrNull()?.let(keyOf))
    // The soft-cap notice comes and goes above the posts: a viewer at the top sees it appear.
    PinToTopOnPrepend(listState = listState, firstKey = softLimitUpsell != null)
    ScrollToTopOnSectionTap(listState)
    val systemNavigation =
        if (LocalHidingBars.current == null) 0.dp else WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize().testTag(listTag).movesHidingBars(listState),
        // With hidden bars the list reaches the window's bottom edge, and the FAB stands above the system navigation area.
        contentPadding = PaddingValues(bottom = FEED_BOTTOM_CLEARANCE + systemNavigation).behindHidingBars(),
        verticalArrangement = verticalArrangement,
    ) {
        header?.invoke(this)
        if (softLimitUpsell != null) {
            item {
                SoftLimitBanner(onActivatePremium = softLimitUpsell)
            }
        }
        val feedItems = interleaveNativeAds(posts, if (adSlot != null) adFrequency else null, keyOf)
        items(
            items = feedItems,
            key = { it.key },
            contentType = {
                when (it) {
                    is FeedItem.PostItem -> "post"
                    is FeedItem.NativeAdSlot -> "nativeAd"
                }
            },
        ) { item ->
            when (item) {
                is FeedItem.PostItem -> {
                    // The ONE shared card (mobile-post-card). The whole card is the open-detail tap; the
                    // action row's like/reply affordances are the only other targets
                    // (mobile-inline-post-actions). All callbacks carry the PII-free post (display identity
                    // included, never the author UUID / coords).
                    PostCard(
                        model = cardModelOf(item.post),
                        onOpen = { onOpenPost(item.post) },
                        onToggleLike = { onToggleLike(item.post) },
                        onReplyShortcut = { onReplyShortcut(item.post) },
                        onOpenProfile = { onOpenProfile(item.post) },
                        modifier = Modifier.testTag(cardTag),
                        onReport = reportActionOf(item.post),
                        onBlock = blockActionOf(item.post),
                        onDelete = deleteActionOf(item.post),
                        onSendMessage = sendMessageActionOf(item.post),
                    )
                }
                // mobile-admob-ads-foundation: the interleaved native-ad slot (host-supplied; loads its
                // NativeAdContent off the composition path + renders the "Bersponsor" card).
                is FeedItem.NativeAdSlot -> adSlot?.invoke(item.key)
            }
        }
        // Load-more footer: spinner while a page loads, non-destructive retry on error, nothing at end
        // (mobile-design-system § "Canonical list load-more pattern"). The scroll-end detector above drives
        // onLoadMore; the LoadMoreController's guards make an eager trigger on a short list a no-op.
        item(key = "loadMoreFooter", contentType = "footer") {
            LoadMoreFooter(
                isLoadingMore = isLoadingMore,
                loadMoreError = loadMoreError,
                onRetry = onRetryLoadMore,
            )
        }
        if (footer != null) item(key = "footer", contentType = "footerSlot") { footer() }
    }
}
