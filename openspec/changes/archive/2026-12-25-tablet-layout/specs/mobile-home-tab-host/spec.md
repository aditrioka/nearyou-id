## ADDED Requirements

### Requirement: A side bar replaces the bottom bar on a tablet

In a tablet window (`mobile-app-scaffold` § "A tablet window shows pages in one column") a signed-in user SHALL see a **side bar** at the start edge instead of the bottom bar, the logo bar and the floating buttons of Beranda and Pesan:

- **Place.** It is 80 dp wide, stands between the status bar and the bottom edge, and has a 1 dp line on its inner side. It SHALL stay in place, without being drawn anew at another position, on every page of the signed-in user: the sections and every page over them.
- **Content**, from top to bottom: the brand logo (as in the logo bar), the five sections in the order of the bottom bar, and at the bottom one round button. Each item is at least 48 dp in both directions, with the same glyphs, badges, names and roles for a screen reader as in the bottom bar.
- **Button.** The composer button (`cta_post`); while the Pesan section is selected, the new-message button (`chat_new_message`). A tap SHALL NOT open a second copy of a page that is already on top.
- **Selected section.** The section below the open page stays selected.
- **Reading order.** A screen reader SHALL read the side bar as one group, before the page.

A tap on a section SHALL close every page over the shell and show that section. When a page is open, a tap on the selected section SHALL only close the page, and the section is as it was left. Without an open page it SHALL scroll the list to the top, as the bottom bar does.

While the composer, the post editor or the profile editor is open, also under another page, the items and the button SHALL be dimmed, marked as disabled for a screen reader, and SHALL NOT answer a tap, so a draft is only given up through the page's own close button.

The badges SHALL follow the shell's counts (§ "Notifikasi nav item shows an unread badge") while another page is open, and the counts SHALL be read again when the app returns to the foreground with a page open.

The feed tab row SHALL stay in place while a feed is read, and the feeds SHALL lie below it.

A new session SHALL start with Beranda selected.

#### Scenario: The side bar takes over from the bars of a phone

- **GIVEN** a signed-in user in a window of 1280 x 800 dp
- **THEN** the side bar shows the logo, the five sections and the composer button AND there is no bottom bar, no logo bar and no second composer button

#### Scenario: It stays while a post is open

- **WHEN** a post is opened from Beranda
- **THEN** the side bar is at the same place with Beranda selected, at every moment of the change

#### Scenario: A section closes the open page

- **GIVEN** a post opened from Beranda, and an author's profile opened from that post
- **WHEN** the user taps Notifikasi
- **THEN** Notifikasi is shown AND the root back stack holds only `HomeRoute`

#### Scenario: The selected section brings back the feed as it was

- **GIVEN** a feed scrolled down and a post opened from it
- **WHEN** the user taps Beranda
- **THEN** the feed is at the place where it was left; AND **WHEN** the user taps Beranda again **THEN** it scrolls to its top

#### Scenario: A draft is not lost to a tap

- **GIVEN** the composer with typed text
- **WHEN** the user taps Notifikasi in the side bar
- **THEN** the composer and its text are still there

#### Scenario: The button follows the section

- **WHEN** Pesan is selected **THEN** the button of the side bar opens "Pesan baru"; AND **WHEN** Profil is selected **THEN** it opens the composer

#### Scenario: Badges change while a post is open

- **GIVEN** a post opened over Beranda and no badge
- **WHEN** a push arrives and the unread count is 2
- **THEN** the Notifikasi item of the side bar shows its badge

#### Scenario: Another session starts on Beranda

- **GIVEN** Profil selected in a tablet window
- **WHEN** the user signs out and signs in again
- **THEN** Beranda is selected

## MODIFIED Requirements

### Requirement: Bottom navigation is a top-level section shell (Beranda / Cari / Notifikasi / Pesan / Profil)

The authenticated root surface SHALL be an app **section shell** (`screens/shell/AppShellScreen.kt`): one Material 3 `Scaffold` whose `bottomBar` holds exactly five top-level **sections** in this order: **Beranda**, **Cari**, **Notifikasi**, **Pesan**, **Profil**. This shell `Scaffold` SHALL be the **single inset-owning Scaffold** for the authenticated surface, running edge-to-edge (per `mobile-design-system` § "The app shell owns a single Scaffold and window insets"); section, feed and screen content in its body is inset-free. In a tablet window the shell SHALL render neither the bottom bar nor the logo bar (§ "A side bar replaces the bottom bar on a tablet"); what follows about these two bars is about every other window.

