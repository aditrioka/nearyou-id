package id.nearyou.app.screens.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import id.nearyou.app.chat.ConversationsFlow
import id.nearyou.app.config.devicePlatform
import id.nearyou.app.followlist.FollowListTab
import id.nearyou.app.notifications.NotificationArrivalSignal
import id.nearyou.app.notifications.NotificationsFlow
import id.nearyou.app.push.FcmRegistrationOutcome
import id.nearyou.app.push.FcmTokenRegistrar
import id.nearyou.app.screens.chat.ConversationListScreen
import id.nearyou.app.screens.chat.ConversationRow
import id.nearyou.app.screens.chat.OpenConversation
import id.nearyou.app.screens.chat.UNREAD_BADGE_MAX
import id.nearyou.app.screens.home.HomeScreen
import id.nearyou.app.screens.home.PostDetailTarget
import id.nearyou.app.screens.notifications.NotificationsScreen
import id.nearyou.app.screens.profile.ProfileScreen
import id.nearyou.app.screens.routing.PaywallEntry
import id.nearyou.app.screens.search.SearchScreen
import id.nearyou.app.ui.components.BarHeight
import id.nearyou.app.ui.components.HidingBars
import id.nearyou.app.ui.components.LocalOpenSectionTaps
import id.nearyou.app.ui.components.LocalTabletWindow
import id.nearyou.app.ui.components.NearYouTopBar
import id.nearyou.app.ui.components.TopBarLogo
import id.nearyou.app.ui.components.feedArea
import id.nearyou.app.ui.components.hidesDownwards
import id.nearyou.app.ui.components.hidesUpwards
import id.nearyou.app.ui.components.rememberHidingBars
import id.nearyou.app.ui.components.sidewaysSwipeIsNoTap
import id.nearyou.app.ui.timeline.PostChatTarget
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.chat_nav_unread_a11y
import id.nearyou.resources.generated.resources.chat_nav_unread_overflow_a11y
import id.nearyou.resources.generated.resources.chat_unread_overflow
import id.nearyou.resources.generated.resources.ic_action_chat
import id.nearyou.resources.generated.resources.ic_action_search
import id.nearyou.resources.generated.resources.ic_chat_bubble
import id.nearyou.resources.generated.resources.ic_nav_home
import id.nearyou.resources.generated.resources.ic_nav_home_filled
import id.nearyou.resources.generated.resources.ic_nav_notifications
import id.nearyou.resources.generated.resources.ic_nav_notifications_filled
import id.nearyou.resources.generated.resources.ic_nav_profile
import id.nearyou.resources.generated.resources.ic_nav_profile_filled
import id.nearyou.resources.generated.resources.ic_nav_search_selected
import id.nearyou.resources.generated.resources.notifications_badge
import id.nearyou.resources.generated.resources.section_chat
import id.nearyou.resources.generated.resources.section_home
import id.nearyou.resources.generated.resources.section_notifications
import id.nearyou.resources.generated.resources.section_profile
import id.nearyou.resources.generated.resources.section_search
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.getKoin
import org.koin.compose.koinInject

private val noPushArrivals: StateFlow<Long> = MutableStateFlow(0L)

