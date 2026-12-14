package id.nearyou.app.screens.profile

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.chat.ChatFlow
import id.nearyou.app.data.report.ReportReasonCategory
import id.nearyou.app.followlist.FollowListTab
import id.nearyou.app.profile.ProfileFlow
import id.nearyou.app.screens.home.PostDetailTarget
import id.nearyou.app.screens.routing.PaywallEntry
import id.nearyou.app.ui.components.ListErrorContent
import id.nearyou.app.ui.components.ListMessageContent
import id.nearyou.app.ui.timeline.PostChatTarget
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.chat_send_blocked
import id.nearyou.resources.generated.resources.cta_close
import id.nearyou.resources.generated.resources.ic_action_settings
import id.nearyou.resources.generated.resources.profile_action_failed
import id.nearyou.resources.generated.resources.profile_action_user_unavailable
import id.nearyou.resources.generated.resources.profile_block_rate_limited
import id.nearyou.resources.generated.resources.profile_block_success_toast
import id.nearyou.resources.generated.resources.profile_follow_rate_limited
import id.nearyou.resources.generated.resources.profile_not_found
import id.nearyou.resources.generated.resources.profile_report_duplicate
import id.nearyou.resources.generated.resources.profile_report_rate_limited
import id.nearyou.resources.generated.resources.profile_report_success_toast
import id.nearyou.resources.generated.resources.profile_settings_action
import id.nearyou.resources.generated.resources.section_profile
import kotlinx.coroutines.flow.StateFlow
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
    // mobile-post-card-send-message: a list card's send action resolved a conversation → push the thread.
    onOpenPostChat: (PostChatTarget) -> Unit = {},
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
        remember(onOpenPost, onOpenPostReply, onOpenProfile, onActivatePremium, onOpenPostChat) {
            ProfilePostsCallbacks(onOpenPost, onOpenPostReply, onOpenProfile, onActivatePremium, onOpenPostChat)
        }

    // Re-read on every resume (a return from Settings after a username change, a section switch, a
    // foreground return) — the VM no-ops the first resume while its init load is in flight (#498).
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.onResume() }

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
                resumeEpoch = viewModel.resumeEpoch,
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
                resumeEpoch = viewModel.resumeEpoch,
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
    resumeEpoch: StateFlow<Int>,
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
                ListMessageContent(stringResource(Res.string.profile_not_found), Modifier.testTag(PROFILE_NOT_FOUND_TAG))
            }
        ProfilePhase.Error -> Box(modifier, contentAlignment = Alignment.Center) { ListErrorContent(onRetry) }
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
                resumeEpoch = resumeEpoch,
                onRefreshProfile = onRefreshProfile,
                onBlockConfirmed = onBlockConfirmed,
                onReportSubmitted = onReportSubmitted,
                callbacks = posts,
                modifier = modifier,
            )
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
