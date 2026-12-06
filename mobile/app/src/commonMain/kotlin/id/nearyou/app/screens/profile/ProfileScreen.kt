package id.nearyou.app.screens.profile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.chat.ChatFlow
import id.nearyou.app.data.block.BlockSubmitter
import id.nearyou.app.data.like.LikeFlow
import id.nearyou.app.data.post.PostDeleteRepository
import id.nearyou.app.data.profile.ProfilePostsFlow
import id.nearyou.app.data.report.ReportReasonCategory
import id.nearyou.app.data.report.ReportSubmitter
import id.nearyou.app.followlist.FollowListTab
import id.nearyou.app.profile.ProfileFlow
import id.nearyou.app.profile.UserProfile
import id.nearyou.app.screens.home.PostDetailTarget
import id.nearyou.app.screens.home.toTarget
import id.nearyou.app.screens.routing.PaywallEntry
import id.nearyou.app.screens.timeline.toCardModel
import id.nearyou.app.ui.components.BlockConfirmDialog
import id.nearyou.app.ui.components.DailyCapUpsellDialog
import id.nearyou.app.ui.components.LetterAvatar
import id.nearyou.app.ui.components.ListErrorContent
import id.nearyou.app.ui.components.ListLoadingContent
import id.nearyou.app.ui.components.ListMessageContent
import id.nearyou.app.ui.components.PostFeedList
import id.nearyou.app.ui.components.PremiumBadgeIcon
import id.nearyou.app.ui.components.ReportDialog
import id.nearyou.app.ui.components.groupedCount
import id.nearyou.app.ui.components.localMonthYear
import id.nearyou.app.ui.components.monthShortLabel
import id.nearyou.app.ui.timeline.TimelineActionsOverlay
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.chat_send_blocked
import id.nearyou.resources.generated.resources.cta_close
import id.nearyou.resources.generated.resources.cta_retry
import id.nearyou.resources.generated.resources.ic_action_settings
import id.nearyou.resources.generated.resources.ic_edit
import id.nearyou.resources.generated.resources.ic_more_vert
import id.nearyou.resources.generated.resources.ic_post_location
import id.nearyou.resources.generated.resources.post_card_handle
import id.nearyou.resources.generated.resources.post_card_meta_separator
import id.nearyou.resources.generated.resources.post_detail_likes_cap_upsell
import id.nearyou.resources.generated.resources.profile_action_failed
import id.nearyou.resources.generated.resources.profile_action_user_unavailable
import id.nearyou.resources.generated.resources.profile_actions_menu_description
import id.nearyou.resources.generated.resources.profile_block_action
import id.nearyou.resources.generated.resources.profile_block_rate_limited
import id.nearyou.resources.generated.resources.profile_block_success_toast
import id.nearyou.resources.generated.resources.profile_edit_action
import id.nearyou.resources.generated.resources.profile_follow
import id.nearyou.resources.generated.resources.profile_follow_rate_limited
import id.nearyou.resources.generated.resources.profile_followers_open_cd
import id.nearyou.resources.generated.resources.profile_following_open_cd
import id.nearyou.resources.generated.resources.profile_joined
import id.nearyou.resources.generated.resources.profile_liked_empty
import id.nearyou.resources.generated.resources.profile_not_found
import id.nearyou.resources.generated.resources.profile_posts_empty_other
import id.nearyou.resources.generated.resources.profile_posts_empty_self
import id.nearyou.resources.generated.resources.profile_premium_badge
import id.nearyou.resources.generated.resources.profile_private_body
import id.nearyou.resources.generated.resources.profile_private_title
import id.nearyou.resources.generated.resources.profile_report_action
import id.nearyou.resources.generated.resources.profile_report_duplicate
import id.nearyou.resources.generated.resources.profile_report_rate_limited
import id.nearyou.resources.generated.resources.profile_report_reason_title
import id.nearyou.resources.generated.resources.profile_report_success_toast
import id.nearyou.resources.generated.resources.profile_send_message
import id.nearyou.resources.generated.resources.profile_settings_action
import id.nearyou.resources.generated.resources.profile_stat_followers
import id.nearyou.resources.generated.resources.profile_stat_following
import id.nearyou.resources.generated.resources.profile_stat_posts
import id.nearyou.resources.generated.resources.profile_tab_liked
import id.nearyou.resources.generated.resources.profile_tab_posts
import id.nearyou.resources.generated.resources.profile_unfollow
import id.nearyou.resources.generated.resources.section_profile
import id.nearyou.resources.generated.resources.signin_error_network
import id.nearyou.resources.generated.resources.timeline_loading
import id.nearyou.resources.generated.resources.timeline_session_redirect
import id.nearyou.resources.theme.locationPin
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.getKoin
import org.koin.compose.koinInject

