## RENAMED Requirements

- FROM: `### Requirement: Bottom navigation is a top-level section shell (Home / Notifikasi / Pesan / Profil)`
- TO: `### Requirement: Bottom navigation is a top-level section shell (Beranda / Cari / Notifikasi / Pesan / Profil)`

## MODIFIED Requirements

### Requirement: HomeScreen is the Nearby/Following/Global tab host

`HomeScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/home/HomeScreen.kt`) SHALL render the **Home section's content**: the Nearby / Following / Global feeds as a **top tab row**, NOT as the bottom bar (that is the app section shell — see § "Bottom navigation is a top-level section shell"). `HomeScreen` SHALL render a tab row with exactly three feed tabs — Nearby, Following, Global — each labelled via `stringResource` (`Res.string.tab_nearby`, `Res.string.tab_following`, `Res.string.tab_global`) **in Bahasa Indonesia** (per `mobile-design-system` § "User-facing labels are single-language Bahasa Indonesia"). The tabs SHALL be **text-only** above an underline that marks the open feed — NO icon and NO brand-tinted dot, except the radius and its arrow on the Sekitar tab (per § "The feed tab row names the radius and fits its labels" and `mobile-design-system` § "Material 3 icons are the canonical navigation, action, and card affordance"). The body below the tab row SHALL render the selected feed tab's content via a **swipeable `HorizontalPager`** (per § "Feed tabs are swipeable via a HorizontalPager synced with the tab row"): Nearby → `NearbyTimelineScreen`; Following → `FollowingTimelineScreen` (per § "Following tab renders the live Following feed" / `mobile-following-timeline`); Global → `GlobalTimelineScreen`. `HomeScreen` SHALL be **inset-free**: it MUST NOT declare its own `Scaffold` — the app section shell owns the single inset-owning `Scaffold` (per `mobile-design-system` § "The app shell owns a single Scaffold and window insets"); `HomeScreen` renders the tab row + pager under the shell's `innerPadding`. No hardcoded UI string literals SHALL appear in `HomeScreen`. `HomeScreen` SHALL render under `NearYouTheme` (light/dark).

#### Scenario: Home section renders three labelled feed tabs in a top tab row

- **WHEN** a test composes `HomeScreen` under `NearYouTheme` (with fakes for the feed tabs)
- **THEN** the rendered tree contains a tab row with selectable feed tabs whose text matches `stringResource(Res.string.tab_nearby)`, `stringResource(Res.string.tab_following)`, and `stringResource(Res.string.tab_global)` — and NO bottom bar is rendered by `HomeScreen` itself (the bottom nav belongs to the shell)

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

### Requirement: The composer FAB stays at the home level and pushes onto the root back stack

The **Home section** SHALL render a single **icon-only** `FloatingActionButton` (the composer affordance) — visible across all three feed tabs of the Home section — that invokes the injected `onOpenComposer` lambda, which appends `PostCreationRoute` to the **root** back stack (above the shell), so the composer overlays the entire surface including the bottom bar. The FAB SHALL render a Material **icon** (per `mobile-design-system` § "Material 3 icons are the canonical navigation and action affordance") with a `contentDescription` sourced via `stringResource(Res.string.cta_post)` — it SHALL NOT display a visible text label (it is a `FloatingActionButton`, NOT an `ExtendedFloatingActionButton`). The FAB MUST NOT be duplicated per feed tab; it pushes onto the root back stack only. The FAB belongs to the Home section (it is NOT shown on the Cari, Notifikasi, Pesan or Profil sections; Pesan's only button is its own new-message button, `chat_new_message`) and is NOT hosted by a nested `Scaffold` inside `HomeScreen` (the single Scaffold is the shell's; the FAB is rendered in the Home section's inset-free body or the shell's FAB slot gated on the Home section). When the bottom bar hides (§ "The bars hide while a feed is read"), the FAB SHALL move down with it and stay above the system navigation area.

#### Scenario: FAB is icon-only and present on every Home feed tab

- **GIVEN** the Home section composed over a test root back stack (or with a recording `onOpenComposer` callback)
- **WHEN** the FAB is activated while the Nearby feed tab is selected, and again while the Global feed tab is selected
- **THEN** a single `FloatingActionButton` (icon-only — a Material icon with `contentDescription` = `stringResource(Res.string.cta_post)`, no visible text label) is present in both cases AND each activation appends `PostCreationRoute` to the root back stack (or invokes the recording callback)