**Bottom bar.** The bar SHALL be 48 dp high plus the system navigation area, including a 1 dp line on its top edge. Each item SHALL show only a Material **icon** (a bundled vector drawable, outlined when not selected and filled when selected; the search glyph, which has no filled form, is drawn thicker) with no visible label. All items SHALL have the same width and be at least 48 dp high. Each item SHALL carry its section's name for screen readers through `stringResource` (`section_home`, `section_search`, `section_notifications`, `section_chat`, `section_profile`), the tab role and its selected state. The number in a badge SHALL grow with the text size only as far as the badge stays whole inside the bar. The guest home shares the bar.

**Top bar.** With the Home section selected, the `topBar` slot SHALL render the shared 48 dp top bar with the brand logo centered (`mobile-design-system` § "One 48 dp top bar for every screen"): `Res.drawable.logo_brand_light` under the light scheme and `Res.drawable.logo_brand_dark` under the dark scheme, with `contentDescription = stringResource(Res.string.app_name)`. It SHALL hold no action. The other sections SHALL render no shell top bar; their content draws its own header.

**Sections.** The shell body SHALL render the selected section's content: Beranda → `HomeScreen`; Cari → `SearchScreen` (`mobile-search`); Notifikasi → the notifications surface (`mobile-notifications-list`); Pesan → the conversation list (`mobile-chat` § "ConversationListScreen renders the Pesan surface" and § "The Pesan section hosts the conversation list with an unread number on its nav item"); Profil → the live self profile (§ "The Profil section renders the live self profile"). The selected section SHALL be a `@Serializable` `Section` enum, defaulting to Home. It SHALL be saved with `rememberSaveable` (iOS-safe) by the navigation host, which shares it with the side bar, or by the shell itself where there is no host around it. The shell SHALL be the authenticated root surface, mapped from the root `NavDisplay` via `AppEntryProvider`, and the sections SHALL render under the `HomeRoute` NavEntry scope, so their ViewModels resolve to `HomeRoute` scope and nothing is fetched again on a switch. The callbacks of the Cari section (a result, a profile, the paywall) SHALL be hoisted to the `appEntryProvider` call site like those of the other sections. No hardcoded UI string literals SHALL appear in the shell source. The shell SHALL render under `NearYouTheme`.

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

### Requirement: The composer FAB stays at the home level and pushes onto the root back stack

The **Home section** SHALL render a single **icon-only** `FloatingActionButton` (the composer affordance) — visible across all three feed tabs of the Home section — that invokes the injected `onOpenComposer` lambda, which appends `PostCreationRoute` to the **root** back stack (above the shell), so the composer overlays the entire surface including the bottom bar. The FAB SHALL render a Material **icon** (per `mobile-design-system` § "Material 3 icons are the canonical navigation and action affordance") with a `contentDescription` sourced via `stringResource(Res.string.cta_post)` — it SHALL NOT display a visible text label (it is a `FloatingActionButton`, NOT an `ExtendedFloatingActionButton`). It SHALL be a circle of 56 dp in `primary` with an `onPrimary` icon, on the guest home as well. The FAB MUST NOT be duplicated per feed tab; it pushes onto the root back stack only. In a tablet window the button stands in the side bar instead (§ "A side bar replaces the bottom bar on a tablet"), and the Home section SHALL render none. The FAB belongs to the Home section (it is NOT shown on the Cari, Notifikasi, Pesan or Profil sections; Pesan's only button is its own new-message button, `chat_new_message`) and is NOT hosted by a nested `Scaffold` inside `HomeScreen` (the single Scaffold is the shell's; the FAB is rendered in the Home section's inset-free body or the shell's FAB slot gated on the Home section). When the bottom bar hides (§ "The bars hide while a feed is read"), the FAB SHALL move down with it and stay above the system navigation area.

#### Scenario: FAB is icon-only and present on every Home feed tab