/** Test tags for the profile surface (Robolectric `ProfileScreenTest`). */
const val PROFILE_FOLLOW_TOGGLE_TAG: String = "profileFollowToggle"
const val PROFILE_ACTIONS_MENU_TAG: String = "profileActionsMenu"
const val PROFILE_BLOCK_DIALOG_TAG: String = "profileBlockDialog"
const val PROFILE_REPORT_DIALOG_TAG: String = "profileReportDialog"
const val PROFILE_FOLLOWERS_TAG: String = "profileFollowers"
const val PROFILE_FOLLOWING_TAG: String = "profileFollowing"
const val PROFILE_NOT_FOUND_TAG: String = "profileNotFound"
const val PROFILE_BACK_TAG: String = "profileBack"
const val PROFILE_SEND_MESSAGE_TAG: String = "profileSendMessage"

/** Test tag on the self-profile settings gear (`ProfileScreenTest` + `AppShellScreenTest`). */
const val PROFILE_SETTINGS_TAG: String = "profileSettings"

/** Test tag on the self-profile "Edit Profil" button (`profile-edit`, mockup frame 3). */
const val PROFILE_EDIT_TAG: String = "profileEdit"

/** profile-post-tabs test tags: the one scrolling list, its cards, the tabs, the state item and the header. */
const val PROFILE_POSTS_LIST_TAG: String = "profilePostsList"
const val PROFILE_POST_CARD_TAG: String = "profilePostCard"
const val PROFILE_TAB_POSTS_TAG: String = "profileTabPosts"
const val PROFILE_TAB_LIKED_TAG: String = "profileTabLiked"
const val PROFILE_POSTS_STATE_TAG: String = "profilePostsState"
const val PROFILE_STAT_POSTS_TAG: String = "profileStatPosts"
const val PROFILE_LOCATION_ICON_TAG: String = "profileLocationIcon"
const val PROFILE_JOINED_TAG: String = "profileJoined"
const val PROFILE_POST_REPORT_DIALOG_TAG: String = "profilePostReportDialog"
const val PROFILE_POST_BLOCK_DIALOG_TAG: String = "profilePostBlockDialog"
const val PROFILE_POST_DELETE_DIALOG_TAG: String = "profilePostDeleteDialog"

