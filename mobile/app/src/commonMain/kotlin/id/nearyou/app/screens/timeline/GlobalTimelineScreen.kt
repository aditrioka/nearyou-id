package id.nearyou.app.screens.timeline

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.chat.ChatFlow
import id.nearyou.app.data.block.BlockSubmitter
import id.nearyou.app.data.like.LikeFlow
import id.nearyou.app.data.post.PostDeleteRepository
import id.nearyou.app.data.report.ReportReasonCategory
import id.nearyou.app.data.report.ReportSubmitter
import id.nearyou.app.screens.routing.PaywallEntry
import id.nearyou.app.timeline.GlobalTimelineFlow
import id.nearyou.app.timeline.GlobalTimelineOutcome
import id.nearyou.app.ui.ads.rememberTimelineAds
import id.nearyou.app.ui.components.DailyCapUpsellDialog
import id.nearyou.app.ui.components.HardLimitState
import id.nearyou.app.ui.components.ListCenteredMessageState
import id.nearyou.app.ui.components.ListErrorState
import id.nearyou.app.ui.components.ListLoadingState
import id.nearyou.app.ui.components.PostCardModel
import id.nearyou.app.ui.components.PostFeedList
import id.nearyou.app.ui.timeline.PostChatTarget
import id.nearyou.app.ui.timeline.TimelineActionsOverlay
import id.nearyou.app.ui.timeline.TimelineBlockMessage
import id.nearyou.app.ui.timeline.TimelineBlockTarget
import id.nearyou.app.ui.timeline.TimelineChatMessage
import id.nearyou.app.ui.timeline.TimelineReportMessage
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.post_detail_likes_cap_upsell
import id.nearyou.resources.generated.resources.timeline_loading
import id.nearyou.resources.generated.resources.timeline_session_redirect
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.getKoin
import org.koin.compose.koinInject

/** Test tag on the scrollable surface — lets the screen test target a pull-to-refresh swipe AND lets
 *  the tab host detect "the Global feed is on screen" from ANY state (the redundant header is gone).
 *  Every screen state renders its scrollable with this tag so the pull-to-refresh gesture is recognized
 *  from each (mobile-design-system § "Canonical list loading and refresh pattern"). */
const val GLOBAL_TIMELINE_LIST_TAG: String = "globalTimelineList"

/** Test tag on each post card — lets the screen test target the open-detail tap. */
const val GLOBAL_POST_CARD_TAG: String = "globalPostCard"

/** Test tag on the timeline report dialog (timeline-card-report-kebab). */
const val GLOBAL_REPORT_DIALOG_TAG: String = "globalReportDialog"

/** Test tag on the timeline block confirmation dialog (timeline-card-block-kebab). */
const val GLOBAL_BLOCK_DIALOG_TAG: String = "globalBlockDialog"

/** Test tag on the own-post delete confirmation dialog (`mobile-post-deletion`). */
const val GLOBAL_DELETE_DIALOG_TAG: String = "globalDeleteDialog"

/**
 * The Global feed — the all-Indonesia chronological feed and the onboarding entry-point surface
 * (`docs/02-Product.md` § Global Timeline). Hosted as the **Global pager page** of the
 * `mobile-home-tab-host` tab host; navigation-free (it holds no back-stack reference). Injects
 * [GlobalTimelineFlow] and observes a `HomeRoute`-scoped [GlobalTimelineViewModel] that holds the
 * [GlobalTimelineOutcome] + the split `isInitialLoad`/`isRefreshing` flags and (re)loads page 1
 * (pull-to-refresh + error-retry both re-fetch). Because the screen composes directly under `HomeRoute`
 * (design D1/D2), the `viewModel { }` resolves to the `HomeRoute` store and the loaded feed survives
 * swipes/tab switches + the composer round-trip with no re-fetch — except after a successful post, when
 * [feedReloadKey] changes and page 1 is re-fetched once (#173).
 *
 * The screen is **inset-free**: it declares NO `Scaffold` and NO `TopAppBar` — the app section shell
 * owns the single inset-owning `Scaffold` (mobile-design-system § "The app shell owns a single Scaffold
 * and window insets"). The redundant `timeline_global_title` "Seluruh Indonesia" header is removed (the
 * Global tab label already identifies the surface).
 *
 * Unlike Nearby, Global has **no location gate** (no spatial filter) and renders **no distance**. The
 * six fetch states (loading / content / empty / error / rate-limit-hard / rate-limit-soft) follow the
 * screen-state-mapping spec, all copy via `stringResource` (zero literals), under `NearYouTheme`
 * tokens. The Empty state reuses the loading skeleton + `timeline_loading` copy (Global is effectively
 * never empty).
 *
 * [onOpenPost] is the hoisted card-tap callback carrying the tapped card's PII-free [GlobalTimelinePost]
 * (no `author_user_id`, no coordinates, no distance — structurally absent from the projection); the tab
 * host maps it to a root-stack `PostDetailRoute` push (with `distanceM = null`, since Global has no
 * spatial filter). A host-level callback, NOT a back-stack reference, so the screen stays navigation-free.
 */