/**
 * The authenticated app **section shell** (`mobile-home-tab-host` § "Bottom navigation is a top-level
 * section shell"). A Material 3 `Scaffold` whose `bottomBar` is the [SectionBar] of five top-level
 * sections — **Home / Cari / Notifikasi / Pesan / Profil** — over a body that renders the selected section's content
 * via `when(selectedSection)` (design D3): Home → [HomeScreen] (the feed tab host + composer FAB), Cari →
 * [SearchScreen], Notifikasi → [NotificationsScreen], Pesan → [ConversationListScreen] (chat-bottom-nav-section), Profil → the live self
 * [ProfileScreen] (`mobile-profile`; `targetUserId = null` → the VM resolves the self id from the session; its
 * settings gear invokes [onOpenSettings] → a `SettingsRoute` push, #288).
 *
 * This shell `Scaffold` is the **single inset-owning `Scaffold`** for the authenticated surface
 * (mobile-design-system § "The app shell owns a single Scaffold and window insets" / design D1): the
 * Android entry calls `enableEdgeToEdge()`, the shell `Scaffold` resolves the system-bar insets ONCE
 * ([shellWindowInsets] + the bottom bar), and the body applies
 * `Modifier.consumeWindowInsets(innerPadding)` so the section/feed/timeline composables below — which
 * declare NO `Scaffold` of their own — do not re-apply the inset (the fix for the nested-Scaffold status-bar gap).
 * The logo bar, the feed tabs and the bottom bar hide while a feed is scrolled down ([HidingBars]); opening another
 * section shows them at once.
 *
 * This is the [HomeRoute][id.nearyou.app.screens.routing.HomeRoute] entry (mapped by `appEntryProvider`):
 * its body composes **directly** under the `HomeRoute` `NavEntry` (no intermediate `NavDisplay`), so every
 * `viewModel { }` inside — this shell's own [AppShellViewModel], the Home feeds' VMs, AND the notifications
 * VM — resolves to the `HomeRoute` store and survives **section switches** (and configuration changes)
 * without re-fetch (design D3/D7), exactly as the feed tabs survive tab switches. Two exceptions: the self
 * profile's VM does one silent re-read on each resume, so a returning Profil section is fresh (#498); and the
 * notifications VM reloads its loaded rows when the forwarded unread count changed and exceeds its loaded unread rows
 * (STG-45, `mobile-notifications-list`); the conversation list's VM re-reads silently on each later Pesan entry and on
 * the same count rule with the unread-conversation count (`mobile-chat`, chat-bottom-nav-section).
 * `selectedSection` is a `@Serializable` [Section] in the host's saveable [ShellState] (iOS-safe; default [Section.Home]).
 * There is **no** per-section `NavDisplay` and **no** section-root `NavKey`. On Android, system back on a section
 * other than Home selects Home (section-back-to-home).
 *
 * A section returns as it was left (keep-section-position): its content sits in a `SaveableStateHolder` keyed by
 * the [Section]'s name, which keeps its tab and scroll positions while the section itself is out of the composition. A tap on the
 * item of the open section scrolls the list on screen to its top ([LocalOpenSectionTaps]).
 *
 * The composer FAB stays inside [HomeScreen] (the Home section), so it shows on Home only — never on the
 * other sections. [onOpenComposer], [onOpenPost], and [onOpenPostReply] are forwarded to
 * [HomeScreen] (wired by `appEntryProvider` to root-stack `PostCreationRoute` / `PostDetailRoute` pushes,
 * above the shell, so they overlay the bottom bar). [onOpenPost] absorbs #159's feed-card → post-detail
 * tap through the shell (design D9); [onOpenPostReply] is the cards' reply shortcut
 * (`mobile-inline-post-actions` — the call site pushes with `focusReplyComposer = true`).
 *
 * The Notifikasi nav item carries an unread **badge** sourced from `GET /api/v1/notifications/unread-count`,
 * owned by the shell-scoped [AppShellViewModel] (audit 05-#9 — off this composable, docs/11 §2.2). The VM
 * re-reads the count on construction, on each push arrival ([NotificationArrivalSignal], Android), on each
 * non-first `ON_RESUME` (forwarded here), and when the user leaves the Notifikasi section (a `DisposableEffect`
 * `onDispose`) — `mobile-notifications-live-unread-badge` (#197). Never polled. Shown only when `count > 0`.
 *
 * The Pesan section (chat-bottom-nav-section) renders [ConversationListScreen] as its body; a row tap and the
 * new-message button push over the shell through [onOpenChatThread] and [onNewMessage]. Its nav item carries the number
 * of conversations with unread messages, read by the same VM at the same moments, leaving Pesan instead of Notifikasi.
 */
