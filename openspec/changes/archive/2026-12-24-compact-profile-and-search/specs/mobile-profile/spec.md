## MODIFIED Requirements

### Requirement: ProfileScreen renders a user's profile from the shipped profile read

The mobile app SHALL ship a composable `ProfileScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/profile/ProfileScreen.kt`, replacing `ProfilePlaceholderScreen.kt`) that renders a user's profile from `GET /api/v1/users/{user_id}` (`user-profile-read`) under `NearYouTheme` (light/dark).

**Header layout (mockup frame 3).** The header SHALL be, top to bottom, with 16 dp at the sides:

- **Avatar and actions:** the **letter avatar** (68 dp) on the left. On the right, at the height of the avatar's center, the actions of this profile: "Edit Profil" and the settings gear on the own profile, "Kirim pesan" and the follow toggle on another user's.
- **Name:** the **display name** (20 sp, extra bold), followed by the **Premium star** when `isPremium = true`. The star is the badge icon of the post rows with the content description `profile_premium_badge_icon_description` ("Akun Premium"); the word "Premium" is NOT shown. Below it the **`@username` handle**. The avatar derivation, the deterministic-color mapping and the @-handle `stringResource` format reuse `mobile-post-card`, so the identity treatment cannot drift.
- **Bio**, when non-null. It is omitted with no empty row when null.
- **Location and join date row:** a `location_on` icon tinted with the `locationPin` color, then `locationCity` when non-null, then a `·` separator, then "Gabung {bulan} {tahun}" formatted from `joinedAt` in the device time zone with Indonesian month abbreviations (Jan, Feb, Mar, Apr, Mei, Jun, Jul, Agu, Sep, Okt, Nov, Des).
  - When `locationCity` is null, the icon, the city and the separator SHALL be omitted, and only the join date renders.
  - When `joinedAt` is absent or unparseable, the join part SHALL be omitted.
- **Counts:** one line of text pairs, each a bold count followed by its `stringResource` label, in this order: **Postingan** (`postCount`, not tappable), **Mengikuti** and **Pengikut** (tappable, per § "Follower and following counts are tappable entries to the member lists"). Counts render with the Indonesian `.` thousands separator (`1204` → "1.204").

**The name shows once.** The app name, the logo and the word "Profil" SHALL NOT be shown as a title on a profile, and the display name SHALL NOT be on the screen twice:

- On the **own profile** the header starts at the top of the section, with no bar above it. When the display name has been scrolled out of view, a 48 dp `NearYouTopBar` (`mobile-design-system`) with the display name as its title SHALL appear over the list; it SHALL go when the name is in view again. While no header is shown (loading, not found, failed), a `NearYouTopBar` with only the settings gear SHALL be shown, so Settings stays reachable.
- On **another user's profile** a `NearYouTopBar` with a back arrow (`cta_back`, icon only) SHALL stay at the top. It SHALL have no title until the display name has been scrolled out of view, and the display name from then on.

No hardcoded UI string literals SHALL appear in the screen source.

**Self and other-user use.** The screen SHALL be usable for both:

- the **self** read, rendered in the shell's Profil section: inset-free, with no own `Scaffold`/`TopAppBar`;
- an **other-user** read: a root-stack overlay owning its own top bar.

It is the same composable, parameterized by the resolved profile and the endpoint's `isSelf`. The post tabs below the header are specified by `mobile-profile-post-tabs`.

**Out of scope.** The frame's Premium tenure chip and tier-coloured name shimmer are NOT part of this requirement (Premium tenure is deferred by the 2026-12-03 scope cut).

#### Scenario: Profile renders identity, bio, and counts

- **GIVEN** a loaded profile with `displayName = "Raka Pratama"`, `username = "raka.jkt"`, `bio = "Penyuka kopi"`, `postCount = 1204`, `followerCount = 12`, `followingCount = 34`
- **WHEN** `ProfileScreen` is rendered
- **THEN** the tree contains "Raka Pratama", the handle format applied to "raka.jkt" (rendering "@raka.jkt"), "Penyuka kopi", the post count "1.204" with the "Postingan" label, and the follower/following count numbers 12 and 34

