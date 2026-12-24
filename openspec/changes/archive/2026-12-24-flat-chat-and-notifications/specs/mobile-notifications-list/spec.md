## RENAMED Requirements

- FROM: `### Requirement: A notification row renders a per-type icon container, an unread tint and dot, and a day/time label`
- TO: `### Requirement: A notification row shows its type, the actor and its age on a flat row`

## MODIFIED Requirements

### Requirement: Screen state mapping covers loading, content, empty, and error

The screen SHALL render one of four visual states, all copy via `stringResource`:
- **Loading** (INITIAL load only — `isInitialLoad`, true until the first outcome arrives) → a placeholder/skeleton AND a node with `stringResource(Res.string.notifications_loading)`. A REFRESH does NOT map to Loading: the prior outcome stays mounted and only the pull-to-refresh indicator (driven by a separate `isRefreshing` flag) spins — the canonical `mobile-design-system` "list loading and refresh" split. (Amended 2026-06-10, holistic audit finding 05-#2: this requirement previously encoded the pre-split single `inFlight` flag, which tore Content down to the skeleton mid-refresh and showed two progress indicators at once.)
- **Content** (`Loaded` with non-empty items) → the notification-row list.
- **Empty** (`Loaded`, empty items) → a node with `stringResource(Res.string.notifications_empty)` ("*Belum ada notifikasi*") below the bell icon, without a button.
- **Error** (`NetworkError` or retryable `Error`) → a node with `stringResource(Res.string.signin_error_network)` AND a retry control labelled `stringResource(Res.string.cta_retry)`.

Every non-Content state SHALL render inside a scrollable container so the pull-to-refresh gesture remains available from Loading/Empty/Error (per `mobile-design-system` § "Pull-to-refresh is available from a non-Content state"; audit finding 05-#3).

The screen state SHALL be modeled as a Compose-free `NotificationsUiState` (data class or sealed type) plus a pure projection `notificationsUiState(outcome: NotificationsOutcome?, isInitialLoad: Boolean): NotificationsUiState` — mirroring `mobile-global-timeline`'s `globalTimelineUiState` — so the outcome→state mapping is deterministically unit-testable in commonTest without composing the UI. The projection MUST carry no PII (no `actor_user_id`/`target_id` UUIDs). There are NO rate-limit states (the notifications read endpoint carries no per-endpoint rate limit / `upsell` on the wire).

#### Scenario: Projection maps each outcome to its state

- **WHEN** the projection is invoked for `inFlight = true`, for `Loaded(non-empty)`, for `Loaded(empty)`, and for `NetworkError`
- **THEN** each call returns the corresponding loading / content / empty / error state respectively, deterministically (no wall-clock or platform dependency)

#### Scenario: Error shows network copy and a retry control

- **WHEN** the outcome is `NetworkError`
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.signin_error_network)` AND a clickable node whose text matches `stringResource(Res.string.cta_retry)`

### Requirement: Mark-all-read action

The screen SHALL provide a "mark all read" action: an icon button (`ic_done_all`) at the end of the top bar with `contentDescription = stringResource(Res.string.notifications_mark_all_read)` ("*Tandai semua dibaca*") and a touch target of at least 48 dp. It SHALL be shown only while the list has rows. It flips every row that is loaded at the tap to read and issues `PATCH /api/v1/notifications/read-all`. After the `{ "marked_read": <Int> }` 200 response those rows SHALL stay read, also when a load has replaced the list since the tap.

A row that a load or a further page brings while the request runs SHALL NOT be flipped by the app, because it may be newer than the request. Instead, one silent reload (§ "A changed unread count that exceeds the loaded unread rows reloads the list") SHALL ask the server which rows are read. It SHALL run after the 200 response when a load or a further page is still in flight or the list holds an unread row, and it SHALL wait for a load that is in flight to settle.

#### Scenario: Mark-all-read flips loaded rows to read

- **GIVEN** a rendered list with at least one unread row AND `PATCH /api/v1/notifications/read-all` returns 200 `{ "marked_read": 3 }`
- **WHEN** the mark-all-read action is activated
- **THEN** a `PATCH /api/v1/notifications/read-all` request is issued AND every loaded row renders as read

#### Scenario: A notification that arrives right after the tap stays unread

- **GIVEN** a list with a reload in flight that brings an unread row the server held before the tap
- **WHEN** the mark-all-read action is activated, `PATCH /api/v1/notifications/read-all` returns 200, and a new notification arrives before the reload is answered
- **THEN** after one more silent reload the older row renders as read AND the new notification renders as unread (`NotificationsViewModelTest.aRowThatArrivesAfterMarkAllRead_staysUnread_inTheReloadThatWasRunning`)

#### Scenario: The action is named and only there with rows

- **WHEN** the screen is loading, empty or failed, and then shows rows
- **THEN** no node has the description "Tandai semua dibaca" in the first three states AND one clickable node has it with rows

### Requirement: Notification rows are grouped under Baru and Sebelumnya headers

The notifications list SHALL render its rows in two groups (mockup frame 4):
- **"Baru"** (`stringResource(Res.string.notifications_group_new)`) over the unread rows (`read_at == null`);
- then **"Sebelumnya"** (`stringResource(Res.string.notifications_group_earlier)`) over the read rows.

Each group SHALL keep the server's newest-first order. A group with no rows SHALL render no header. Every row SHALL end in a 1 dp line over the full width, and the groups SHALL have no divider of their own. Each header SHALL be a bold heading in the `rowSmall` text style (`semantics { heading() }`): primary for "Baru", `onSurfaceVariant` for "Sebelumnya".

The grouping SHALL be computed in the Compose-free projection: `NotificationsUiState.Content.groups`, derived from `rows` by a pure `groupNotificationRows(rows)`. That keeps it deterministic and unit-testable in commonTest.

The canonical source for this grouping is mockup frame 4. `docs/02`, `docs/03` and the shipped specs carry no grouping rule, and the operator chose the frame-4 layout literally on 2026-12-11. Two consequences of grouping by read state are deliberate:
- an old unread row sits above newer read rows;
- a row moves to "Sebelumnya" once it is marked read.

A row whose read state flips (tap-to-read, mark-all-read) SHALL move to the "Sebelumnya" group on the next projection. Rows and headers animate the move with `Modifier.animateItem()`.

#### Scenario: Unread rows sit under Baru, read rows under Sebelumnya, each in server order

- **GIVEN** a `Loaded` outcome whose items are, in server order, unread `a`, read `b`, unread `c`, read `d`
- **WHEN** `notificationsUiState` projects it
- **THEN** `Content.groups` is `[NEW: a, c]` then `[EARLIER: b, d]`

#### Scenario: An old unread row sits above newer read rows

- **GIVEN** a `Loaded` outcome in server order: read `r-new` (newest), read `r-mid`, unread `u-old` (oldest)
- **WHEN** `notificationsUiState` projects it
- **THEN** the rows display in the order `u-old`, `r-new`, `r-mid` AND the first group is `NEW`

#### Scenario: An empty group renders no header

- **GIVEN** a loaded inbox where every row is read
- **WHEN** the screen renders
- **THEN** the "Sebelumnya" header is shown AND no "Baru" header node exists

#### Scenario: The screen renders the two headers over their rows

- **GIVEN** a loaded inbox with one unread and one read row
- **WHEN** the screen renders
- **THEN** a "Baru" heading renders above the unread row AND a "Sebelumnya" heading renders above the read row

#### Scenario: A row marked read moves to Sebelumnya

- **GIVEN** a projected `Content` holding two unread rows `n1` and `n2`
- **WHEN** `n1`'s `read_at` is set and the outcome is projected again
- **THEN** `Content.groups` is `[NEW: n2]` then `[EARLIER: n1]`

#### Scenario: Mark-all-read empties Baru into Sebelumnya

- **GIVEN** the screen showing two unread rows under "Baru" and no "Sebelumnya" header
- **WHEN** the mark-all-read action is activated
- **THEN** the "Baru" header is gone AND a "Sebelumnya" header renders above every row

### Requirement: A notification row shows its type, the actor and its age on a flat row

Each notification row SHALL render, per mockup frame 4:
- a leading 24 dp type icon in a 28 dp wide column, without a circle behind it (`painterResource(Res.drawable.*)`, decorative `contentDescription = null`), test-tagged `"$NOTIFICATION_TYPE_ICON_TAG:<kind>"`;
- **when the copy names the actor** (`post_liked`, `post_replied`, `followed` and `chat_message` with an actor identity), a first line with the actor's 30 dp `LetterAvatar` at the start and the time label at the end, and the type-keyed copy below it;
- **when it names nobody**, the copy and the time label on the first line;
- the excerpt below the copy, one line with an ellipsis;
- the **time label** in `rowSmall` / `onSurfaceVariant`: the compact relative age of `createdAt` per `mobile-design-system` § "Post and notification times render as relative ages" ("5 mnt" / "1 j" / "Kemarin" / "2 hr"), with `now` taken from the screen's injectable `Clock`;
- when unread, a background of `primary` at 7% over the surface. There is no dot; the "Baru" heading states the same in words.

The copy SHALL be `rowText` / `onSurface` for read and unread rows alike. The avatar is decorative and SHALL be hidden from screen readers. Its color comes from the actor's username, so the projected row SHALL carry `actorUsername` as a display string next to `actorName`, both null when the item names no actor. While a tapped row's by-id read is in flight, a progress circle SHALL take the place of its type icon, so nothing else in the row moves.

The icon is chosen by a pure `notificationIconKind(type)` carried on the projected row as `iconKind`. Colors come only from theme tokens:

| Kind | Types | Glyph | Color |
|---|---|---|---|
| `LIKE` | `post_liked` | `ic_post_like_filled` | `locationPin` |
| `REPLY` | `post_replied` | `ic_mode_comment` | `primary` |
| `FOLLOW` | `followed` | `ic_person_add_filled` | `onSurfaceVariant` |
| `CHAT` | `chat_message`, `chat_message_redacted` | `ic_chat_bubble` | `onTertiaryContainer` |
| `HIDDEN` | `post_auto_hidden` | `ic_visibility_off` | `onWarningContainer` |
| `MODERATION` | `account_action_applied` | `ic_block` | `onWarningContainer` |
| `PRIVACY` | `privacy_flip_warning` | `ic_privacy_shield` | `onWarningContainer` |
| `PREMIUM` | `subscription_billing_issue`, `subscription_expired` | `ic_workspace_premium` | `premiumBadge` |
| `GENERIC` | every other type, incl. unknown future values | `ic_nav_notifications_filled` | `onSurfaceVariant` |

#### Scenario: The projection maps each type family to its icon kind

- **WHEN** `notificationIconKind` is evaluated for `post_liked`, `post_replied`, `followed`, `chat_message_redacted`, `post_auto_hidden`, `subscription_expired`, and `some_future_type`
- **THEN** it returns `LIKE`, `REPLY`, `FOLLOW`, `CHAT`, `HIDDEN`, `PREMIUM`, and `GENERIC` respectively

#### Scenario: Each row renders its type icon

- **GIVEN** a loaded inbox with a `post_liked` row and a `followed` row
- **WHEN** the screen renders
- **THEN** a node tagged `"$NOTIFICATION_TYPE_ICON_TAG:LIKE"` and a node tagged `"$NOTIFICATION_TYPE_ICON_TAG:FOLLOW"` exist

#### Scenario: A row from the previous calendar day shows Kemarin

- **GIVEN** a row whose `created_at` is one day before the injected clock's `now`
- **WHEN** the screen renders
- **THEN** the row shows "Kemarin"

#### Scenario: The projection carries the row's created_at

- **WHEN** an item with `created_at = "2026-12-10T08:00:00Z"` is projected
- **THEN** its `NotificationRow.createdAt` is `"2026-12-10T08:00:00Z"`

#### Scenario: A recent row shows its age in minutes

- **GIVEN** a row whose `created_at` is 5 minutes before the injected clock's `now`
- **WHEN** the screen renders
- **THEN** the row shows "5 mnt" AND no clock time ("HH.mm") for that row

#### Scenario: The actor's avatar is shown only when the copy names the actor

- **GIVEN** a `post_liked` row with `actor_display_name = "Bob Builder"` and `actor_username = "bob_x"`, a `post_replied` row whose actor is masked, and a `post_auto_hidden` row with `actor_display_name = "Zed"`
- **WHEN** the screen renders
- **THEN** exactly one avatar is shown, with the initials "BB", AND the merged semantics of its row do not contain "BB" AND no row contains a UUID

#### Scenario: Unread rows have a tinted background

- **GIVEN** one unread and one read row
- **WHEN** the screen renders and the unread row is then marked read
- **THEN** only the unread row has the tinted background at first AND no row has it afterwards

#### Scenario: Resolving does not move the row

- **GIVEN** a tapped row whose by-id read is in flight
- **WHEN** the row renders
- **THEN** a progress circle stands where the type icon stood AND the row's copy and time keep their position

### Requirement: The Notifikasi header stays readable at large text sizes

The title "Notifikasi" and the "mark all read" button SHALL share the shared 48 dp top bar at every system text size, the title at the start and the button at the end. The title SHALL be whole and on one line.

#### Scenario: The largest text size
- **WHEN** Notifikasi with at least one row is shown on a 360 dp wide screen at font scale 1.0 and 2.0
- **THEN** the title is one whole line both times AND the button is beside it, at the end of the same bar