@Composable
fun AppShellScreen(
    onOpenComposer: () -> Unit,
    // The HomeRoute feed reload key (#173): bumped by `appEntryProvider` on each successful post; forwarded to
    // HomeScreen so the Nearby + Global feeds re-fetch page 1 once on a change.
    feedReloadKey: Int = 0,
    onOpenChatThread: (conversationId: String, partnerUsername: String, partnerDisplayName: String, partnerIsPremium: Boolean) -> Unit =
        { _, _, _, _ -> },
    onOpenPost: (PostDetailTarget) -> Unit = {},
    onOpenPostReply: (PostDetailTarget) -> Unit = {},
    onOpenProfile: (authorUserId: String) -> Unit = {},
    // mobile-post-card-send-message: a Home feed / self-list card's send action resolved a conversation.
    onOpenPostChat: (PostChatTarget) -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenEditProfile: () -> Unit = {},
    onOpenFollowList: (userId: String, tab: FollowListTab) -> Unit = { _, _ -> },
    onActivatePremium: (PaywallEntry) -> Unit = {},
    onOpenAppeal: () -> Unit = {},
    onNewMessage: () -> Unit = {},
    // Whether HomeRoute is the last entry of the root back stack: system back belongs to a pushed screen first.
    isTopEntry: Boolean = true,
    // The thread that stands beside the Pesan section on a wide tablet.
    openConversation: OpenConversation? = null,
) {
    val flow = koinInject<NotificationsFlow>()
    val conversations = koinInject<ConversationsFlow>()
    // Remembered: a shell that fades out after a sign-out keeps the state it was drawn with.
    val hostState = LocalShellState.current
    val shell = remember { hostState } ?: rememberSaveable(saver = ShellState.saver()) { ShellState() }
    val selectedSection = shell.section
    // The side bar takes the place of the bottom bar and the logo bar.
    val tablet = LocalTabletWindow.current
    // A section leaves the composition when another one opens, and its saveable state waits here (keep-section-position).
    // The key is the name: the hash of an enum differs per process, and Android could not restore the state by it.
    val sectionStates = rememberSaveableStateHolder()

    val bars = rememberHidingBars()

    // The unread-count badge state lives in a shell-scoped ViewModel (audit 05-#9) so the count survives
    // rotation + section switches with the HomeRoute store, and no data work launches from this composable
    // (docs/11 §2.2). The shell IS the HomeRoute NavEntry, so this `viewModel { }` scopes to that store. The
    // push-arrival signal is resolved fail-safe (the rememberPremiumConfirmed idiom): a host without the
    // binding (a screen test's own Koin module) gets a never-arriving flow.
    val koin = getKoin()
    val pushArrivals = remember(koin) { koin.getOrNull<NotificationArrivalSignal>()?.arrivals ?: noPushArrivals }
    val shellViewModel = viewModel { AppShellViewModel(flow, conversations, pushArrivals) }
    val shellState by shellViewModel.uiState.collectAsStateWithLifecycle()
    SideEffect { shell.counts.source = shellViewModel }
    // The silent ON_RESUME re-read (docs/11 §2.3): a foreground return or an overlay pop refreshes the badge.
    // The VM skips the first resume (its construction read covers the shell's first composition).
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { shellViewModel.onResumed() }

    // section-back-to-home: Android back on a section does what a tap on Beranda does; on Beranda the system leaves the
    // app. This handler runs before NavDisplay's own (the last one registered wins), so it must be off while a pushed screen
    // slides in over the shell. Off on iOS, where the edge swipe arrives here too.
    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = isTopEntry && selectedSection != Section.Home && devicePlatform == "android",
        onBackCompleted = { shell.section = Section.Home },
    )

    // mobile-fcm-token-registration — the single session-active hook (design D4). The authenticated shell is
    // where every authenticated path converges (cold-start, sign-in, signup), so registering here fires once
    // per authenticated entry, never while unauthenticated (the shell is composed only behind the auth gate),
    // and without coupling AuthRepository to push. Fire-and-forget on the shell's composition scope: the refresh
    // collector re-registers a rotated token for the shell's lifetime (cancelled on sign-out, when the shell
    // leaves composition). registration NEVER delays navigation (the shell is already composed).
    val fcmRegistrar = koinInject<FcmTokenRegistrar>()
    LaunchedEffect(Unit) { fcmRegistrar.observeTokenRefreshes() }
    // Acquires + registers on the first resume, and again on a later one only while there was no token: iOS has none
    // before the notification permission, which the user can give in Settings while the app is in the background.
    val pushScope = rememberCoroutineScope()
    var tokenMissing by remember { mutableStateOf(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (tokenMissing) {
            tokenMissing = false // one registration at a time: another resume can come while it is on its way
            pushScope.launch { tokenMissing = fcmRegistrar.registerCurrentToken() == FcmRegistrationOutcome.NoTokenAvailable }
        }
    }

    Scaffold(
        // Beranda's logo bar; the other sections have their own headers in their bodies.
        topBar = { if (selectedSection == Section.Home && !tablet) HomeBrandTopBar(bars) },
        bottomBar = {
            if (!tablet) {
                SectionBar(
                    selected = selectedSection,
                    onSelect = {
                        if (it == selectedSection) {
                            shell.tapOpenSection()
                        } else {
                            bars.reset()
                            shell.section = it
                        }
                    },
                    bars = bars,
                    // Badge shown only when there are unread notifications (shellState.showBadge ⇔ count > 0).
                    showNotificationBadge = shellState.showBadge,
                    chatUnreadCount = shellState.chatUnreadCount,
                )
            }
        },
        contentWindowInsets = shellWindowInsets,
    ) { padding ->
        // The shell Scaffold applied the system-bar insets once (via `padding`); consume them so the
        // section/feed/timeline content below does NOT re-apply them (design D1 — the nested-Scaffold fix).
        val body = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).sidewaysSwipeIsNoTap()
        Box(modifier = if (selectedSection == Section.Home) body else body.navigationBarsPadding()) {
            CompositionLocalProvider(LocalOpenSectionTaps provides shell.openSectionTaps) {
                sectionStates.SaveableStateProvider(selectedSection.name) {
                    when (selectedSection) {
                        // The Home section's content (HomeScreen) composes directly under the HomeRoute NavEntry
                        // (this shell IS that entry), so the feed viewModel { }s stay HomeRoute-scoped (design D3).
                        // onOpenPost + onOpenPostReply are forwarded so a Home feed-card tap / reply shortcut
                        // pushes PostDetailRoute (#159 + mobile-inline-post-actions, design D9).
                        Section.Home ->
                            HomeScreen(
                                onOpenComposer = onOpenComposer,
                                feedReloadKey = feedReloadKey,
                                onOpenPost = onOpenPost,
                                onOpenPostReply = onOpenPostReply,
                                onOpenProfile = onOpenProfile,
                                onActivatePremium = onActivatePremium,
                                onOpenPostChat = onOpenPostChat,
                                bars = bars,
                            )
                        Section.Cari ->
                            SearchScreen(
                                onOpenPost = onOpenPost,
                                onActivatePremium = { onActivatePremium(PaywallEntry.SEARCH_GATE) },
                                onOpenProfile = onOpenProfile,
                            )
                        Section.Notifikasi -> {
                            // Deep-link tap-through (mobile-notifications-deep-link-targets): forward the shell's
                            // already-hoisted post/profile pushes + a chat-thread push and an appeal-screen push
                            // (appeal_decided, #390) — both wired in appEntryProvider.
                            NotificationsScreen(
                                onOpenPost = onOpenPost,
                                onOpenProfile = onOpenProfile,
                                onOpenChatThread = onOpenChatThread,
                                onOpenAppeal = onOpenAppeal,
                                // STG-45: a changed badge count that names unread rows the list lacks reloads it.
                                unreadCount = shellState.unreadCount,
                            )
                            // Refresh the badge once when leaving Notifikasi (the user likely read some): onDispose fires
                            // when the section body leaves composition and delegates the read to the VM (the data work
                            // runs in viewModelScope, not here — §2.2).
                            DisposableEffect(Unit) {
                                onDispose { shellViewModel.refreshUnreadCount() }
                            }
                        }
                        Section.Pesan -> {
                            ConversationListScreen(
                                onOpenThread = { row: ConversationRow ->
                                    onOpenChatThread(row.conversationId, row.partnerUsername, row.partnerDisplayName, row.partnerIsPremium)
                                },
                                onNewMessage = onNewMessage,
                                // A changed badge count that names unread conversations the list lacks re-reads it (design D6).
                                unreadConversationCount = shellState.chatUnreadCount,
                                openConversation = openConversation,
                            )
                            // Beside the list a conversation is read without leaving Pesan.
                            LaunchedEffect(openConversation) { if (openConversation != null) shellViewModel.refreshChatUnreadCount() }
                            // Leaving Pesan (a section switch, or a thread / "Pesan baru" pushed over the shell) re-reads only
                            // the chat count: the user likely read some.
                            DisposableEffect(Unit) {
                                onDispose { shellViewModel.refreshChatUnreadCount() }
                            }
                        }
                        // The live self profile (mobile-profile): targetUserId = null → the VM resolves the self
                        // id from the session; onBack = null → inset-free section body, no own Scaffold/back bar.
                        // onSettings → the gear pushes SettingsRoute (#288); onOpenFollowList → the tappable
                        // follower/following counts push FollowListRoute (#298); onEditProfile → the "Edit Profil"
                        // button pushes EditProfileRoute (profile-edit). All hoisted to appEntryProvider.
                        Section.Profil ->
                            ProfileScreen(
                                targetUserId = null,
                                onBack = null,
                                onSettings = onOpenSettings,
                                onEditProfile = onOpenEditProfile,
                                onOpenFollowList = onOpenFollowList,
                                // profile-post-tabs: the self lists' card taps / reply shortcut / identity tap / like-cap
                                // paywall reuse the Home feed's root-stack pushes.
                                onOpenPost = onOpenPost,
                                onOpenPostReply = onOpenPostReply,
                                onOpenProfile = onOpenProfile,
                                onActivatePremium = onActivatePremium,
                                onOpenPostChat = onOpenPostChat,
                            )
                    }
                }
            }
        }
    }
}