- **GIVEN** the Home section composed over a test root back stack (or with a recording `onOpenComposer` callback)
- **WHEN** the FAB is activated while the Nearby feed tab is selected, and again while the Global feed tab is selected
- **THEN** a single `FloatingActionButton` (icon-only — a Material icon with `contentDescription` = `stringResource(Res.string.cta_post)`, no visible text label) is present in both cases AND each activation appends `PostCreationRoute` to the root back stack (or invokes the recording callback)

#### Scenario: FAB is a circle in the main color

- **WHEN** the composer button is drawn in the light and in the dark theme
- **THEN** it is 56 dp wide and high AND its edge at the middle of a side is `primary` AND its corner is not painted

#### Scenario: FAB is absent on the other sections

- **GIVEN** the shell composed with the Cari, the Notifikasi, the Pesan and the Profil section selected in turn
- **THEN** no composer `FloatingActionButton` (`contentDescription` = `cta_post`) is rendered in any case (the FAB belongs to the Home section only) AND on Pesan the only floating button is the new-message button (`chat_new_message`)

### Requirement: The bars hide while a feed is read

On Beranda and on the guest home the logo bar, the feed tab row and the bottom bar SHALL make room for the posts while the user scrolls down, and return when the user scrolls up. In a tablet window there is nothing to hide, and the feed tab row SHALL stay:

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

### Requirement: The Pesan section hosts the conversation list with an unread number on its nav item

When the Pesan section is selected, the shell body SHALL render `ConversationListScreen` as a section body (per `mobile-chat` § "ConversationListScreen renders the Pesan surface"), with its row tap wired to a root-stack `ChatThreadRoute` push through the shell's hoisted `onOpenChatThread` and its new-message button wired to a root-stack `NewMessageRoute` push through a hoisted `onNewMessage`, both at the `appEntryProvider` call site; on a tablet the side bar's button does the latter (§ "A side bar replaces the bottom bar on a tablet"), and on a wide one the thread opens beside the list (`mobile-chat` § "Pesan shows the list and the conversation side by side on a wide tablet"). Its `ConversationListViewModel` SHALL resolve to the `HomeRoute` store, so the loaded list and the search text survive section switches. The Pesan item's icon SHALL be the Material `chat_bubble` glyph (bundled vectors, outlined when unselected and filled when selected) and the item's name is `stringResource(Res.string.section_chat)`.

The Pesan item SHALL render an M3 `Badge` carrying a number when the caller has conversations with unread messages, sourced from `GET /api/v1/conversations/unread-count` (`chat-conversations`): the count itself, or `stringResource(Res.string.chat_unread_overflow)` ("99+") above 99. Its screen-reader text SHALL be the nav item's own `stateDescription` (as for the Notifikasi badge; the number itself is not read a second time): `stringResource(Res.string.chat_nav_unread_a11y, count)` ("{n} percakapan belum dibaca"), or `chat_nav_unread_overflow_a11y` ("Lebih dari 99 percakapan belum dibaca") above 99. The badge SHALL be shown only when the count is above 0, and SHALL stay shown while Pesan is selected, like the Notifikasi badge. A failed or absent read SHALL leave the current count unchanged; the count starts at 0.

The count SHALL be owned by the `HomeRoute`-scoped `AppShellViewModel`, beside the notification count, read through `ConversationsFlow.unreadConversationCount()`, at these moments and no others:
- once at construction;
- once when the Pesan section leaves composition: a switch to another section, or a screen pushed over the shell from Pesan (a thread, "Pesan baru");
- once each time a conversation opens beside the list, is marked as read there, or the user sends a message in it there: Pesan does not leave the composition then;
- once for each push arrival observed on `NotificationArrivalSignal`, excluding the value current at construction, with arrivals during an in-flight read conflated to at most one trailing read;
- once for each `ON_RESUME` the shell forwards, excluding the first resume after construction; beside a page that covers the shell on a tablet, the side bar forwards it instead, and never both.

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

#### Scenario: Reading beside the list updates the badge
- **GIVEN** a window of 1280 x 800 dp, Pesan selected and two unread conversations
- **WHEN** the first one is opened and marked as read
- **THEN** the badge reads "1" while the conversation is still open

#### Scenario: A return to the app reads the counts once beside a conversation
- **GIVEN** a conversation open beside the list
- **WHEN** the app goes to the background and comes back
- **THEN** each count is read once for that return
