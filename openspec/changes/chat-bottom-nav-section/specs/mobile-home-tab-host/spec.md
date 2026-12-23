## RENAMED Requirements

- FROM: `### Requirement: Bottom navigation is a top-level section shell (Home / Notifikasi / Profil)`
- TO: `### Requirement: Bottom navigation is a top-level section shell (Home / Notifikasi / Pesan / Profil)`

## MODIFIED Requirements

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

### Requirement: The composer FAB stays at the home level and pushes onto the root back stack

The **Home section** SHALL render a single **icon-only** `FloatingActionButton` (the composer affordance) — visible across all three feed tabs of the Home section — that invokes the injected `onOpenComposer` lambda, which appends `PostCreationRoute` to the **root** back stack (above the shell), so the composer overlays the entire surface including the bottom `NavigationBar`. The FAB SHALL render a Material **icon** (per `mobile-design-system` § "Material 3 icons are the canonical navigation and action affordance") with a `contentDescription` sourced via `stringResource(Res.string.cta_post)` — it SHALL NOT display a visible text label (it is a `FloatingActionButton`, NOT an `ExtendedFloatingActionButton`). The FAB MUST NOT be duplicated per feed tab; it pushes onto the root back stack only. The FAB belongs to the Home section (it is NOT shown on the Notifikasi, Pesan or Profil sections; Pesan's only button is its own new-message button, `chat_new_message`) and is NOT hosted by a nested `Scaffold` inside `HomeScreen` (the single Scaffold is the shell's; the FAB is rendered in the Home section's inset-free body or the shell's FAB slot gated on the Home section).

#### Scenario: FAB is icon-only and present on every Home feed tab

- **GIVEN** the Home section composed over a test root back stack (or with a recording `onOpenComposer` callback)
- **WHEN** the FAB is activated while the Nearby feed tab is selected, and again while the Global feed tab is selected
- **THEN** a single `FloatingActionButton` (icon-only — a Material icon with `contentDescription` = `stringResource(Res.string.cta_post)`, no visible text label) is present in both cases AND each activation appends `PostCreationRoute` to the root back stack (or invokes the recording callback)

#### Scenario: FAB is absent on the Notifikasi, Pesan and Profil sections

- **GIVEN** the shell composed with the Notifikasi section selected, again with the Pesan section selected, and again with the Profil section selected
- **THEN** no composer `FloatingActionButton` (`contentDescription` = `cta_post`) is rendered in any case (the FAB belongs to the Home section only) AND on Pesan the only floating button is the new-message button (`chat_new_message`)

### Requirement: Test coverage for the tab host

The change SHALL ship: (1) a Robolectric shell/host test (`mobile/app/src/androidUnitTest/...`, e.g. `AppShellScreenTest` / extended `HomeScreenTest` / `HomeTabHostScreenTest`) covering the bottom-nav sections, section switching swapping the section body, the three Home feed top-tabs, feed-tab switching swapping the feed body, the composer FAB on the Home section, the **Profil placeholder and the live Following feed** (the Following page now renders `FollowingTimelineScreen` and issues its fetch), and the Notifikasi badge — added to the `mobile/app/build.gradle.kts` Release-variant test-exclude list (per the `*ScreenTest` convention); (2) a commonTest covering the selected-section + selected-feed-`Tab` saved-state round-trips + the no-re-fetch-on-feed-tab-switch AND no-re-fetch-on-section-switch invariants via fakes (now including the Following fake); (3) an iOS flow test under `mobile/app/src/iosTest/...` (mirroring `HomeTabHostFlowIosTest`) exercising the shell + Home tabs on the simulator, with Kotlin/Native-legal test function names. The obsolete `FollowingTabNoFetchScanTest` (which asserted the Following tab issues no fetch) SHALL be **removed** — the live feed now fetches on first display.

#### Scenario: Shell + tab-host tests exist and are discoverable

- **WHEN** running `./gradlew :mobile:app:testDevDebugUnitTest`
- **THEN** the shell/host Robolectric test and the commonTest serialization + no-re-fetch tests are discovered AND each documented shell/tab-host behavior corresponds to at least one `@Test` AND no `FollowingTabNoFetchScanTest` remains in the source tree

#### Scenario: Shell/host screen test is excluded from the Release variant

- **WHEN** inspecting `mobile/app/build.gradle.kts`
- **THEN** the Release-variant `tasks.withType<Test>()` exclude block lists the shell/host `*ScreenTest` glob alongside the existing `*ScreenTest` exclusions, and `:mobile:app:testDevReleaseUnitTest` passes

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

## ADDED Requirements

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

## REMOVED Requirements

### Requirement: The Home brand app bar exposes a Pesan action that opens the conversation list

**Reason**: Pesan is a bottom-nav section (`chat-bottom-nav-section`), so the Home app bar's chat icon would be a second way into the same list, and mockup frame 1 has none. `ConversationListRoute`, which it pushed, is retired.

**Migration**: Open the list from the Pesan item in the bottom bar (§ "The Pesan section hosts the conversation list with an unread number on its nav item"). The Home app bar keeps its search action.
