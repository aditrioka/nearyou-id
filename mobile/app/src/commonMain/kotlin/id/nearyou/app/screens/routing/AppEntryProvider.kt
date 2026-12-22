package id.nearyou.app.screens.routing

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import id.nearyou.app.auth.AuthFlow
import id.nearyou.app.data.onboarding.OnboardingStore
import id.nearyou.app.screens.appeal.AppealScreen
import id.nearyou.app.screens.auth.AgeGateScreen
import id.nearyou.app.screens.auth.SignInScreen
import id.nearyou.app.screens.chat.ChatThreadScreen
import id.nearyou.app.screens.chat.ConversationListScreen
import id.nearyou.app.screens.chat.ConversationPickerScreen
import id.nearyou.app.screens.chat.NewMessageScreen
import id.nearyou.app.screens.consent.ConsentScreen
import id.nearyou.app.screens.faq.FaqScreen
import id.nearyou.app.screens.followlist.FollowListScreen
import id.nearyou.app.screens.guest.GuestHomeScreen
import id.nearyou.app.screens.home.PostDetailTarget
import id.nearyou.app.screens.onboarding.OnboardingScreen
import id.nearyou.app.screens.paywall.PaywallScreen
import id.nearyou.app.screens.post.EditPostScreen
import id.nearyou.app.screens.post.PostCreationScreen
import id.nearyou.app.screens.post.PostDetailScreen
import id.nearyou.app.screens.profile.ProfileScreen
import id.nearyou.app.screens.profileedit.EditProfileScreen
import id.nearyou.app.screens.referral.ReferralScreen
import id.nearyou.app.screens.search.SearchScreen
import id.nearyou.app.screens.settings.BlockedUsersScreen
import id.nearyou.app.screens.settings.ConsentSettingsScreen
import id.nearyou.app.screens.settings.SettingsScreen
import id.nearyou.app.screens.shell.AppShellScreen
import id.nearyou.app.screens.username.UsernameCustomizationScreen
import id.nearyou.app.ui.timeline.PostChatTarget
import org.koin.compose.koinInject

/**
 * Maps each [NavKey] route to its screen composable, wiring every screen's narrow navigation lambdas
 * (design Decision 6) to back-stack operations on [backStack]. Auth-boundary transitions use
 * [replaceAll] (clear-and-set — no back-navigation across the boundary); in-auth transitions use
 * `add()` (push) / `removeLastOrNull()` (pop):
 *
 *  - [RootRoute] → [RootRouterScreen] — token-presence routing → `replaceAll(HomeRoute/GuestHomeRoute)`;
 *    an authenticated user with no consent snapshot is re-gated → `replaceAll(ConsentRoute)`
 *    (`consent-rootrouter-regate`, #199), and one with a pending onboarding → `replaceAll(OnboardingRoute)`.
 *    After a refused sign-up, no session → `replaceAll(SignInRoute)`.
 *  - [GuestHomeRoute] → [GuestHomeScreen] — login → `add(SignInRoute)`; a stored session or a refused
 *    sign-up on resume → `replaceAll(RootRoute)`.
 *  - [SignInRoute] → [SignInScreen] — success → `replaceAll(HomeRoute)`; 404 no-account → `add(AgeGateRoute)`;
 *    back from an age gate that has stored a session → `replaceAll(RootRoute)`.
 *  - [HomeRoute] → [AppShellScreen] — the bottom-nav section shell (Home / Notifikasi / Profil); the Home
 *    section hosts the feed tab host + composer FAB → `add(PostCreationRoute)`, and a feed card tap →
 *    `add(PostDetailRoute(...))` — both on the root stack (above the shell).
 *  - [AgeGateRoute] → [AgeGateScreen] — success → `replaceAll(ConsentRoute)`; account-exists / absent
 *    identity → `replaceAll(SignInRoute)`.
 *  - [ConsentRoute] → [ConsentScreen] — done (Success or post-failure skip) → `replaceAll(OnboardingRoute)` after a
 *    sign-up, else `replaceAll(HomeRoute)`.
 *  - [OnboardingRoute] → [OnboardingScreen] — "Mulai" or "Lewati" → `replaceAll(HomeRoute)`.
 *  - [FaqRoute] → [FaqScreen] — pushed from the sign-in screen and from Pengaturan; back pops it.
 *  - [PostCreationRoute] → [PostCreationScreen] — success → raise `postCreated` + `removeLastOrNull()`; the
 *    [HomeRoute] entry consumes the flag into its feed reload key, so Nearby + Global re-fetch page 1 (#173);
 *    the app bar ✕ → `removeLastOrNull()` only (no reload signal).
 *  - [PostDetailRoute] → [PostDetailScreen] — back → `removeLastOrNull()` (pop off the root stack).
 *
 * Adding a new screen requires only declaring its `NavKey` (NavKeys.kt) + one `entry<…>` mapping
 * here (`mobile-app-scaffold` § "Typed navigation host with start destination").
 */

