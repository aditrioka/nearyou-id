package id.nearyou.app.screens.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.nearyou.app.post.PostTargetResolution
import id.nearyou.app.screens.routing.PaywallEntry
import id.nearyou.app.screens.timeline.FollowingTimelinePost
import id.nearyou.app.screens.timeline.FollowingTimelineScreen
import id.nearyou.app.screens.timeline.GlobalTimelinePost
import id.nearyou.app.screens.timeline.GlobalTimelineScreen
import id.nearyou.app.screens.timeline.NearbyTimelinePost
import id.nearyou.app.screens.timeline.NearbyTimelineScreen
import id.nearyou.app.ui.components.LocalOpenSectionTaps
import id.nearyou.app.ui.components.rememberSharedLabelSize
import id.nearyou.app.ui.timeline.PostChatTarget
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.cta_post
import id.nearyou.resources.generated.resources.ic_action_compose
import id.nearyou.resources.generated.resources.tab_following
import id.nearyou.resources.generated.resources.tab_global
import id.nearyou.resources.generated.resources.tab_nearby
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import androidx.compose.material3.Tab as Material3Tab

/** Test tag on the feed `HorizontalPager` — lets the screen test target a horizontal swipe gesture. */
const val HOME_FEED_PAGER_TAG: String = "homeFeedPager"

/**
 * The **Home section's content** (`mobile-home-tab-host`) — the Nearby/Following/Global feed tab host,
 * hosted by the app section shell ([AppShellScreen][id.nearyou.app.screens.shell.AppShellScreen]) as the
 * Home section. The body is a Material 3 `PrimaryTabRow` of the three **text-only** feed tabs over a
 * **swipeable [HorizontalPager]** of the three feed pages (design D2/D10): Nearby → [NearbyTimelineScreen],
 * Following → [FollowingTimelineScreen], Global → [GlobalTimelineScreen]. The tabs carry NO icon and NO
 * brand dot — just the `stringResource` label under the M3 underline indicator (matching the operator's
 * X / Niche-style text-tab references); the selected/unselected label colors are the `Tab` defaults
 * (selected = primary, unselected = `onSurfaceVariant`), always visible (D5).
 *
 * `HomeScreen` declares NO `Scaffold` of its own (design D1): the app section shell owns the single
 * inset-owning `Scaffold`, so `HomeScreen` renders the tab row + pager + FAB under the shell's already-
 * consumed padding. The composer FAB is an **icon-only** `FloatingActionButton` (the `+` glyph, no
 * visible label; `contentDescription = cta_post`) rendered in this inset-free body's bottom-end overlay
 * (`Box`), NOT in a nested `Scaffold` — and because it is part of [HomeScreen] it shows only on the Home
 * section (never Notifikasi / Pesan / Profil).
 *
 * Pager↔tab-row sync (design D2): `PrimaryTabRow(selectedTabIndex = pagerState.currentPage)`; tapping a
 * tab animates the pager to that page (`animateScrollToPage`); a settled swipe writes the page back into
 * the `@Serializable` [Tab] held in `rememberSaveable` — the **durable selection** (iOS-safe; default
 * [Tab.Nearby]). There is **no** per-tab `NavDisplay` and **no** new tab-root `NavKey`: each feed page
 * composes directly under the shell's `HomeRoute` `NavEntry`, so its `viewModel { }` resolves to the
 * `HomeRoute` store and the feed state survives feed swipes/tab taps, section switches, AND the composer
 * round-trip with no re-fetch (design D1/D2/D3) — except after a SUCCESSFUL post: [feedReloadKey] changes and
 * the Nearby + Global pages re-fetch page 1 once (an off-screen page on its next display); Following gets no
 * key, since own posts never appear there (#173). Per-tab back stacks are deferred (follow-up issue
 * #189, `mobile-home-tab-host-per-tab-backstacks`). Each feed also keeps its scroll position across all of these
 * (keep-section-position).
 *
 * Three callbacks are hoisted (all wired by the shell + `appEntryProvider` call site to root-stack pushes):
 * - [onOpenComposer] — the single composer FAB shared across all three feed pages → `add(PostCreationRoute)`.
 * - [onOpenPost] — the feed card-tap callback (`mobile-post-detail-screen`, #159): the Nearby + Global pages
 *   invoke it with the tapped card's PII-free fields (as a [PostDetailTarget]) → `add(PostDetailRoute(...))`.
 * - [onOpenPostReply] — the cards' reply-shortcut callback (`mobile-inline-post-actions`): same payload,
 *   wired by the call site to `add(PostDetailRoute(..., focusReplyComposer = true))` so the detail entry
 *   autofocuses the reply composer.
 *   As of `mobile-following-timeline-screen` the Following page is a LIVE feed ([FollowingTimelineScreen])
 *   and wires both card callbacks identically to Nearby + Global (Following cards carry `distanceM = null`).
 *
 * The Nearby AND Following pages' empty-state "lihat Global" CTAs animate the pager to the Global page
 * (host-level state, not a back-stack reference — those screens stay navigation-free).
 */