#### Scenario: Null bio renders no bio row

- **GIVEN** a loaded profile whose `bio` is null (absent on the wire)
- **WHEN** `ProfileScreen` is rendered
- **THEN** no empty bio row is rendered (no blank text node, no crash)

#### Scenario: Premium badge reflects isPremium

- **WHEN** `ProfileScreen` is rendered with `isPremium = true` and again with `isPremium = false`
- **THEN** the Premium star with the content description "Akun Premium" is present in the first render and absent in the second, AND no node shows the text "Premium" in either

#### Scenario: Location and join date render from the profile read

- **GIVEN** a loaded profile with `locationCity = "Jakarta Selatan"` and `joinedAt = "2026-02-14T03:00:00Z"`, rendered in the `Asia/Jakarta` time zone
- **WHEN** `ProfileScreen` is rendered
- **THEN** the tree contains "Jakarta Selatan" AND "Gabung Feb 2026"

#### Scenario: A null location renders only the join date

- **GIVEN** a loaded profile with no `locationCity`
- **WHEN** `ProfileScreen` is rendered
- **THEN** the join date renders AND no location icon, city or separator is rendered

#### Scenario: The counts stand in one line in the approved order

- **WHEN** a profile is rendered at font scale 1.0 on a screen 360 dp wide
- **THEN** the three counts and their labels share one line AND read "Postingan", "Mengikuti", "Pengikut" from left to right

#### Scenario: The own name moves into the bar only after scrolling

- **GIVEN** the own profile "Raka Pratama" with enough posts to scroll
- **WHEN** the list is at the top, then is scrolled until the display name is out of view, then is scrolled back
- **THEN** exactly one node with "Raka Pratama" as a header or a title is shown each time: in the header, then in the top bar, then in the header again

#### Scenario: Another user's bar has no title at the top

- **GIVEN** another user's profile with enough posts to scroll
- **WHEN** the list is at the top, and then is scrolled until the display name is out of view
- **THEN** the bar shows the back arrow and the kebab without a title at first, AND the display name as its title afterwards

#### Scenario: Settings stays reachable when the own profile does not load

- **GIVEN** the own profile read answers `NetworkError`
- **WHEN** the Profil section is shown
- **THEN** the settings gear is present and opens Settings AND the failed state with its retry button is shown

### Requirement: Self vs other-user rendering is driven by isSelf

`ProfileScreen` SHALL show the follow/unfollow toggle, the **"Kirim pesan"** action, and the kebab (Blokir / Laporkan), which stands at the end of the top bar, **only when `isSelf = false`**. The kebab SHALL be shown only once the profile has loaded, because its entries name the user. When `isSelf = true` (the self read) it SHALL render NO follow toggle, NO "Kirim pesan" action, and NO block/report kebab for the profile itself (a user cannot follow, message, block, or report themselves; the backend rejects self-follow/self-DM/self-block/self-report anyway). These rules govern the **profile header and its top bar** only. The post cards in the profile's lists carry their own per-post kebab (`mobile-profile-post-tabs`): on the self "Disukai" tab, another author's card offers Laporkan / Blokir against that author, never against the profile owner. The self profile is reached via the Profil bottom-nav section (its `userId` resolved from the session, per `mobile-home-tab-host`); an other-user profile is reached via `ProfileRoute(userId)`.

#### Scenario: Self read shows no actions

- **GIVEN** a loaded profile with `isSelf = true`
- **WHEN** `ProfileScreen` is rendered
- **THEN** no follow/unfollow control, no "Kirim pesan" action, and no Blokir/Laporkan kebab for the profile are present in the tree

#### Scenario: Other-user read shows the actions

- **GIVEN** a loaded profile with `isSelf = false`
- **WHEN** `ProfileScreen` is rendered
- **THEN** a follow/unfollow control AND a "Kirim pesan" action AND a kebab exposing Blokir + Laporkan are present

### Requirement: "Kirim pesan" opens or resumes a 1:1 conversation from the other-user profile