/** Test tags on the bottom-bar items, which have no visible label. */
const val SHELL_NAV_HOME_TAG: String = "shellNavHome"
const val SHELL_NAV_SEARCH_TAG: String = "shellNavSearch"
const val SHELL_NAV_NOTIFICATIONS_TAG: String = "shellNavNotifications"
const val SHELL_NAV_CHAT_TAG: String = "shellNavChat"
const val SHELL_NAV_PROFILE_TAG: String = "shellNavProfile"

/** Test tag on the Home top bar (signed-in shell and guest home). */
const val SHELL_TOP_APP_BAR_TAG: String = "shellTopAppBar"

/**
 * The insets of the shell's and the guest home's `Scaffold`, without the bottom one: the bottom bar covers that area
 * itself, and on a tablet, which has no bottom bar, the posts of a feed run on behind it ([feedArea]).
 */
internal val shellWindowInsets: WindowInsets
    @Composable get() = ScaffoldDefaults.contentWindowInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)

/**
 * The logo bar of Beranda and of the guest home. It hides with [bars]; the status bar area above it stays, so no post is
 * drawn under the clock.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeBrandTopBar(bars: HidingBars) {
    Box(Modifier.background(MaterialTheme.colorScheme.surface).windowInsetsPadding(TopAppBarDefaults.windowInsets)) {
        NearYouTopBar(
            modifier = Modifier.hidesUpwards(bars::hidden).testTag(SHELL_TOP_APP_BAR_TAG),
            centered = true,
            title = { TopBarLogo() },
        )
    }
}

/**
 * The Beranda / Cari / Notifikasi / Pesan / Profil bottom bar, shared with the guest home (`mobile-guest-browse`, which
 * shows no badge): 48 dp above the system navigation area, icons without visible labels. The Pesan badge carries the
 * [chatUnreadCount] (99+ above 99), the Notifikasi one a dot. Hides with [bars].
 */