@Composable
fun HomeScreen(
    onOpenComposer: () -> Unit,
    feedReloadKey: Int = 0,
    onOpenPost: (PostDetailTarget) -> Unit = {},
    onOpenPostReply: (PostDetailTarget) -> Unit = {},
    onOpenProfile: (authorUserId: String) -> Unit = {},
    // mobile-post-card-send-message: a feed card's send action resolved a conversation → push the thread.
    onOpenPostChat: (PostChatTarget) -> Unit = {},
    onActivatePremium: (PaywallEntry) -> Unit = {},
) {
    // The durable selection (iOS-safe @Serializable enum) — kept in sync with the settled pager page.
    var selectedTab by rememberSaveable { mutableStateOf(Tab.Nearby) }
    // Not rememberPagerState: that also saves how far a swipe had come, and Beranda left in the middle of one would come
    // back between two feeds. The saved selectedTab is the last tab at rest (keep-section-position).
    val pagerState = remember { PagerState(currentPage = selectedTab.ordinal) { Tab.entries.size } }
    // Outside the pager, whose own saved state drops the pages that are not on screen when it is saved itself. Keyed by
    // name, as in AppShellScreen.
    val feedStates = rememberSaveableStateHolder()
    val openSectionTaps = LocalOpenSectionTaps.current
    val scope = rememberCoroutineScope()

    // Settled-swipe write-back: once a swipe (or a tab-tap animation) settles, persist the page into the
    // durable @Serializable Tab (design D2). The PrimaryTabRow + each `selected` follow pagerState.currentPage.
    LaunchedEffect(pagerState.settledPage) {
        selectedTab = Tab.entries[pagerState.settledPage]
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            HomeFeedTabRow(
                selected = Tab.entries[pagerState.currentPage],
                onSelect = { tab -> scope.launch { pagerState.animateScrollToPage(tab.ordinal) } },
            )
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize().testTag(HOME_FEED_PAGER_TAG),
            ) { page ->
                // Each feed page composes DIRECTLY under the shell's HomeRoute NavEntry (no per-tab
                // NavDisplay), so each feed's viewModel { } resolves to the HomeRoute store (design D1/D2)
                // — swiping/tapping between feeds OR switching bottom-nav sections and returning does not
                // re-fetch. All three feed cards hoist onOpenPost/onOpenPostReply (mapped card →
                // PostDetailTarget); Nearby + Following additionally hoist onSeeGlobal (empty-state CTA).
                val tab = Tab.entries[page]
                feedStates.SaveableStateProvider(tab.name) {
                    // A tap on Beranda is for the open feed only; a second one is composed during a swipe.
                    val taps = openSectionTaps.takeIf { page == pagerState.currentPage }
                    CompositionLocalProvider(LocalOpenSectionTaps provides taps) {
                        when (tab) {
                            Tab.Nearby ->
                                NearbyTimelineScreen(
                                    feedReloadKey = feedReloadKey,
                                    onSeeGlobal = { scope.launch { pagerState.animateScrollToPage(Tab.Global.ordinal) } },
                                    onOpenPost = { post -> onOpenPost(post.toTarget()) },
                                    onOpenPostReply = { post -> onOpenPostReply(post.toTarget()) },
                                    onOpenProfile = onOpenProfile,
                                    onOpenPostChat = onOpenPostChat,
                                    onActivatePremium = onActivatePremium,
                                )
                            Tab.Following ->
                                FollowingTimelineScreen(
                                    onSeeGlobal = { scope.launch { pagerState.animateScrollToPage(Tab.Global.ordinal) } },
                                    onOpenPost = { post -> onOpenPost(post.toTarget()) },
                                    onOpenPostReply = { post -> onOpenPostReply(post.toTarget()) },
                                    onOpenProfile = onOpenProfile,
                                    onOpenPostChat = onOpenPostChat,
                                    onActivatePremium = onActivatePremium,
                                )
                            Tab.Global ->
                                GlobalTimelineScreen(
                                    feedReloadKey = feedReloadKey,
                                    onOpenPost = { post -> onOpenPost(post.toTarget()) },
                                    onOpenPostReply = { post -> onOpenPostReply(post.toTarget()) },
                                    onOpenProfile = onOpenProfile,
                                    onOpenPostChat = onOpenPostChat,
                                    onActivatePremium = onActivatePremium,
                                )
                        }
                    }
                }
            }
        }
        ComposerFab(onClick = onOpenComposer, modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp))
    }
}