/**
 * The profile surface (`mobile-profile`). Renders a user from `GET /api/v1/users/{id}` via a
 * `viewModel { }`-scoped [ProfileViewModel]. Two modes (design D1):
 *  - **other-user overlay** ([onBack] non-null) — a root-stack `ProfileRoute` overlay owning its own
 *    `Scaffold` + back `TopAppBar` + `SnackbarHost`; shows the follow toggle, "Kirim pesan", and the
 *    Blokir/Laporkan kebab when the loaded profile's `isSelf` is false.
 *  - **self section** ([onBack] null, [targetUserId] null) — rendered inset-free in the shell's Profil
 *    section (no own `Scaffold`/`TopAppBar`); the loaded `isSelf = true` profile shows no follow/block/
 *    report actions, but DOES carry an in-body header (the `NotificationsScreen` idiom) with a trailing
 *    settings gear that invokes [onSettings] — the Settings surface's entry point (mockup frame 3; #288).
 *
 * One-shot events: [ProfileUiState.message] → a snackbar (overlay only — the self read raises none);
 * [ProfileUiState.navigateBack] (block success) → [onBack] then cleared; [ProfileUiState.openChat]
 * ("Kirim pesan" resolved) → [onOpenChatThread] with the snapshotted display identity, then cleared (the host
 * pushes `ChatThreadRoute`). The target `userId` is the route resource key, never rendered.
 * [onSettings] is self-section-only (defaulted no-op so the other-user route need not pass it), as is
 * [onEditProfile] (`profile-edit`: the self profile's full-width "Edit Profil" button → `EditProfileRoute`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(
    targetUserId: String?,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onSettings: () -> Unit = {},
    onEditProfile: () -> Unit = {},
    onOpenFollowList: (userId: String, tab: FollowListTab) -> Unit = { _, _ -> },
    onOpenChatThread: (conversationId: String, partnerUsername: String, partnerDisplayName: String, partnerIsPremium: Boolean) -> Unit =
        { _, _, _, _ -> },
    // profile-post-tabs: the profile lists' card taps, reply shortcut, identity tap and like-cap paywall.
    onOpenPost: (PostDetailTarget) -> Unit = {},
    onOpenPostReply: (PostDetailTarget) -> Unit = {},
    onOpenProfile: (authorUserId: String) -> Unit = {},
    onActivatePremium: (PaywallEntry) -> Unit = {},
) {
    val flow = koinInject<ProfileFlow>()
    val selfUserIdProvider = koinInject<SelfUserIdProvider>()
    // profile-send-message: fail-safe resolution (the TimelineAds getOrNull idiom) — a screen test not
    // exercising "Kirim pesan" binds no ChatFlow; the action is then simply absent. Production binds it.
    val koin = getKoin()
    val chatFlow = remember(koin) { koin.getOrNull<ChatFlow>() }
    val viewModel = viewModel { ProfileViewModel(flow, selfUserIdProvider, targetUserId, chatFlow) }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val onSendMessage: (() -> Unit)? = if (chatFlow != null) viewModel::onSendMessage else null
    val postsCallbacks =
        remember(onOpenPost, onOpenPostReply, onOpenProfile, onActivatePremium) {
            ProfilePostsCallbacks(onOpenPost, onOpenPostReply, onOpenProfile, onActivatePremium)
        }

    // Re-read on every resume (a return from Settings after a username change, a section switch, a
    // foreground return) — the VM no-ops the first resume while its init load is in flight (#498).
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }

    // One-shot navigate-back after a successful block (other-user overlay only).
    LaunchedEffect(uiState.navigateBack) {
        if (uiState.navigateBack) {
            onBack?.invoke()
            viewModel.onNavigatedBack()
        }
    }
    // One-shot open-chat after create-or-return resolved → the host pushes ChatThreadRoute with the
    // snapshotted display identity (the route carries no user UUID).
    LaunchedEffect(uiState.openChat) {
        val target = uiState.openChat ?: return@LaunchedEffect
        onOpenChatThread(target.conversationId, target.partnerUsername, target.partnerDisplayName, target.partnerIsPremium)
        viewModel.onChatOpened()
    }
    // One-shot message → snackbar. messageText resolves the enum to a string; null → nothing.
    val message = uiState.message
    val messageText = message?.let { stringResource(it.resource(), *it.formatArgs()) }
    LaunchedEffect(message) {
        if (messageText != null) {
            snackbarHostState.showSnackbar(messageText)
            viewModel.onMessageShown()
        }
    }

    if (onBack != null) {
        // Other-user overlay: own chrome (back bar + snackbar host).
        Scaffold(
            modifier = modifier,
            topBar = {
                TopAppBar(
                    title = { Text(text = stringResource(Res.string.section_profile)) },
                    navigationIcon = {
                        TextButton(onClick = onBack, modifier = Modifier.testTag(PROFILE_BACK_TAG)) {
                            Text(text = stringResource(Res.string.cta_close))
                        }
                    },
                )
            },
            snackbarHost = { SnackbarHost(snackbarHostState) },
        ) { padding ->
            ProfileBody(
                uiState = uiState,
                settledFollowedByViewer = viewModel.settledFollowedByViewer,
                onRefreshProfile = viewModel::refresh,
                onToggleFollow = viewModel::onToggleFollow,
                onSendMessage = onSendMessage,
                onBlockConfirmed = viewModel::onBlockConfirmed,
                onReportSubmitted = viewModel::onReportSubmitted,
                onRetry = viewModel::retry,
                onOpenFollowList = onOpenFollowList,
                onEditProfile = onEditProfile,
                posts = postsCallbacks,
                modifier = Modifier.fillMaxSize().padding(padding),
            )
        }
    } else {
        // Self section: inset-free body under the shell's Scaffold, which already applies + consumes the
        // window insets (mobile-design-system single-Scaffold contract) — so NO own Scaffold/TopAppBar
        // and NO statusBarsPadding here (that would double-pad below the status bar). The section's chrome
        // is an in-body header row (the NotificationsScreen idiom): the "Profil" title + the settings gear
        // (mockup frame 3; #288). The body fills the remaining height (weight) so its inner scroll works.
        Column(modifier = modifier.fillMaxSize()) {
            SelfProfileHeader(onSettings = onSettings)
            ProfileBody(
                uiState = uiState,
                settledFollowedByViewer = viewModel.settledFollowedByViewer,
                onRefreshProfile = viewModel::refresh,
                onToggleFollow = viewModel::onToggleFollow,
                onSendMessage = onSendMessage,
                onBlockConfirmed = viewModel::onBlockConfirmed,
                onReportSubmitted = viewModel::onReportSubmitted,
                onRetry = viewModel::retry,
                onOpenFollowList = onOpenFollowList,
                onEditProfile = onEditProfile,
                posts = postsCallbacks,
                modifier = Modifier.fillMaxWidth().weight(1f),
            )
        }
    }
}

/**
 * The self-profile section's in-body header (mockup frame 3 "Profil — profil sendiri"): the section title
 * + a trailing settings gear. The self section declares NO own `Scaffold`/`TopAppBar` (the shell owns the
 * single Scaffold — mobile-design-system § single Scaffold), so this is a plain header `Row`, mirroring
 * `NotificationsScreen`'s in-body header. The gear is the Settings surface's only entry point (#288):
 * tapping it invokes [onSettings], which `AppShellScreen` wires to a `SettingsRoute` push.
 */
