## ADDED Requirements

### Requirement: Messages of one person form a group with one time

Messages that follow each other and come from the same person SHALL form a group (mockup frame 5). Only the last message of a group SHALL have the time label below its bubble, on the sender's side, and only its bubble SHALL have the small tail corner. Every other message SHALL show no time.

A pure function SHALL decide whether a message is the last of its group from the message and the next newer one. It is the last when at least one of these holds:
- there is no newer message;
- the newer message is from the other person;
- the newer message starts a local calendar day;
- the newer message has another read state;
- the newer message was sent more than 15 minutes later.

A redacted message SHALL count like any other. A bubble SHALL be at most 76% of the list's width.

#### Scenario: Two messages in a row share one time
- **GIVEN** partner messages at 09.10 and 09.12, then an own message at 09.13
- **WHEN** the thread renders
- **THEN** exactly two time labels are shown: "09.12" and "09.13"

#### Scenario: Every cause ends a group
- **WHEN** the function is called with no newer message, with a newer message of the other person, of a new day, of another read state, and 16 minutes later
- **THEN** it returns true each time AND it returns false for a newer message of the same person, day and read state 15 minutes later

#### Scenario: A long message leaves room on the other side
- **GIVEN** a thread on a 411 dp wide screen
- **WHEN** a message of several lines renders
- **THEN** its bubble is at most 76% of the list's content width

### Requirement: The newest message stays visible above the input

The message list SHALL keep its lower edge in place when its height changes. When the keyboard, a banner or the shared-post preview takes space from it, the message that stood directly above the input SHALL still stand there, and the messages above it move up. When the space comes back, the same message SHALL stay above the input.

A thread SHALL open at its newest message. A thread that does not fill the screen SHALL start at the top, below the header, and SHALL NOT move while it still fits. Loading an older page SHALL NOT move the messages on screen, and a new newest message SHALL be scrolled into view, also for a reader further up.

#### Scenario: The keyboard does not cover the newest message
- **GIVEN** a thread longer than the screen, opened at its newest message
- **WHEN** the height of the list shrinks by 300 dp
- **THEN** the newest message is fully visible directly above the input

#### Scenario: A reader further up keeps the same lower edge
- **GIVEN** a reader who has scrolled up in a long thread
- **WHEN** the height of the list shrinks and grows back
- **THEN** the message at the lower edge is the same as before, at the same distance from the edge

#### Scenario: A short thread starts at the top
- **GIVEN** a thread with two messages
- **WHEN** it renders
- **THEN** the older message is directly below the header AND the newer one below it

#### Scenario: A short thread stands still when the keyboard opens
- **GIVEN** a thread with two messages
- **WHEN** the height of the list shrinks by 300 dp and grows back
- **THEN** both messages stand at the same place in every frame

### Requirement: The thread input is one pill with the send button inside

The input bar SHALL be one pill on `surfaceContainerHigh`, at least 48 dp high, with the text field and the send button inside it, and a line above the bar (mockup frame 5). The send button SHALL be `primary` while a message can be sent and `onSurfaceVariant` otherwise, with a touch target of at least 48 dp and `contentDescription = stringResource(Res.string.chat_send)`. The field SHALL grow with its text up to five lines and scroll inside itself after that, with the button at the lower end.

#### Scenario: The button is inside the pill
- **WHEN** the thread renders with an empty input and with text
- **THEN** the send button lies inside the bounds of the input's pill both times AND is at least 48 dp wide and high AND is enabled only with text

#### Scenario: A long draft does not push the thread away
- **WHEN** the draft has ten lines
- **THEN** the field is five lines high AND the send button is fully visible

### Requirement: Leaving the thread removes only the thread

The thread's back arrow SHALL remove the thread's own entry from the back stack and nothing below it, however often it is pressed. The arrow stays pressable while the thread slides away, and an empty back stack closes the app.

#### Scenario: Quick presses on the back arrow
- **WHEN** the back arrow of a thread is pressed four times before the thread has left the screen
- **THEN** the screen the thread was opened from is shown
- **AND** its entry is still on the back stack

### Requirement: Empty chat lists show an icon and the next step

The empty states of the conversation list, a search without a match, "Pesan baru" and the conversation picker SHALL use the shared list state (`mobile-design-system` § "List states share one centered look") with an icon. The empty conversation list SHALL also have a button labelled `stringResource(Res.string.chat_new_message)` that does the same as the new-message button. The other three SHALL have no button.