/**
 * Icon-only composer FAB (design D10 / mobile-post-creation): the `+` glyph, NO visible text label
 * (a FloatingActionButton, not an ExtendedFloatingActionButton), `contentDescription = cta_post`. The host
 * places it in its inset-free body's bottom-end overlay (NOT a nested Scaffold). Shared with the guest home.
 */
@Composable
internal fun ComposerFab(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FloatingActionButton(onClick = onClick, modifier = modifier) {
        Icon(
            painter = painterResource(Res.drawable.ic_action_compose),
            contentDescription = stringResource(Res.string.cta_post),
        )
    }
}

/** The Sekitar / Mengikuti / Global tab row, shared with the guest home (`mobile-guest-browse`). */
@Composable
internal fun HomeFeedTabRow(
    selected: Tab,
    onSelect: (Tab) -> Unit,
) {
    val nearby = stringResource(Res.string.tab_nearby)
    val following = stringResource(Res.string.tab_following)
    val global = stringResource(Res.string.tab_global)
    // At a large font size "Mengikuti" would break inside the word (section-back-to-home).
    val labelSize = rememberSharedLabelSize(listOf(nearby, following, global), MaterialTheme.typography.titleSmall)
    PrimaryTabRow(selectedTabIndex = selected.ordinal) {
        HomeFeedTab(
            selected = selected == Tab.Nearby,
            onSelect = { onSelect(Tab.Nearby) },
            label = nearby,
            labelSize = labelSize,
        )
        HomeFeedTab(
            selected = selected == Tab.Following,
            onSelect = { onSelect(Tab.Following) },
            label = following,
            labelSize = labelSize,
        )
        HomeFeedTab(
            selected = selected == Tab.Global,
            onSelect = { onSelect(Tab.Global) },
            label = global,
            labelSize = labelSize,
        )
    }
}

/**
 * One top feed-tab — **text-only** (design D10): just the `stringResource` label under the
 * `PrimaryTabRow` underline indicator, NO icon and NO brand dot (mobile-design-system § "Feed tabs are
 * text-only with an underline indicator"). The label color uses the `Tab` defaults (selected = primary,
 * unselected = `onSurfaceVariant`), always visible in both states (D5).
 */
@Composable
private fun HomeFeedTab(
    selected: Boolean,
    onSelect: () -> Unit,
    label: String,
    labelSize: TextAutoSize,
) {
    Material3Tab(
        selected = selected,
        onClick = onSelect,
        text = { Text(text = label, maxLines = 1, overflow = TextOverflow.Ellipsis, autoSize = labelSize) },
    )
}

