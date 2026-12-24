# mobile-home-tab-host Specification

## Purpose

The Nearby/Following/Global tab host in `:mobile:app`. `HomeScreen` is repurposed from a single-feed host into a Material 3 `NavigationBar` host whose body renders the selected tab's screen **directly under the `HomeRoute` scope** — selection is a `rememberSaveable` serializable `Tab` enum, NOT per-tab `NavDisplay` back stacks. Because each tab's feed screen composes directly under the `HomeRoute` NavEntry, its feed load-state ViewModel (resolved via `viewModel { }` inside the screen, exactly as the shipped Nearby feed already does) is `HomeRoute`-scoped and survives both tab switches and the composer round-trip with no re-fetch. A successful post is the one exception: the HomeRoute feed reload key re-fetches Nearby and Global once, and never Following (`mobile-post-creation`). Per-tab `NavDisplay` back stacks are **deferred** to the first intra-tab destination (post detail / profile) — there is no intra-tab navigation in this change, so building them now would be vestigial; the deferral is tracked by GitHub issue [#189](https://github.com/aditrioka/nearyou-id/issues/189) `mobile-home-tab-host-per-tab-backstacks` (label `follow-up`). The composer FAB stays at the home level (one affordance shared across all three tabs) and pushes `PostCreationRoute` onto the **root** back stack so the composer overlays the tab bar. The Nearby tab hosts the shipped `NearbyTimelineScreen`; the Global tab hosts `GlobalTimelineScreen` (`mobile-global-timeline`); the Following tab hosts the live `FollowingTimelineScreen` (`mobile-following-timeline`, as of `mobile-following-timeline-screen`). Every label/copy is sourced via `:shared:resources`; the authenticated default tab is Nearby. This closes the earlier follow-ups `mobile-home-tab-host` + `mobile-timeline-empty-global-cta`.
## Requirements
### Requirement: HomeScreen is the Nearby/Following/Global tab host

`HomeScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/home/HomeScreen.kt`) SHALL render the **Home section's content**: the Nearby / Following / Global feeds as a **top tab row** (Material 3 `PrimaryTabRow`), NOT as the bottom `NavigationBar` (the bottom bar is the app section shell — see § "Bottom navigation is a top-level section shell"). `HomeScreen` SHALL render a `PrimaryTabRow` with exactly three feed tabs — Nearby, Following, Global — each labelled via `stringResource` (`Res.string.tab_nearby`, `Res.string.tab_following`, `Res.string.tab_global`) **in Bahasa Indonesia** (per `mobile-design-system` § "User-facing labels are single-language Bahasa Indonesia"). The tabs SHALL be **text-only** with the Material 3 `PrimaryTabRow` underline indicator — NO icon and NO brand-tinted dot (per `mobile-design-system` § "Material 3 icons are the canonical navigation, action, and card affordance"; matching the operator's X / Niche-style text-tab references, `design.md` D10). The body below the tab row SHALL render the selected feed tab's content via a **swipeable `HorizontalPager`** (per § "Feed tabs are swipeable via a HorizontalPager synced with the tab row"): Nearby → `NearbyTimelineScreen`; Following → `FollowingTimelineScreen` (per § "Following tab renders the live Following feed" / `mobile-following-timeline`); Global → `GlobalTimelineScreen`. `HomeScreen` SHALL be **inset-free**: it MUST NOT declare its own `Scaffold` — the app section shell owns the single inset-owning `Scaffold` (per `mobile-design-system` § "The app shell owns a single Scaffold and window insets"); `HomeScreen` renders the tab row + pager under the shell's `innerPadding`. No hardcoded UI string literals SHALL appear in `HomeScreen`. `HomeScreen` SHALL render under `NearYouTheme` (light/dark).

#### Scenario: Home section renders three labelled feed tabs in a top tab row

- **WHEN** a test composes `HomeScreen` under `NearYouTheme` (with fakes for the feed tabs)
- **THEN** the rendered tree contains a `PrimaryTabRow` with selectable **text-only** feed tabs (no icon, no dot) whose text matches `stringResource(Res.string.tab_nearby)`, `stringResource(Res.string.tab_following)`, and `stringResource(Res.string.tab_global)` — and NO bottom `NavigationBar` is rendered by `HomeScreen` itself (the bottom nav belongs to the shell)

#### Scenario: Selecting a feed tab swaps the body to that feed's content

- **GIVEN** `HomeScreen` composed with the Nearby feed tab selected (default)
- **WHEN** the test activates the Global feed tab
- **THEN** the body renders the Global feed surface (its list or loading skeleton — asserted via the Global feed list test tag / Global-only content, NOT the removed `timeline_global_title` header) AND no longer renders the Nearby feed surface

#### Scenario: HomeScreen declares no Scaffold of its own

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/home/HomeScreen.kt`
- **THEN** `HomeScreen` declares no `Scaffold` and no `TopAppBar`; it renders the tab row + pager directly under the shell-provided padding (the single Scaffold lives in the shell)

#### Scenario: No hardcoded UI strings in HomeScreen source

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/home/HomeScreen.kt`
- **THEN** every `Text(...)` / `contentDescription = ...` / label call site sources its text via `stringResource(Res.string.<name>)`; zero literal string arguments appear in such call sites

### Requirement: Tab selection is serializable and survives process death