@Composable
private fun SelfProfileHeader(onSettings: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(Res.string.section_profile),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onSettings, modifier = Modifier.testTag(PROFILE_SETTINGS_TAG)) {
            Icon(
                painter = painterResource(Res.drawable.ic_action_settings),
                contentDescription = stringResource(Res.string.profile_settings_action),
            )
        }
    }
}

@Composable
private fun ProfileBody(
    uiState: ProfileUiState,
    settledFollowedByViewer: StateFlow<Boolean?>,
    onRefreshProfile: () -> Unit,
    onToggleFollow: () -> Unit,
    onSendMessage: (() -> Unit)?,
    onBlockConfirmed: () -> Unit,
    onReportSubmitted: (ReportReasonCategory, String?) -> Unit,
    onRetry: () -> Unit,
    onOpenFollowList: (userId: String, tab: FollowListTab) -> Unit,
    onEditProfile: () -> Unit,
    posts: ProfilePostsCallbacks,
    modifier: Modifier = Modifier,
) {
    when (val phase = uiState.phase) {
        // A loading / not-found / error profile renders the shipped centered phase with no tabs: the lists load
        // only once the profile itself has loaded (mobile-profile-post-tabs).
        ProfilePhase.Loading -> Box(modifier, contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        ProfilePhase.NotFound ->
            Box(modifier, contentAlignment = Alignment.Center) {
                CenteredMessage(stringResource(Res.string.profile_not_found), Modifier.testTag(PROFILE_NOT_FOUND_TAG))
            }
        ProfilePhase.Error -> Box(modifier, contentAlignment = Alignment.Center) { ErrorRetry(onRetry) }
        is ProfilePhase.Content ->
            ProfileLoaded(
                profile = phase.profile,
                header = { headerModifier, onBlock, onReport ->
                    ProfileHeader(
                        profile = phase.profile,
                        followedByViewer = uiState.followedByViewer,
                        isFollowInFlight = uiState.isFollowInFlight,
                        onToggleFollow = onToggleFollow,
                        isOpeningChat = uiState.isOpeningChat,
                        onSendMessage = onSendMessage,
                        onBlock = onBlock,
                        onReport = onReport,
                        onOpenFollowList = onOpenFollowList,
                        onEditProfile = onEditProfile,
                        modifier = headerModifier,
                    )
                },
                settledFollowedByViewer = settledFollowedByViewer,
                onRefreshProfile = onRefreshProfile,
                onBlockConfirmed = onBlockConfirmed,
                onReportSubmitted = onReportSubmitted,
                callbacks = posts,
                modifier = modifier,
            )
    }
}

/** The hoisted post navigation of the profile lists (`mobile-profile-post-tabs`), threaded from the host. */
internal class ProfilePostsCallbacks(
    val onOpenPost: (PostDetailTarget) -> Unit,
    val onOpenPostReply: (PostDetailTarget) -> Unit,
    val onOpenProfile: (authorUserId: String) -> Unit,
    val onActivatePremium: (PaywallEntry) -> Unit,
)

/**
 * A loaded profile (`mobile-profile-post-tabs`): ONE scrolling list — the frame-3 header, the self-only
 * Postingan / Disukai tab row and the selected tab's state, all passed through the shared [PostFeedList] header
 * slot, then that tab's cards. Each tab is its own [ProfilePostsViewModel] keyed in the hosting entry's store
 * (docs/11 § 2.2); Disukai is created only on its first selection, and each tab keeps its loaded list across
 * switches. Pull re-reads the header and reloads the selected list; `ON_RESUME` silently refreshes the selected
 * list (the VM skips it while a read is in flight or after paging).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProfileLoaded(
    profile: UserProfile,
    header: @Composable (modifier: Modifier, onBlock: () -> Unit, onReport: () -> Unit) -> Unit,
    settledFollowedByViewer: StateFlow<Boolean?>,
    onRefreshProfile: () -> Unit,
    onBlockConfirmed: () -> Unit,
    onReportSubmitted: (ReportReasonCategory, String?) -> Unit,
    callbacks: ProfilePostsCallbacks,
    modifier: Modifier = Modifier,
) {
    val flow = koinInject<ProfilePostsFlow>()
    val likeFlow = koinInject<LikeFlow>()
    val reportSubmitter = koinInject<ReportSubmitter>()
    val selfUserIdProvider = koinInject<SelfUserIdProvider>()
    val blockSubmitter = koinInject<BlockSubmitter>()
    val postDeleteRepository = koinInject<PostDeleteRepository>()

    var selectedTab by rememberSaveable { mutableStateOf(TAB_POSTS) }
    var likedOpened by rememberSaveable { mutableStateOf(false) }

    val postsViewModel =
        viewModel(key = "profilePosts:${profile.userId}") {
            ProfilePostsViewModel(
                ProfilePostsSource.Authored(profile.userId),
                flow,
                likeFlow,
                reportSubmitter,
                selfUserIdProvider,
                blockSubmitter,
                postDeleteRepository,
                // The self list has no follow gate; another user's list re-reads on a SETTLED follow change.
                viewerFollows = if (profile.isSelf) flowOf(null) else settledFollowedByViewer,
            )
        }
    // "Disukai" is self-only (operator decision 2026-12-06) and lazy: never created for another user's profile.
    val likedViewModel =
        if (profile.isSelf && likedOpened) {
            viewModel(key = "profileLiked") {
                ProfilePostsViewModel(
                    ProfilePostsSource.Liked,
                    flow,
                    likeFlow,
                    reportSubmitter,
                    selfUserIdProvider,
                    blockSubmitter,
                    postDeleteRepository,
                    viewerFollows = flowOf(null),
                )
            }
        } else {
            null
        }
    val listViewModel = if (selectedTab == TAB_LIKED && likedViewModel != null) likedViewModel else postsViewModel
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { listViewModel.refresh() }

    var showBlockDialog by remember { mutableStateOf(false) }
    var showReportDialog by remember { mutableStateOf(false) }

    ProfilePostsList(
        viewModel = listViewModel,
        emptyCopy =
            when {
                listViewModel === likedViewModel -> Res.string.profile_liked_empty
                profile.isSelf -> Res.string.profile_posts_empty_self
                else -> Res.string.profile_posts_empty_other
            },
        profileUserId = profile.userId,
        onRefresh = {
            onRefreshProfile()
            listViewModel.reload()
        },
        header = {
            item(key = "profileHeader", contentType = "profileHeader") {
                header(Modifier.fillMaxWidth(), { showBlockDialog = true }, { showReportDialog = true })
            }
            if (profile.isSelf) {
                item(key = "profileTabs", contentType = "profileTabs") {
                    ProfileTabs(
                        selected = selectedTab,
                        onSelect = { tab ->
                            if (tab == TAB_LIKED) likedOpened = true
                            selectedTab = tab
                        },
                    )
                }
            }
        },
        callbacks = callbacks,
        modifier = modifier,
    )

    // The profile's own block / report dialogs live outside the list, so scrolling the header away never
    // drops an open dialog's state.
    if (showBlockDialog) {
        // The shared ui/components dialog (mobile-block-from-content D3).
        BlockConfirmDialog(
            username = profile.username,
            onConfirm = {
                showBlockDialog = false
                onBlockConfirmed()
            },
            onDismiss = { showBlockDialog = false },
            testTag = PROFILE_BLOCK_DIALOG_TAG,
        )
    }
    if (showReportDialog) {
        ReportDialog(
            title = Res.string.profile_report_reason_title,
            testTag = PROFILE_REPORT_DIALOG_TAG,
            onSubmit = { category, note ->
                showReportDialog = false
                onReportSubmitted(category, note)
            },
            onDismiss = { showReportDialog = false },
        )
    }
}

private const val TAB_POSTS = 0
private const val TAB_LIKED = 1

@Composable
private fun ProfileTabs(
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    SecondaryTabRow(selectedTabIndex = selected) {
        Tab(
            selected = selected == TAB_POSTS,
            onClick = { onSelect(TAB_POSTS) },
            text = { Text(stringResource(Res.string.profile_tab_posts)) },
            modifier = Modifier.testTag(PROFILE_TAB_POSTS_TAG),
        )
        Tab(
            selected = selected == TAB_LIKED,
            onClick = { onSelect(TAB_LIKED) },
            text = { Text(stringResource(Res.string.profile_tab_liked)) },
            modifier = Modifier.testTag(PROFILE_TAB_LIKED_TAG),
        )
    }
}

/**
 * One profile list in its `PullToRefreshBox`: the header items ([header]), then the state body item for a
 * non-`Content` state (the list-state kit's in-list bodies, docs/11 § 2.1) or the cards, the shared
 * [TimelineActionsOverlay] for the card kebab actions, and the Free like-cap dialog. The card kebabs follow the
 * surface matrix in [ProfilePostsViewModel]; an identity tap on the shown profile's own card is a no-op.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProfilePostsList(
    viewModel: ProfilePostsViewModel,
    emptyCopy: StringResource,
    profileUserId: String,
    onRefresh: () -> Unit,
    header: LazyListScope.() -> Unit,
    callbacks: ProfilePostsCallbacks,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    val isLoadingMore by viewModel.isLoadingMore.collectAsStateWithLifecycle()
    val loadMoreError by viewModel.loadMoreError.collectAsStateWithLifecycle()
    val likeCapRetryAfterSeconds by viewModel.likeCapRetryAfterSeconds.collectAsStateWithLifecycle()
    val selfUserId by viewModel.selfUserId.collectAsStateWithLifecycle()
    val reportingPostId by viewModel.reportingPostId.collectAsStateWithLifecycle()
    val reportMessage by viewModel.reportMessage.collectAsStateWithLifecycle()
    val blockTarget by viewModel.blockTarget.collectAsStateWithLifecycle()
    val blockMessage by viewModel.blockMessage.collectAsStateWithLifecycle()
    val deleteTarget by viewModel.deleteTarget.collectAsStateWithLifecycle()
    val deleteFailed by viewModel.deleteFailed.collectAsStateWithLifecycle()

    PullToRefreshBox(isRefreshing = isRefreshing, onRefresh = onRefresh, modifier = modifier.fillMaxSize()) {
        val state = uiState
        PostFeedList(
            posts = (state as? ProfilePostsUiState.Content)?.posts.orEmpty(),
            keyOf = { it.id },
            cardModelOf = { it.toCardModel() },
            isLoadingMore = isLoadingMore,
            loadMoreError = loadMoreError,
            onLoadMore = viewModel::onLoadMore,
            onRetryLoadMore = viewModel::onRetryLoadMore,
            onOpenPost = { post -> callbacks.onOpenPost(post.toTarget()) },
            onToggleLike = { post -> viewModel.toggleLike(post.id, post.likedByViewer) },
            onReplyShortcut = { post -> callbacks.onOpenPostReply(post.toTarget()) },
            onOpenProfile = { post ->
                viewModel.authorUserIdForPost(post.id)?.takeIf { it != profileUserId }?.let(callbacks.onOpenProfile)
            },
            listTag = PROFILE_POSTS_LIST_TAG,
            cardTag = PROFILE_POST_CARD_TAG,
            reportActionOf = { post -> viewModel.reportActionFor(post.id, selfUserId) },
            blockActionOf = { post -> viewModel.blockActionFor(post.id, selfUserId) },
            deleteActionOf = { post -> viewModel.deleteActionFor(post.id, selfUserId) },
            header = {
                header()
                if (state !is ProfilePostsUiState.Content) {
                    item(key = "profileListState", contentType = "profileListState") {
                        ProfileListState(state = state, emptyCopy = emptyCopy, onRetry = viewModel::reload)
                    }
                }
            },
        )
        TimelineActionsOverlay(
            reportingPostId = reportingPostId,
            reportMessage = reportMessage,
            onSubmit = viewModel::onReportSubmitted,
            onDismiss = viewModel::onReportDialogDismissed,
            onMessageShown = viewModel::onReportMessageShown,
            dialogTestTag = PROFILE_POST_REPORT_DIALOG_TAG,
            blockTarget = blockTarget,
            blockMessage = blockMessage,
            onBlockConfirm = viewModel::onBlockConfirmed,
            onBlockDismiss = viewModel::onBlockDialogDismissed,
            onBlockMessageShown = viewModel::onBlockMessageShown,
            blockDialogTestTag = PROFILE_POST_BLOCK_DIALOG_TAG,
            modifier = Modifier.align(Alignment.BottomCenter),
            deleteTarget = deleteTarget,
            deleteFailed = deleteFailed,
            onDeleteConfirm = viewModel::onDeleteConfirmed,
            onDeleteDismiss = viewModel::onDeleteDialogDismissed,
            onDeleteMessageShown = viewModel::onDeleteMessageShown,
            deleteDialogTestTag = PROFILE_POST_DELETE_DIALOG_TAG,
        )
    }

    // The Free like-cap dialog (mobile-cap-upsell-dialog), the feeds' wiring: the Premium CTA dismisses AND opens
    // the paywall as LIKE_CAP through the host.
    likeCapRetryAfterSeconds?.let { retryAfterSeconds ->
        DailyCapUpsellDialog(
            retryAfterSeconds = retryAfterSeconds,
            body = { countdown -> stringResource(Res.string.post_detail_likes_cap_upsell, countdown) },
            onDismiss = viewModel::onLikeCapDialogDismissed,
            onActivatePremium = {
                viewModel.onLikeCapDialogDismissed()
                callbacks.onActivatePremium(PaywallEntry.LIKE_CAP)
            },
        )
    }
}

/** A non-`Content` list state below the header, via the list-state kit's in-list bodies. */
@Composable
private fun ProfileListState(
    state: ProfilePostsUiState,
    emptyCopy: StringResource,
    onRetry: () -> Unit,
) {
    Box(
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp).testTag(PROFILE_POSTS_STATE_TAG),
        contentAlignment = Alignment.TopCenter,
    ) {
        when (state) {
            ProfilePostsUiState.Loading ->
                ListLoadingContent(message = stringResource(Res.string.timeline_loading), showSkeleton = true)
            ProfilePostsUiState.Empty -> ListMessageContent(message = stringResource(emptyCopy))
            ProfilePostsUiState.Private ->
                ListMessageContent(
                    title = stringResource(Res.string.profile_private_title),
                    message = stringResource(Res.string.profile_private_body),
                )
            ProfilePostsUiState.NotFound -> ListMessageContent(message = stringResource(Res.string.profile_not_found))
            ProfilePostsUiState.Error -> ListErrorContent(onRetry = onRetry)
            ProfilePostsUiState.SessionRedirect ->
                ListMessageContent(message = stringResource(Res.string.timeline_session_redirect))
            is ProfilePostsUiState.Content -> Unit
        }
    }
}