fun appEntryProvider(
    backStack: NavBackStack<NavKey>,
    // feed-refresh-on-post (#173): the one-shot "a post just succeeded" signal, raised by the composer entry and
    // consumed by the HomeRoute entry. Hoisted state — not an event bus. Defaulted so App.kt / TestNavHost keep
    // their single `remember(backStack) { appEntryProvider(backStack) }` call (one instance per back stack).
    postCreated: MutableState<Boolean> = mutableStateOf(false),
): (NavKey) -> NavEntry<NavKey> =
    entryProvider {
        entry<RootRoute> {
            val pendingReturnDestination = koinInject<PendingReturnDestination>()
            // A start without a session: what an earlier session expiry left in this process no longer applies.
            val startSignedOut = { route: NavKey ->
                pendingReturnDestination.clear()
                backStack.replaceAll(route)
            }
            val onboardingStore = koinInject<OnboardingStore>()
            RootRouterScreen(
                onAuthenticated = { backStack.openHomeOrOnboarding(onboardingStore) },
                onUnauthenticated = { startSignedOut(GuestHomeRoute) },
                onConsentPending = { backStack.replaceAll(ConsentRoute) },
                onGuestBrowsingClosed = { startSignedOut(SignInRoute) },
            )
        }
        entry<GuestHomeRoute> {
            // Going back from the sign-in screen can leave a session stored but never navigated to, and a
            // restored guest home can hold one. A refused sign-up can also be answered after the user went back.
            // RootRoute applies the normal cold-start routing to both.
            val authFlow = koinInject<AuthFlow>()
            val lifecycleOwner = LocalLifecycleOwner.current
            LaunchedEffect(lifecycleOwner) {
                lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    if (authFlow.isAuthenticated() || authFlow.isGuestBrowsingClosed()) backStack.replaceAll(RootRoute)
                }
            }
            GuestHomeScreen(onLogin = { if (backStack.lastOrNull() != SignInRoute) backStack.add(SignInRoute) })
        }
        entry<SignInRoute> {
            // mobile-session-expiry-and-proactive-refresh (D5) — on sign-in success, return the user to
            // the destination captured before an involuntary terminal-401 re-route (else HomeRoute), then
            // clear the holder. A fresh-launch sign-in has no captured destination → restores HomeRoute.
            val pendingReturnDestination = koinInject<PendingReturnDestination>()
            // The guest home can sit below: a second back tap, or a result that lands after the pop, must not
            // act on it (the same guard as the PostCreationRoute entry).
            val onTop = { backStack.lastOrNull() == SignInRoute }
            // Back from an age gate. Either the sign-up had just stored its session (RootRoute then shows consent and
            // the onboarding; a second sign-in would end both unseen), or it was refused: guest browsing is closed,
            // so nothing stays below. The session check needs the flag: a screen recreated during a sign-in also
            // finds a stored session, and that sign-in must be left to finish.
            val authFlow = koinInject<AuthFlow>()
            var openedAgeGate by rememberSaveable { mutableStateOf(false) }
            val isOnTop = onTop()
            LaunchedEffect(isOnTop) {
                if (isOnTop && openedAgeGate) {
                    if (authFlow.isAuthenticated() && onTop()) {
                        pendingReturnDestination.clear()
                        backStack.replaceAll(RootRoute)
                        return@LaunchedEffect
                    }
                    openedAgeGate = false
                }
                if (authFlow.isGuestBrowsingClosed() && onTop()) backStack.remove(GuestHomeRoute)
            }
            SignInScreen(
                onSignedIn = {
                    val destination = pendingReturnDestination.peek()
                    pendingReturnDestination.clear()
                    backStack.restoreAfterReauth(destination)
                },
                onNoAccount = {
                    if (onTop()) {
                        openedAgeGate = true
                        backStack.add(AgeGateRoute)
                    }
                },
                // content-moderation-appeal: a banned/suspended sign-in stashes the appeal token in
                // AppealSession (AuthRepository) and surfaces this entry → push the appeal surface.
                onOpenAppeal = { if (onTop()) backStack.add(AppealRoute) },
                onOpenFaq = { if (onTop()) backStack.add(FaqRoute) },
                // Only when opened from the guest home; as the only entry there is nothing to go back to.
                onBack = if (backStack.indexOf(SignInRoute) > 0) ({ if (onTop()) backStack.popUnlessLast() }) else null,
            )
        }
        entry<HomeRoute> {
            // The bottom-nav section shell is the authenticated root entry (mobile-home-tab-host §
            // "Bottom navigation is a top-level section shell"). The shell hosts HomeScreen for the Home
            // section; BOTH root-stack pushes live HERE at the call site (the shell + HomeScreen hold no
            // back-stack reference, mirroring the composer FAB): the composer FAB → PostCreationRoute,
            // and a feed card tap → PostDetailRoute (built from the tapped card's non-PII
            // [PostDetailTarget] — NO latitude/longitude — appended above the shell so the detail overlays
            // the section bar). This absorbs #159's onOpenPost wiring through the shell (design D9 /
            // tasks.md 14.5): the call site moved from HomeScreen to AppShellScreen, which forwards
            // onOpenPost to the Home section's HomeScreen.
            //
            // The feed reload key (#173): saveable IN this entry, so it is saved/restored together with the
            // HomeRoute-scoped feed ViewModels that compare against it (a provider-level counter would reset on
            // an Activity recreation while the VMs survive → a spurious read). A successful post bumps it once;
            // the Nearby + Global VMs re-fetch page 1 on the change (Following never shows own posts).
            var feedReloadKey by rememberSaveable { mutableIntStateOf(0) }
            LaunchedEffect(postCreated.value) {
                if (postCreated.value) {
                    postCreated.value = false
                    feedReloadKey++
                }
            }
            AppShellScreen(
                feedReloadKey = feedReloadKey,
                onOpenComposer = { backStack.add(PostCreationRoute) },
                // mobile-chat-screen (task 10.1): the Home brand app-bar "Pesan" action pushes the
                // conversation list onto the root stack (overlaying the section bar, like PostDetailRoute).
                onOpenChat = { backStack.add(ConversationListRoute) },
                // Notification appeal_decided deep-link (appeal-decision-notification, #390): the signed-in
                // user opens the shipped appeal screen, which reads their own status via the session.
                onOpenAppeal = { backStack.add(AppealRoute) },
                // Notification chat_message deep-link (mobile-notifications-deep-link-targets): push the
                // thread directly atop the shell (the VM resolved the partner identity via user-profile-read).
                onOpenChatThread = { conversationId, partnerUsername, partnerDisplayName, partnerIsPremium ->
                    backStack.add(
                        ChatThreadRoute(
                            conversationId = conversationId,
                            partnerUsername = partnerUsername,
                            partnerDisplayName = partnerDisplayName,
                            partnerIsPremium = partnerIsPremium,
                        ),
                    )
                },
                // image-attached-posts: the target carries the tapped card's image URL so detail renders it with
                // no by-id re-fetch (null = text-only) — via the ONE target→route mapping (toRoute).
                onOpenPost = { target -> backStack.add(target.toRoute()) },
                // The cards' reply shortcut (mobile-inline-post-actions): the SAME detail push with
                // focusReplyComposer = true, so the entry autofocuses the reply composer. The
                // whole-card onOpenPost above keeps the default false.
                onOpenPostReply = { target -> backStack.add(target.toRoute(focusReplyComposer = true)) },
                // The card identity tap (mobile-profile): push the author's profile onto the root stack.
                // The host receives the resolved authorUserId (the screens resolve it from the VM's raw
                // DTO outcome — never on the PII-free card model); ProfileRoute carries only that id.
                onOpenProfile = { authorUserId -> backStack.add(ProfileRoute(authorUserId)) },
                // A card's send action resolved the author's conversation (mobile-post-card-send-message): push the
                // thread with the post pending as an embed.
                onOpenPostChat = { target -> backStack.add(target.toRoute()) },
                // The Home brand app bar's search action (mobile-search) → push the parameterless
                // SearchRoute onto the root stack (above the shell, overlaying the section bar). Same
                // call-site mechanism as onOpenComposer; the shell + app bar hold no back-stack reference.
                onOpenSearch = { backStack.add(SearchRoute) },
                // The self-profile section's settings gear (mobile-settings, #288) → push the parameterless
                // SettingsRoute onto the root stack (above the shell). Same call-site mechanism as the
                // others; AppShellScreen forwards this to ProfileScreen's onSettings on the Profil section.
                onOpenSettings = { backStack.add(SettingsRoute) },
                // profile-edit: the self profile's "Edit Profil" button → the parameterless EditProfileRoute.
                onOpenEditProfile = { backStack.add(EditProfileRoute) },
                // The self profile's tappable follower/following counts (mobile-follow-lists): push the
                // tabbed list onto the root stack at the tapped count's tab. The self ProfileScreen resolves
                // its own userId from the session and supplies it here; the route carries only userId + tab.
                onOpenFollowList = { followUserId, tab -> backStack.add(FollowListRoute(followUserId, tab)) },
                // mobile-paywall-screen (#235) + cap-upsell-parity (#493): the feed upsells' "Aktifkan Premium"
                // (threaded dialog → timeline screens → HomeScreen → here) pushes the paywall onto the root
                // stack with the entry the surface named — LIKE_CAP for the like cap, RADIUS_GATE for radius.
                onActivatePremium = backStack::openPaywall,
            )
        }
        entry<AgeGateRoute> {
            val pendingReturnDestination = koinInject<PendingReturnDestination>()
            AgeGateScreen(
                onSignedUp = {
                    // A new account: what an earlier session's expiry captured is not for it.
                    pendingReturnDestination.clear()
                    backStack.replaceAll(ConsentRoute)
                },
                onExitToSignIn = { backStack.replaceAll(SignInRoute) },
            )
        }
        entry<ConsentRoute> {
            // ConsentRoute REPLACES AgeGateRoute (the signup-success transition uses `replaceAll`,
            // not `add`), so the back stack holds [ConsentRoute] with no AgeGateRoute beneath —
            // back-press cannot re-enter the age gate. Also reached from the RootRoute consent
            // re-gate above (same sole-entry stack shape, so the gate cannot be back-pressed away).
            // onDone (Success or the post-failure skip) → OnboardingRoute after a sign-up, else HomeRoute.
            val onboardingStore = koinInject<OnboardingStore>()
            ConsentScreen(onDone = { backStack.openHomeOrOnboarding(onboardingStore) })
        }
        entry<OnboardingRoute> {
            // mobile-onboarding: the only entry on the stack, so back on its first page leaves the app and it stays
            // pending. A second tap while the screen is leaving must not replace the stack again.
            val onboardingStore = koinInject<OnboardingStore>()
            OnboardingScreen(
                username = remember { onboardingStore.pendingUsername().orEmpty() },
                onFinish = {
                    if (backStack.lastOrNull() == OnboardingRoute) {
                        onboardingStore.setPendingUsername(null)
                        backStack.replaceAll(HomeRoute)
                    }
                },
            )
        }
        entry<FaqRoute> {
            // mobile-faq. After a sign-out SignInRoute is the only entry below, so a second back tap must not pop it.
            FaqScreen(onBack = { if (backStack.lastOrNull() == FaqRoute) backStack.popUnlessLast() })
        }
        entry<PostCreationRoute> {
            // PostCreationRoute is only ever appended ATOP HomeRoute (the home-surface FAB), so popping it
            // leaves HomeRoute. Both pops are guarded on this entry still being on top: a submit landing after
            // the app bar ✕ (the VM outlives the pop during the exit transition) must not pop HomeRoute and
            // leave NavDisplay an empty stack — the same guard as the EditPostRoute entry below.
            val pop = { if (backStack.lastOrNull() == PostCreationRoute) backStack.removeLastOrNull() }
            PostCreationScreen(
                // The app bar ✕ (#574) leaves without a post: a plain pop, no feed-reload signal.
                onClose = { pop() },
                // Raise the post-created signal BEFORE popping, so the HomeRoute entry sees it as it re-enters.
                onPostCreated = {
                    postCreated.value = true
                    pop()
                },
                // The composer's two gates name their entry: IMAGE_ATTACH (a Free viewer tapping attach,
                // image-attached-posts) and POST_CAP (the 10/day cap dialog, cap-upsell-parity). The
                // composer holds no back-stack reference.
                onActivatePremium = backStack::openPaywall,
            )
        }
        entry<PostDetailRoute> { route ->
            // `removeLastOrNull()` is size-safe: PostDetailRoute is only ever appended ATOP HomeRoute
            // (the feed card tap), so popping it leaves HomeRoute — never an empty stack.
            PostDetailScreen(
                route = route,
                onBack = { backStack.removeLastOrNull() },
                onEditPost = { postId, content -> backStack.add(EditPostRoute(postId, content)) },
                // chat-embedded-posts: "Bagikan ke chat" pushes the conversation picker for this post.
                onShareToChat = { postId -> backStack.add(ConversationPickerRoute(postId)) },
                // post-detail-tap-to-profile: header/reply identity taps push the author's profile onto
                // the root stack — the same mechanism as the feed-card identity tap. The screen resolves
                // the UUID from the freshness read / reply wire; the route payload stays UUID-free.
                onOpenProfile = { userId -> backStack.add(ProfileRoute(userId)) },
                // cap-upsell-parity: the like / reply cap dialogs push the paywall as LIKE_CAP / REPLY_CAP.
                onActivatePremium = backStack::openPaywall,
            )
        }
        entry<EditPostRoute> { route ->
            // `removeLastOrNull()` is size-safe: EditPostRoute is only ever appended ATOP a PostDetailRoute
            // (the detail Edit affordance), so popping it reveals that detail — never an empty stack. On a
            // successful edit it pops; post-detail refreshes its content + "Diedit" label on the resumed entry.
            // Both pops are guarded on this entry still being on top: a save landing after a close (the VM
            // outlives the pop during the exit transition) must not pop the detail underneath.
            val pop = { if (backStack.lastOrNull() == route) backStack.removeLastOrNull() }
            EditPostScreen(
                route = route,
                onBack = { pop() },
                onPostEdited = { pop() },
                // cap-upsell-parity: the reactive 403 premium_required upsell opens the paywall.
                onActivatePremium = { backStack.openPaywall(PaywallEntry.EDIT_GATE) },
            )
        }
        // mobile-settings — the Settings surface + its two sub-surfaces, pushed onto the root stack above
        // the shell. SettingsRoute is reached from the settings gear on the self-profile section, wired via
        // AppShellScreen.onOpenSettings → ProfileScreen.onSettings (#288); the route→screen mappings are
        // owned here. A terminal 401 on a sub-surface routes to sign-in (replaceAll — the auth boundary).
        entry<SettingsRoute> {
            SettingsScreen(
                onBack = { backStack.removeLastOrNull() },
                // The "Ganti username" row pushes the Ganti Username surface (the route-scoped screen owns
                // the Free/Premium gate — mobile-premium-username); Settings disables it during the cooldown.
                onOpenUsernameCustomization = { backStack.add(UsernameCustomizationRoute) },
                // profile-edit: the AKUN "Edit profil" row (no longer a "Segera hadir" stub).
                onOpenEditProfile = { backStack.add(EditProfileRoute) },
                onOpenBlocked = { backStack.add(BlockedUsersRoute) },
                onOpenConsent = { backStack.add(ConsentSettingsRoute) },
                // mobile-referral: the "Undang teman" row pushes the parameterless ReferralRoute onto the
                // root stack (above the shell, the BlockedUsersRoute / ConsentSettingsRoute mechanism).
                // Open to all tiers (design D3) — NOT a paywall divert.
                onOpenReferral = { backStack.add(ReferralRoute) },
                onOpenFaq = { if (backStack.lastOrNull() == SettingsRoute) backStack.add(FaqRoute) },
                onLoggedOut = { backStack.replaceAll(SignInRoute) },
            )
        }
        entry<BlockedUsersRoute> {
            BlockedUsersScreen(
                onBack = { backStack.removeLastOrNull() },
                onTokenInvalid = { backStack.replaceAll(SignInRoute) },
            )
        }
        entry<ConsentSettingsRoute> {
            ConsentSettingsScreen(
                onBack = { backStack.removeLastOrNull() },
                onTokenInvalid = { backStack.replaceAll(SignInRoute) },
            )
        }
        entry<ReferralRoute> {
            // The referral surface (mobile-referral). `removeLastOrNull()` is size-safe: ReferralRoute is
            // only ever appended ATOP SettingsRoute (the "Undang teman" row), so popping it reveals
            // Settings — never an empty stack. The screen's ViewModel fetches the code+progress on entry.
            ReferralScreen(onBack = { backStack.removeLastOrNull() })
        }
        entry<AppealRoute> {
            // The ban/suspension appeal surface (mobile-appeal). Reached from the banned/suspended sign-in
            // (the 5.4 wiring, appeal token held) OR from an appeal_decided notification (signed in, no token —
            // the status read goes through the session). onBack pops; an approved decision on the banned path
            // offers re-sign-in via `replaceAll` (picks up the lifted ban). The session-redirect state calls
            // onReSignIn itself, except after a session invalidation, which SessionExpiryEffect re-routes.
            AppealScreen(
                onBack = { backStack.removeLastOrNull() },
                onReSignIn = { backStack.replaceAll(SignInRoute) },
            )
        }
        entry<ProfileRoute> { route ->
            // The other-user profile overlay (mobile-profile). `removeLastOrNull()` is size-safe:
            // ProfileRoute is only ever appended atop another entry (HomeRoute's card identity tap, or a chat
            // thread's "Lihat profil"), so popping it leaves that entry. targetUserId = the route's resource key; onBack pops the overlay.
            // onOpenFollowList (mobile-follow-lists): the tappable counts push the tabbed list onto the
            // root stack at the tapped tab — the screen supplies the resolved profile userId.
            // onOpenChatThread (profile-send-message): "Kirim pesan" resolved a conversation → push the thread
            // atop the profile (back returns here); the route carries display identity only, no UUID.
            ProfileScreen(
                targetUserId = route.userId,
                onBack = { backStack.removeLastOrNull() },
                // A ProfileRoute can name the caller (their own card's identity tap) — its isSelf "Edit
                // Profil" button must then work too, not fall to the no-op default.
                onEditProfile = { backStack.add(EditProfileRoute) },
                onOpenFollowList = { followUserId, tab -> backStack.add(FollowListRoute(followUserId, tab)) },
                onOpenChatThread = { conversationId, partnerUsername, partnerDisplayName, partnerIsPremium ->
                    backStack.add(ChatThreadRoute(conversationId, partnerUsername, partnerDisplayName, partnerIsPremium))
                },
                // profile-post-tabs: the profile list's cards open post-detail (the ONE target→route mapping), the
                // reply shortcut focuses the composer, an identity tap opens that author, the like cap opens the paywall.
                onOpenPost = { target -> backStack.add(target.toRoute()) },
                onOpenPostReply = { target -> backStack.add(target.toRoute(focusReplyComposer = true)) },
                onOpenProfile = { authorUserId -> backStack.add(ProfileRoute(authorUserId)) },
                onActivatePremium = backStack::openPaywall,
                onOpenPostChat = { target -> backStack.add(target.toRoute()) },
            )
        }
        entry<FollowListRoute> { route ->
            // The follower/following list overlay (mobile-follow-lists). `removeLastOrNull()` is size-safe:
            // FollowListRoute is only ever appended ATOP HomeRoute (a profile-count tap). A row tap pushes
            // the row user's profile onto the root stack; back pops the list.
            FollowListScreen(
                userId = route.userId,
                initialTab = route.initialTab,
                onBack = { backStack.removeLastOrNull() },
                onOpenProfile = { rowUserId -> backStack.add(ProfileRoute(rowUserId)) },
            )
        }
        entry<ConversationListRoute> {
            // The conversation list overlays the shell via the root stack (the Home app-bar "Pesan"
            // action appended it ATOP HomeRoute). A row tap pushes the thread; back pops to the shell.
            ConversationListScreen(
                onBack = { backStack.removeLastOrNull() },
                onOpenThread = { row ->
                    backStack.add(
                        ChatThreadRoute(
                            conversationId = row.conversationId,
                            partnerUsername = row.partnerUsername,
                            partnerDisplayName = row.partnerDisplayName,
                            partnerIsPremium = row.partnerIsPremium,
                        ),
                    )
                },
                onNewMessage = { backStack.add(NewMessageRoute) },
            )
        }
        entry<NewMessageRoute> {
            // "Pesan baru" overlays the conversation list. A pick pops it THEN pushes the thread, so back from the
            // thread returns to the list (the share picker's idiom below). Both act only while this entry is on top: a
            // pick answered after a back (the VM outlives the pop during the exit transition) must not pop the list.
            NewMessageScreen(
                onBack = { if (backStack.lastOrNull() == NewMessageRoute) backStack.removeLastOrNull() },
                onOpenThread = { target ->
                    if (backStack.lastOrNull() == NewMessageRoute) {
                        backStack.removeLastOrNull()
                        backStack.add(
                            ChatThreadRoute(
                                conversationId = target.conversationId,
                                partnerUsername = target.partnerUsername,
                                partnerDisplayName = target.partnerDisplayName,
                                partnerIsPremium = target.partnerIsPremium,
                            ),
                        )
                    }
                },
            )
        }
        entry<ChatThreadRoute> { route ->
            // The thread overlays the list (appended ATOP ConversationListRoute); back pops to the list.
            ChatThreadScreen(
                route = route,
                onBack = { backStack.removeLastOrNull() },
                // chat-embedded-posts: tapping a live shared-post context card opens that post's detail.
                // The PostDetailRoute is built from the immutable snapshot's display fields (the nav-arg
                // pattern a feed-card tap uses); the detail's /likes + /replies fetches are authoritative
                // for the defaulted likedByViewer/replyCount/distanceM.
                // cap-upsell-parity: the 50/day chat cap dialog opens the paywall as CHAT_CAP.
                onActivatePremium = { backStack.openPaywall(PaywallEntry.CHAT_CAP) },
                // chat-thread-header-menu: "Lihat profil" pops back to the profile the thread came from, else pushes it.
                onOpenProfile = { userId -> backStack.openProfile(userId) },
                onOpenSharedPost = { postId, snapshot ->
                    backStack.add(
                        PostDetailRoute(
                            postId = postId,
                            content = snapshot.content,
                            cityName = snapshot.cityName,
                            distanceM = null,
                            createdAtIso = snapshot.createdAt,
                            likedByViewer = false,
                            replyCount = 0,
                            authorUsername = snapshot.authorUsername,
                            authorDisplayName = snapshot.authorDisplayName,
                        ),
                    )
                },
            )
        }
        entry<ConversationPickerRoute> { route ->
            // The share-to-chat picker overlays the post-detail it was opened from (appended ATOP it).
            // On a successful share it pops itself THEN pushes the thread (so back from the thread
            // returns to post-detail, not the picker); back from the picker pops to post-detail. Guarded on this
            // entry still being on top, like "Pesan baru" above.
            ConversationPickerScreen(
                postId = route.postId,
                onBack = { if (backStack.lastOrNull() == route) backStack.removeLastOrNull() },
                onSelectConversation = { conversationId, partnerUsername, partnerDisplayName, partnerIsPremium ->
                    if (backStack.lastOrNull() == route) {
                        backStack.removeLastOrNull()
                        backStack.add(ChatThreadRoute(conversationId, partnerUsername, partnerDisplayName, partnerIsPremium))
                    }
                },
                // cap-upsell-parity: a share is a chat send — the same 50/day cap dialog → CHAT_CAP.
                onActivatePremium = { backStack.openPaywall(PaywallEntry.CHAT_CAP) },
            )
        }
        entry<SearchRoute> {
            // The Cari surface (mobile-search). `removeLastOrNull()` is size-safe: SearchRoute is only
            // ever appended ATOP HomeRoute (the app-bar search action). A result tap is resolved by the
            // screen's ViewModel through the by-id single-post-read BEFORE this push (#255), so the target
            // carries the real city / like state / reply count / image (distanceM = null — search has no
            // spatial origin); an unavailable read falls back to the hit's fields + documented defaults
            // (mobile-search § "A result tap opens PostDetailRoute hydrated from the by-id post read").
            SearchScreen(
                onBack = { backStack.removeLastOrNull() },
                // mobile-paywall-screen (#254): the 403 / on-entry Premium-gate CTA pushes the paywall.
                onActivatePremium = { backStack.openPaywall(PaywallEntry.SEARCH_GATE) },
                onOpenPost = { target -> backStack.add(target.toRoute()) },
                // #252: a username-suggestion tap opens that user's profile on the root stack.
                onOpenProfile = { userId -> backStack.add(ProfileRoute(userId)) },
            )
        }
        entry<PaywallRoute> { route ->
            // The Premium paywall (mobile-paywall, frame 17). `removeLastOrNull()` is size-safe:
            // PaywallRoute is only ever appended ATOP the surface that opened it (a cap dialog or a
            // Premium gate — PaywallEntry names which), so popping returns there. `route.entry` tailors
            // only the hero subheadline; on a confirmed purchase the screen pops itself (onPurchaseComplete
            // defaults to onClose) and the underlying surface re-evaluates its gate on next action (design D5).
            PaywallScreen(
                entry = route.entry,
                onClose = { backStack.removeLastOrNull() },
            )
        }
        entry<EditProfileRoute> {
            // The Edit Profil surface (profile-edit). Only ever appended ATOP HomeRoute (the self profile's
            // button, a self ProfileRoute, or the Settings row), so `removeLastOrNull()` is size-safe. Both
            // close and a committed save pop; the self profile's ON_RESUME re-read shows the new values. Both
            // pops are guarded on this entry still being on top: a save landing after a close (the VM outlives
            // the pop during the exit transition) must not pop the screen underneath — from the Profil tab
            // that would empty the stack.
            val pop = { if (backStack.lastOrNull() == EditProfileRoute) backStack.removeLastOrNull() }
            EditProfileScreen(
                onBack = { pop() },
                onSaved = { pop() },
            )
        }
        entry<UsernameCustomizationRoute> {
            // The Ganti Username surface (mobile-premium-username). `removeLastOrNull()` is size-safe:
            // UsernameCustomizationRoute is only ever appended ATOP HomeRoute (the Settings "Ganti
            // username" row), so popping it leaves the settings/home surface. The route-scoped screen
            // owns the Free/Premium gate (an on-entry self-isPremium read + the reactive 403 backstop),
            // so Settings never diverts to the paywall itself. onChanged pops back to Settings on a
            // successful change; Settings re-reads the self profile on resume (now in the cooldown).
            UsernameCustomizationScreen(
                onBack = { backStack.removeLastOrNull() },
                onChanged = { backStack.removeLastOrNull() },
                // mobile-premium-username § "The Premium gate ... routes to the paywall": the call site
                // pushes PaywallRoute with the USERNAME entry-context — the reserved entry mobile-paywall-screen
                // (#309) introduced for exactly this cross-change hook (fulfils that change's TODO(#309)).
                onActivatePremium = { backStack.openPaywall(PaywallEntry.USERNAME) },
            )
        }
    }