#### Scenario: FAB is absent on the other sections

- **GIVEN** the shell composed with the Cari, the Notifikasi, the Pesan and the Profil section selected in turn
- **THEN** no composer `FloatingActionButton` (`contentDescription` = `cta_post`) is rendered in any case (the FAB belongs to the Home section only) AND on Pesan the only floating button is the new-message button (`chat_new_message`)

### Requirement: Test coverage for the tab host

The change SHALL ship: (1) a Robolectric shell/host test (`mobile/app/src/androidUnitTest/...`, e.g. `AppShellScreenTest` / extended `HomeScreenTest` / `HomeTabHostScreenTest`) covering the bottom-nav sections, section switching swapping the section body, the three Home feed top-tabs, feed-tab switching swapping the feed body, the composer FAB on the Home section, the **live Profil section and the live Following feed** (the Following page now renders `FollowingTimelineScreen` and issues its fetch), and the Notifikasi badge — added to the `mobile/app/build.gradle.kts` Release-variant test-exclude list (per the `*ScreenTest` convention); (2) a commonTest covering the selected-section + selected-feed-`Tab` saved-state round-trips + the no-re-fetch-on-feed-tab-switch AND no-re-fetch-on-section-switch invariants via fakes (now including the Following fake); (3) an iOS flow test under `mobile/app/src/iosTest/...` (mirroring `HomeTabHostFlowIosTest`) exercising the shell + Home tabs on the simulator, with Kotlin/Native-legal test function names. The obsolete `FollowingTabNoFetchScanTest` (which asserted the Following tab issues no fetch) SHALL be **removed** — the live feed now fetches on first display.

#### Scenario: Shell + tab-host tests exist and are discoverable

- **WHEN** running `./gradlew :mobile:app:testDevDebugUnitTest`
- **THEN** the shell/host Robolectric test and the commonTest serialization + no-re-fetch tests are discovered AND each documented shell/tab-host behavior corresponds to at least one `@Test` AND no `FollowingTabNoFetchScanTest` remains in the source tree

#### Scenario: Shell/host screen test is excluded from the Release variant

- **WHEN** inspecting `mobile/app/build.gradle.kts`
- **THEN** the Release-variant `tasks.withType<Test>()` exclude block lists the shell/host `*ScreenTest` glob alongside the existing `*ScreenTest` exclusions, and `:mobile:app:testDevReleaseUnitTest` passes

### Requirement: Bottom navigation is a top-level section shell (Beranda / Cari / Notifikasi / Pesan / Profil)

The authenticated root surface SHALL be an app **section shell** (`screens/shell/AppShellScreen.kt`): one Material 3 `Scaffold` whose `bottomBar` holds exactly five top-level **sections** in this order: **Beranda**, **Cari**, **Notifikasi**, **Pesan**, **Profil**. This shell `Scaffold` SHALL be the **single inset-owning Scaffold** for the authenticated surface, running edge-to-edge (per `mobile-design-system` § "The app shell owns a single Scaffold and window insets"); section, feed and screen content in its body is inset-free.

**Bottom bar.** The bar SHALL be 48 dp high plus the system navigation area, including a 1 dp line on its top edge. Each item SHALL show only a Material **icon** (a bundled vector drawable, outlined when not selected and filled when selected; the search glyph, which has no filled form, is drawn thicker) with no visible label. All items SHALL have the same width and be at least 48 dp high. Each item SHALL carry its section's name for screen readers through `stringResource` (`section_home`, `section_search`, `section_notifications`, `section_chat`, `section_profile`), the tab role and its selected state. The number in a badge SHALL grow with the text size only as far as the badge stays whole inside the bar. The guest home shares the bar.

**Top bar.** With the Home section selected, the `topBar` slot SHALL render the shared 48 dp top bar with the brand logo centered (`mobile-design-system` § "One 48 dp top bar for every screen"): `Res.drawable.logo_brand_light` under the light scheme and `Res.drawable.logo_brand_dark` under the dark scheme, with `contentDescription = stringResource(Res.string.app_name)`. It SHALL hold no action. The other sections SHALL render no shell top bar; their content draws its own header.