@Composable
internal fun SectionBar(
    selected: Section,
    onSelect: (Section) -> Unit,
    bars: HidingBars,
    showNotificationBadge: Boolean = false,
    chatUnreadCount: Int = 0,
) {
    Box(Modifier.hidesDownwards(bars).background(MaterialTheme.colorScheme.surface)) {
        Row(Modifier.windowInsetsPadding(NavigationBarDefaults.windowInsets).fillMaxWidth().height(BarHeight).selectableGroup()) {
            SectionItems(
                selected = selected,
                onSelect = onSelect,
                itemModifier = Modifier.weight(1f).fillMaxHeight(),
                iconSize = 26.dp,
                showNotificationBadge = showNotificationBadge,
                chatUnreadCount = chatUnreadCount,
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest)
    }
}

/** The five items, for the bottom bar and the side bar. */
@Composable
internal fun SectionItems(
    selected: Section,
    onSelect: (Section) -> Unit,
    itemModifier: Modifier,
    iconSize: Dp,
    enabled: Boolean = true,
    showNotificationBadge: Boolean,
    chatUnreadCount: Int,
) {
    val chatOverflow = chatUnreadCount > UNREAD_BADGE_MAX
    SectionItem(
        selected = selected == Section.Home,
        onSelect = { onSelect(Section.Home) },
        name = stringResource(Res.string.section_home),
        icon = Res.drawable.ic_nav_home,
        selectedIcon = Res.drawable.ic_nav_home_filled,
        tag = SHELL_NAV_HOME_TAG,
        modifier = itemModifier,
        iconSize = iconSize,
        enabled = enabled,
    )
    SectionItem(
        selected = selected == Section.Cari,
        onSelect = { onSelect(Section.Cari) },
        name = stringResource(Res.string.section_search),
        icon = Res.drawable.ic_action_search,
        selectedIcon = Res.drawable.ic_nav_search_selected,
        tag = SHELL_NAV_SEARCH_TAG,
        modifier = itemModifier,
        iconSize = iconSize,
        enabled = enabled,
    )
    SectionItem(
        selected = selected == Section.Notifikasi,
        onSelect = { onSelect(Section.Notifikasi) },
        name = stringResource(Res.string.section_notifications),
        icon = Res.drawable.ic_nav_notifications,
        selectedIcon = Res.drawable.ic_nav_notifications_filled,
        badgeDescription = if (showNotificationBadge) stringResource(Res.string.notifications_badge) else null,
        tag = SHELL_NAV_NOTIFICATIONS_TAG,
        modifier = itemModifier,
        iconSize = iconSize,
        enabled = enabled,
    )
    SectionItem(
        selected = selected == Section.Pesan,
        onSelect = { onSelect(Section.Pesan) },
        name = stringResource(Res.string.section_chat),
        icon = Res.drawable.ic_action_chat,
        selectedIcon = Res.drawable.ic_chat_bubble,
        badgeDescription =
            when {
                chatUnreadCount <= 0 -> null
                chatOverflow -> stringResource(Res.string.chat_nav_unread_overflow_a11y)
                else -> stringResource(Res.string.chat_nav_unread_a11y, chatUnreadCount)
            },
        badgeText = if (chatOverflow) stringResource(Res.string.chat_unread_overflow) else chatUnreadCount.toString(),
        tag = SHELL_NAV_CHAT_TAG,
        modifier = itemModifier,
        iconSize = iconSize,
        enabled = enabled,
    )
    SectionItem(
        selected = selected == Section.Profil,
        onSelect = { onSelect(Section.Profil) },
        name = stringResource(Res.string.section_profile),
        icon = Res.drawable.ic_nav_profile,
        selectedIcon = Res.drawable.ic_nav_profile_filled,
        tag = SHELL_NAV_PROFILE_TAG,
        modifier = itemModifier,
        iconSize = iconSize,
        enabled = enabled,
    )
}

/** The bar has the same height at every font size, so its number stops growing where it would no longer fit. */
@Composable
private fun CountBadge(text: String) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.3f))) {
        Badge { Text(text = text) }
    }
}