/**
 * Where a signed-in start and a finished consent screen lead: to onboarding while it is pending on this device, else Home.
 * A sign-in does not come through here, because it has just removed a pending one (`AuthRepository.startSession`).
 */
private fun NavBackStack<NavKey>.openHomeOrOnboarding(store: OnboardingStore) =
    replaceAll(if (store.pendingUsername() != null) OnboardingRoute else HomeRoute)

/**
 * Opens the paywall for [entry] — the ONE push every upsell CTA routes through (cap-upsell-parity). A no-op
 * when the paywall is already on top, so a same-frame double tap on a CTA cannot stack two paywalls.
 */
private fun NavBackStack<NavKey>.openPaywall(entry: PaywallEntry) {
    if (lastOrNull() !is PaywallRoute) add(PaywallRoute(entry))
}

/**
 * The ONE [PostDetailTarget] → [PostDetailRoute] mapping every target-based detail push shares (the Home feed card open +
 * reply shortcut, the search-result tap, the notification push-tap) — so no call site can drop a field the
 * route carries (the `imageUrl` miss, #388). [focusReplyComposer] is the reply shortcut's autofocus flag.
 */
internal fun PostDetailTarget.toRoute(focusReplyComposer: Boolean = false): PostDetailRoute =
    PostDetailRoute(
        postId = postId,
        content = content,
        cityName = cityName,
        distanceM = distanceM,
        createdAtIso = createdAtIso,
        likedByViewer = likedByViewer,
        replyCount = replyCount,
        authorUsername = authorUsername,
        authorDisplayName = authorDisplayName,
        focusReplyComposer = focusReplyComposer,
        imageUrl = imageUrl,
        focusReplyId = focusReplyId,
    )

/**
 * The ONE [PostChatTarget] → [ChatThreadRoute] mapping (mobile-post-card-send-message): the partner IS the post's author,
 * so the top-bar identity comes from the embed snapshot. `partnerIsPremium` is false — the timeline DTOs carry no
 * Premium flag (an accepted cosmetic gap: the header badge is absent on this entry only).
 */
internal fun PostChatTarget.toRoute(): ChatThreadRoute =
    ChatThreadRoute(
        conversationId = conversationId,
        partnerUsername = embed.snapshot.authorUsername,
        partnerDisplayName = embed.snapshot.authorDisplayName,
        partnerIsPremium = false,
        pendingEmbed = embed,
    )