The other-user `ProfileScreen` SHALL render a "Kirim pesan" action beside the follow toggle: an outlined round button of 36 dp with the send icon, whose content description is `profile_send_message` ("Kirim pesan") and whose touch target is at least 48 dp. The actions SHALL wrap below the avatar rather than shrink or be cut when they outgrow the width (e.g. at a large font scale). Activating it SHALL make `ProfileViewModel` call the shipped create-or-return path through the `ChatFlow` seam (`ChatFlow.createOrReturn(recipientUserId)` with the profile's resolved `userId`; never `ConversationsApiClient` directly, per the `UI → ViewModel → Repository → ApiClient` direction) and map the `CreateConversationOutcome` exhaustively (no generic fallthrough):

- `Ready(conversationId)` (the endpoint's `201` new OR `200` existing) SHALL set a nullable one-shot `ProfileUiState.openChat`. It carries the conversation id plus the partner's display identity (`username`, `displayName`, and the `isPremium` badge flag), snapshotted from the loaded profile when the call resolves, so consuming it never depends on the current phase. The screen SHALL consume it by emitting `onOpenChatThread(conversationId, partnerUsername, partnerDisplayName, partnerIsPremium)` to the host (the same name and shape as the shell's existing thread-push lambda) and then SHALL clear it via `onChatOpened()`. The host (`AppEntryProvider`) SHALL push `ChatThreadRoute(conversationId, partnerUsername, partnerDisplayName, partnerIsPremium)` onto the root back stack. `ProfileScreen` performs no navigation itself. A `Ready` that resolves after a block from the same profile has already succeeded (the block navigate-back is pending) SHALL NOT open the chat; the block wins.
- `Blocked` (`403`) SHALL surface the docs-verbatim `chat_send_blocked` copy ("Tidak dapat mengirim pesan ke user ini") and SHALL NOT navigate.
- `RecipientNotFound` (`404`) SHALL surface the existing neutral, direction-less "user unavailable" copy (`profile_action_user_unavailable`), with no block/shadow-ban/deletion hint, and SHALL NOT navigate.
- `SelfConversation`, `Error`, `NetworkError`, and `SessionExpired` SHALL surface the generic `profile_action_failed` copy and SHALL NOT navigate. A terminal `401` is additionally re-routed by the `Auth` plugin.

Messages SHALL use the existing nullable `ProfileUiState.message` one-shot (no `Channel`/`SharedFlow`). While a create-or-return is in flight (`ProfileUiState.isOpeningChat = true`), the action SHALL be disabled and a further activation SHALL NOT issue a second call. The call is also a no-op on the self read or before the profile has loaded. The `ChatThreadRoute` pushed SHALL carry only the conversation id + display identity (no user UUID, per `mobile-chat` § "Chat navigation uses serializable root-stack routes with no PII"), and the target `userId` SHALL NOT be rendered or logged.

`ProfileScreen` SHALL resolve `ChatFlow` fail-safe (`getKoin().getOrNull<ChatFlow>()`, the established `TimelineAds` / `SettingsScreen` idiom). Production always binds `ChatFlow` (`di/MobileModule.kt`). When it is unbound, the "Kirim pesan" action SHALL be absent rather than the screen failing to resolve.

#### Scenario: Ready opens the thread with the profile's display identity

- **GIVEN** an other-user Premium profile (`username = "raka.jkt"`, `displayName = "Raka Pratama"`, `isPremium = true`) and a create-or-return that yields `Ready("c1")`
- **WHEN** "Kirim pesan" is activated
- **THEN** `ChatFlow.createOrReturn` is called once with the profile's resolved `userId` AND `onOpenChatThread("c1", "raka.jkt", "Raka Pratama", true)` is emitted to the host AND the `openChat` one-shot is cleared after emission (a second activation that resolves the same `"c1"` emits again)

#### Scenario: Existing and new conversations behave identically

- **WHEN** the create-or-return resolves an existing conversation (`200`) and, separately, a new one (`201`)
- **THEN** both collapse to `Ready(conversationId)` AND both open the thread the same way (no user-visible difference)

#### Scenario: Blocked surfaces the send-blocked copy and does not navigate

- **WHEN** the create-or-return yields `Blocked`
- **THEN** the message one-shot is the `chat_send_blocked` copy AND no `onOpenChatThread` is emitted

#### Scenario: Recipient not found surfaces the neutral unavailable copy

- **WHEN** the create-or-return yields `RecipientNotFound`
- **THEN** the message one-shot is the neutral `profile_action_user_unavailable` copy (no block/shadow-ban/deletion hint) AND no `onOpenChatThread` is emitted

#### Scenario: Other failures surface the generic failure copy

- **WHEN** the create-or-return yields `SelfConversation`, `Error`, `NetworkError`, or `SessionExpired`
- **THEN** each maps to the `profile_action_failed` message AND no `onOpenChatThread` is emitted AND `isOpeningChat` returns to false

#### Scenario: In-flight guard prevents a double push

- **GIVEN** a create-or-return that has not yet resolved
- **WHEN** "Kirim pesan" is activated a second time
- **THEN** `ChatFlow.createOrReturn` has been called exactly once AND the action renders disabled while in flight

#### Scenario: A Ready after a successful block does not open the chat

- **GIVEN** a create-or-return that has not yet resolved
- **WHEN** a block from the same profile succeeds (navigate-back pending) AND the create-or-return then resolves `Ready`
- **THEN** no `openChat` one-shot is set (the block's navigate-back wins) AND `isOpeningChat` returns to false

#### Scenario: A not-yet-loaded profile never calls create-or-return

- **GIVEN** a profile that is not loaded (`NotFound` / `NetworkError`)
- **WHEN** the ViewModel's send-message entry is invoked
- **THEN** `ChatFlow.createOrReturn` is NOT called

#### Scenario: Self read never calls create-or-return

- **GIVEN** a loaded self profile (`isSelf = true`)
- **WHEN** the ViewModel's send-message entry is invoked
- **THEN** `ChatFlow.createOrReturn` is NOT called

#### Scenario: Action is absent when ChatFlow is unbound

- **GIVEN** a Koin graph with no `ChatFlow` binding
- **WHEN** an other-user `ProfileScreen` renders
- **THEN** the screen renders normally (identity, follow toggle, kebab) AND no "Kirim pesan" action is present

### Requirement: Follower and following counts are tappable entries to the member lists

`ProfileScreen` SHALL render `followerCount` and `followingCount` as numbers with a `stringResource` label, and each count SHALL be a **tappable control** that navigates to the follower/following member-list surface (`mobile-follow-lists`) opened at the matching tab: tapping the **follower** count emits navigation to `FollowListRoute(userId, initialTab = Followers)` and tapping the **following** count emits navigation to `FollowListRoute(userId, initialTab = Following)`. Each count control SHALL expose a `stringResource` content description (no color-only or icon-only affordance) and SHALL have a touch target at least 48 dp high. The tappable counts apply to **both** the self read and the other-user read (a user may browse their own and others' follower/following lists; the backend filters each list against the viewer regardless of owner). The displayed count VALUES remain a read snapshot of the raw public aggregate and SHALL NOT be mutated locally (unchanged from the prior behavior — a follow/unfollow elsewhere does not adjust the number here). The `userId` passed to `FollowListRoute` is the profile's resolved id (the same id the profile read used) and SHALL NOT be rendered as a UI string. The navigation SHALL be emitted to the host (the `mobile-home-tab-host` root-stack push mechanism), not performed by `ProfileScreen` directly.

#### Scenario: Counts are tappable and navigate to the matching list tab

- **WHEN** the follower count is activated, and again when the following count is activated
- **THEN** the follower-count activation emits navigation to `FollowListRoute(userId, initialTab = Followers)` AND the following-count activation emits navigation to `FollowListRoute(userId, initialTab = Following)` AND each count is a clickable node in the semantics tree carrying a `stringResource` content description

#### Scenario: Tapping a count does not mutate the displayed value

- **GIVEN** a loaded profile with `followerCount = 12` and `followingCount = 34`
- **WHEN** either count is activated
- **THEN** the rendered count values remain 12 and 34 (only a navigation intent is emitted; no local count mutation)

#### Scenario: Both self and other-user reads expose the tappable counts

- **WHEN** `ProfileScreen` is rendered with `isSelf = true` and again with `isSelf = false`
- **THEN** in both renders the follower and following counts are tappable controls wired to `FollowListRoute` with the profile's `userId` (the counts entry is independent of the follow/block/report actions, which remain `isSelf = false` only)

### Requirement: The self profile renders an "Edit Profil" entry

When the loaded profile's `isSelf` is true, `ProfileScreen` SHALL render the shared outlined `PillButton` (36 dp high, growing with the text size) labelled "Edit Profil" (`stringResource`, no icon, mockup frame 3) at the height of the avatar, before the settings gear. Activating it SHALL invoke the hoisted `onEditProfile` callback, which the host wires (through `AppShellScreen`) to a push of `EditProfileRoute` (per `profile-edit`); `ProfileScreen` performs no navigation itself. The button SHALL NOT render on an other-user profile.

#### Scenario: The self profile shows the button and it opens the editor

- **GIVEN** a loaded self profile (`isSelf = true`)
- **WHEN** `ProfileScreen` is rendered and "Edit Profil" is activated
- **THEN** the button is present AND `onEditProfile` is invoked once

#### Scenario: An other-user profile has no edit button

- **GIVEN** a loaded other-user profile (`isSelf = false`)
- **WHEN** `ProfileScreen` is rendered
- **THEN** no "Edit Profil" control is present

### Requirement: The profile header stays readable at large text sizes

The profile header SHALL stay readable at every system text size:

- Each count and its label SHALL stay together on one line. When the three pairs do not fit one line, a whole pair SHALL move to the next line; no text is shrunk or cut off.
- When the joined date does not fit next to the city, it SHALL move to the next line as a whole.
- The Premium star SHALL stay beside the name, and the name SHALL break only between words as long as its longest word fits beside the star.
- The actions beside the avatar SHALL keep their whole labels and SHALL move below the avatar when they do not fit beside it.

#### Scenario: Labels stay whole at 200% text on a narrow screen

- **WHEN** a profile is shown at font scale 2.0 on a screen 320 dp wide
- **THEN** "Postingan", "Mengikuti" and "Pengikut" are each one line beside their count, in their scaled size AND none ends in an ellipsis

#### Scenario: The joined date moves down whole

- **WHEN** a profile with a city and a joined date is shown at font scale 2.0 on a screen 320 dp wide
- **THEN** the "Gabung …" text is one line, below the city

#### Scenario: The Premium star does not squeeze the name

- **WHEN** a Premium profile named "Raka Pratama Wijaya" is shown at font scale 2.0 on a screen 320 dp wide
- **THEN** the name breaks only between words AND the Premium star is shown in full beside it

#### Scenario: At normal text size nothing wraps

- **WHEN** the same profile is shown at font scale 1.0
- **THEN** the counts share one line AND the city and the joined date share one line AND the Premium star is beside the name

#### Scenario: The actions keep their labels at 200% text

- **WHEN** another user's profile that the viewer follows is shown at font scale 2.0 on a screen 320 dp wide
- **THEN** "Mengikuti" on the follow toggle is one whole line AND "Kirim pesan" is shown in full AND both lie inside the screen

### Requirement: All profile copy is sourced via shared resources

Every user-facing string on the profile surface (the counts labels, the description of the Premium star, the follow/unfollow labels, the kebab items, the block confirmation modal copy, the report categories + note placeholder, the toasts, the not-found / error / loading copy) SHALL be sourced via `:shared:resources` `stringResource(Res.string.<name>)` in single-language Bahasa Indonesia. No hardcoded UI string literal SHALL appear in the profile source. Each new key SHALL be covered by `SharedStringsCatalogTest`, which parses the declared keys from `strings.xml` and asserts they match the generated `Res.allStringResources` key set 1:1 (no per-change list or count edit).

#### Scenario: No hardcoded UI strings on the profile surface

- **WHEN** the `screens/profile/` + `profile/` sources are inspected
- **THEN** no hardcoded UI string literal appears AND every user-facing string resolves from a `Res.string` accessor AND `SharedStringsCatalogTest` passes (each new key is declared in `strings.xml` with a generated `Res.string` accessor)