/**
 * The frame-3 profile header (`mobile-profile-post-tabs` D7): the 84 dp avatar beside the name (+ the Premium
 * badge) and handle; the bio; the location · "Gabung {Mon} {yyyy}" row (the city part hidden when the server
 * omits it, the join part when `joinedAt` is absent or unparseable); the Postingan / Pengikut / Mengikuti stat
 * row (followers / following tappable → the member lists); then the self "Edit Profil" button or the other-user
 * follow / message / kebab row.
 */
@Composable
private fun ProfileHeader(
    profile: UserProfile,
    followedByViewer: Boolean,
    isFollowInFlight: Boolean,
    onToggleFollow: () -> Unit,
    isOpeningChat: Boolean,
    onSendMessage: (() -> Unit)?,
    onBlock: () -> Unit,
    onReport: () -> Unit,
    onOpenFollowList: (userId: String, tab: FollowListTab) -> Unit,
    onEditProfile: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, top = 16.dp, end = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LetterAvatar(displayName = profile.displayName, username = profile.username, modifier = Modifier.size(84.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = profile.displayName,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (profile.isPremium) {
                        PremiumBadgeIcon(size = 20.dp)
                        Text(
                            text = stringResource(Res.string.profile_premium_badge),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Text(
                    text = stringResource(Res.string.post_card_handle, profile.username),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        if (!profile.bio.isNullOrEmpty()) {
            Text(
                text = profile.bio,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, top = 14.dp, end = 20.dp),
            )
        }
        LocationJoinedRow(
            city = profile.locationCity,
            joinedAt = profile.joinedAt,
            modifier = Modifier.padding(start = 20.dp, top = 8.dp, end = 20.dp),
        )
        // The counts are a read snapshot of public aggregates, never mutated locally; only navigation is emitted
        // (mobile-follow-lists design D3). Postingan is not tappable.
        val followersOpenCd = stringResource(Res.string.profile_followers_open_cd)
        val followingOpenCd = stringResource(Res.string.profile_following_open_cd)
        Row(modifier = Modifier.fillMaxWidth().padding(start = 20.dp, top = 18.dp, end = 20.dp)) {
            ProfileStat(
                count = profile.postCount.toLong(),
                label = stringResource(Res.string.profile_stat_posts),
                modifier = Modifier.weight(1f).testTag(PROFILE_STAT_POSTS_TAG),
            )
            ProfileStat(
                count = profile.followerCount.toLong(),
                label = stringResource(Res.string.profile_stat_followers),
                modifier =
                    Modifier
                        .weight(1f)
                        .testTag(PROFILE_FOLLOWERS_TAG)
                        .clickable { onOpenFollowList(profile.userId, FollowListTab.Followers) }
                        .semantics(mergeDescendants = true) { contentDescription = followersOpenCd },
            )
            ProfileStat(
                count = profile.followingCount.toLong(),
                label = stringResource(Res.string.profile_stat_following),
                modifier =
                    Modifier
                        .weight(1f)
                        .testTag(PROFILE_FOLLOWING_TAG)
                        .clickable { onOpenFollowList(profile.userId, FollowListTab.Following) }
                        .semantics(mergeDescendants = true) { contentDescription = followingOpenCd },
            )
        }
        val actionsModifier = Modifier.fillMaxWidth().padding(start = 20.dp, top = 16.dp, end = 20.dp, bottom = 8.dp)
        // profile-edit (mockup frame 3): the self profile's full-width tonal "Edit Profil" button. Self only — the
        // endpoint's isSelf is authoritative.
        if (profile.isSelf) {
            FilledTonalButton(onClick = onEditProfile, modifier = actionsModifier.testTag(PROFILE_EDIT_TAG)) {
                Icon(
                    painter = painterResource(Res.drawable.ic_edit),
                    contentDescription = null,
                    modifier = Modifier.size(ButtonDefaults.IconSize),
                )
                Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                Text(text = stringResource(Res.string.profile_edit_action))
            }
        } else {
            // Other-user actions. A FlowRow so a large font scale wraps the row instead of squeezing the trailing
            // kebab (the Blokir/Laporkan safety entry).
            FlowRow(
                modifier = actionsModifier,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                FollowButton(followedByViewer, isFollowInFlight, onToggleFollow)
                // "Kirim pesan" (profile-send-message): null when no ChatFlow is bound (test graphs). Disabled
                // while the create-or-return is in flight.
                if (onSendMessage != null) {
                    OutlinedButton(
                        onClick = onSendMessage,
                        enabled = !isOpeningChat,
                        modifier = Modifier.testTag(PROFILE_SEND_MESSAGE_TAG),
                    ) {
                        Text(text = stringResource(Res.string.profile_send_message))
                    }
                }
                ProfileActionsMenu(username = profile.username, onBlock = onBlock, onReport = onReport)
            }
        }
    }
}

/** The pin + city · "Gabung {Mon} {yyyy}" row; renders nothing when both parts are absent. */
@Composable
private fun LocationJoinedRow(
    city: String?,
    joinedAt: String?,
    modifier: Modifier = Modifier,
) {
    val joined = joinedAt?.let(::localMonthYear)
    if (city == null && joined == null) return
    val style = MaterialTheme.typography.bodySmall
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (city != null) {
            Icon(
                painter = painterResource(Res.drawable.ic_post_location),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.locationPin,
                modifier = Modifier.size(15.dp).testTag(PROFILE_LOCATION_ICON_TAG),
            )
            Text(text = city, style = style, color = color)
        }
        if (city != null && joined != null) {
            Text(text = stringResource(Res.string.post_card_meta_separator), style = style, color = color)
        }
        if (joined != null) {
            Text(
                text = stringResource(Res.string.profile_joined, stringResource(monthShortLabel(joined.first)), joined.second),
                style = style,
                color = color,
                modifier = Modifier.testTag(PROFILE_JOINED_TAG),
            )
        }
    }
}

/** One stat column: the grouped count ("1.204") over its label. */
@Composable
private fun ProfileStat(
    count: Long,
    label: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Text(
            text = groupedCount(count),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.ExtraBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

@Composable
private fun FollowButton(
    followedByViewer: Boolean,
    isFollowInFlight: Boolean,
    onToggleFollow: () -> Unit,
) {
    if (followedByViewer) {
        OutlinedButton(
            onClick = onToggleFollow,
            enabled = !isFollowInFlight,
            modifier = Modifier.testTag(PROFILE_FOLLOW_TOGGLE_TAG),
        ) {
            Text(text = stringResource(Res.string.profile_unfollow))
        }
    } else {
        Button(
            onClick = onToggleFollow,
            enabled = !isFollowInFlight,
            modifier = Modifier.testTag(PROFILE_FOLLOW_TOGGLE_TAG),
        ) {
            Text(text = stringResource(Res.string.profile_follow))
        }
    }
}

@Composable
private fun ProfileActionsMenu(
    username: String,
    onBlock: () -> Unit,
    onReport: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.testTag(PROFILE_ACTIONS_MENU_TAG),
        ) {
            Icon(
                painter = painterResource(Res.drawable.ic_more_vert),
                contentDescription = stringResource(Res.string.profile_actions_menu_description),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.profile_block_action, username)) },
                onClick = {
                    expanded = false
                    onBlock()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.profile_report_action)) },
                onClick = {
                    expanded = false
                    onReport()
                },
            )
        }
    }
}