**Sections.** The shell body SHALL render the selected section's content: Beranda → `HomeScreen`; Cari → `SearchScreen` (`mobile-search`); Notifikasi → the notifications surface (`mobile-notifications-list`); Pesan → the conversation list (`mobile-chat` § "ConversationListScreen renders the Pesan surface" and § "The Pesan section hosts the conversation list with an unread number on its nav item"); Profil → the live self profile (§ "The Profil section renders the live self profile"). The selected section SHALL be a `@Serializable` `Section` enum held in `rememberSaveable` (iOS-safe), defaulting to Home. The shell SHALL be the authenticated root surface, mapped from the root `NavDisplay` via `AppEntryProvider`, and the sections SHALL render under the `HomeRoute` NavEntry scope, so their ViewModels resolve to `HomeRoute` scope and nothing is fetched again on a switch. The callbacks of the Cari section (a result, a profile, the paywall) SHALL be hoisted to the `appEntryProvider` call site like those of the other sections. No hardcoded UI string literals SHALL appear in the shell source. The shell SHALL render under `NearYouTheme`.

#### Scenario: Shell renders five sections in bar order and defaults to Home

- **WHEN** a test composes the shell under `NearYouTheme` with fakes
- **THEN** the bottom bar holds five selectable nodes whose content descriptions are the names of Beranda, Cari, Notifikasi, Pesan and Profil, in that order from start to end, each with a Material icon and without a visible label AND the Home section is selected by default (the Home feed surface is rendered)

#### Scenario: The bar keeps its height and target size at every text size

- **GIVEN** the bar at a width of 360 dp without a system navigation area
- **WHEN** it is composed at font scale 1.0 and again at 2.0
- **THEN** it is 48 dp high in both cases AND every item is at least 48 dp wide and 48 dp high

#### Scenario: A badge is not cut off at the largest text size

- **GIVEN** an unread count of 1
- **WHEN** the bar is drawn at font scale 2.0
- **THEN** the badge with the number is whole

#### Scenario: The open section is recognizable without color

- **WHEN** a section is selected
- **THEN** its item shows the filled or thicker glyph AND its node is marked selected AND the other items show their outlined glyph

#### Scenario: Selecting a section swaps the shell body

- **GIVEN** the shell composed with the Home section selected (default)
- **WHEN** the test activates the Notifikasi section
- **THEN** the shell body renders the notifications surface AND no longer renders the Home feed surface

#### Scenario: The Cari section renders the search surface

- **WHEN** the test activates the Cari section
- **THEN** the shell body renders the search field and no back button AND nothing was pushed on the root back stack

#### Scenario: Selected section survives a saved-state round-trip

- **GIVEN** a commonTest that sets the selected `Section` and saves + restores it via the `rememberSaveable` saver, for every `Section` value (`Cari` included)
- **WHEN** the saved value is restored
- **THEN** the restored selection equals the original `Section` (no `SerializationException`) — proving the iOS-safe saved-state path

#### Scenario: Home section shows the centered brand-logo top bar without an action

- **GIVEN** the shell composed with the Home section selected
- **THEN** the tree contains one top bar whose logo image has `contentDescription = stringResource(Res.string.app_name)` AND the bar holds no button AND it is rendered by the shell `Scaffold`'s `topBar` slot

#### Scenario: Logo asset follows the active scheme

- **WHEN** the shell is composed under `NearYouTheme` light and again under `NearYouTheme` dark with the Home section selected
- **THEN** the light composition renders `logo_brand_light` and the dark composition renders `logo_brand_dark`

#### Scenario: Other sections render no shell top bar

- **WHEN** the test activates Cari, Notifikasi, Pesan and Profil in turn
- **THEN** the shell renders no logo bar in any of them

### Requirement: The Notifikasi section hosts the notifications surface with an unread badge on its nav item

