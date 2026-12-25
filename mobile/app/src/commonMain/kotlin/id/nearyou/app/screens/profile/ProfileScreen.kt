package id.nearyou.app.screens.profile

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.chat.ChatFlow
import id.nearyou.app.followlist.FollowListTab
import id.nearyou.app.profile.ProfileFlow
import id.nearyou.app.screens.home.PostDetailTarget
import id.nearyou.app.screens.routing.PaywallEntry
import id.nearyou.app.ui.components.BackNavigationIcon
import id.nearyou.app.ui.components.BlockConfirmDialog
import id.nearyou.app.ui.components.ListCenteredMessageState
import id.nearyou.app.ui.components.ListErrorState
import id.nearyou.app.ui.components.NearYouSnackbarHost
import id.nearyou.app.ui.components.NearYouTopBar
import id.nearyou.app.ui.components.ReportDialog
import id.nearyou.app.ui.components.TopBarTitle
import id.nearyou.app.ui.timeline.PostChatTarget
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.chat_send_blocked
import id.nearyou.resources.generated.resources.ic_nav_profile
import id.nearyou.resources.generated.resources.profile_action_failed
import id.nearyou.resources.generated.resources.profile_action_user_unavailable
import id.nearyou.resources.generated.resources.profile_block_rate_limited
import id.nearyou.resources.generated.resources.profile_block_success_toast
import id.nearyou.resources.generated.resources.profile_follow_rate_limited
import id.nearyou.resources.generated.resources.profile_not_found
import id.nearyou.resources.generated.resources.profile_report_duplicate
import id.nearyou.resources.generated.resources.profile_report_rate_limited
import id.nearyou.resources.generated.resources.profile_report_reason_title
import id.nearyou.resources.generated.resources.profile_report_success_toast
import org.jetbrains.compose.resources.StringResource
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
const val PROFILE_ERROR_TAG: String = "profileError"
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
 *  - **other-user overlay** ([onBack] non-null) — a root-stack `ProfileRoute` overlay with its own `Scaffold`,
 *    back bar and [NearYouSnackbarHost]; when the loaded profile's `isSelf` is false it shows the follow toggle and
 *    "Kirim pesan" beside the avatar, and the Blokir/Laporkan kebab in the bar.
 *  - **self section** ([onBack] null, [targetUserId] null) — rendered inset-free in the shell's Profil section, with
 *    "Edit Profil" and the settings gear beside the avatar ([onSettings], the Settings surface's entry point, #288).
 *    It has no bar until the name has been scrolled away; before the profile is there, a bar with only the gear.
 *
 * The bar shows the name only while the header's name is out of view, so it is never on the screen twice.
 *
 * One-shot events: [ProfileUiState.message] → a snackbar (overlay only — the self read raises none);
 * [ProfileUiState.navigateBack] (block success) → [onBack] then cleared; [ProfileUiState.openChat]
 * ("Kirim pesan" resolved) → [onOpenChatThread] with the snapshotted display identity, then cleared (the host
 * pushes `ChatThreadRoute`). The target `userId` is the route resource key, never rendered.
 * [onSettings] is self-section-only (defaulted no-op so the other-user route need not pass it), as is
 * [onEditProfile] (`profile-edit`: "Edit Profil" → `EditProfileRoute`).
 */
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

    var showBlockDialog by remember { mutableStateOf(false) }
    var showReportDialog by remember { mutableStateOf(false) }
    val profile = (uiState.phase as? ProfilePhase.Content)?.profile
    val listState = rememberLazyListState()
    // The name is in the list's first item, so it is out of view exactly when that item is.
    val nameInBar by remember(listState) { derivedStateOf { listState.firstVisibleItemIndex > 0 } }
    val body: @Composable (Modifier) -> Unit = { bodyModifier ->
        when (val phase = uiState.phase) {
            // A loading / not-found / error profile has no tabs: the lists load only once the profile itself has
            // loaded (mobile-profile-post-tabs).
            ProfilePhase.Loading -> Box(bodyModifier, contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            ProfilePhase.NotFound ->
                ListCenteredMessageState(
                    message = stringResource(Res.string.profile_not_found),
                    testTag = PROFILE_NOT_FOUND_TAG,
                    modifier = bodyModifier,
                    icon = Res.drawable.ic_nav_profile,
                )
            ProfilePhase.Error -> ListErrorState(viewModel::retry, PROFILE_ERROR_TAG, bodyModifier)
            is ProfilePhase.Content ->
                ProfileLoaded(
                    profile = phase.profile,
                    listState = listState,
                    actions = {
                        if (phase.profile.isSelf) {
                            SelfProfileActions(onEditProfile, onSettings.takeIf { onBack == null })
                        } else {
                            OtherProfileActions(uiState, viewModel::onToggleFollow, onSendMessage)
                        }
                    },
                    onOpenFollowList = onOpenFollowList,
                    settledFollowedByViewer = viewModel.settledFollowedByViewer,
                    resumeEpoch = viewModel.resumeEpoch,
                    onRefreshProfile = viewModel::refresh,
                    callbacks = postsCallbacks,
                    modifier = bodyModifier,
                )
        }
    }

    when {
        onBack != null ->
            Scaffold(
                modifier = modifier,
                topBar = {
                    NearYouTopBar(
                        navigationIcon = { BackNavigationIcon(onBack = onBack, modifier = Modifier.testTag(PROFILE_BACK_TAG)) },
                        actions = {
                            if (profile != null && !profile.isSelf) {
                                ProfileActionsMenu(
                                    username = profile.username,
                                    onBlock = { showBlockDialog = true },
                                    onReport = { showReportDialog = true },
                                )
                            }
                        },
                    ) {
                        if (profile != null && nameInBar) TopBarTitle(profile.displayName)
                    }
                },
                snackbarHost = { NearYouSnackbarHost(snackbarHostState) },
            ) { padding ->
                Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                    body(Modifier.fillMaxSize())
                    if (nameInBar) BarLine()
                }
            }
        // The own section is inset-free under the shell's Scaffold (mobile-design-system single-Scaffold contract).
        profile == null ->
            Column(modifier = modifier.fillMaxSize()) {
                NearYouTopBar(actions = { SettingsButton(onSettings) }) {}
                body(Modifier.fillMaxWidth().weight(1f))
            }
        else ->
            Box(modifier = modifier.fillMaxSize()) {
                body(Modifier.fillMaxSize())
                // Over the list: a bar that took space would move the list under the finger when it appears.
                AnimatedVisibility(visible = nameInBar, enter = fadeIn(), exit = fadeOut()) {
                    Column {
                        NearYouTopBar(actions = { SettingsButton(onSettings) }) { TopBarTitle(profile.displayName) }
                        BarLine()
                    }
                }
            }
    }

    if (profile != null && showBlockDialog) {
        BlockConfirmDialog(
            username = profile.username,
            onConfirm = {
                showBlockDialog = false
                viewModel.onBlockConfirmed()
            },
            onDismiss = { showBlockDialog = false },
            testTag = PROFILE_BLOCK_DIALOG_TAG,
        )
    }
    if (showReportDialog) {
        ReportDialog(
            title = Res.string.profile_report_reason_title,
            testTag = PROFILE_REPORT_DIALOG_TAG,
            onSubmit = { reason, note ->
                showReportDialog = false
                viewModel.onReportSubmitted(reason, note)
            },
            onDismiss = { showReportDialog = false },
        )
    }
}

/** The line under a bar that has posts behind it. */
@Composable
private fun BarLine() {
    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest)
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