@Composable
private fun CenteredMessage(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = modifier.padding(24.dp),
    )
}

@Composable
private fun ErrorRetry(onRetry: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
        Text(
            text = stringResource(Res.string.signin_error_network),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Button(onClick = onRetry, modifier = Modifier.padding(top = 16.dp)) {
            Text(text = stringResource(Res.string.cta_retry))
        }
    }
}

internal fun ProfileMessage.resource(): StringResource =
    when (this) {
        ProfileMessage.FOLLOW_RATE_LIMITED -> Res.string.profile_follow_rate_limited
        ProfileMessage.TARGET_UNAVAILABLE -> Res.string.profile_action_user_unavailable
        ProfileMessage.BLOCK_SUCCESS -> Res.string.profile_block_success_toast
        ProfileMessage.BLOCK_RATE_LIMITED -> Res.string.profile_block_rate_limited
        ProfileMessage.REPORT_SUCCESS -> Res.string.profile_report_success_toast
        ProfileMessage.REPORT_DUPLICATE -> Res.string.profile_report_duplicate
        ProfileMessage.REPORT_RATE_LIMITED -> Res.string.profile_report_rate_limited
        ProfileMessage.CHAT_BLOCKED -> Res.string.chat_send_blocked
        ProfileMessage.ACTION_FAILED -> Res.string.profile_action_failed
    }

private fun ProfileMessage.formatArgs(): Array<Any> = emptyArray()