The Notifikasi bottom-nav item SHALL render an unread **badge** (a dot on the item's icon) when the caller has unread notifications, sourced from `GET /api/v1/notifications/unread-count` (`{ count }`). The badge is shown only when `count > 0`. A failed or absent read SHALL leave the current count unchanged (the count starts at 0, so a failed first read shows no badge, never an error). Activating the Notifikasi section SHALL render the `NotificationsScreen` (owned by `mobile-notifications-list`) as the section body. The badge's screen-reader text SHALL be the nav item's own `stateDescription`, sourced via `stringResource(Res.string.notifications_badge)` ("Notifikasi belum dibaca"), and SHALL be absent when the badge is: the item is one node for a screen reader, which reads its name and then this state.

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

### Requirement: Feed tabs are swipeable via a HorizontalPager synced with the tab row

The Home section's three feeds SHALL be horizontally swipeable: the body below the tab row SHALL be a `HorizontalPager` whose page order equals the tab order (page 0 = Nearby, page 1 = Following, page 2 = Global). The pager and the tab row SHALL be **bidirectionally synced**: the selected tab is driven by `pagerState.currentPage`, and the underline follows the pager's position while it moves; tapping a tab animates the pager to that page (`pagerState.animateScrollToPage`); swiping the pager updates the selected tab once the swipe settles. Swiping left advances to the next feed (Nearby → Following → Global) and swiping right returns to the previous one. The selected feed SHALL remain modeled as a `@Serializable Tab` enum in `rememberSaveable` (the durable selection, kept in sync with the settled pager page), so it survives configuration change and process death on every target including Kotlin/Native. The pager SHALL NOT introduce a per-tab `NavDisplay` or any new tab-root `NavKey`: all three pages compose **directly** under the `HomeRoute` scope, so each feed's `viewModel { }` resolves to the `HomeRoute` store and switching feeds by swipe or tap (or switching bottom-nav sections and returning) does NOT re-fetch (the `HomeRoute`-scoped ViewModels survive). 

#### Scenario: Swiping the pager changes the selected feed tab

- **GIVEN** the Home section composed with the Nearby feed (page 0) selected
- **WHEN** the test performs a horizontal swipe-left gesture on the pager
- **THEN** the pager settles on the Following page (page 1) AND the selected tab becomes Following AND a subsequent swipe-right returns to Nearby (page 0)

#### Scenario: Tapping a tab animates the pager to that page

- **GIVEN** the Home section composed with Nearby selected
- **WHEN** the test activates the Global tab
- **THEN** the pager scrolls to the Global page (page 2) AND the Global surface is rendered

#### Scenario: Swiping between feeds does not re-fetch and introduces no per-tab NavDisplay

- **GIVEN** a `FakeNearbyTimelineFlow` + `FakeGlobalTimelineFlow` counting fetch invocations, the Home section composed with Nearby selected (one Nearby fetch having occurred)
- **WHEN** the test swipes to Global (first Global fetch occurs), then swipes back to Nearby, then to Global again
- **THEN** the Nearby fetch count remains 1 AND the Global fetch count remains 1 (no re-fetch on swipe) AND inspecting `HomeScreen.kt` + `screens/routing/NavKeys.kt` shows no per-tab `NavDisplay` and no `NearbyTabRoot`/`FollowingTabRoot`/`GlobalTabRoot` `NavKey`

> The serializable-`Tab` saved-state round-trip (the durable selection kept in sync with the settled pager page) is covered by § "Tab selection is serializable and survives process death".

### Requirement: The Pesan section hosts the conversation list with an unread number on its nav item

When the Pesan section is selected, the shell body SHALL render `ConversationListScreen` as a section body (per `mobile-chat` § "ConversationListScreen renders the Pesan surface"), with its row tap wired to a root-stack `ChatThreadRoute` push through the shell's hoisted `onOpenChatThread` and its new-message button wired to a root-stack `NewMessageRoute` push through a hoisted `onNewMessage`, both at the `appEntryProvider` call site. Its `ConversationListViewModel` SHALL resolve to the `HomeRoute` store, so the loaded list and the search text survive section switches. The Pesan item's icon SHALL be the Material `chat_bubble` glyph (bundled vectors, outlined when unselected and filled when selected) and the item's name is `stringResource(Res.string.section_chat)`.

The Pesan item SHALL render an M3 `Badge` carrying a number when the caller has conversations with unread messages, sourced from `GET /api/v1/conversations/unread-count` (`chat-conversations`): the count itself, or `stringResource(Res.string.chat_unread_overflow)` ("99+") above 99. Its screen-reader text SHALL be the nav item's own `stateDescription` (as for the Notifikasi badge; the number itself is not read a second time): `stringResource(Res.string.chat_nav_unread_a11y, count)` ("{n} percakapan belum dibaca"), or `chat_nav_unread_overflow_a11y` ("Lebih dari 99 percakapan belum dibaca") above 99. The badge SHALL be shown only when the count is above 0, and SHALL stay shown while Pesan is selected, like the Notifikasi badge. A failed or absent read SHALL leave the current count unchanged; the count starts at 0.

The count SHALL be owned by the `HomeRoute`-scoped `AppShellViewModel`, beside the notification count, read through `ConversationsFlow.unreadConversationCount()`, at these moments and no others:
- once at construction;
- once when the Pesan section leaves composition: a switch to another section, or a screen pushed over the shell from Pesan (a thread, "Pesan baru");
- once for each push arrival observed on `NotificationArrivalSignal`, excluding the value current at construction, with arrivals during an in-flight read conflated to at most one trailing read;
- once for each `ON_RESUME` the shell forwards, excluding the first resume after construction.

The two counts SHALL be read independently: leaving Notifikasi reads only the notification count, leaving Pesan reads only the chat count, and a failure or a stall of one read SHALL NOT keep the other from running or change its value (each count has its own arrival collector). The shell SHALL NOT derive the chat count locally and SHALL NOT poll it.

#### Scenario: Pesan section renders the conversation list
- **WHEN** the Pesan section is selected in the composed shell
- **THEN** the shell body renders the conversation list (the list's test tag and its search field) AND no Home feed surface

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

On Android, when the Cari, Notifikasi, Pesan or Profil section is selected and `HomeRoute` is the top entry of the root back stack, system back (button or gesture) SHALL select the Home section through the same state change as a tap on Beranda, and SHALL NOT leave the app. The unread counts are therefore re-read exactly as on a tap: leaving Notifikasi reads the notification count, leaving Pesan the chat count, leaving Cari or Profil neither. Back SHALL always go to Home, never to a previously visited section, and Home comes back as it was left, as after a tap (§ "A section returns as it was left"). With the Home section selected, the shell SHALL NOT handle back, whichever feed tab is open, so the system leaves the app.

The shell's handler SHALL be a `NavigationBackHandler` (docs/11 § 2.3) that is enabled only in that case. A screen pushed over the shell SHALL receive back first, also while it is still opening. Once it is closing, `HomeRoute` is the top entry again and back acts on the section. A sheet, a dialog, the open keyboard and any back handling inside a section SHALL also go before the shell.

On iOS the shell SHALL NOT handle back, so the start-edge swipe does not change the section. The guest home has one section and SHALL NOT handle back either: back closes its login sheet if one is open and leaves the app otherwise.

#### Scenario: Back on each section selects Beranda, then leaves the app
- **GIVEN** the shell on Android with nothing pushed on top
- **WHEN** back is pressed on Cari, on Notifikasi, on Pesan and on Profil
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

### Requirement: A section returns as it was left

When the user leaves a bottom-nav section and returns to it, by a tap or by Android back, the section SHALL show what it showed when it was left:
- **Beranda**: the same feed tab, and each of the three feeds at its own scroll position;
- **Cari**: the same query, with its results at the same scroll position;
- **Notifikasi** and **Pesan**: the same scroll position;
- **Profil**: the same tab (Postingan or Disukai) and the same scroll position.

A feed SHALL also keep its position while another feed tab is open and while a screen is pushed over the shell, whichever feed tab was open at that moment. Beranda left in the middle of a swipe or of a tab animation SHALL come back on the feed tab that was last at rest.

**New rows.** A list that gains rows above the kept position SHALL follow `mobile-design-system` § "A list stays pinned to the top when items are prepended": a user at the top sees the new row at the top, and a user further down stays on the row they were reading. The section badges tell the second user that something is new.

**How it is kept.** `AppShellScreen` SHALL wrap the section content in one `SaveableStateHolder` keyed by the name of the `Section`, and `HomeScreen` SHALL wrap each feed in another one keyed by the name of the `Tab` and created outside the pager. The key SHALL NOT be the enum value itself, because Android would then not restore the state after it has ended the process. Only saveable state is kept: a hidden section SHALL NOT stay in the composition. A hidden section therefore SHALL NOT request anything, hold a realtime subscription or mark anything as read because its position is kept, and the unread counts SHALL be re-read at the same moments as before.

**What starts fresh.** After a sign-out, an expired session or a new sign-in the shell SHALL open on Beranda with the Nearby feed at the top. A list that a loading, empty or error state replaces while its section is open, for example on a new search in Cari or Pesan, SHALL start at the top when rows are shown again. A pull to refresh and a changed radius SHALL behave as without this requirement.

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

#### Scenario: Cari, Notifikasi, Pesan and Profil keep their position
- **GIVEN** each of the four sections scrolled down to a later row, Cari after a search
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

A tap on the bottom-nav item of the section that is already open SHALL scroll the list on screen to its top with an animation. On Beranda this is the list of the open feed tab: the feed tab SHALL NOT change and the other feeds SHALL keep their position. On Profil the top is the profile header. On Beranda the tap SHALL also bring hidden bars back (§ "The bars hide while a feed is read"). The tap SHALL NOT request anything, reset paging or mark anything as read. A section that shows no list (loading, empty, error) SHALL ignore it, and so SHALL a list that is already at its top.

The request SHALL reach only a list that is on screen at the time of the tap: a feed or section opened later SHALL NOT scroll because of it. A tap on another section SHALL open that section as it was left (§ "A section returns as it was left"). The guest home SHALL NOT change.

#### Scenario: The open section scrolls to its top
- **GIVEN** Cari with results, Notifikasi, Pesan and Profil in turn, each scrolled down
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

A sideways drag on the content of a section SHALL NOT count as a tap on the item under the finger, on Android and on iOS. Taps, vertical scrolling, pull-to-refresh and the swipe between the feed tabs SHALL keep working, with the bars shown and with the bars hidden.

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

- **WHEN** the user swipes sideways on the Sekitar feed, once with the bars shown and once with the bars hidden
- **THEN** the next feed tab is shown each time AND nothing opens

## REMOVED Requirements

### Requirement: The tab host hoists onOpenSearch, wired at the call site to a root-stack SearchRoute push

**Reason**: Cari is a section of the shell now, so there is no search action in the top bar and no `SearchRoute` to push.

**Migration**: Open the section with `Section.Cari`. `onOpenSearch`, `SearchRoute` and `SHELL_SEARCH_ACTION_TAG` are deleted. The section's own callbacks are hoisted like those of the other sections (§ "Bottom navigation is a top-level section shell (Beranda / Cari / Notifikasi / Pesan / Profil)").

### Requirement: Feed tab labels stay whole on one line at every text size

**Reason**: The labels no longer shrink to fit. The row scrolls sideways when large text does not fit, and the Sekitar tab also carries the radius.

**Migration**: § "The feed tab row names the radius and fits its labels".

## ADDED Requirements

### Requirement: The feed tab row names the radius and fits its labels

The Home feed tab row (Sekitar, Mengikuti, Global), which the guest home shares, SHALL be 48 dp high, including a 1 dp line on its bottom edge. Its labels SHALL use the `feedTab` text style: bold and `onSurface` on the open feed, `onSurfaceVariant` on the others. One underline in `primary` SHALL mark the open feed, slightly wider than its label, and follow the pager while it moves. Each tab SHALL carry the tab role and its selected state and be at least 48 dp high and wide.

**Radius.** When the viewer has granted the location permission, the Sekitar tab SHALL show the selected radius after its label and a down arrow after that ("Sekitar 20 km", `radius_value_km`), whichever feed is open. Without the permission, before it is known, and on the guest home the tab SHALL say only "Sekitar". A tap on Sekitar while another feed is open SHALL open the Nearby feed and nothing else. A tap on Sekitar while it is the open feed SHALL open the radius sheet (`mobile-nearby-radius-slider`) when a radius is shown, and SHALL do nothing otherwise. For a screen reader the tab SHALL be one node that reads the label and the radius, and while it is the open feed its action SHALL be named `radius_change_cd` ("Ubah radius").

**Fit.** The three tabs SHALL share the row's width in the ratio 1.35 : 1 : 1, and no tab SHALL be narrower than its content. Each label SHALL stay on one line, whole, at its scaled size: no shrinking, no ellipsis, no break. When the tabs do not fit the width together, the row SHALL scroll sideways, and the open tab SHALL be scrolled into view.

#### Scenario: The labels are whole at the largest font size
- **GIVEN** the feed tab row at a width of 360 dp with the radius shown
- **WHEN** it is composed at font scale 2.0
- **THEN** each label is one line without an ellipsis at its full scaled size AND the row can be scrolled sideways AND selecting Global brings its tab fully into view

#### Scenario: The row fits a small phone at the normal font size
- **WHEN** the row is composed at a width of 360 dp and font scale 1.0 with "Sekitar 100 km"
- **THEN** all three tabs are fully visible without scrolling

#### Scenario: The Sekitar tab shows the radius
- **GIVEN** a viewer with location permission
- **THEN** the Sekitar tab reads "Sekitar 20 km" AND still does so while Global is open

#### Scenario: Without location permission there is no radius
- **GIVEN** a viewer who denied the location permission
- **WHEN** Sekitar is open and its tab is tapped
- **THEN** the tab reads only "Sekitar" AND no sheet opens

#### Scenario: A tap from another feed opens the feed only
- **GIVEN** the Global feed open
- **WHEN** Sekitar is tapped once
- **THEN** the Nearby feed is open AND no sheet is open; AND **WHEN** it is tapped again **THEN** the radius sheet opens

### Requirement: The bars hide while a feed is read

On Beranda and on the guest home the logo bar, the feed tab row and the bottom bar SHALL make room for the posts while the user scrolls down, and return when the user scrolls up:

- **Follow.** While the finger moves, the bars SHALL follow it 1:1: a scroll of 96 dp hides the logo bar and the tab row completely, and the bottom bar with its system navigation area hides over the same distance. A scroll up SHALL bring them back in the same way from any position in the list, before the list itself moves. A fling SHALL carry the posts as far as it would with bars that stay.
- **Settle.** When the finger is lifted and the list has come to rest with the bars half hidden, they SHALL finish within 200 ms in the direction of the last scroll. A new scroll SHALL stop that movement.
- **Status bar.** The area of the system status bar SHALL keep its background, so no post is drawn under it.
- **Content.** The posts SHALL use the room that becomes free. The composer button SHALL follow the bottom bar and keep 16 dp to the system navigation area.

The bars SHALL be fully shown again when another section is opened, when the pager moves to another feed, on a tap on the Beranda item, when the user comes back from a pushed screen, and when the open feed shows no list. They SHALL NOT hide when the feed is too short to scroll. They SHALL NOT hide while a screen reader (TalkBack, VoiceOver) is on, and SHALL return when one is turned on. A kept scroll position (§ "A section returns as it was left") SHALL NOT depend on the bars. The other sections and pushed screens SHALL keep their bars.

Where the system asks for less motion, the settling SHALL be immediate; following the finger stays.

#### Scenario: Scrolling down hides the bars and gives the room to the posts
- **GIVEN** Beranda with a feed longer than the screen
- **WHEN** the user scrolls down by more than 96 dp
- **THEN** the logo bar, the feed tab row and the bottom bar are not on screen AND the feed is as high as the window below the status bar AND the composer button is still on screen

#### Scenario: A fling keeps its speed
- **GIVEN** a feed longer than the screen
- **WHEN** the same fling is made once with bars that hide and once with a screen reader on, so that they stay
- **THEN** the posts travel the same distance on the screen, within a few percent

#### Scenario: Scrolling up brings them back from the middle of the list
- **GIVEN** the bars hidden and the feed far from its top
- **WHEN** the user scrolls up by 96 dp
- **THEN** all three bars are fully shown AND the first visible post has not changed

#### Scenario: Half-hidden bars finish in the last direction
- **WHEN** the user scrolls down by 30 dp and lifts the finger
- **THEN** within 200 ms the bars are hidden; AND **WHEN** the user then scrolls up by 30 dp and lifts the finger **THEN** within 200 ms they are shown

#### Scenario: The bars return on a change of place
- **GIVEN** the bars hidden on the Global feed
- **WHEN** the user swipes to another feed
- **THEN** the bars are fully shown; AND **WHEN** the user hides them again, and the feed is replaced by its error state **THEN** they are fully shown

#### Scenario: A short feed keeps the bars
- **GIVEN** a feed whose posts fit the screen
- **WHEN** the user drags up
- **THEN** the bars stay

#### Scenario: A screen reader keeps the bars
- **GIVEN** a screen reader is on
- **WHEN** the feed is scrolled down
- **THEN** the bars stay

#### Scenario: Other sections keep their bars
- **WHEN** Notifikasi, Pesan or Profil is scrolled down
- **THEN** the bottom bar stays