/**
 * One item of the bottom bar or the side bar. The open section is marked by its glyph and by the selected state, not by color. [name] is
 * what a screen reader says, and [badgeDescription] the item's state: a dot, or [badgeText] when there is one. The drawn
 * icon and badge are silent, so nothing is read twice.
 */
@Composable
private fun SectionItem(
    selected: Boolean,
    onSelect: () -> Unit,
    name: String,
    icon: DrawableResource,
    selectedIcon: DrawableResource,
    tag: String,
    modifier: Modifier,
    iconSize: Dp,
    enabled: Boolean,
    badgeDescription: String? = null,
    badgeText: String? = null,
) {
    Box(
        modifier =
            modifier
                .testTag(tag)
                .selectable(selected = selected, enabled = enabled, onClick = onSelect, role = Role.Tab)
                .semantics {
                    contentDescription = name
                    if (badgeDescription != null) stateDescription = badgeDescription
                },
        contentAlignment = Alignment.Center,
    ) {
        BadgedBox(
            modifier = Modifier.clearAndSetSemantics {},
            badge = {
                if (badgeDescription != null) {
                    if (badgeText != null) CountBadge(badgeText) else Badge()
                }
            },
        ) {
            Icon(
                painter = painterResource(if (selected) selectedIcon else icon),
                contentDescription = null,
                modifier = Modifier.size(iconSize),
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}
