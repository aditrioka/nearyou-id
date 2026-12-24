package id.nearyou.app.screens.shell

import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemColors
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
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
import id.nearyou.app.screens.chat.UNREAD_BADGE_MAX
import id.nearyou.app.screens.home.HomeScreen
import id.nearyou.app.screens.home.PostDetailTarget
import id.nearyou.app.screens.notifications.NotificationsScreen
import id.nearyou.app.screens.profile.ProfileScreen
import id.nearyou.app.screens.routing.PaywallEntry
import id.nearyou.app.ui.components.LocalOpenSectionTaps
import id.nearyou.app.ui.components.rememberSharedLabelSize
import id.nearyou.app.ui.timeline.PostChatTarget
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.app_name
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
import id.nearyou.resources.generated.resources.logo_brand_dark
import id.nearyou.resources.generated.resources.logo_brand_light
import id.nearyou.resources.generated.resources.notifications_badge
import id.nearyou.resources.generated.resources.search_icon_cd
import id.nearyou.resources.generated.resources.section_chat
import id.nearyou.resources.generated.resources.section_chat_icon_description
import id.nearyou.resources.generated.resources.section_home
import id.nearyou.resources.generated.resources.section_home_icon_description
import id.nearyou.resources.generated.resources.section_notifications
import id.nearyou.resources.generated.resources.section_notifications_icon_description
import id.nearyou.resources.generated.resources.section_profile
import id.nearyou.resources.generated.resources.section_profile_icon_description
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
 * section shell"). A Material 3 `Scaffold` whose `bottomBar` is a `NavigationBar` of four top-level
 * sections — **Home / Notifikasi / Pesan / Profil** — over a body that renders the selected section's content
 * via `when(selectedSection)` (design D3): Home → [HomeScreen] (the feed tab host + composer FAB), Notifikasi
 * → [NotificationsScreen], Pesan → [ConversationListScreen] (chat-bottom-nav-section), Profil → the live self
 * [ProfileScreen] (`mobile-profile`; `targetUserId = null` → the VM resolves the self id from the session; its
 * settings gear invokes [onOpenSettings] → a `SettingsRoute` push, #288).
 *
 * This shell `Scaffold` is the **single inset-owning `Scaffold`** for the authenticated surface
 * (mobile-design-system § "The app shell owns a single Scaffold and window insets" / design D1): the
 * Android entry calls `enableEdgeToEdge()`, the shell `Scaffold` resolves the system-bar insets ONCE
 * (its default `contentWindowInsets` + the bottom `NavigationBar`), and the body applies
 * `Modifier.consumeWindowInsets(innerPadding)` so the section/feed/timeline composables below — which
 * declare NO `Scaffold`/`TopAppBar` of their own — do not re-apply the inset (the fix for the
 * nested-Scaffold status-bar gap). The bottom-nav icons are real Material glyphs (bundled vector
 * drawables, outlined↔filled on selection — D4/D10), NOT brand-tinted dots, and use
 * `NavigationBarItemDefaults.colors()` so the selected label stays visible (D5).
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
 * `selectedSection` is a `@Serializable` [Section] in `rememberSaveable` (iOS-safe; default [Section.Home]).
 * There is **no** per-section `NavDisplay` and **no** section-root `NavKey`. On Android, system back on a section
 * other than Home selects Home (section-back-to-home).
 *
 * A section returns as it was left (keep-section-position): its content sits in a `SaveableStateHolder` keyed by
 * the [Section]'s name, which keeps its tab and scroll positions while the section itself is out of the composition. A tap on the
 * item of the open section scrolls the list on screen to its top ([LocalOpenSectionTaps]).
 *
 * The composer FAB stays inside [HomeScreen] (the Home section), so it shows on Home only — never on the
 * Notifikasi / Pesan / Profil sections. [onOpenComposer], [onOpenPost], and [onOpenPostReply] are forwarded to
 * [HomeScreen] (wired by `appEntryProvider` to root-stack `PostCreationRoute` / `PostDetailRoute` pushes,
 * above the shell, so they overlay the bottom bar). [onOpenPost] absorbs #159's feed-card → post-detail
 * tap through the shell (design D9); [onOpenPostReply] is the cards' reply shortcut
 * (`mobile-inline-post-actions` — the call site pushes with `focusReplyComposer = true`) — the
 * Notifikasi / Pesan / Profil sections wire neither card callback.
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
    onOpenSearch: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenEditProfile: () -> Unit = {},
    onOpenFollowList: (userId: String, tab: FollowListTab) -> Unit = { _, _ -> },
    onActivatePremium: (PaywallEntry) -> Unit = {},
    onOpenAppeal: () -> Unit = {},
    onNewMessage: () -> Unit = {},
    // Whether HomeRoute is the last entry of the root back stack: system back belongs to a pushed screen first.
    isTopEntry: Boolean = true,
) {
    val flow = koinInject<NotificationsFlow>()
    val conversations = koinInject<ConversationsFlow>()
    var selectedSection by rememberSaveable { mutableStateOf(Section.Home) }
    // A section leaves the composition when another one opens, and its saveable state waits here (keep-section-position).
    // The key is the name: the hash of an enum differs per process, and Android could not restore the state by it.
    val sectionStates = rememberSaveableStateHolder()
    // Taps on the item of the section that is already open: its list scrolls to the top.
    var openSectionTaps by remember { mutableIntStateOf(0) }

    // The unread-count badge state lives in a shell-scoped ViewModel (audit 05-#9) so the count survives
    // rotation + section switches with the HomeRoute store, and no data work launches from this composable
    // (docs/11 §2.2). The shell IS the HomeRoute NavEntry, so this `viewModel { }` scopes to that store. The
    // push-arrival signal is resolved fail-safe (the rememberPremiumConfirmed idiom): a host without the
    // binding (a screen test's own Koin module) gets a never-arriving flow.
    val koin = getKoin()
    val pushArrivals = remember(koin) { koin.getOrNull<NotificationArrivalSignal>()?.arrivals ?: noPushArrivals }
    val shellViewModel = viewModel { AppShellViewModel(flow, conversations, pushArrivals) }
    val shellState by shellViewModel.uiState.collectAsStateWithLifecycle()
    // The silent ON_RESUME re-read (docs/11 §2.3): a foreground return or an overlay pop refreshes the badge.
    // The VM skips the first resume (its construction read covers the shell's first composition).
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { shellViewModel.onResumed() }

    // section-back-to-home: Android back on a section does what a tap on Beranda does; on Beranda the system leaves the
    // app. This handler runs before NavDisplay's own (the last one registered wins), so it must be off while a pushed screen
    // slides in over the shell. Off on iOS, where the edge swipe arrives here too.
    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = isTopEntry && selectedSection != Section.Home && devicePlatform == "android",
        onBackCompleted = { selectedSection = Section.Home },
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
            pushScope.launch { tokenMissing = fcmRegistrar.registerCurrentToken() == FcmRegistrationOutcome.NoTokenAvailable }
        }
    }

    Scaffold(
        // The shell Scaffold's topBar slot is the only top app bar on the shell-rendered section
        // surfaces (mobile-design-system § single-Scaffold; mobile-timeline-card-redesign D5):
        // the Home section gets the centered brand-logo CenterAlignedTopAppBar per mockup frames
        // 1/19; Notifikasi/Pesan/Profil keep their own in-body headers (no shell top bar).
        topBar = {
            if (selectedSection == Section.Home) {
                HomeBrandTopBar(onOpenSearch = onOpenSearch)
            }
        },
        bottomBar = {
            SectionBar(
                selected = selectedSection,
                onSelect = { if (it == selectedSection) openSectionTaps++ else selectedSection = it },
                // Badge shown only when there are unread notifications (shellState.showBadge ⇔ count > 0).
                showNotificationBadge = shellState.showBadge,
                chatUnreadCount = shellState.chatUnreadCount,
            )
        },
    ) { padding ->
        // The shell Scaffold applied the system-bar insets once (via `padding`); consume them so the
        // section/feed/timeline content below does NOT re-apply them (design D1 — the nested-Scaffold fix).
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .consumeWindowInsets(padding)
                    // Takes the sideways drags that no section handles, so a swipe never counts as a tap on a row.
                    .draggable(rememberDraggableState {}, Orientation.Horizontal),
        ) {
            CompositionLocalProvider(LocalOpenSectionTaps provides openSectionTaps) {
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
                            )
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

/** Scheme-keyed test tags on the app-bar logo — which drawable rendered is otherwise opaque to
 *  semantics (both variants share the `app_name` contentDescription). */
const val SHELL_LOGO_LIGHT_TAG: String = "shellLogoLight"
const val SHELL_LOGO_DARK_TAG: String = "shellLogoDark"

/** Test tags on the bottom-nav items: the Pesan label and the list title are both "Pesan", so tests select by tag. */
const val SHELL_NAV_HOME_TAG: String = "shellNavHome"
const val SHELL_NAV_NOTIFICATIONS_TAG: String = "shellNavNotifications"
const val SHELL_NAV_CHAT_TAG: String = "shellNavChat"
const val SHELL_NAV_PROFILE_TAG: String = "shellNavProfile"

/** Test tag on the Home app-bar search action (mobile-search) — Home-section-only entry point. */
const val SHELL_SEARCH_ACTION_TAG: String = "shellSearchAction"

/** Test tag on the Home app bar (signed-in shell and guest home), so a test can count its actions. */
const val SHELL_TOP_APP_BAR_TAG: String = "shellTopAppBar"

/**
 * The Home section's pinned centered brand-logo app bar (mockup frames 1 + 19): the bundled
 * `logo_brand_light`/`logo_brand_dark` vector selected by [isSystemInDarkTheme] (the SignInScreen
 * idiom — `NearYouTheme` itself defaults to the same flag), `contentDescription` = the app name via
 * `stringResource`. Pinned — no scroll-collapse behavior (design D5: collapse would be new motion
 * surface with no spec backing). Lives in the shell Scaffold's `topBar` slot so window insets stay
 * applied exactly once.
 *
 * As of `mobile-search`, the `actions` slot carries a trailing **search action icon** (a Material
 * search glyph, `contentDescription = search_icon_cd`) invoking the hoisted [onOpenSearch] — the
 * `appEntryProvider` call site pushes `SearchRoute` onto the root stack. Home-section only (this app
 * bar renders only on Home, mirroring the Home-only composer FAB). It is the only action: chat is the Pesan
 * section since chat-bottom-nav-section. The guest home reuses this bar with search opening the login wall.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeBrandTopBar(onOpenSearch: () -> Unit) {
    val dark = isSystemInDarkTheme()
    val logo = if (dark) Res.drawable.logo_brand_dark else Res.drawable.logo_brand_light
    CenterAlignedTopAppBar(
        modifier = Modifier.testTag(SHELL_TOP_APP_BAR_TAG),
        title = {
            Image(
                painter = painterResource(logo),
                contentDescription = stringResource(Res.string.app_name),
                // Frame-1 annex: 40dp logo (full-bleed glyph per
                // mobile-mockup-visual-conformance; was 28dp for the boxed asset).
                modifier =
                    Modifier.height(40.dp).testTag(
                        if (dark) SHELL_LOGO_DARK_TAG else SHELL_LOGO_LIGHT_TAG,
                    ),
            )
        },
        // The trailing search action (mobile-search), pushing SearchRoute via a hoisted callback. Home-section only.
        actions = {
            IconButton(onClick = onOpenSearch, modifier = Modifier.testTag(SHELL_SEARCH_ACTION_TAG)) {
                Icon(
                    painter = painterResource(Res.drawable.ic_action_search),
                    contentDescription = stringResource(Res.string.search_icon_cd),
                )
            }
        },
    )
}

/**
 * The bottom-nav item colors for the section shell. `NearYouColorScheme` now defines `secondary` /
 * `secondaryContainer` as genuine readable accents, so the bare `NavigationBarItemDefaults.colors()`
 * (whose Material 3 1.4 default selected label = `secondary`) would no longer be invisible — the
 * override is therefore **no longer a readability band-aid**. It is retained as a deliberate
 * **brand-identity** choice: the selected bottom-nav state uses the PRIMARY (brand cobalt) family
 * rather than M3's default `secondary` accent. Tokens applied via the official
 * `NavigationBarItemDefaults.colors(...)` API: a light-cobalt indicator pill (`primaryContainer`)
 * behind a brand-cobalt selected icon (`primary` = `#1E4FD6`), a near-black selected label
 * (`onSurface`), and `onSurfaceVariant` for the unselected state. This satisfies
 * `mobile-design-system` § "Navigation and tab labels are visible" (D5) — the selected label clears
 * WCAG AA, verified by a contrast assertion in `AppShellScreenTest`, not just an inequality check.
 */
@Composable
fun nearYouNavigationBarItemColors(): NavigationBarItemColors =
    NavigationBarItemDefaults.colors(
        selectedIconColor = MaterialTheme.colorScheme.primary,
        selectedTextColor = MaterialTheme.colorScheme.onSurface,
        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
    )

/**
 * The Beranda / Notifikasi / Pesan / Profil bottom bar, shared with the guest home (`mobile-guest-browse`, which shows
 * no badge). The Pesan badge carries the [chatUnreadCount] (99+ above 99), the Notifikasi one a dot.
 */
@Composable
internal fun SectionBar(
    selected: Section,
    onSelect: (Section) -> Unit,
    showNotificationBadge: Boolean = false,
    chatUnreadCount: Int = 0,
) {
    val chatOverflow = chatUnreadCount > UNREAD_BADGE_MAX
    val homeLabel = stringResource(Res.string.section_home)
    val notificationsLabel = stringResource(Res.string.section_notifications)
    val chatLabel = stringResource(Res.string.section_chat)
    val profileLabel = stringResource(Res.string.section_profile)
    val labelSize =
        rememberSharedLabelSize(
            labels = listOf(homeLabel, notificationsLabel, chatLabel, profileLabel),
            style = MaterialTheme.typography.labelMedium,
        )
    NavigationBar {
        SectionItem(
            selected = selected == Section.Home,
            onSelect = { onSelect(Section.Home) },
            label = homeLabel,
            labelSize = labelSize,
            iconOutlined = Res.drawable.ic_nav_home,
            iconFilled = Res.drawable.ic_nav_home_filled,
            iconDescription = stringResource(Res.string.section_home_icon_description),
            badgeContentDescription = null,
            tag = SHELL_NAV_HOME_TAG,
        )
        SectionItem(
            selected = selected == Section.Notifikasi,
            onSelect = { onSelect(Section.Notifikasi) },
            label = notificationsLabel,
            labelSize = labelSize,
            iconOutlined = Res.drawable.ic_nav_notifications,
            iconFilled = Res.drawable.ic_nav_notifications_filled,
            iconDescription = stringResource(Res.string.section_notifications_icon_description),
            badgeContentDescription = if (showNotificationBadge) stringResource(Res.string.notifications_badge) else null,
            tag = SHELL_NAV_NOTIFICATIONS_TAG,
        )
        SectionItem(
            selected = selected == Section.Pesan,
            onSelect = { onSelect(Section.Pesan) },
            label = chatLabel,
            labelSize = labelSize,
            iconOutlined = Res.drawable.ic_action_chat,
            iconFilled = Res.drawable.ic_chat_bubble,
            iconDescription = stringResource(Res.string.section_chat_icon_description),
            badgeContentDescription =
                when {
                    chatUnreadCount <= 0 -> null
                    chatOverflow -> stringResource(Res.string.chat_nav_unread_overflow_a11y)
                    else -> stringResource(Res.string.chat_nav_unread_a11y, chatUnreadCount)
                },
            badgeText = if (chatOverflow) stringResource(Res.string.chat_unread_overflow) else chatUnreadCount.toString(),
            tag = SHELL_NAV_CHAT_TAG,
        )
        SectionItem(
            selected = selected == Section.Profil,
            onSelect = { onSelect(Section.Profil) },
            label = profileLabel,
            labelSize = labelSize,
            iconOutlined = Res.drawable.ic_nav_profile,
            iconFilled = Res.drawable.ic_nav_profile_filled,
            iconDescription = stringResource(Res.string.section_profile_icon_description),
            badgeContentDescription = null,
            tag = SHELL_NAV_PROFILE_TAG,
        )
    }
}

/**
 * One bottom-nav section destination. The icon is a real Material glyph (bundled vector drawable,
 * outlined when unselected, filled when selected — the M3 selected/unselected convention) carrying its
 * `contentDescription` via `stringResource`. Item colors come from [nearYouNavigationBarItemColors] so
 * the selected label stays visible (design D5 — fixes the invisible-selected-label bug). When
 * [badgeContentDescription] is non-null an unread [Badge] is overlaid: a dot, or [badgeText] inside it (the
 * conversation-row badge idiom). The screen-reader text is the item's own `stateDescription`, not the badge's: with a
 * label, M3 clears the icon slot's semantics, badge included, so only the item node reaches TalkBack and VoiceOver
 * (which reads it as the value). A `RowScope` extension because `NavigationBarItem` is one.
 */
@Composable
private fun RowScope.SectionItem(
    selected: Boolean,
    onSelect: () -> Unit,
    label: String,
    labelSize: TextAutoSize,
    iconOutlined: DrawableResource,
    iconFilled: DrawableResource,
    iconDescription: String,
    badgeContentDescription: String?,
    tag: String,
    badgeText: String? = null,
) {
    NavigationBarItem(
        selected = selected,
        onClick = onSelect,
        modifier = Modifier.testTag(tag).semantics { if (badgeContentDescription != null) stateDescription = badgeContentDescription },
        colors = nearYouNavigationBarItemColors(),
        icon = {
            val icon: @Composable () -> Unit = {
                Icon(
                    painter = painterResource(if (selected) iconFilled else iconOutlined),
                    contentDescription = iconDescription,
                )
            }
            if (badgeContentDescription != null) {
                BadgedBox(
                    badge = {
                        // No content keeps the Notifikasi dot; a text makes the M3 number badge.
                        if (badgeText != null) Badge { Text(text = badgeText) } else Badge()
                    },
                ) {
                    icon()
                }
            } else {
                icon()
            }
        },
        label = { Text(text = label, maxLines = 1, overflow = TextOverflow.Ellipsis, autoSize = labelSize) },
    )
}