@Composable
fun GlobalTimelineScreen(
    // The HomeRoute feed reload key (#173) — a change re-fetches page 1 once (a successful post).
    feedReloadKey: Int = 0,
    onOpenPost: (GlobalTimelinePost) -> Unit = {},
    onOpenPostReply: (GlobalTimelinePost) -> Unit = {},
    onOpenProfile: (authorUserId: String) -> Unit = {},
    // mobile-post-card-send-message: a card's send action resolved a conversation → the host pushes the thread.
    onOpenPostChat: (PostChatTarget) -> Unit = {},
    onActivatePremium: (PaywallEntry) -> Unit = {},
) {
    val flow = koinInject<GlobalTimelineFlow>()
    // The extracted cross-surface like seam (mobile-inline-post-actions D1) — the SAME
    // PostDetailRepository singleton post-detail and Nearby use.
    val likeFlow = koinInject<LikeFlow>()
    // timeline-card-report-kebab / timeline-card-block-kebab: the shared report + block seams (the
    // SAME singletons the profile/post-detail/chat surfaces use) + the self-id seam for the kebabs'
    // authorship gate.
    val reportSubmitter = koinInject<ReportSubmitter>()
    val selfUserIdProvider = koinInject<SelfUserIdProvider>()
    val blockSubmitter = koinInject<BlockSubmitter>()
    // mobile-post-card-send-message: fail-safe (the ProfileScreen getOrNull idiom) — unbound → no send action.
    val koin = getKoin()
    val chatFlow = remember(koin) { koin.getOrNull<ChatFlow>() }
    // mobile-post-deletion: the shared own-post delete seam (the SAME singleton post-detail + search observe).
    val postDeleteRepository = koinInject<PostDeleteRepository>()
    val viewModel =
        viewModel {
            GlobalTimelineViewModel(
                flow,
                likeFlow,
                reportSubmitter,
                selfUserIdProvider,
                blockSubmitter,
                postDeleteRepository,
                chatFlow,
            )
        }
    // #173: hand the HomeRoute feed reload key to the VM — it records the first key and re-fetches page 1 on a
    // change (a successful post). Re-entering composition with the same key is a no-op in the VM.
    LaunchedEffect(viewModel, feedReloadKey) { viewModel.onFeedReloadKey(feedReloadKey) }
    // The single screen state — the globalTimelineUiState projection now lives in the VM (docs/11 §2.2),
    // collected here instead of re-derived in the composable.
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    val likeCapRetryAfterSeconds by viewModel.likeCapRetryAfterSeconds.collectAsStateWithLifecycle()
    val isLoadingMore by viewModel.isLoadingMore.collectAsStateWithLifecycle()
    val loadMoreError by viewModel.loadMoreError.collectAsStateWithLifecycle()
    // timeline-card-report-kebab: the collected self id feeds reportActionFor so the kebabs appear once
    // the id resolves (compose-state read → the cards recompose); the dialog/message one-shots below.
    val selfUserId by viewModel.selfUserId.collectAsStateWithLifecycle()
    val openChat by viewModel.openChat.collectAsStateWithLifecycle()
    val chatMessage by viewModel.chatMessage.collectAsStateWithLifecycle()
    val reportingPostId by viewModel.reportingPostId.collectAsStateWithLifecycle()
    val reportMessage by viewModel.reportMessage.collectAsStateWithLifecycle()
    val blockTarget by viewModel.blockTarget.collectAsStateWithLifecycle()
    val blockMessage by viewModel.blockMessage.collectAsStateWithLifecycle()
    val deleteTarget by viewModel.deleteTarget.collectAsStateWithLifecycle()
    val deleteFailed by viewModel.deleteFailed.collectAsStateWithLifecycle()

    GlobalTimelineContent(
        // Initial load → Loading skeleton; a retained Loaded outcome during a refresh → Content (the
        // list stays mounted). The refresh spinner is conveyed by isRefreshing, NOT by this state.
        uiState = uiState,
        isRefreshing = isRefreshing,
        // Load-more (infinite scroll): the footer flags + the scroll-end/retry callbacks. The shared
        // LoadMoreController appends pages into the retained Loaded outcome (cursor-only — no anchor).
        isLoadingMore = isLoadingMore,
        loadMoreError = loadMoreError,
        onLoadMore = viewModel::onLoadMore,
        onRetryLoadMore = viewModel::onRetryLoadMore,
        // Both pull-to-refresh and the error-retry control re-fetch page 1 via the VM (shared reload path).
        onRefresh = viewModel::reload,
        onRetry = viewModel::reload,
        // The read-cap banner/state CTA opens the paywall as TIMELINE_CAP via the host (#516).
        onReadCapUpsell = { onActivatePremium(PaywallEntry.TIMELINE_CAP) },
        onOpenPost = onOpenPost,
        // Inline like (shared controller in the VM) + the reply shortcut (hoisted to the tab host,
        // which pushes PostDetailRoute(focusReplyComposer = true)).
        onToggleLike = { post -> viewModel.toggleLike(post.id, post.likedByViewer) },
        onReplyShortcut = onOpenPostReply,
        // Identity tap → author profile: resolve the author UUID from the VM's raw DTO outcome (never on
        // the PII-free card model) and hand it to the hoisted onOpenProfile (mobile-profile).
        onOpenProfile = { post -> viewModel.authorUserIdForPost(post.id)?.let(onOpenProfile) },
        // timeline-card-report-kebab / timeline-card-block-kebab: the per-item kebab actions (null =
        // own post / unresolved self id → no item) + the dialog/message one-shot wiring for the shared
        // overlay.
        reportActionOf = { post -> viewModel.reportActionFor(post.id, selfUserId) },
        reportingPostId = reportingPostId,
        reportMessage = reportMessage,
        onReportSubmit = viewModel::onReportSubmitted,
        onReportDismiss = viewModel::onReportDialogDismissed,
        onReportMessageShown = viewModel::onReportMessageShown,
        blockActionOf = { post -> viewModel.blockActionFor(post.id, selfUserId) },
        blockTarget = blockTarget,
        blockMessage = blockMessage,
        onBlockConfirm = viewModel::onBlockConfirmed,
        onBlockDismiss = viewModel::onBlockDialogDismissed,
        onBlockMessageShown = viewModel::onBlockMessageShown,
        // mobile-post-card-send-message: the per-card "kirim pesan" (null = own post / unresolved self id / no
        // ChatFlow) + its one-shots; the overlay pushes the thread through the hoisted onOpenPostChat.
        sendMessageActionOf = { post -> viewModel.sendMessageActionFor(post.id, selfUserId) },
        openChat = openChat,
        chatMessage = chatMessage,
        onOpenChat = onOpenPostChat,
        onChatOpened = viewModel::onChatOpened,
        onChatMessageShown = viewModel::onChatMessageShown,
        deleteActionOf = { post -> viewModel.deleteActionFor(post.id, selfUserId) },
        deleteTarget = deleteTarget,
        deleteFailed = deleteFailed,
        onDeleteConfirm = viewModel::onDeleteConfirmed,
        onDeleteDismiss = viewModel::onDeleteDialogDismissed,
        onDeleteMessageShown = viewModel::onDeleteMessageShown,
    )

    // The Free like-cap dialog (mobile-cap-upsell-dialog, frame 18) — same one-shot wiring as Nearby;
    // the Premium CTA dismisses AND pushes PaywallRoute(LIKE_CAP) via the host (mobile-paywall-screen #235).
    likeCapRetryAfterSeconds?.let { retryAfterSeconds ->
        DailyCapUpsellDialog(
            retryAfterSeconds = retryAfterSeconds,
            body = { countdown -> stringResource(Res.string.post_detail_likes_cap_upsell, countdown) },
            onDismiss = viewModel::onLikeCapDialogDismissed,
            // mobile-paywall-screen (#235): dismiss the dialog AND push PaywallRoute(LIKE_CAP) via the host.
            onActivatePremium = {
                viewModel.onLikeCapDialogDismissed()
                onActivatePremium(PaywallEntry.LIKE_CAP)
            },
        )
    }
}