#### Scenario: The empty list offers a new message
- **WHEN** the caller has no conversation
- **THEN** `chat_list_empty` is shown with a button "Pesan baru" below it AND tapping the button invokes the hoisted `onNewMessage`

## MODIFIED Requirements

### Requirement: ConversationListScreen renders the Pesan surface

The mobile app SHALL ship a Compose Multiplatform screen `ConversationListScreen` (file under `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/chat/`) that renders the authenticated conversation list as the body of the Pesan bottom-nav section (`mobile-home-tab-host` § "The Pesan section hosts the conversation list with an unread number on its nav item"); it is not a route of its own. As a section body it SHALL declare no `Scaffold` and call no Material `TopAppBar` (`mobile-design-system` § single shell Scaffold), and SHALL take no back callback. It SHALL start with the shared top bar (`mobile-design-system` § "One 48 dp top bar for every screen") titled `stringResource(Res.string.chat_list_title)` ("*Pesan*"), with no navigation icon and no actions (mockup frame 2), over the search field (§ "The conversation list searches by person") and a scrollable list of conversation rows wrapped in a pull-to-refresh container, with the new-message button overlaid at the body's bottom end (§ "A new-message button starts a conversation with a followed person"), with the loading / empty / error states per § "Conversation list fetches the canonical endpoint and projects six states". The screen SHALL render under `NearYouTheme` (light/dark). No hardcoded UI string literal SHALL appear in the screen source.