The selected **feed tab** within the Home section SHALL be modeled as a `@Serializable` `Tab` enum (Nearby / Following / Global) held in `rememberSaveable`, so it survives configuration change and process death on every target including Kotlin/Native (iOS), where reflection-based saving is unavailable. The selected **bottom-nav section** SHALL likewise be serializable (see § "Bottom navigation is a top-level section shell"). The Home section SHALL render the selected feed tab's screen **under the `HomeRoute` scope via a `HorizontalPager`** (per § "Feed tabs are swipeable via a HorizontalPager synced with the tab row") — NOT inside a per-tab `NavDisplay` — so each feed screen's `viewModel { }` resolves to the `HomeRoute` NavEntry store. The `HorizontalPager` is a layout surface within the single `HomeRoute` scope and is explicitly NOT a per-tab navigation scope. Per-tab `NavDisplay` back stacks remain **deferred** (tracked by GitHub issue [#189](https://github.com/aditrioka/nearyou-id/issues/189) `mobile-home-tab-host-per-tab-backstacks` (label `follow-up`)); this change adds NO new tab-root `NavKey`s.

#### Scenario: Selected feed tab survives a saved-state round-trip

- **GIVEN** a commonTest that sets the selected feed `Tab` and saves + restores it via the `rememberSaveable` saver (the serializable-enum path)
- **WHEN** the saved value is restored
- **THEN** the restored selection equals the original `Tab` (no `SerializationException`) — proving the iOS-safe saved-state path

#### Scenario: The pager is not a per-tab NavDisplay and adds no tab-root NavKey

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/home/HomeScreen.kt` and `screens/routing/NavKeys.kt`
- **THEN** the Home section renders the feeds via a single `HorizontalPager` under the `HomeRoute` scope (no nested per-tab `NavDisplay`) AND no `NearbyTabRoot` / `FollowingTabRoot` / `GlobalTabRoot` `NavKey` is declared (per-tab back stacks remain deferred)

### Requirement: The composer FAB stays at the home level and pushes onto the root back stack

The **Home section** SHALL render a single **icon-only** `FloatingActionButton` (the composer affordance) — visible across all three feed tabs of the Home section — that invokes the injected `onOpenComposer` lambda, which appends `PostCreationRoute` to the **root** back stack (above the shell), so the composer overlays the entire surface including the bottom `NavigationBar`. The FAB SHALL render a Material **icon** (per `mobile-design-system` § "Material 3 icons are the canonical navigation and action affordance") with a `contentDescription` sourced via `stringResource(Res.string.cta_post)` — it SHALL NOT display a visible text label (it is a `FloatingActionButton`, NOT an `ExtendedFloatingActionButton`). The FAB MUST NOT be duplicated per feed tab; it pushes onto the root back stack only. The FAB belongs to the Home section (it is NOT shown on the Notifikasi, Pesan or Profil sections; Pesan's only button is its own new-message button, `chat_new_message`) and is NOT hosted by a nested `Scaffold` inside `HomeScreen` (the single Scaffold is the shell's; the FAB is rendered in the Home section's inset-free body or the shell's FAB slot gated on the Home section).

#### Scenario: FAB is icon-only and present on every Home feed tab

- **GIVEN** the Home section composed over a test root back stack (or with a recording `onOpenComposer` callback)
- **WHEN** the FAB is activated while the Nearby feed tab is selected, and again while the Global feed tab is selected
- **THEN** a single `FloatingActionButton` (icon-only — a Material icon with `contentDescription` = `stringResource(Res.string.cta_post)`, no visible text label) is present in both cases AND each activation appends `PostCreationRoute` to the root back stack (or invokes the recording callback)

#### Scenario: FAB is absent on the Notifikasi, Pesan and Profil sections

- **GIVEN** the shell composed with the Notifikasi section selected, again with the Pesan section selected, and again with the Profil section selected
- **THEN** no composer `FloatingActionButton` (`contentDescription` = `cta_post`) is rendered in any case (the FAB belongs to the Home section only) AND on Pesan the only floating button is the new-message button (`chat_new_message`)

### Requirement: The authenticated default tab is Nearby

When the shell is first composed for an authenticated session, the selected **section** SHALL default to **Home**, and within the Home section the selected **feed tab** SHALL default to **Nearby** (preserving the pre-restructure landing). Both the selected-section value and the selected-feed-tab value SHALL be held in `rememberSaveable` so they survive configuration change and process death. (The `docs/03-UX-Design.md` "Default tab: Global" describes the guest home, `mobile-guest-browse`, NOT the authenticated home — the authenticated landing is Nearby.)

#### Scenario: First composition selects Home → Nearby

- **WHEN** the shell is composed fresh (no saved selected-section/feed-tab state)
- **THEN** the Home section is selected AND within it the Nearby feed tab is selected AND the body renders the Nearby feed surface (its list or loading skeleton — asserted via the Nearby feed list test tag / Nearby-only content, NOT the removed `timeline_nearby_title` header), NOT the Global or Following surface

### Requirement: Tab switching preserves each tab's state and never re-fetches

Switching between **feed tabs** within the Home section SHALL preserve the selected-feed-tab value and each feed's already-loaded state. Because the Nearby, Following, and Global feed load-state ViewModels are scoped to the `HomeRoute` NavEntry (`mobile-nearby-timeline` § "Nearby feed load state is scoped …", `mobile-following-timeline` § "Following feed load state is scoped …", and `mobile-global-timeline` § "Global feed load state is scoped …") and each feed screen composes directly under that scope, leaving a feed tab and returning SHALL NOT trigger a re-fetch (the previously loaded posts render immediately). The one exception is a successful post: the HomeRoute feed reload key changes, and a Nearby or Global page that was off-screen re-fetches page 1 once when it is next shown (`mobile-post-creation` § "Successful post returns to Home and refreshes the Nearby and Global feeds"). Following never does. Switching **bottom-nav sections** (Home ↔ Notifikasi ↔ Profil) and returning to Home SHALL likewise preserve the Home feeds' loaded state (the Home section content is not torn down and re-fetched on section switch).

#### Scenario: Returning to a feed tab does not re-fetch

- **GIVEN** a commonTest with a `FakeNearbyTimelineFlow` + `FakeFollowingTimelineFlow` + `FakeGlobalTimelineFlow` counting fetch invocations, the Home section composed with Nearby selected (one Nearby fetch having occurred)
- **WHEN** the test switches to the Following feed tab (first Following fetch occurs), then the Global feed tab (first Global fetch occurs), then back to Nearby, then back to Following, then back to Global
- **THEN** the Nearby fetch count remains 1 AND the Following fetch count remains 1 AND the Global fetch count remains 1 (no re-fetch on feed-tab return)

#### Scenario: Returning to the Home section does not re-fetch the feeds

- **GIVEN** the shell composed with the Home section selected and the Nearby feed loaded once
- **WHEN** the test switches to the Notifikasi section and back to Home
- **THEN** the Nearby feed's fetch count is unchanged (the Home feeds are not re-fetched on section return)

### Requirement: Following tab renders the live Following feed

The Following tab SHALL render the live `FollowingTimelineScreen` (`mobile-following-timeline`) as the middle page (page 1) of the Home `HorizontalPager`, replacing the retired `FollowingPlaceholderScreen`. The Following page SHALL issue `GET /api/v1/timeline/following` on first display via its `HomeRoute`-scoped `FollowingTimelineViewModel` (resolved via `viewModel { }` under the `HomeRoute` NavEntry, exactly as the Nearby and Global pages resolve theirs). The Following page SHALL compose **directly** under the `HomeRoute` scope (NOT inside a per-tab `NavDisplay` and NOT introducing any new tab-root `NavKey`), so its ViewModel survives feed swipes/tab switches, bottom-nav section switches, and the composer round-trip with **no re-fetch**. The host SHALL hoist `onOpenPost` and `onOpenPostReply` into the Following page (per the § "The tab host hoists onOpenPost …") and SHALL additionally wire an `onSeeGlobal` lambda into the Following page (the empty-state "*Lihat Global*" CTA per `mobile-following-timeline` § "The empty-state CTA switches the Home pager to the Global tab"), implemented as `pagerState.animateScrollToPage(<Global page index>)`.

#### Scenario: Following tab renders the live feed and fetches once on first display

- **GIVEN** the Home section composed over a Ktor MockEngine wired to the Following graph, with the Following tab selected
- **THEN** the Following page renders `FollowingTimelineScreen` (its loaded list, loading skeleton, or directive empty state — NOT the removed placeholder) AND exactly one `GET` request to a path containing `/api/v1/timeline/following` is issued on first display

#### Scenario: Following feed survives swipe/section/composer round-trips with no re-fetch

- **GIVEN** a `FakeFollowingTimelineFlow` counting fetch invocations, the Home section composed with the Following tab selected (one Following fetch having occurred)
- **WHEN** the test swipes to Global and back to Following, then switches to the Notifikasi section and back to Home/Following, then opens the composer and returns
- **THEN** the Following fetch count remains 1 (the `HomeRoute`-scoped ViewModel is not reconstructed)

#### Scenario: The empty-state "Lihat Global" CTA animates the pager to Global

- **GIVEN** the Home section composed with the Following tab selected and the Following feed in its directive empty state
- **WHEN** the "*Lihat Global*" (`cta_see_global`) control is activated
- **THEN** the pager scrolls to the Global page (page 2) AND the `PrimaryTabRow` selected tab becomes Global

### Requirement: Test coverage for the tab host

The change SHALL ship: (1) a Robolectric shell/host test (`mobile/app/src/androidUnitTest/...`, e.g. `AppShellScreenTest` / extended `HomeScreenTest` / `HomeTabHostScreenTest`) covering the bottom-nav sections, section switching swapping the section body, the three Home feed top-tabs, feed-tab switching swapping the feed body, the composer FAB on the Home section, the **Profil placeholder and the live Following feed** (the Following page now renders `FollowingTimelineScreen` and issues its fetch), and the Notifikasi badge — added to the `mobile/app/build.gradle.kts` Release-variant test-exclude list (per the `*ScreenTest` convention); (2) a commonTest covering the selected-section + selected-feed-`Tab` saved-state round-trips + the no-re-fetch-on-feed-tab-switch AND no-re-fetch-on-section-switch invariants via fakes (now including the Following fake); (3) an iOS flow test under `mobile/app/src/iosTest/...` (mirroring `HomeTabHostFlowIosTest`) exercising the shell + Home tabs on the simulator, with Kotlin/Native-legal test function names. The obsolete `FollowingTabNoFetchScanTest` (which asserted the Following tab issues no fetch) SHALL be **removed** — the live feed now fetches on first display.

#### Scenario: Shell + tab-host tests exist and are discoverable

- **WHEN** running `./gradlew :mobile:app:testDevDebugUnitTest`
- **THEN** the shell/host Robolectric test and the commonTest serialization + no-re-fetch tests are discovered AND each documented shell/tab-host behavior corresponds to at least one `@Test` AND no `FollowingTabNoFetchScanTest` remains in the source tree

#### Scenario: Shell/host screen test is excluded from the Release variant

- **WHEN** inspecting `mobile/app/build.gradle.kts`
- **THEN** the Release-variant `tasks.withType<Test>()` exclude block lists the shell/host `*ScreenTest` glob alongside the existing `*ScreenTest` exclusions, and `:mobile:app:testDevReleaseUnitTest` passes

### Requirement: Bottom navigation is a top-level section shell (Home / Notifikasi / Pesan / Profil)

The authenticated root surface SHALL be an app **section shell** (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/shell/AppShellScreen.kt` or equivalent) rendering a Material 3 `Scaffold` whose `bottomBar` is a `NavigationBar` with exactly four top-level **sections** — **Home**, **Notifikasi**, **Pesan**, **Profil**, in that order (mockup frames 1 to 4) — each labelled via `stringResource` (`Res.string.section_home`, `Res.string.section_notifications`, `Res.string.section_chat`, `Res.string.section_profile`) with a **Material icon** (per `mobile-design-system` § "Material 3 icons …" — a bundled vector drawable, NOT a brand-tinted dot) + `contentDescription` via `stringResource`. This shell `Scaffold` SHALL be the **single inset-owning Scaffold** for the authenticated surface, running edge-to-edge (per `mobile-design-system` § "The app shell owns a single Scaffold and window insets"); section/feed/screen content rendered in its body is inset-free. As of `mobile-timeline-card-redesign`, when the **Home** section is selected the shell `Scaffold`'s `topBar` slot SHALL render a **`CenterAlignedTopAppBar` with the brand logo centered** (per mockup frames 1 + 19): the logo is the bundled vector `Res.drawable.logo_brand_light` under the light scheme and `Res.drawable.logo_brand_dark` under the dark scheme, with `contentDescription = stringResource(Res.string.app_name)`; the app bar is **pinned** (no scroll-collapse behavior). As of `mobile-search-screen`, when the **Home** section is selected that same `CenterAlignedTopAppBar` SHALL render a trailing **search action icon** in its `actions` slot — a Material search icon with `contentDescription = stringResource(Res.string.search_icon_cd)` — that invokes a hoisted `onOpenSearch` lambda (the actual `SearchRoute` root-stack push is wired at the `appEntryProvider` call site per § "The tab host hoists onOpenSearch, wired at the call site to a root-stack SearchRoute push"). The search action icon SHALL be shown only on the Home section (the Notifikasi, Pesan and Profil sections render NO shell top app bar, so they carry no search action), mirroring the Home-only scoping of the composer FAB. As of `chat-bottom-nav-section` the search icon is the Home app bar's only action: the chat action is gone, because Pesan is a section. The Notifikasi, Pesan and Profil sections render NO shell top app bar (their surfaces keep their in-body headers). Each section item's label SHALL be **visible in both the selected and unselected states** via readable M3 item theming — the shell's `nearYouNavigationBarItemColors()`, NOT the bare `NavigationBarItemDefaults.colors()` default (per `mobile-design-system` § "Navigation and tab labels are visible in selected and unselected states"). The shell body SHALL render the selected section's content (Home → `HomeScreen`; Notifikasi → the notifications surface per `mobile-notifications-list`; Pesan → the conversation list per `mobile-chat` § "ConversationListScreen renders the Pesan surface" and § "The Pesan section hosts the conversation list with an unread number on its nav item"; Profil → the live self profile per § "The Profil section renders the live self profile"). The selected section SHALL be a `@Serializable` `Section` enum held in `rememberSaveable` (iOS-safe), defaulting to Home. The shell SHALL be the authenticated root surface (mapped from the root `NavDisplay` via `AppEntryProvider`); the Home section's content (`HomeScreen`) SHALL render under the `HomeRoute` NavEntry scope so the feed ViewModels continue to resolve to `HomeRoute` scope (per `mobile-app-scaffold` § entry decorators), preserving the no-re-fetch invariant. No hardcoded UI string literals SHALL appear in the shell source. The shell SHALL render under `NearYouTheme`.

Each label SHALL stay on one line at every system font size, on the guest bar too. When a label at its scaled size does not fit its item, all four labels SHALL shrink together to the largest single size at which every one fits, never below the size the label has at the normal font scale; only a label that does not fit even there SHALL end in an ellipsis. At a font scale below 1.0 the labels SHALL have their scaled size, so they follow the smaller setting too. The item icons and the selected indicator SHALL NOT be clipped.

#### Scenario: Shell renders four labelled sections in bar order with Material icons and defaults to Home

- **WHEN** a test composes the shell under `NearYouTheme` with fakes
- **THEN** the rendered tree contains a bottom `NavigationBar` with selectable nodes whose text matches `stringResource(Res.string.section_home)`, `stringResource(Res.string.section_notifications)`, `stringResource(Res.string.section_chat)`, and `stringResource(Res.string.section_profile)`, in that order from start to end — each with a Material icon affordance — AND the Home section is selected by default (the Home feed surface is rendered)

#### Scenario: Labels stay whole on one line at the largest font size

- **GIVEN** the bar at a width of 360 dp
- **WHEN** it is composed at font scale 2.0
- **THEN** each of the four labels is one line without an ellipsis AND all four have the same font size, above their size at font scale 1.0 and below their scaled size; AND **WHEN** it is composed at font scale 1.0 **THEN** the labels keep the `labelMedium` size

#### Scenario: Labels follow a font size below the normal one

- **WHEN** the bar is composed at a width of 320 dp and font scale 0.85
- **THEN** all four labels have the `labelMedium` size scaled by 0.85, not their size at font scale 1.0, and none ends in an ellipsis

#### Scenario: A label shrinks no further than its normal size

- **WHEN** the bar is too narrow for "Notifikasi" at the normal label size, at font scale 2.0
- **THEN** all four labels have their size at font scale 1.0 AND "Notifikasi" ends in an ellipsis

#### Scenario: Selected section label is visible (not collapsed to the background)

- **GIVEN** the shell composed with the Home section selected
- **THEN** the selected section's label node is present AND its resolved content color is a non-background Material 3 token (the label is not invisible)

#### Scenario: Selecting a section swaps the shell body

- **GIVEN** the shell composed with the Home section selected (default)
- **WHEN** the test activates the Notifikasi section
- **THEN** the shell body renders the notifications surface AND no longer renders the Home feed surface

#### Scenario: Selected section survives a saved-state round-trip

- **GIVEN** a commonTest that sets the selected `Section` and saves + restores it via the `rememberSaveable` saver, for every `Section` value (`Pesan` included)
- **WHEN** the saved value is restored
- **THEN** the restored selection equals the original `Section` (no `SerializationException`) — proving the iOS-safe saved-state path

#### Scenario: Home section shows the centered brand-logo app bar

- **GIVEN** the shell composed with the Home section selected
- **THEN** the tree contains a top app bar node whose logo image has `contentDescription = stringResource(Res.string.app_name)` AND the app bar is rendered by the shell `Scaffold`'s `topBar` slot (no Scaffold/TopAppBar is declared by `HomeScreen` or the timeline screens)

#### Scenario: Logo asset follows the active scheme

- **WHEN** the shell is composed under `NearYouTheme` light and again under `NearYouTheme` dark with the Home section selected
- **THEN** the light composition renders `logo_brand_light` and the dark composition renders `logo_brand_dark`

#### Scenario: Non-Home sections render no shell top app bar

- **WHEN** the test activates the Notifikasi section (and again the Pesan and the Profil section)
- **THEN** the shell renders no top app bar node (the notifications surface's own in-body header is unaffected) AND no search action icon is rendered (the search action lives only on the Home app bar)

#### Scenario: Home app bar renders the search action icon that invokes onOpenSearch

- **GIVEN** the shell composed with the Home section selected and a recording `onOpenSearch` callback
- **WHEN** the search action icon (`contentDescription = stringResource(Res.string.search_icon_cd)`) in the Home `CenterAlignedTopAppBar` `actions` slot is activated
- **THEN** the recording `onOpenSearch` fires exactly once AND the search action icon is present only while the Home section is selected AND it is the app bar's only action (no chat action, whose `contentDescription` was `chat_open_action`)

### Requirement: The Notifikasi section hosts the notifications surface with an unread badge on its nav item

The Notifikasi bottom-nav item SHALL render an unread **badge** (Material 3 `Badge` on the `NavigationBarItem`) when the caller has unread notifications, sourced from `GET /api/v1/notifications/unread-count` (`{ count }`). The badge is shown only when `count > 0`. A failed or absent read SHALL leave the current count unchanged (the count starts at 0, so a failed first read shows no badge, never an error). Activating the Notifikasi section SHALL render the `NotificationsScreen` (owned by `mobile-notifications-list`) as the section body. The badge's screen-reader text SHALL be the nav item's own `stateDescription`, sourced via `stringResource(Res.string.notifications_badge)` ("Notifikasi belum dibaca"), and SHALL be absent when the badge is: Material 3 clears the semantics of a `NavigationBarItem`'s icon slot when the item has a label, so a description set on the `Badge` itself never reaches TalkBack or VoiceOver.

The count SHALL be owned by the HomeRoute-scoped `AppShellViewModel`, which SHALL read it at each of these triggers and no others:

- once at construction (shell composition);
- once when the user leaves the Notifikasi section (having likely read some);
- once for each **push arrival** observed on the app-wide `NotificationArrivalSignal` (`mobile-push-message-handling`), excluding the value current at construction. Arrivals that land while a read is in flight conflate to at most one trailing read;
- once for each **`ON_RESUME`** the shell forwards (`LifecycleEventEffect`, the docs/11 §2.3 silent re-read), excluding the first resume after construction. That covers a foreground return, the return from a root-stack overlay, and a rotation.

Each trigger SHALL re-read the server count; the shell SHALL NOT derive the count locally (no `count + 1` on a push). The badge SHALL NOT be polled: no timer, repeating delay or polling loop backs it.

#### Scenario: Unread badge shows when count > 0 and hides at zero

- **GIVEN** the unread-count source yields `count = 4`
- **THEN** the Notifikasi nav item renders an unread badge; AND **WHEN** the source yields `count = 0` the badge is absent

#### Scenario: Screen readers hear the unread badge on the item

- **GIVEN** the unread-count source yields `count = 4`
- **THEN** the Notifikasi item's merged semantics node carries the `stateDescription` `notifications_badge`; AND **WHEN** the source yields `count = 0` it carries none

#### Scenario: A failed re-read keeps the current count

- **GIVEN** an `AppShellViewModel` whose construction read yielded `count = 2`
- **WHEN** the source then fails (no count) AND a re-read is triggered
- **THEN** the count was read again AND `uiState.unreadCount == 2` AND the badge is still shown

#### Scenario: Notifikasi section renders the notifications surface

- **WHEN** the Notifikasi section is selected in the composed shell
- **THEN** the shell body renders the `NotificationsScreen` (a node matching `stringResource(Res.string.notifications_title)`)

#### Scenario: A push arrival re-reads the count while the shell is alive

- **GIVEN** an `AppShellViewModel` constructed over a fake unread-count source yielding `count = 1` and an arrival signal at value 0
- **WHEN** the source then yields `count = 3` AND the signal records one arrival
- **THEN** the unread count was read exactly twice (construction + the arrival) AND `uiState.unreadCount == 3` AND the badge is shown

#### Scenario: The arrival value current at construction does not trigger a second read

- **GIVEN** an arrival signal that has already recorded 5 arrivals before the VM is constructed
- **WHEN** the `AppShellViewModel` is constructed over it
- **THEN** the unread count was read exactly once (the construction read)

#### Scenario: A burst of arrivals during an in-flight read costs at most one trailing read

- **GIVEN** an `AppShellViewModel` whose arrival-triggered read is suspended in flight
- **WHEN** the signal records 10 further arrivals before that read completes, and then it completes
- **THEN** the unread count was read at most once more after the in-flight read (not 10 times)

#### Scenario: The first resume is skipped and later resumes re-read

- **GIVEN** an `AppShellViewModel` that has completed its construction read
- **WHEN** `onResumed()` is invoked once
- **THEN** no additional read happens; AND **WHEN** `onResumed()` is invoked again **THEN** the count is read once more

#### Scenario: The composed shell re-reads the count on a lifecycle resume

- **GIVEN** the shell composed in a resumed host with an unread-count fake
- **WHEN** the host lifecycle moves to `STARTED` and back to `RESUMED` (a background → foreground return)
- **THEN** the fake's unread count was read exactly once more than after the initial composition

#### Scenario: The badge is never polled

- **WHEN** inspecting the `AppShellViewModel` and `AppShellScreen` sources (comments stripped)
- **THEN** neither contains a polling loop (`while (`), a repeating `delay(`, or a `Timer`

### Requirement: The tab host hoists onOpenPost, wired at the call site to a root-stack PostDetailRoute push

`HomeScreen` SHALL hoist an `onOpenPost(...)` callback (taking a card's non-PII display fields) and pass it into ALL THREE feed tabs — `NearbyTimelineScreen`, `FollowingTimelineScreen`, and `GlobalTimelineScreen` — exactly as it already hoists `onOpenComposer`. It SHALL additionally hoist an `onOpenPostReply(...)` callback (same non-PII display-field payload — the feed cards' reply shortcut) into all three feed tabs. The actual `PostDetailRoute` **root** back-stack appends SHALL be wired at the **shell** call site (in `screens/routing/AppEntryProvider.kt`, where `appEntryProvider` maps `HomeRoute` → `AppShellScreen(onOpenComposer = { backStack.add(PostCreationRoute) }, onOpenPost = { … backStack.add(PostDetailRoute(...)) }, onOpenPostReply = { … backStack.add(PostDetailRoute(..., focusReplyComposer = true)) })`; `AppShellScreen` forwards both to the Home section's `HomeScreen`), NOT inside `HomeScreen.kt` / `AppShellScreen.kt` (neither holds a back-stack reference, matching the existing composer-FAB wiring). The appended `PostDetailRoute` SHALL be constructed from exactly the card fields (`postId`, `content`, `cityName`, `distanceM`, `createdAtIso`, `likedByViewer`, `replyCount`, `authorUsername`, `authorDisplayName`; never `latitude`/`longitude`, never the author UUID) — with `focusReplyComposer = true` when constructed from `onOpenPostReply` and the default `false` when constructed from the whole-card `onOpenPost` — so the detail surface overlays the section `NavigationBar`, NOT introducing a per-tab `NavDisplay` back stack (still deferred per GitHub issue [#189](https://github.com/aditrioka/nearyou-id/issues/189) `mobile-home-tab-host-per-tab-backstacks` (label `follow-up`)). As of `mobile-following-timeline-screen` the **Following tab is a live feed** and therefore wires `onOpenPost` and `onOpenPostReply` identically to Nearby and Global (the prior "the Following tab is a deferred placeholder and wires no callbacks" clause is removed). The host additionally wires an `onSeeGlobal` lambda into the Following page (per § "Following tab renders the live Following feed"). The Following cards supply `distanceM = null` (Following has no spatial filter).

#### Scenario: Invoking onOpenPost in any feed tab pushes PostDetailRoute onto the root stack

- **GIVEN** the `AppShellScreen` call site (`appEntryProvider`) composed over a test root back stack, or `HomeScreen` composed with a recording `onOpenPost` callback
- **WHEN** a Nearby card's `onOpenPost` is invoked (and again with the Following tab selected and its card's `onOpenPost`, and again with the Global tab)
- **THEN** in each case a `PostDetailRoute` carrying the card's display fields including `authorUsername`/`authorDisplayName` with `focusReplyComposer = false` (and no `latitude`/`longitude`, no author UUID) is appended to the **root** back stack, becoming the current entry over `HomeRoute` — and the Following case carries `distanceM = null`

#### Scenario: Invoking onOpenPostReply pushes the route with focusReplyComposer = true

- **GIVEN** the `AppShellScreen` call site (`appEntryProvider`) composed over a test root back stack
- **WHEN** the Nearby card's `onOpenPostReply` is invoked (and again from the Following tab, and again from the Global tab)
- **THEN** in each case a `PostDetailRoute` carrying the same non-PII display fields with `focusReplyComposer = true` is appended to the **root** back stack

#### Scenario: HomeScreen hoists both callbacks into all three feed tabs; the appends live at the call site; no per-tab NavDisplay

- **WHEN** inspecting `screens/home/HomeScreen.kt`, `screens/shell/AppShellScreen.kt`, and `screens/routing/AppEntryProvider.kt`
- **THEN** `HomeScreen` takes `onOpenPost` and `onOpenPostReply` as hoisted parameters and passes them into all three feed tabs (including `FollowingTimelineScreen`) and holds no back-stack reference, `AppShellScreen` forwards both to the Home-section `HomeScreen`, AND the `backStack.add(PostDetailRoute(...))` appends live at the `AppShellScreen(...)` call site in `appEntryProvider`, AND no per-tab `NavDisplay` / tab-root `NavKey` is introduced

### Requirement: Feed tabs are swipeable via a HorizontalPager synced with the tab row

The Home section's three feeds SHALL be horizontally swipeable: the body below the `PrimaryTabRow` SHALL be a Material 3 `HorizontalPager` whose page order equals the tab order (page 0 = Nearby, page 1 = Following, page 2 = Global). The pager and the tab row SHALL be **bidirectionally synced**: `PrimaryTabRow`'s `selectedTabIndex` is driven by `pagerState.currentPage`; tapping a tab animates the pager to that page (`pagerState.animateScrollToPage`); swiping the pager updates the selected tab once the swipe settles. Swiping left advances to the next feed (Nearby → Following → Global) and swiping right returns to the previous one. The selected feed SHALL remain modeled as a `@Serializable Tab` enum in `rememberSaveable` (the durable selection, kept in sync with the settled pager page), so it survives configuration change and process death on every target including Kotlin/Native. The pager SHALL NOT introduce a per-tab `NavDisplay` or any new tab-root `NavKey`: all three pages compose **directly** under the `HomeRoute` scope, so each feed's `viewModel { }` resolves to the `HomeRoute` store and switching feeds by swipe or tap (or switching bottom-nav sections and returning) does NOT re-fetch (the `HomeRoute`-scoped ViewModels survive). 

#### Scenario: Swiping the pager changes the selected feed tab

- **GIVEN** the Home section composed with the Nearby feed (page 0) selected
- **WHEN** the test performs a horizontal swipe-left gesture on the pager
- **THEN** the pager settles on the Following page (page 1) AND the `PrimaryTabRow` selected tab becomes Following AND a subsequent swipe-right returns to Nearby (page 0)

#### Scenario: Tapping a tab animates the pager to that page

- **GIVEN** the Home section composed with Nearby selected
- **WHEN** the test activates the Global tab
- **THEN** the pager scrolls to the Global page (page 2) AND the Global surface is rendered

#### Scenario: Swiping between feeds does not re-fetch and introduces no per-tab NavDisplay

- **GIVEN** a `FakeNearbyTimelineFlow` + `FakeGlobalTimelineFlow` counting fetch invocations, the Home section composed with Nearby selected (one Nearby fetch having occurred)
- **WHEN** the test swipes to Global (first Global fetch occurs), then swipes back to Nearby, then to Global again
- **THEN** the Nearby fetch count remains 1 AND the Global fetch count remains 1 (no re-fetch on swipe) AND inspecting `HomeScreen.kt` + `screens/routing/NavKeys.kt` shows no per-tab `NavDisplay` and no `NearbyTabRoot`/`FollowingTabRoot`/`GlobalTabRoot` `NavKey`

> The serializable-`Tab` saved-state round-trip (the durable selection kept in sync with the settled pager page) is covered by § "Tab selection is serializable and survives process death".

### Requirement: The tab host hoists onOpenSearch, wired at the call site to a root-stack SearchRoute push

The shell SHALL hoist an `onOpenSearch` callback (no payload — `SearchRoute` is parameterless) invoked by the Home app-bar search action icon (per § "Bottom navigation is a top-level section shell"). Its actual **root** back-stack append SHALL be wired at the `appEntryProvider` call site as `onOpenSearch = { backStack.add(SearchRoute) }`, NOT inside `HomeScreen.kt` / `AppShellScreen.kt` (neither holds a back-stack reference) — exactly the call-site mechanism the existing `onOpenComposer` / `onOpenPost` wiring uses (per § "The tab host hoists onOpenPost, wired at the call site to a root-stack PostDetailRoute push"). `AppShellScreen` SHALL forward `onOpenSearch` to the Home app bar; the appended `SearchRoute` SHALL overlay the section `NavigationBar` (a root-stack entry above `HomeRoute`, mirroring `PostDetailRoute` / `PostCreationRoute`), and SHALL NOT introduce a per-tab `NavDisplay` back stack. This requirement is additive to (and does not modify) the existing `onOpenPost` / `onOpenPostReply` hoist requirement.

#### Scenario: Invoking onOpenSearch pushes SearchRoute onto the root stack

- **GIVEN** the `AppShellScreen` call site (`appEntryProvider`) composed over a test root back stack with the Home section selected
- **WHEN** the Home app bar's search action invokes `onOpenSearch`
- **THEN** a parameterless `SearchRoute` is appended to the **root** back stack, becoming the current entry over `HomeRoute` (overlaying the section `NavigationBar`)

#### Scenario: onOpenSearch is hoisted, not back-stack-bound inside the screens

- **WHEN** inspecting `screens/home/HomeScreen.kt`, `screens/shell/AppShellScreen.kt`, and `screens/routing/AppEntryProvider.kt`
- **THEN** `AppShellScreen` takes/forwards `onOpenSearch` as a hoisted parameter and holds no back-stack reference, AND the `backStack.add(SearchRoute)` append lives at the `AppShellScreen(...)` call site in `appEntryProvider` (the same mechanism as `onOpenComposer`), AND no per-tab `NavDisplay` / tab-root `NavKey` is introduced

#### Scenario: The existing onOpenPost hoist requirement is unchanged

- **WHEN** comparing the live `mobile-home-tab-host` § "The tab host hoists onOpenPost, wired at the call site to a root-stack PostDetailRoute push" requirement before and after this change
- **THEN** that requirement's header and its `onOpenPost` / `onOpenPostReply` scenarios are unmodified by `mobile-search-screen` (the search entry point is added as this separate `onOpenSearch` requirement, avoiding a renamed-header MODIFIED that would not match on archive and that would collide with concurrent feed-tab changes)

### Requirement: The Profil section renders the live self profile

The Profil bottom-nav section SHALL render the live self `ProfileScreen` (per `mobile-profile`) — replacing `ProfilePlaceholderScreen` — for the **authenticated self user**, whose `userId` is resolved from the session/auth layer (NOT a nav arg). The self profile SHALL be rendered **inset-free** in the shell body (it declares no own `Scaffold`/`TopAppBar`; the shell renders no top app bar on the Profil section per § "Bottom navigation is a top-level section shell"), and SHALL issue the profile read (`GET /api/v1/users/{self_id}`) so the section shows real identity / bio / counts. Because the read returns `isSelf = true`, the self profile shows no follow/block/report actions (per `mobile-profile` § "Self vs other-user rendering is driven by isSelf"). The Profil section continues to render NO composer FAB (per § "FAB is absent on the Notifikasi, Pesan and Profil sections").

#### Scenario: The Profil section renders the self profile, not the placeholder

- **GIVEN** the shell composed with the Profil section selected and a MockEngine returning the self profile (`isSelf = true`)
- **WHEN** the Profil section is rendered
- **THEN** the live self `ProfileScreen` is shown (identity / bio / counts) AND the "Profil segera hadir." placeholder copy is NOT present AND no follow/block/report action is rendered

#### Scenario: The Profil section still shows no composer FAB

- **GIVEN** the shell composed with the Profil section selected
- **WHEN** the section is rendered
- **THEN** no composer `FloatingActionButton` is present (the FAB remains Home-section-only)

### Requirement: The tab host hoists onOpenProfile, wired at the call site to a root-stack ProfileRoute push

`HomeScreen` SHALL hoist an `onOpenProfile(authorUserId: String)` callback and pass it into BOTH the Nearby tab content (`NearbyTimelineScreen`) and the Global tab content (`GlobalTimelineScreen`) — exactly as it already hoists `onOpenPost` / `onOpenComposer`. The actual `ProfileRoute(authorUserId)` **root** back-stack append SHALL be wired at the `HomeScreen` call site (in `screens/routing/AppEntryProvider.kt`, where `appEntryProvider` maps `HomeRoute` → `HomeScreen(...)`), NOT inside `HomeScreen.kt` (which holds no back-stack reference, matching the existing `onOpenPost` wiring). The appended `ProfileRoute` SHALL carry only the `authorUserId` (the navigation resource key — never `latitude`/`longitude`, never a token) so the profile surface overlays the `NavigationBar`. `appEntryProvider` SHALL also map `ProfileRoute` → `ProfileScreen` (other-user mode). The Following tab (a deferred placeholder) and the Notifikasi / Pesan / Profil sections wire no `onOpenProfile` for cards (they host no feed cards).

#### Scenario: Invoking onOpenProfile in either feed tab pushes ProfileRoute onto the root stack

- **GIVEN** the `HomeScreen` call site (`appEntryProvider`) composed over a test root back stack, or `HomeScreen` composed with a recording `onOpenProfile` callback, with the Nearby tab selected
- **WHEN** a card's `onOpenProfile` is invoked with an `authorUserId` (and again with the Global tab selected)
- **THEN** in both cases a `ProfileRoute` carrying that `authorUserId` (and no coordinate, no token) is appended to the **root** back stack, becoming the current entry over `HomeRoute`

#### Scenario: HomeScreen hoists onOpenProfile; the append lives at the call site

- **WHEN** inspecting `screens/home/HomeScreen.kt` and `screens/routing/AppEntryProvider.kt`
- **THEN** `HomeScreen` takes `onOpenProfile` as a hoisted parameter and holds no back-stack reference, AND the `backStack.add(ProfileRoute(...))` append plus the `ProfileRoute` → `ProfileScreen` mapping live at the `appEntryProvider` call site (the same mechanism as `onOpenPost`)

### Requirement: The Pesan section hosts the conversation list with an unread number on its nav item

When the Pesan section is selected, the shell body SHALL render `ConversationListScreen` as a section body (per `mobile-chat` § "ConversationListScreen renders the Pesan surface"), with its row tap wired to a root-stack `ChatThreadRoute` push through the shell's hoisted `onOpenChatThread` and its new-message button wired to a root-stack `NewMessageRoute` push through a hoisted `onNewMessage`, both at the `appEntryProvider` call site. Its `ConversationListViewModel` SHALL resolve to the `HomeRoute` store, so the loaded list and the search text survive section switches. The Pesan item's icon SHALL be the Material `chat_bubble` glyph (bundled vectors, outlined when unselected and filled when selected) with `contentDescription = stringResource(Res.string.section_chat_icon_description)`.

The Pesan item SHALL render an M3 `Badge` carrying a number when the caller has conversations with unread messages, sourced from `GET /api/v1/conversations/unread-count` (`chat-conversations`): the count itself, or `stringResource(Res.string.chat_unread_overflow)` ("99+") above 99. Its screen-reader text SHALL be the nav item's own `stateDescription` (as for the Notifikasi badge; never the `Badge`'s, which Material 3 clears): `stringResource(Res.string.chat_nav_unread_a11y, count)` ("{n} percakapan belum dibaca"), or `chat_nav_unread_overflow_a11y` ("Lebih dari 99 percakapan belum dibaca") above 99. The badge SHALL be shown only when the count is above 0, and SHALL stay shown while Pesan is selected, like the Notifikasi badge. A failed or absent read SHALL leave the current count unchanged; the count starts at 0.

The count SHALL be owned by the `HomeRoute`-scoped `AppShellViewModel`, beside the notification count, read through `ConversationsFlow.unreadConversationCount()`, at these moments and no others:
- once at construction;
- once when the Pesan section leaves composition: a switch to another section, or a screen pushed over the shell from Pesan (a thread, "Pesan baru");
- once for each push arrival observed on `NotificationArrivalSignal`, excluding the value current at construction, with arrivals during an in-flight read conflated to at most one trailing read;
- once for each `ON_RESUME` the shell forwards, excluding the first resume after construction.

The two counts SHALL be read independently: leaving Notifikasi reads only the notification count, leaving Pesan reads only the chat count, and a failure or a stall of one read SHALL NOT keep the other from running or change its value (each count has its own arrival collector). The shell SHALL NOT derive the chat count locally and SHALL NOT poll it.

#### Scenario: Pesan section renders the conversation list
- **WHEN** the Pesan section is selected in the composed shell
- **THEN** the shell body renders the conversation list (the list's test tag and its search field, found by tag because the nav label and the list title are both "Pesan") AND no Home feed surface

#### Scenario: A row tap and the new-message button push over the shell
- **GIVEN** the Pesan section showing a loaded list
- **WHEN** a row is tapped, and separately the new-message button
- **THEN** the hoisted `onOpenChatThread` fires with that row's conversation id, partner display fields and `partnerIsPremium` flag, and the hoisted `onNewMessage` fires once; nothing is pushed inside the shell

#### Scenario: The list survives a section switch
- **GIVEN** the Pesan section has loaded its list once
- **WHEN** the user switches to Beranda and back to Pesan
- **THEN** the list is shown without a loading skeleton AND page 1 was read twice: the first load and the silent re-read of the return
- **AND GIVEN** a search typed in Pesan **WHEN** the user switches away and back **THEN** the field still holds the text AND the filtered rows are shown

#### Scenario: The Pesan badge shows the number and hides at zero
- **GIVEN** the count source yields 2
- **THEN** the Pesan item renders a badge reading "2" AND the item's merged semantics node carries the `stateDescription` `chat_nav_unread_a11y` with 2; AND **WHEN** the source yields 99 it reads "99" with `chat_nav_unread_a11y`; AND **WHEN** the source yields 0 the badge is absent

#### Scenario: Above 99 the badge reads 99+
- **GIVEN** the count source yields 100
- **THEN** the badge reads `chat_unread_overflow` ("99+") AND its screen-reader text is `chat_nav_unread_overflow_a11y`

#### Scenario: The badge stays while Pesan is selected
- **GIVEN** the count source yields 3
- **WHEN** the Pesan section is selected
- **THEN** the Pesan item still renders its badge

#### Scenario: Construction, arrival and resume read the chat count
- **GIVEN** an `AppShellViewModel` over a chat count source yielding 1 and an arrival signal at value 0
- **WHEN** the source then yields 4 AND the signal records one arrival, and later `onResumed()` is called twice
- **THEN** the chat count was read three times: at construction, for the arrival and for the second resume (the first resume is skipped) AND `uiState.chatUnreadCount == 4`

#### Scenario: A burst of arrivals during an in-flight read costs at most one trailing read
- **GIVEN** an `AppShellViewModel` whose arrival-triggered chat count read is suspended in flight
- **WHEN** the signal records 10 further arrivals before that read completes, and then it completes
- **THEN** the chat count was read at most once more after the in-flight read

#### Scenario: Leaving a section re-reads only its own count
- **GIVEN** the composed shell with the Pesan section selected
- **WHEN** the user leaves Pesan for Profil
- **THEN** the chat count was read once more AND the notification count was not; AND **WHEN** the user then visits and leaves Notifikasi **THEN** only the notification count is read again

#### Scenario: One failing count does not touch the other
- **GIVEN** an `AppShellViewModel` whose construction read yielded a notification count of 2 and a chat count of 3
- **WHEN** the chat source fails AND a resume triggers both reads with the notification source now yielding 5
- **THEN** `uiState.unreadCount == 5` AND `uiState.chatUnreadCount == 3`

#### Scenario: A stalled read of one count does not hold the other
- **GIVEN** an `AppShellViewModel` whose notification read is suspended on a gate
- **WHEN** an arrival is recorded
- **THEN** the chat count read completes and its value is shown while the notification read is still suspended

#### Scenario: The chat count is never polled
- **WHEN** inspecting the `AppShellViewModel` and `AppShellScreen` sources (comments stripped)
- **THEN** neither contains a polling loop (`while (`), a repeating `delay(`, or a `Timer`

### Requirement: Android back from a section returns to Beranda

On Android, when the Notifikasi, Pesan or Profil section is selected and `HomeRoute` is the top entry of the root back stack, system back (button or gesture) SHALL select the Home section through the same state change as a tap on Beranda, and SHALL NOT leave the app. The unread counts are therefore re-read exactly as on a tap: leaving Notifikasi reads the notification count, leaving Pesan the chat count, leaving Profil neither. Back SHALL always go to Home, never to a previously visited section, and Home comes back as it was left, as after a tap (§ "A section returns as it was left"). With the Home section selected, the shell SHALL NOT handle back, whichever feed tab is open, so the system leaves the app.

The shell's handler SHALL be a `NavigationBackHandler` (docs/11 § 2.3) that is enabled only in that case. A screen pushed over the shell SHALL receive back first, also while it is still opening. Once it is closing, `HomeRoute` is the top entry again and back acts on the section. A sheet, a dialog, the open keyboard and any back handling inside a section SHALL also go before the shell.

On iOS the shell SHALL NOT handle back, so the start-edge swipe does not change the section. The guest home has one section and SHALL NOT handle back either: back closes its login sheet if one is open and leaves the app otherwise.

#### Scenario: Back on each section selects Beranda, then leaves the app
- **GIVEN** the shell on Android with nothing pushed on top
- **WHEN** back is pressed on Notifikasi, on Pesan and on Profil
- **THEN** each time the Home section is selected and the app is not left AND **WHEN** back is pressed again **THEN** the app is left

#### Scenario: Back returns to Beranda as it was left
- **GIVEN** Beranda left on the Global feed tab, scrolled down, for Notifikasi
- **WHEN** back is pressed
- **THEN** the Global feed tab is open AND its first visible post is the one it was left at

#### Scenario: Back on Beranda leaves the app from every feed tab
- **GIVEN** the Home section with the Global feed tab open
- **WHEN** back is pressed
- **THEN** the app is left AND the feed tab does not change first

#### Scenario: Back re-reads the counts like a tap
- **WHEN** back leaves Notifikasi, Pesan and Profil in turn
- **THEN** the first re-reads only the notification count once, the second only the chat count once, and the third neither

#### Scenario: A pushed screen goes first, also while it opens
- **GIVEN** the Profil section and a screen pushed over the shell from it
- **WHEN** back is pressed while the pushed screen's opening animation runs, and separately after it has ended
- **THEN** the pushed screen closes and Profil is still selected

#### Scenario: Back while a pushed screen closes acts on the section
- **GIVEN** the Profil section and a pushed screen whose closing animation runs
- **WHEN** back is pressed
- **THEN** the Home section is selected and the app is not left

#### Scenario: iOS sections ignore back
- **GIVEN** the shell on iOS with the Profil section selected
- **WHEN** a back event reaches the window's navigation event dispatcher
- **THEN** Profil is still selected and the shell has not consumed the event

#### Scenario: The guest home does not handle back
- **GIVEN** the guest home with no sheet open
- **WHEN** back is pressed
- **THEN** the app is left

### Requirement: Feed tab labels stay whole on one line at every text size

Each label of the Home feed tab row (Sekitar, Mengikuti, Global), which the guest home shares, SHALL stay on one line at every system font size, and no word SHALL be broken. When a label at its scaled size does not fit its tab, all three SHALL shrink together to the largest single size at which every one fits, never below the size the label has at the normal font scale; only a label that does not fit even there SHALL end in an ellipsis. At a font scale below 1.0 the labels SHALL have their scaled size, so they follow the smaller setting too. This is the rule and the implementation of the bottom bar labels (§ "Bottom navigation is a top-level section shell (Home / Notifikasi / Pesan / Profil)"). At the normal font scale the row SHALL keep the `titleSmall` size and its layout.

#### Scenario: The labels are whole at the largest font size
- **GIVEN** the feed tab row at a width of 360 dp
- **WHEN** it is composed at font scale 2.0
- **THEN** each label is one line without an ellipsis AND all three have the same font size, above their size at font scale 1.0 and below their scaled size

#### Scenario: The labels follow a font scale below 1.0
- **WHEN** the row is composed at a width of 360 dp and font scale 0.85
- **THEN** all three labels have the `titleSmall` size scaled by 0.85, not their size at font scale 1.0

#### Scenario: The labels keep their size at the normal font scale
- **WHEN** the row is composed at a width of 360 dp and font scale 1.0
- **THEN** all three labels have the `titleSmall` size

### Requirement: A section returns as it was left

When the user leaves a bottom-nav section and returns to it, by a tap or by Android back, the section SHALL show what it showed when it was left:
- **Beranda**: the same feed tab, and each of the three feeds at its own scroll position;
- **Notifikasi** and **Pesan**: the same scroll position;
- **Profil**: the same tab (Postingan or Disukai) and the same scroll position.

A feed SHALL also keep its position while another feed tab is open and while a screen is pushed over the shell, whichever feed tab was open at that moment. Beranda left in the middle of a swipe or of a tab animation SHALL come back on the feed tab that was last at rest.

**New rows.** A list that gains rows above the kept position SHALL follow `mobile-design-system` § "A list stays pinned to the top when items are prepended": a user at the top sees the new row at the top, and a user further down stays on the row they were reading. The section badges tell the second user that something is new.

**How it is kept.** `AppShellScreen` SHALL wrap the section content in one `SaveableStateHolder` keyed by the name of the `Section`, and `HomeScreen` SHALL wrap each feed in another one keyed by the name of the `Tab` and created outside the pager. The key SHALL NOT be the enum value itself, because Android would then not restore the state after it has ended the process. Only saveable state is kept: a hidden section SHALL NOT stay in the composition. A hidden section therefore SHALL NOT request anything, hold a realtime subscription or mark anything as read because its position is kept, and the unread counts SHALL be re-read at the same moments as before.

**What starts fresh.** After a sign-out, an expired session or a new sign-in the shell SHALL open on Beranda with the Nearby feed at the top. A list that a loading, empty or error state replaces while its section is open, for example on a new search in Pesan, SHALL start at the top when rows are shown again. A pull to refresh and a changed radius SHALL behave as without this requirement.

**Accepted limit.** After the user's own new post, Nearby and Global hold their first page of 30 posts again (`mobile-post-creation`). A user further down than that comes back at the end of those 30 posts and SHALL be able to scroll on from there; a user within them stays on the post they were reading. The feed that was open while posting already behaves this way.

**Accepted limit.** A position is kept as a row number and an offset. If a request that was still running when the user left changes the list while its section is hidden, the section comes back at the same row number: off by the rows that were added or removed above it, or, after an error and a retry, at that row number of the new list. A change that lands while the section is open is not affected.

The guest home has one section and SHALL NOT change.

#### Scenario: Beranda keeps its feed tab and position
- **GIVEN** the Global feed tab scrolled down to a later post
- **WHEN** the user opens Notifikasi and taps Beranda
- **THEN** the Global feed tab is selected AND that post is the first visible one AND no feed was requested again

#### Scenario: Every feed keeps its own position
- **GIVEN** the Nearby and the Global feed each scrolled down to a different post, with Global open
- **WHEN** the user opens Pesan, returns to Beranda and selects Nearby
- **THEN** both feeds show the post they were left at

#### Scenario: A pushed screen keeps the feeds that were not open
- **GIVEN** the Nearby feed scrolled down and the Global feed open
- **WHEN** a screen is pushed over the shell and closed again, and the user selects Nearby
- **THEN** the Nearby feed shows the post it was left at

#### Scenario: Notifikasi, Pesan and Profil keep their position
- **GIVEN** each of the three sections scrolled down to a later row
- **WHEN** the user goes to Beranda and back to that section
- **THEN** the row it was left at is the first visible one

#### Scenario: A new conversation row appears above a kept position
- **GIVEN** Pesan left once at the top and once scrolled down, and a message that arrives in another conversation while Beranda is open
- **WHEN** the user returns to Pesan and its re-read lands
- **THEN** in the first case the conversation with the new message is fully visible at the top AND in the second case the first visible row has not changed

#### Scenario: Beranda left in the middle of a swipe
- **GIVEN** the feed pager between two tabs
- **WHEN** the user opens another section and returns to Beranda
- **THEN** the pager rests with no offset on the feed tab it was last at rest on AND the tab row selects that tab

#### Scenario: Hidden sections do no work
- **GIVEN** every section opened once and scrolled down
- **WHEN** the user stays on Profil
- **THEN** the feeds, the notifications list and the conversation list are not in the composition and issue no request AND nothing is marked as read AND leaving Notifikasi and leaving Pesan each re-read their own count exactly once

#### Scenario: A configuration change keeps the hidden sections
- **GIVEN** Beranda left on Global, scrolled down, and Notifikasi open
- **WHEN** the shell's saved state is saved and restored and the user returns to Beranda
- **THEN** the Global feed tab is selected at the post it was left at

#### Scenario: Android ends the app and the user comes back
- **GIVEN** Beranda left on Global, scrolled down, and Notifikasi open
- **WHEN** Android ends the process in the background and the user returns to the app
- **THEN** every saved section and feed is found under its name in the new process, so Notifikasi is open and Beranda returns on Global at the kept position, or at the end of the loaded posts if the new first page is shorter

#### Scenario: An own new post while a feed is scrolled down within its first page
- **GIVEN** the Global feed with two loaded pages, left at a post within the first 30, and the Nearby feed open
- **WHEN** the user publishes a post and selects Global
- **THEN** Global has loaded its first page again AND shows the post it was left at

#### Scenario: An own new post makes the read-limit notice appear or go away
- **GIVEN** the Global feed left at a post within its first 30, and the Nearby feed open
- **WHEN** the user publishes a new post, the reload of Global answers with `upsell.soft` changed, and the user selects Global
- **THEN** Global is at the same post
- **AND** a user who left Global at its very top sees the top again, with the notice first when it is shown

#### Scenario: An own new post while a feed is scrolled down past its first page
- **GIVEN** the Global feed with two loaded pages, left at a post past the first 30, and the Nearby feed open
- **WHEN** the user publishes a post and selects Global
- **THEN** Global has loaded its first page again AND is at the last post of that page AND scrolling on loads the next page

#### Scenario: A new session starts fresh
- **GIVEN** Beranda left on Global, scrolled down
- **WHEN** the user signs out and an account signs in
- **THEN** the shell opens on Beranda with the Nearby feed at the top

#### Scenario: The iPhone keeps sections the same way
- **GIVEN** the shell on iOS with Global open and scrolled down
- **WHEN** the user opens Profil and taps Beranda
- **THEN** the Global feed tab is selected at the post it was left at

### Requirement: A tap on the open section scrolls it to the top

A tap on the bottom-nav item of the section that is already open SHALL scroll the list on screen to its top with an animation. On Beranda this is the list of the open feed tab: the feed tab SHALL NOT change and the other feeds SHALL keep their position. On Profil the top is the profile header. The tap SHALL NOT request anything, reset paging or mark anything as read. A section that shows no list (loading, empty, error) SHALL ignore it, and so SHALL a list that is already at its top.

The request SHALL reach only a list that is on screen at the time of the tap: a feed or section opened later SHALL NOT scroll because of it. A tap on another section SHALL open that section as it was left (§ "A section returns as it was left"). The guest home SHALL NOT change.

#### Scenario: The open section scrolls to its top
- **GIVEN** Notifikasi, Pesan and Profil in turn, each scrolled down
- **WHEN** the item of the open section is tapped
- **THEN** its list is at the top AND no request was issued

#### Scenario: Beranda scrolls only the open feed
- **GIVEN** the Nearby and the Global feed both scrolled down, with Global open
- **WHEN** Beranda is tapped
- **THEN** the Global feed is at the top and still selected AND the Nearby feed, selected next, shows the post it was left at

#### Scenario: A tap that opens a section does not scroll it
- **GIVEN** Pesan scrolled down and left for Notifikasi, whose item was then tapped twice
- **WHEN** Pesan is tapped once
- **THEN** Pesan shows the row it was left at

#### Scenario: A section without a list ignores the tap
- **GIVEN** Notifikasi showing its empty state
- **WHEN** Notifikasi is tapped
- **THEN** the empty state stays AND no request was issued

### Requirement: A sideways swipe on a section opens nothing

A sideways drag on the content of a section SHALL NOT count as a tap on the item under the finger, on Android and on iOS. Taps, vertical scrolling, pull-to-refresh and the swipe between the feed tabs SHALL keep working.

#### Scenario: A swipe on a notification row does not open it

- **GIVEN** Notifikasi with a row that opens a post
- **WHEN** the user drags sideways on that row and lifts the finger inside it
- **THEN** nothing opens AND the row stays unread

#### Scenario: A tap still opens the row

- **WHEN** the user taps the same row
- **THEN** its target opens

#### Scenario: A slanted thumb movement still scrolls

- **GIVEN** a section with a list longer than the screen
- **WHEN** the user moves the finger in an arc that starts more sideways than vertical and then goes up
- **THEN** the list scrolls AND nothing opens

#### Scenario: The feed tabs still swipe

- **WHEN** the user swipes sideways on the Sekitar feed
- **THEN** the next feed tab is shown