/**
 * Inset-free stateless render of the Global surface: a `PullToRefreshBox` filling the space under the
 * shell's padding (NO `Scaffold`, NO `TopAppBar`). It shows one of the six states; every non-`Content`
 * state is rendered inside a scrollable tagged [GLOBAL_TIMELINE_LIST_TAG] so the pull-to-refresh gesture
 * is recognized from each. [isRefreshing] drives only the pull-to-refresh indicator (kept separate from
 * the initial-load skeleton so the two never overlap).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GlobalTimelineContent(
    uiState: GlobalTimelineUiState,
    isRefreshing: Boolean,
    isLoadingMore: Boolean,
    loadMoreError: Boolean,
    onLoadMore: () -> Unit,
    onRetryLoadMore: () -> Unit,
    onRefresh: () -> Unit,
    onRetry: () -> Unit,
    onReadCapUpsell: () -> Unit,
    onOpenPost: (GlobalTimelinePost) -> Unit,
    onToggleLike: (GlobalTimelinePost) -> Unit,
    onReplyShortcut: (GlobalTimelinePost) -> Unit,
    onOpenProfile: (GlobalTimelinePost) -> Unit,
    reportActionOf: (GlobalTimelinePost) -> (() -> Unit)?,
    reportingPostId: String?,
    reportMessage: TimelineReportMessage?,
    onReportSubmit: (ReportReasonCategory, String?) -> Unit,
    onReportDismiss: () -> Unit,
    onReportMessageShown: () -> Unit,
    blockActionOf: (GlobalTimelinePost) -> (() -> Unit)?,
    blockTarget: TimelineBlockTarget?,
    blockMessage: TimelineBlockMessage?,
    onBlockConfirm: () -> Unit,
    onBlockDismiss: () -> Unit,
    onBlockMessageShown: () -> Unit,
    sendMessageActionOf: (GlobalTimelinePost) -> (() -> Unit)?,
    openChat: PostChatTarget?,
    chatMessage: TimelineChatMessage?,
    onOpenChat: (PostChatTarget) -> Unit,
    onChatOpened: () -> Unit,
    onChatMessageShown: () -> Unit,
    deleteActionOf: (GlobalTimelinePost) -> (() -> Unit)?,
    deleteTarget: String?,
    deleteFailed: Boolean,
    onDeleteConfirm: () -> Unit,
    onDeleteDismiss: () -> Unit,
    onDeleteMessageShown: () -> Unit,
) {
    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize(),
    ) {
        // mobile-admob-ads-foundation — shared ad controller (config fetch + UMP gate once/session) → the
        // placement frequency (null = no ads) + native-ad slot.
        val timelineAds = rememberTimelineAds()
        when (uiState) {
            // Loading AND Empty both render the loading skeleton (Global is effectively never empty —
            // spec § "Screen state mapping": Empty reuses the timeline_loading skeleton).
            GlobalTimelineUiState.Loading, GlobalTimelineUiState.Empty ->
                ListLoadingState(
                    message = stringResource(Res.string.timeline_loading),
                    testTag = GLOBAL_TIMELINE_LIST_TAG,
                    showSkeleton = true,
                )
            // The Free read cap (Free-only, so never a Premium reader): copy + "Aktifkan Premium" → TIMELINE_CAP.
            GlobalTimelineUiState.HardLimit ->
                HardLimitState(onActivatePremium = onReadCapUpsell, onRetry = onRetry, testTag = GLOBAL_TIMELINE_LIST_TAG)
            GlobalTimelineUiState.Error -> ListErrorState(onRetry = onRetry, testTag = GLOBAL_TIMELINE_LIST_TAG)
            // Terminal 401 → neutral redirect placeholder: the redirect copy with NO retry control and
            // NOT signin_error_network (the SessionInvalidator re-route whisks the user to SignInScreen).
            GlobalTimelineUiState.SessionRedirect ->
                ListCenteredMessageState(
                    message = stringResource(Res.string.timeline_session_redirect),
                    testTag = GLOBAL_TIMELINE_LIST_TAG,
                )
            is GlobalTimelineUiState.Content ->
                PostFeedList(
                    posts = uiState.posts,
                    keyOf = { it.id },
                    cardModelOf = { it.toCardModel() },
                    isLoadingMore = isLoadingMore,
                    loadMoreError = loadMoreError,
                    onLoadMore = onLoadMore,
                    onRetryLoadMore = onRetryLoadMore,
                    onOpenPost = onOpenPost,
                    onToggleLike = onToggleLike,
                    onReplyShortcut = onReplyShortcut,
                    onOpenProfile = onOpenProfile,
                    listTag = GLOBAL_TIMELINE_LIST_TAG,
                    cardTag = GLOBAL_POST_CARD_TAG,
                    adFrequency = timelineAds.frequency,
                    adSlot = { timelineAds.Slot(it) },
                    reportActionOf = reportActionOf,
                    blockActionOf = blockActionOf,
                    sendMessageActionOf = sendMessageActionOf,
                    deleteActionOf = deleteActionOf,
                )
            is GlobalTimelineUiState.SoftLimit ->
                PostFeedList(
                    posts = uiState.posts,
                    keyOf = { it.id },
                    cardModelOf = { it.toCardModel() },
                    isLoadingMore = isLoadingMore,
                    loadMoreError = loadMoreError,
                    onLoadMore = onLoadMore,
                    onRetryLoadMore = onRetryLoadMore,
                    onOpenPost = onOpenPost,
                    onToggleLike = onToggleLike,
                    onReplyShortcut = onReplyShortcut,
                    onOpenProfile = onOpenProfile,
                    listTag = GLOBAL_TIMELINE_LIST_TAG,
                    cardTag = GLOBAL_POST_CARD_TAG,
                    softLimitUpsell = onReadCapUpsell,
                    adFrequency = timelineAds.frequency,
                    adSlot = { timelineAds.Slot(it) },
                    reportActionOf = reportActionOf,
                    blockActionOf = blockActionOf,
                    sendMessageActionOf = sendMessageActionOf,
                    deleteActionOf = deleteActionOf,
                )
        }
        // timeline-card-report-kebab + timeline-card-block-kebab: the shared kebab-action dialogs +
        // ONE one-shot result snackbar (ui/timeline/TimelineActionsOverlay, design D5/D6) — mounted
        // once inside the PullToRefreshBox (a BoxScope) so the snackbar bottom-aligns over the feed.
        TimelineActionsOverlay(
            reportingPostId = reportingPostId,
            reportMessage = reportMessage,
            onSubmit = onReportSubmit,
            onDismiss = onReportDismiss,
            onMessageShown = onReportMessageShown,
            dialogTestTag = GLOBAL_REPORT_DIALOG_TAG,
            blockTarget = blockTarget,
            blockMessage = blockMessage,
            onBlockConfirm = onBlockConfirm,
            onBlockDismiss = onBlockDismiss,
            onBlockMessageShown = onBlockMessageShown,
            blockDialogTestTag = GLOBAL_BLOCK_DIALOG_TAG,
            chatMessage = chatMessage,
            onChatMessageShown = onChatMessageShown,
            openChat = openChat,
            onOpenChat = onOpenChat,
            onChatOpened = onChatOpened,
            modifier = Modifier.align(Alignment.BottomCenter),
            deleteTarget = deleteTarget,
            deleteFailed = deleteFailed,
            onDeleteConfirm = onDeleteConfirm,
            onDeleteDismiss = onDeleteDismiss,
            onDeleteMessageShown = onDeleteMessageShown,
            deleteDialogTestTag = GLOBAL_DELETE_DIALOG_TAG,
        )
    }
}

/** Global → shared-card model: identity + content + city; `distanceM = null` (no spatial filter). */
internal fun GlobalTimelinePost.toCardModel(): PostCardModel =
    PostCardModel(
        id = id,
        authorUsername = authorUsername,
        authorDisplayName = authorDisplayName,
        authorIsPremium = authorIsPremium,
        content = content,
        cityName = cityName,
        distanceM = null,
        createdAt = createdAt,
        likedByViewer = likedByViewer,
        replyCount = replyCount,
        imageUrl = imageUrl,
        editedAt = editedAt,
    )
