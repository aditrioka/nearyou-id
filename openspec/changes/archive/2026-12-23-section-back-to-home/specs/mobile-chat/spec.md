## MODIFIED Requirements

### Requirement: The thread header reads its conversation and shows the partner's city

`ChatFlow` SHALL offer `loadPartner(conversationId): ThreadPartnerOutcome`, implemented by `ChatRepository` over the existing `ConversationsApiClient.getConversation` (`GET /api/v1/conversations/{id}`):
- `200` → `Loaded(ThreadPartner(userId, username, displayName, isPremium, locationCity))`, where `locationCity` is `partner.location_city` (null when the key is absent);
- any non-200, a transport failure or an unparseable body → `Unavailable`.

`ChatThreadViewModel` SHALL take the route's display fields as constructor arguments and call `loadPartner` once when it is created, again on every `retry()`, and again after a successful block from the menu. While no read has returned `Loaded` yet, a successful load of the first page of messages SHALL also trigger one: it waits for the read in flight, if any, and reads once more only if that one did not return `Loaded` either. A thread opened without a connection thus gets its city and menu when the connection returns, with no action from the user. The latest read SHALL win: a new read cancels the one in flight, so an older answer can never overwrite a newer one. It SHALL keep the partner's `userId` in a private field and expose ONE `chrome: StateFlow<ThreadChrome>` for the thread's header, menu and prompt signals. `ThreadChrome.header` is a `ThreadHeader` (`displayName`, `username`, `isPremium`, `city`, `hasMenu`), which never contains the user id:
- until the first `Loaded`, the header SHALL carry the route's display fields, `city = null` and `hasMenu = false`;
- a `Loaded` of an unmasked partner SHALL replace it with the read's display fields and `city`, and `hasMenu = true`;
- an `Unavailable` SHALL leave the header as it is: a failed refresh never removes a loaded city or menu;
- a masked partner (`isMaskedPartner`: the `akun_dihapus` placeholder or a blank name) SHALL have `city = null` and `hasMenu = false`, and the ViewModel SHALL NOT keep its user id.

`ChatThreadTopBar` SHALL render from `chrome.header`. Under the name it SHALL show the filled pin (`ic_post_location`, 13dp, `locationPin`) and the city in `bodySmall` / `onSurfaceVariant` with a 4dp gap when `city` is non-null (mockup frame 5 `.st`), and the `@username` otherwise. It SHALL NOT show a distance.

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

### Requirement: Conversation rows render an unread badge

The list DTO SHALL parse the item-level `unread_count` (`@SerialName("unread_count")`, defaulting to `0` when absent) and the projected `ConversationRow` SHALL carry it as `unreadCount`. A row with `unreadCount > 0` SHALL render, per mockup frame 2:
- an M3 `Badge` with `containerColor = primary` / `contentColor = onPrimary`, trailing, under the last-message time, showing the count (or `stringResource(Res.string.chat_unread_overflow)` "99+" when the count exceeds 99), with `contentDescription = stringResource(Res.string.chat_unread_count_a11y, count)`, or `stringResource(Res.string.chat_unread_count_overflow_a11y)` ("Lebih dari 99 pesan belum dibaca") over 99 so the spoken label matches the visible "99+";
- the last-message time in `primary` with bold weight.

The row is one clickable element, so a screen reader hears it as one: its merged semantics node SHALL carry the badge's description, and not the badge's number, which the description already says. The avatar initials SHALL be hidden from screen readers: Compose for iOS passes VoiceOver only the first five text parts of such an element, and a Premium partner's row (name, Premium badge, time, preview, unread count) holds exactly five without them. The row SHALL NOT gain a sixth.

A row with `unreadCount = 0` SHALL render no badge and the time in `onSurfaceVariant` (the shipped look). Every badge string SHALL come from CMP Resources. The share-to-chat picker reuses the same row composable and projection, so it shows the same badge.

#### Scenario: The DTO parses unread_count and tolerates its absence

- **WHEN** `GET /api/v1/conversations` returns one item with `"unread_count": 4` and one item without the field
- **THEN** the parsed items carry `unreadCount = 4` and `unreadCount = 0` respectively

#### Scenario: An unread row shows the count badge

- **GIVEN** a loaded list whose row has `unreadCount = 3`
- **WHEN** `ConversationListScreen` renders
- **THEN** the row shows a badge node with text "3" AND content description `chat_unread_count_a11y` formatted with 3 AND its time label is `primary` + bold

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
- **THEN** the row shows no badge node AND its time label is `onSurfaceVariant`, not bold

#### Scenario: A count over 99 renders 99+

- **GIVEN** a row with `unreadCount = 100`
- **WHEN** the screen renders
- **THEN** the badge text is `chat_unread_overflow` ("99+") AND its content description is `chat_unread_count_overflow_a11y`