/**
 * The non-PII display fields a tapped feed card carries up to the tab host's hoisted [HomeScreen]
 * `onOpenPost`, which the `appEntryProvider` call site (via
 * [AppShellScreen][id.nearyou.app.screens.shell.AppShellScreen]) turns into a root-stack `PostDetailRoute`
 * push. Deliberately distinct from `PostDetailRoute` (a routing-layer `NavKey`) so the feed screens + the
 * tab host stay free of the routing types — mirroring how the cards already carry PII-free
 * [NearbyTimelinePost] / [GlobalTimelinePost] rather than the wire DTOs. Carries NO `latitude`/`longitude`:
 * raw coordinates must never reach the serialized back stack. [distanceM] is `null` for a Global card (no
 * spatial filter).
 */
data class PostDetailTarget(
    val postId: String,
    val content: String,
    val cityName: String,
    val distanceM: Double?,
    val createdAtIso: String,
    val likedByViewer: Boolean,
    val replyCount: Int,
    // Author DISPLAY identity (mobile-timeline-card-redesign) — display data, never the author UUID.
    val authorUsername: String,
    val authorDisplayName: String,
    // content-author-premium: whether the author shows the Premium badge.
    val authorIsPremium: Boolean,
    // image-attached-posts: the post's public image URL, carried into PostDetailRoute so detail renders
    // the image with no by-id re-fetch (null = text-only). Timeline cards pass the card's URL; the
    // by-id lookups (a notification deep-link #388, a search-result tap) pass the single-post-read's
    // `imageUrl`. NOT a coordinate — safe to serialize.
    val imageUrl: String? = null,
    // notification-reply-and-redaction-deep-link: the reply detail scrolls to once (a reply id, not PII).
    val focusReplyId: String? = null,
)

/**
 * The ONE [PostTargetResolution.Resolved] → [PostDetailTarget] mapping every pre-push by-id lookup shares
 * (the notification deep-link resolver and the search-result tap — no second resolver). The by-id
 * `single-post-read` projection carries no coordinates, so a by-id-resolved post has no distance.
 */
fun PostTargetResolution.Resolved.toPostDetailTarget(): PostDetailTarget =
    PostDetailTarget(
        postId = postId,
        content = content,
        cityName = cityName,
        distanceM = null,
        createdAtIso = createdAtIso,
        likedByViewer = likedByViewer,
        replyCount = replyCount,
        authorUsername = authorUsername,
        authorDisplayName = authorDisplayName,
        authorIsPremium = authorIsPremium,
        imageUrl = imageUrl,
    )

private fun NearbyTimelinePost.toTarget(): PostDetailTarget =
    PostDetailTarget(
        postId = id,
        content = content,
        cityName = cityName,
        distanceM = distanceM,
        createdAtIso = createdAt,
        likedByViewer = likedByViewer,
        replyCount = replyCount,
        authorUsername = authorUsername,
        authorDisplayName = authorDisplayName,
        authorIsPremium = authorIsPremium,
        imageUrl = imageUrl,
    )

internal fun GlobalTimelinePost.toTarget(): PostDetailTarget =
    PostDetailTarget(
        postId = id,
        content = content,
        cityName = cityName,
        // Global has no spatial filter → no distance on the detail header.
        distanceM = null,
        createdAtIso = createdAt,
        likedByViewer = likedByViewer,
        replyCount = replyCount,
        authorUsername = authorUsername,
        authorDisplayName = authorDisplayName,
        authorIsPremium = authorIsPremium,
        imageUrl = imageUrl,
    )

private fun FollowingTimelinePost.toTarget(): PostDetailTarget =
    PostDetailTarget(
        postId = id,
        content = content,
        cityName = cityName,
        // Following has no spatial filter → no distance on the detail header.
        distanceM = null,
        createdAtIso = createdAt,
        likedByViewer = likedByViewer,
        replyCount = replyCount,
        authorUsername = authorUsername,
        authorDisplayName = authorDisplayName,
        authorIsPremium = authorIsPremium,
        imageUrl = imageUrl,
    )