#### Scenario: Initial render shows the Pesan title
- **WHEN** a test composes `ConversationListScreen` under `NearYouTheme` with a fake flow emitting a loaded list of conversations
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.chat_list_title)`

#### Scenario: No hardcoded UI strings in the chat screens
- **WHEN** inspecting the chat screen sources (`ConversationListScreen`, `ChatThreadScreen`, `NewMessageScreen`)
- **THEN** every `Text(...)` / `contentDescription = ...` / placeholder call site sources its text via `stringResource(Res.string.<name>)`; zero literal UI-string arguments appear

#### Scenario: The list is a section body without back or app-bar actions
- **WHEN** a test composes `ConversationListScreen` under `NearYouTheme` with a fake flow
- **THEN** the tree holds no back-navigation node (no `contentDescription` matching `stringResource(Res.string.cta_back)` or the former `CONVERSATION_LIST_BACK_TAG`) AND the top bar holds the title only, with no clickable action
- **AND WHEN** inspecting `screens/chat/ConversationListScreen.kt` with comments stripped
- **THEN** it declares no `Scaffold(` and calls no Material `TopAppBar(`; its bar is `NearYouTopBar`

#### Scenario: The search field lifts above the keyboard inside the shell
- **WHEN** inspecting `ConversationListScreen.kt` and `AppShellScreen.kt` with comments stripped
- **THEN** the shell body applies `consumeWindowInsets(padding)` around the section bodies AND the list's root applies `imePadding()`, so the keyboard inset is added once, less the consumed bottom bar (checked on a device with the keyboard up in task 7.3)

#### Scenario: The first conversation starts high on the screen
- **WHEN** the loaded list is composed at font scale 1.0 without system bars
- **THEN** the first avatar starts at most 110 dp from the top (the 48 dp bar, the search field and the row's own padding)

### Requirement: Conversation rows render an unread badge

The list DTO SHALL parse the item-level `unread_count` (`@SerialName("unread_count")`, defaulting to `0` when absent) and the projected `ConversationRow` SHALL carry it as `unreadCount`. A row with `unreadCount > 0` SHALL render, per mockup frame 2:
- an M3 `Badge` with `containerColor = primary` / `contentColor = onPrimary`, at least 20 dp high, at the end of the preview line, showing the count (or `stringResource(Res.string.chat_unread_overflow)` "99+" when the count exceeds 99), with `contentDescription = stringResource(Res.string.chat_unread_count_a11y, count)`, or `stringResource(Res.string.chat_unread_count_overflow_a11y)` ("Lebih dari 99 pesan belum dibaca") over 99 so the spoken label matches the visible "99+";
- the last-message time in `primary`.

The row is one clickable element, so a screen reader hears it as one: its merged semantics node SHALL carry the badge's description, and not the badge's number, which the description already says. The avatar initials SHALL be hidden from screen readers: Compose for iOS passes VoiceOver only the first five text parts of such an element, and a Premium partner's row (name, Premium badge, time, preview, unread count) holds exactly five without them. The row SHALL NOT gain a sixth.

A row with `unreadCount = 0` SHALL render no badge and the time in `onSurfaceVariant`. Every badge string SHALL come from CMP Resources. The share-to-chat picker reuses the same row composable and projection, so it shows the same badge.

#### Scenario: The DTO parses unread_count and tolerates its absence

- **WHEN** `GET /api/v1/conversations` returns one item with `"unread_count": 4` and one item without the field
- **THEN** the parsed items carry `unreadCount = 4` and `unreadCount = 0` respectively

#### Scenario: An unread row shows the count badge

- **GIVEN** a loaded list whose row has `unreadCount = 3`
- **WHEN** `ConversationListScreen` renders
- **THEN** the row shows a badge node with text "3" AND content description `chat_unread_count_a11y` formatted with 3 AND its time label is `primary`

#### Scenario: A screen reader hears the unread count of a Premium partner

- **GIVEN** a loaded list whose row has a Premium partner "Dewi Lestari" and `unreadCount = 3`
- **WHEN** `ConversationListScreen` renders
- **THEN** the row's merged semantics node carries the content descriptions of the Premium badge and of `chat_unread_count_a11y` with 3 AND does not contain the avatar initials "DL"

#### Scenario: A screen reader hears the unread number once
- **GIVEN** a loaded list whose row has a partner without Premium and `unreadCount = 3`
- **WHEN** `ConversationListScreen` renders
- **THEN** the row's merged semantics node carries the content description `chat_unread_count_a11y` with 3 AND has no text part "3"

#### Scenario: A read row shows no badge

- **GIVEN** a loaded list whose row has `unreadCount = 0`
- **WHEN** the screen renders
- **THEN** the row shows no badge node AND its time label is `onSurfaceVariant`

#### Scenario: A count over 99 renders 99+

- **GIVEN** a row with `unreadCount = 100`
- **WHEN** the screen renders
- **THEN** the badge text is `chat_unread_overflow` ("99+") AND its content description is `chat_unread_count_overflow_a11y`

### Requirement: Conversation rows render a last-message preview

The list DTO SHALL parse the item-level `last_message` (`content`, `created_at`, `is_own`, `is_redacted`; the whole object optional) and the projected `ConversationRow` SHALL carry a display-only preview. The row's second line SHALL be, per mockup frame 2:

| Case | Second line |
|---|---|
| Redacted message | `stringResource(Res.string.chat_message_redacted)`, without a prefix |
| Text | The text with each run of whitespace collapsed to one space, so a line break cannot end the line early |
| No text and not redacted (a shared post) | `stringResource(Res.string.chat_shared_post_label)` |
| No `last_message` | The partner's `@username`; nothing for a masked partner |

- The caller's own text and shared post SHALL be prefixed through `stringResource(Res.string.chat_preview_own, …)` ("Kamu: …").
- The line SHALL be one line with an ellipsis, in the `rowMeta` text style. It is `onSurface` and semibold while `unreadCount > 0`, and `onSurfaceVariant` at normal weight otherwise.
- The row's time SHALL be the preview message's `created_at`, at the end of the name line and always whole: a long name ends in an ellipsis before it. A row without `last_message` SHALL show no time.
- The avatar SHALL be 44 dp, and rows SHALL have no line between them.
- The preview text SHALL NOT be logged.

The share-to-chat picker reuses the same row composable and projection, so it shows the same preview.

#### Scenario: The DTO parses last_message and tolerates its absence

- **WHEN** `GET /api/v1/conversations` returns one item with a `last_message` object and one without the key
- **THEN** the first parsed item carries all four fields AND the second carries `null`

#### Scenario: The partner's text is shown as it is

- **GIVEN** a read row whose last message is the partner's "Nanti aku kabari"
- **WHEN** `ConversationListScreen` renders
- **THEN** the second line is "Nanti aku kabari" in `onSurfaceVariant` at normal weight AND the row shows no `@username`

#### Scenario: The caller's own text has the prefix

- **GIVEN** a row whose last message is the caller's "Oke"
- **WHEN** the screen renders
- **THEN** the second line is "Kamu: Oke"

#### Scenario: An unread row's preview is emphasised

- **GIVEN** a row with `unreadCount = 2` and a partner text
- **WHEN** the screen renders
- **THEN** the second line is semibold and `onSurface`

#### Scenario: A redacted message shows the neutral placeholder

- **GIVEN** a row whose last message has `is_redacted = true`, once from the partner and once the caller's own
- **WHEN** the screen renders
- **THEN** both second lines are `chat_message_redacted` without the "Kamu:" prefix

#### Scenario: A shared post without text is labelled

- **GIVEN** a row whose last message has no content and `is_redacted = false`
- **WHEN** the screen renders
- **THEN** the second line is `chat_shared_post_label` for the partner's message AND "Kamu: " plus that label for the caller's own

#### Scenario: A row without a message shows the handle and no time

- **GIVEN** a row with no `last_message`
- **WHEN** the screen renders
- **THEN** the second line is the partner's `@username` AND the row has no time label

#### Scenario: A masked partner without a visible message shows only the placeholder name

- **GIVEN** a row with the `akun_dihapus` identity and no `last_message`
- **WHEN** the screen renders
- **THEN** the row shows `chat_account_deleted` AND no handle, preview or time

#### Scenario: A line break does not cut the preview

- **GIVEN** a partner message "Halo\n\nApa kabar?"
- **WHEN** the row is projected
- **THEN** the preview text is "Halo Apa kabar?"

#### Scenario: The time belongs to the preview message

- **GIVEN** an item whose `conversation.last_message_at` is newer than its `last_message.created_at`
- **WHEN** the row is projected
- **THEN** the row's time source is `last_message.created_at`

#### Scenario: A long name leaves the time whole
- **GIVEN** a Premium partner with a name wider than the row, once at font scale 1.0 and once at 2.0
- **WHEN** the row renders
- **THEN** the name is one line with an ellipsis AND the Premium badge and the time are whole and on the name's line

### Requirement: The conversation list searches by person

`ConversationListScreen` SHALL show the shared `SearchField` (`ui/components/SearchField.kt`, also used by the search screen) under the top bar, fixed above the list. The field SHALL look like a 40 dp high pill on `surfaceContainerHigh`, inside a touch target of at least 48 dp, and grow with the text size. It SHALL have the placeholder `stringResource(Res.string.chat_list_search_hint)` ("Cari percakapan") and a clear button while it holds text. The wording names conversations, because message text is not searched.

`ConversationListViewModel` SHALL own the search:
- The field text SHALL be its own `StateFlow` backed by one `MutableStateFlow`, capped at 60 Unicode code points. It SHALL NOT be folded into `uiState`, so typing never lags.
- When the trimmed text differs from the active search, the ViewModel SHALL wait 300 ms for further typing, then load page 1 for it. The keyboard's search action and emptying the field SHALL skip the wait.
- Text whose trimmed value equals the active search SHALL start nothing, and SHALL cancel a wait that an earlier keystroke started.
- Starting a search SHALL cancel a list read in flight (any page of it), drop a load-more in flight with its retry footer, end a running pull-to-refresh indicator, and show the standard loading state until the result lands. Starting a search SHALL NOT show the pull-to-refresh indicator. A result of a superseded search SHALL never be shown.
- Pull-to-refresh, the silent re-read and load-more SHALL use the active search.

An empty search result SHALL render `stringResource(Res.string.chat_list_no_matches, query)` ("Tidak ada percakapan dengan '%1$s'. Coba nama atau username lain.") inside the pull-to-refresh scrollable, not the "no conversations yet" copy. The query text SHALL NOT be logged: the HTTP client's debug request log SHALL mask the value of a `q` query parameter, as it masks coordinates (`mobile-location` § "Coordinate query parameters are masked in HTTP-client logs").

#### Scenario: The debug request log does not show the search text

- **GIVEN** the shared `HttpClient` with request logging installed and a capturing logger
- **WHEN** a conversation search for "rina" is sent
- **THEN** the captured log holds no "rina"

#### Scenario: Typing loads the filtered list once

- **GIVEN** a loaded list
- **WHEN** the user types "ri", "rin", "rina" with less than 300 ms between keystrokes
- **THEN** exactly one request with `q = "rina"` and no cursor is issued AND the list then shows its rows

#### Scenario: The search action skips the wait

- **WHEN** the user types "rina" and presses the keyboard's search action at once
- **THEN** the request is issued without the 300 ms wait AND no second request follows

#### Scenario: Clearing the field restores the plain list

- **GIVEN** an active search for "rina"
- **WHEN** the user taps the clear button
- **THEN** the field is empty AND page 1 without `q` is loaded at once

#### Scenario: A superseded search result is dropped

- **GIVEN** a search for "ri" whose response has not arrived
- **WHEN** the user's next search "budi" lands first and the "ri" response arrives later
- **THEN** the list shows the result for "budi"

#### Scenario: A search replaces a silent re-read in flight

- **GIVEN** a silent re-read of the plain list in flight
- **WHEN** a search for "rina" starts
- **THEN** the search is issued AND the plain list never replaces its result

#### Scenario: A search drops a load-more of the plain list

- **GIVEN** a load-more of the plain list in flight
- **WHEN** a search for "rina" lands and the load-more answers after it
- **THEN** the list holds only the search result AND no footer is shown

#### Scenario: The field stops at 60 characters

- **WHEN** the user pastes 61 emoji
- **THEN** the field keeps the first 60 AND the search sends those 60

#### Scenario: Whitespace does not start a search

- **GIVEN** a loaded plain list
- **WHEN** the user types only spaces
- **THEN** no request is issued AND the list stays

#### Scenario: Deleting the text before the wait ends starts no search

- **GIVEN** a loaded plain list
- **WHEN** the user types "r" and deletes it within 300 ms
- **THEN** no request is issued AND the list stays

#### Scenario: A search during a pull-to-refresh shows one indicator

- **GIVEN** a pull-to-refresh in flight
- **WHEN** a search starts
- **THEN** the list shows the loading state AND `isRefreshing` is false AND it stays false when the search result lands

#### Scenario: No match has its own copy

- **WHEN** a search for "zzz" returns no conversation
- **THEN** the screen shows `chat_list_no_matches` with "zzz" AND the search field stays usable

#### Scenario: Return, refresh and paging keep the search

- **GIVEN** an active search for "rina" with a next cursor
- **WHEN** the list re-reads on return, is pulled to refresh, and loads a further page
- **THEN** every request carries `q = "rina"`

#### Scenario: The field is a full touch target
- **WHEN** the search field with text is composed at font scale 1.0
- **THEN** the field is 48 dp high AND its clear button is at least 48 dp wide and high

### Requirement: A new-message button starts a conversation with a followed person

`ConversationListScreen` SHALL show an icon-only M3 `FloatingActionButton` (mockup frame 2: a 56 dp `primary` circle with the `edit_square` glyph in `onPrimary`, like the composer button) with `contentDescription = stringResource(Res.string.chat_new_message)` ("Pesan baru"). Tapping it SHALL invoke the hoisted `onNewMessage`, which `appEntryProvider` wires to a root-stack `NewMessageRoute` push.

`NewMessageScreen` SHALL show the shared top bar titled `chat_new_message` with a back arrow and a line below it, and the people the caller follows as shared `UserRow`s, newest follow first, read through the shipped `FollowListFlow` (`FollowListTab.Following`, the caller's own id from `SelfUserIdProvider`) and paged with the shared `LoadMoreController`. Loading, empty and error states SHALL be the shared list-state kit inside a pull-to-refresh container; the empty copy is `chat_new_message_empty` ("Kamu belum mengikuti siapa pun. Buka profil seseorang untuk mengikuti atau mengirim pesan."). A failed pull-to-refresh SHALL keep the loaded people. A missing own id and a not-found read SHALL show the error state. It SHALL offer no search over other users: finding people the caller does not follow stays with `premium-search`.

Tapping a person SHALL call `ChatFlow.createOrReturn(userId)`:
- `Ready` SHALL pop the screen and push `ChatThreadRoute` with the returned id and the row's display identity, so back from the thread returns to the Pesan list. An answer that arrives after the user left the screen SHALL change nothing, and a second back tap SHALL NOT close the list.
- Any other outcome SHALL show the snackbar copy the post card's send action uses for it (`timelineChatMessage`) and keep the screen open.
- A tap while a call is in flight SHALL be ignored.

`NewMessageViewModel` SHALL expose one `uiState` through `stateIn`, with the navigation target and the failure message as nullable one-shots cleared by a callback. A user id SHALL only be the call argument and the list key; it SHALL NOT be rendered, logged or put in a route.

#### Scenario: The button opens the list of followed people

- **GIVEN** the conversation list under the real `appEntryProvider`
- **WHEN** the new-message button is tapped
- **THEN** the root back stack's top entry is `NewMessageRoute` AND the screen shows the people the caller follows with name and `@username`

#### Scenario: Picking a person opens the thread

- **GIVEN** `createOrReturn` answers `Ready("conv-1")`
- **WHEN** the user taps Rina's row
- **THEN** the back stack's top entry is `ChatThreadRoute("conv-1")` with Rina's display identity AND the entry below it is `HomeRoute` (the shell, with the Pesan section still selected)

#### Scenario: A refused conversation keeps the screen open

- **WHEN** `createOrReturn` answers `Blocked`, then `RecipientNotFound`, then `NetworkError`
- **THEN** the snackbar shows `chat_send_blocked`, `profile_action_user_unavailable` and `profile_action_failed` respectively AND no navigation happens

#### Scenario: A double tap opens one thread

- **GIVEN** a `createOrReturn` call in flight
- **WHEN** the user taps a row again
- **THEN** no second call is made

#### Scenario: Following nobody has its own copy

- **WHEN** the caller follows nobody
- **THEN** the screen shows `chat_new_message_empty`

#### Scenario: Further followed people load on scroll

- **GIVEN** a first page of followed people with a next cursor
- **WHEN** the user scrolls near the end
- **THEN** the next page is requested with that cursor AND appended

#### Scenario: A failed load offers a retry

- **GIVEN** nothing is loaded yet
- **WHEN** the first page fails, or the caller's own id cannot be resolved
- **THEN** the error state with a retry is shown AND retrying loads again

### Requirement: The thread header reads its conversation and shows the partner's city

`ChatFlow` SHALL offer `loadPartner(conversationId): ThreadPartnerOutcome`, implemented by `ChatRepository` over the existing `ConversationsApiClient.getConversation` (`GET /api/v1/conversations/{id}`):
- `200` → `Loaded(ThreadPartner(userId, username, displayName, isPremium, locationCity))`, where `locationCity` is `partner.location_city` (null when the key is absent);
- any non-200, a transport failure or an unparseable body → `Unavailable`.

`ChatThreadViewModel` SHALL take the route's display fields as constructor arguments and call `loadPartner` once when it is created, again on every `retry()`, and again after a successful block from the menu. While no read has returned `Loaded` yet, a successful load of the first page of messages SHALL also trigger one: it waits for the read in flight, if any, and reads once more only if that one did not return `Loaded` either. A thread opened without a connection thus gets its city and menu when the connection returns, with no action from the user. The latest read SHALL win: a new read cancels the one in flight, so an older answer can never overwrite a newer one. It SHALL keep the partner's `userId` in a private field and expose ONE `chrome: StateFlow<ThreadChrome>` for the thread's header, menu and prompt signals. `ThreadChrome.header` is a `ThreadHeader` (`displayName`, `username`, `isPremium`, `city`, `hasMenu`), which never contains the user id:
- until the first `Loaded`, the header SHALL carry the route's display fields, `city = null` and `hasMenu = false`;
- a `Loaded` of an unmasked partner SHALL replace it with the read's display fields and `city`, and `hasMenu = true`;
- an `Unavailable` SHALL leave the header as it is: a failed refresh never removes a loaded city or menu;
- a masked partner (`isMaskedPartner`: the `akun_dihapus` placeholder or a blank name) SHALL have `city = null` and `hasMenu = false`, and the ViewModel SHALL NOT keep its user id.

`ChatThreadTopBar` SHALL be the shared 48 dp top bar with a line below it, and render from `chrome.header`: a 32 dp avatar, the name in bold with the Premium star, and a second line. That line SHALL show the filled pin (`ic_post_location`, 12 dp, `locationPin`) and the city in `onSurfaceVariant` when `city` is non-null (mockup frame 5), and the `@username` otherwise. It SHALL NOT show a distance. Because the bar keeps its height at every text size, the two lines SHALL grow with the text size up to 1.35 times and no further.

#### Scenario: The partner read maps the by-id body
- **GIVEN** a Ktor MockEngine answering `GET /api/v1/conversations/{X}` with a partner that has `location_city` "Jakarta Selatan", then one without the key, then a `404`, then a transport failure
- **WHEN** `ChatRepository.loadPartner(X)` runs each time
- **THEN** the outcomes are `Loaded` with `locationCity = "Jakarta Selatan"`, `Loaded` with `locationCity = null`, `Unavailable`, `Unavailable`

#### Scenario: The header shows the route first, then the server's partner
- **GIVEN** a route with display name "Dewi L" and a partner read that returns display name "Dewi Lestari" and city "Jakarta Selatan"
- **WHEN** the thread ViewModel is created and the read returns
- **THEN** `chrome.header` first carries "Dewi L", no city and no menu, AND then "Dewi Lestari", city "Jakarta Selatan" and `hasMenu = true`

#### Scenario: A failed read keeps the route identity without a menu, and a refresh retries
- **GIVEN** a thread opened without a connection: the partner read returns `Unavailable` and the first page fails
- **WHEN** the user pulls to refresh and the partner read returns `Loaded`
- **THEN** `chrome.header` carries the route fields with `hasMenu = false` before the refresh AND the loaded partner with `hasMenu = true` after it

#### Scenario: A thread opened offline gets its city when the connection returns
- **GIVEN** a thread opened without a connection: the partner read returns `Unavailable` and the first page fails
- **WHEN** the automatic reload of the first page succeeds and the partner read now returns city "Jakarta Selatan"
- **THEN** `chrome.header` carries city "Jakarta Selatan" and `hasMenu = true` without any user action AND a later reload of the first page reads the partner no more

#### Scenario: A read in flight is awaited, not repeated
- **GIVEN** a partner read still in flight when the first page loads
- **WHEN** it returns `Loaded`
- **THEN** the partner was read once; AND **GIVEN** it returns `Unavailable` instead **THEN** the partner is read exactly once more

#### Scenario: A masked partner found by the second read shows no city
- **GIVEN** a first partner read that returned `Unavailable`
- **WHEN** the read after the first page loads returns the `akun_dihapus` placeholder with a city
- **THEN** `chrome.header` has `city = null` and `hasMenu = false`

#### Scenario: A failed refresh keeps the loaded partner
- **GIVEN** a partner read that returns `Loaded` with city "Bandung", then `Unavailable`
- **WHEN** the thread opens, then the user pulls to refresh
- **THEN** `chrome.header` still carries city "Bandung" and `hasMenu = true` after the refresh

#### Scenario: An older read cannot overwrite a newer one
- **GIVEN** a partner read on create that is still in flight, and a pull-to-refresh whose read returns city "Bandung" first
- **WHEN** the first read then returns city "Jakarta Selatan"
- **THEN** `chrome.header` keeps city "Bandung" AND the partner has been read twice, not a third time

#### Scenario: A masked partner gets no city and no menu
- **GIVEN** a partner read that returns the `akun_dihapus` placeholder
- **WHEN** the read returns
- **THEN** `chrome.header` shows the `chat_account_deleted` label semantics, `city = null` and `hasMenu = false` AND calling the ViewModel's view-profile, block or report action makes no seam call and sets no profile target

#### Scenario: The city line replaces the handle, with no distance
- **WHEN** the top bar renders a header with city "Jakarta Selatan", and then one with no city
- **THEN** the first shows the pin icon and "Jakarta Selatan" and no `@username` and no distance text, AND the second shows `@username` and no pin

#### Scenario: The header never holds the partner id
- **WHEN** inspecting `ThreadHeader` and `ChatThreadRoute`
- **THEN** neither declares a user-id property AND the only user id in `ThreadChrome` is the one-shot `openProfileUserId`

#### Scenario: Both header lines are whole at the largest text size
- **WHEN** the top bar renders a header with a city at font scale 1.0 and 2.0
- **THEN** the bar is 48 dp high both times AND the name and the city lie inside it, one line each

### Requirement: Own messages that the partner has read show a double tick

`ChatThreadViewModel` SHALL hold the partner read-through as an `Instant?`:
- every first-page history load that yields `ChatThreadOutcome.Loaded` (the initial load, a resubscribe resync, a pull-to-refresh) SHALL set it from the response. An absent `partner_read_through` clears it to null, for example after a switch was turned off, unless a read-receipt event was applied after that load's request started; then the held value stays. A present value raises it to the later of the held value and the response. The server value never moves backwards, so a response that was in flight while a live event arrived cannot take back a newer tick;
- a block from the thread menu that the server confirms (`BlockOutcome.Blocked`) SHALL clear it to null at once. The server shares no read state across a block, so every first-page load that starts after the block agrees. A first-page load that was already in flight when the block landed SHALL be treated as having no value;
- an older-page load SHALL NOT change it.

A pure function SHALL fold the value into the rows: `ChatMessageRow.isRead` is true only for a row that meets all of these:
- it is the viewer's own;
- it is confirmed by the server, so not an optimistic row that still has its client id and not a failed send;
- its `createdAt <= partnerReadThrough`.

A redacted own message follows the same rule: the value is only a time bound.

The pinned `combine(_historyOutcome, initialLoad, _rows)` shape of § "ChatThreadScreen renders the 1:1 thread" SHALL stay as it is.

The time below a message group (§ "Messages of one person form a group with one time") SHALL be followed by `painterResource(Res.drawable.ic_done_all)`, at the time label's size and color, when the group's messages have `isRead`. A group never mixes read and unread messages, so the tick stands below the last message that was read. Its content description SHALL be `stringResource(Res.string.chat_message_read)` ("Dibaca"). No other group SHALL draw a receipt icon, and there SHALL be no single "sent" tick: an unread message and a message nobody may see receipts for look the same. The conversation list SHALL show no receipt.

#### Scenario: Own messages up to the read-through show the tick

- **GIVEN** a thread whose first page returns own messages M1 (T1) and M2 (T3) and a partner message P (T2), with `partner_read_through = T1`
- **WHEN** the thread renders
- **THEN** the time below M1 has the `done_all` icon with content description "Dibaca" AND the times below M2 and P have no receipt icon

#### Scenario: No field means no ticks

- **GIVEN** a first page without `partner_read_through`
- **WHEN** the thread renders
- **THEN** no row shows a receipt icon

#### Scenario: A resync without the field clears the ticks

- **GIVEN** a rendered thread with ticked own messages
- **WHEN** a pull-to-refresh returns a first page without `partner_read_through`
- **THEN** no row shows a receipt icon

#### Scenario: A refresh does not take back a newer live tick

- **GIVEN** a held read-through of T3, set by a live event while a pull-to-refresh was in flight
- **WHEN** that refresh returns `partner_read_through = T1` (T1 < T3)
- **THEN** the held value stays T3

#### Scenario: A refresh without the field does not clear a tick that arrived during it

- **GIVEN** a thread with no held read-through, a pull-to-refresh in flight, and then a live event that sets T1
- **WHEN** that refresh returns a first page without `partner_read_through`
- **THEN** the held value stays T1

#### Scenario: A block from the thread menu clears the ticks at once

- **GIVEN** a thread with ticked own messages
- **WHEN** the viewer blocks the partner from the thread menu and the block succeeds
- **THEN** no row shows a receipt icon, before any further history load

#### Scenario: A load in flight during the block does not bring the ticks back

- **GIVEN** a thread with ticked own messages and a pull-to-refresh in flight whose response carries `partner_read_through`
- **WHEN** the viewer blocks the partner from the thread menu, the block succeeds, and then that refresh returns
- **THEN** no row shows a receipt icon

#### Scenario: An older page keeps the value

- **GIVEN** a thread whose first page set `partner_read_through = T1`
- **WHEN** an older page loads (its response carrying any value or none)
- **THEN** the value is still T1 AND own messages from the older page with `createdAt <= T1` show the tick

#### Scenario: A pending or failed own message never shows the tick

- **GIVEN** `partner_read_through` later than every message, an optimistic own row still carrying its client id, and a failed send
- **WHEN** the thread renders
- **THEN** neither of those rows shows a receipt icon

#### Scenario: The fold is pure and tested

- **WHEN** the row-fold function is called with a row list and a read-through value (including null)
- **THEN** it returns rows whose `isRead` follows the rule above without any Compose or ViewModel dependency

#### Scenario: Two own messages in a row, only the first one read

- **GIVEN** own messages M1 and M2 sent one minute apart, with a read-through between them
- **WHEN** the thread renders
- **THEN** M1 has its own time with the receipt icon below it AND M2 has its own time without one
