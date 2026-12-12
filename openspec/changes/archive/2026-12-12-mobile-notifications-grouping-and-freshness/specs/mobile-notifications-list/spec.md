## ADDED Requirements

### Requirement: Notification rows are grouped under Baru and Sebelumnya headers

The notifications list SHALL render its rows in two groups (mockup frame 4):
- **"Baru"** (`stringResource(Res.string.notifications_group_new)`) over the unread rows (`read_at == null`);
- then **"Sebelumnya"** (`stringResource(Res.string.notifications_group_earlier)`) over the read rows.

Each group SHALL keep the server's newest-first order. A group with no rows SHALL render no header. One inset `HorizontalDivider` SHALL separate the two groups when both render, and no divider SHALL appear between rows. Each header SHALL be a `labelMedium` bold heading (`semantics { heading() }`): primary for "Baru", `onSurfaceVariant` for "Sebelumnya".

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

### Requirement: A notification row renders a per-type icon container, an unread tint and dot, and a day/time label

Each notification row SHALL render the frame-4 row anatomy:
- a leading **40dp circular icon container** holding a filled 20dp Material glyph (`painterResource(Res.drawable.*)`, decorative `contentDescription = null`), test-tagged `"$NOTIFICATION_TYPE_ICON_TAG:<kind>"`;
- the type-keyed copy (`bodyMedium`, `onSurface` for read and unread rows alike) and the excerpt, which is clipped to one line with an ellipsis, both keyed as in § "Notification row renders type-keyed actor-named copy…";
- a **day/time label** under them: `labelSmall`, computed as `relativeDayTimeLabel(createdAt, now)` (the conversation-list idiom: today the clock time, yesterday "Kemarin", the rest of the past week the short weekday, older the date), with `now` taken from an injectable `Clock`;
- when unread, a `surfaceContainerLow` row tint plus a trailing 8dp **primary** dot (`NOTIFICATION_UNREAD_DOT_TAG`). This replaces the previous leading coral dot.

The icon is chosen by a pure `notificationIconKind(type)` carried on the projected row as `iconKind`. Colours come only from theme tokens:

| Kind | Types | Glyph | Container / content |
|---|---|---|---|
| `LIKE` | `post_liked` | `ic_post_like_filled` | `locationPinContainer` / `locationPin` |
| `REPLY` | `post_replied` | `ic_mode_comment` | `primaryContainer` / `onPrimaryContainer` |
| `FOLLOW` | `followed` | `ic_person_add_filled` | `secondaryContainer` / `onSecondaryContainer` |
| `CHAT` | `chat_message`, `chat_message_redacted` | `ic_chat_bubble` | `tertiaryContainer` / `onTertiaryContainer` |
| `HIDDEN` | `post_auto_hidden` | `ic_visibility_off` | `warningContainer` / `onWarningContainer` |
| `MODERATION` | `account_action_applied` | `ic_block` | `warningContainer` / `onWarningContainer` |
| `PRIVACY` | `privacy_flip_warning` | `ic_privacy_shield` | `warningContainer` / `onWarningContainer` |
| `PREMIUM` | `subscription_billing_issue`, `subscription_expired` | `ic_workspace_premium` | `premiumBadgeContainer` / `premiumBadge` |
| `GENERIC` | every other type, incl. unknown future values | `ic_nav_notifications_filled` | `surfaceContainerHigh` / `onSurfaceVariant` |

#### Scenario: The projection maps each type family to its icon kind

- **WHEN** `notificationIconKind` is evaluated for `post_liked`, `post_replied`, `followed`, `chat_message_redacted`, `post_auto_hidden`, `subscription_expired`, and `some_future_type`
- **THEN** it returns `LIKE`, `REPLY`, `FOLLOW`, `CHAT`, `HIDDEN`, `PREMIUM`, and `GENERIC` respectively

#### Scenario: Each row renders its type icon container

- **GIVEN** a loaded inbox with a `post_liked` row and a `followed` row
- **WHEN** the screen renders
- **THEN** a node tagged `"$NOTIFICATION_TYPE_ICON_TAG:LIKE"` and a node tagged `"$NOTIFICATION_TYPE_ICON_TAG:FOLLOW"` exist

#### Scenario: A row shows its day/time label

- **GIVEN** a row whose `created_at` is one day before the injected clock's `now`
- **WHEN** the screen renders
- **THEN** the row shows "Kemarin"

#### Scenario: The projection carries the row's created_at

- **WHEN** an item with `created_at = "2026-12-10T08:00:00Z"` is projected
- **THEN** its `NotificationRow.createdAt` is `"2026-12-10T08:00:00Z"`

### Requirement: A changed unread count that exceeds the loaded unread rows reloads the list

`AppShellScreen` SHALL pass the shell's unread-badge count (`AppShellUiState.unreadCount`) to `NotificationsScreen(unreadCount = …)`. The screen SHALL forward it to the entry-scoped ViewModel with `LaunchedEffect(viewModel, unreadCount) { viewModel.onUnreadCount(unreadCount) }`, the same parameter → VM bridge as the feed ViewModels' `onFeedReloadKey`.

`NotificationsViewModel.onUnreadCount(count)` SHALL behave as follows:
- **The first report SHALL only be recorded.** The construction load is already current.
- **On a later report, it SHALL reload page 1 when both hold:**
  - (a) the count differs from the previously reported count;
  - (b) the count exceeds the number of unread rows in the loaded outcome.
- **An unchanged count SHALL NOT re-fetch.** A plain section switch therefore costs no request.
- **A count the loaded unread rows already cover SHALL NOT re-fetch.**
- **A qualifying report that arrives while a load or refresh is in flight SHALL queue exactly one trailing reload.** It SHALL NOT start a concurrent fetch. The trailing reload runs when that load settles, and only if the last reported count still exceeds the settled load's unread rows.

The baseline is the loaded unread rows, not the previous count. The shell count is re-read only on leaving Notifikasi, on resume and on push arrival, so it stays stale-high while rows are read in the section. A push after reading everything here can report a count lower than the last one and still name rows the list lacks.

Two limits are accepted:
- **A net-zero change between reports does not reload.** For example, one row is read on another device while one new notification arrives.
- **A reload can return a row as unread while its mark-read PATCH is still in flight.** A pull-to-refresh can already do this, and the next reload corrects it.

#### Scenario: A lit badge over a stale empty list reloads it on entry

- **GIVEN** the shell whose Notifikasi list loaded empty, and the user moves to another section
- **WHEN** the badge count rises to 1 (a resume re-read) and the user opens Notifikasi again
- **THEN** the list re-fetches page 1 AND shows the new row AND "Belum ada notifikasi" is not shown

#### Scenario: The first report is only recorded

- **GIVEN** a freshly constructed `NotificationsViewModel` (its construction load ran)
- **WHEN** `onUnreadCount(2)` is the first report
- **THEN** `loadFirstPage()` has been invoked exactly once

#### Scenario: An unchanged count does not re-fetch on a section switch

- **GIVEN** a ViewModel whose last report was 3 and whose loaded page holds 1 unread row
- **WHEN** `onUnreadCount(3)` is reported again (twice)
- **THEN** no further `loadFirstPage()` call is made

#### Scenario: A count the loaded unread rows cover does not re-fetch

- **GIVEN** a ViewModel with 2 loaded unread rows whose last report was 3
- **WHEN** `onUnreadCount(2)` and then `onUnreadCount(0)` are reported
- **THEN** no further `loadFirstPage()` call is made

#### Scenario: A push after reading everything here reloads even though the count dropped

- **GIVEN** a ViewModel with 3 loaded unread rows, a last report of 3, and every row then marked read in the section
- **WHEN** `onUnreadCount(1)` is reported
- **THEN** page 1 is re-fetched

#### Scenario: Rises during an in-flight refresh queue one trailing reload

- **GIVEN** a pull-to-refresh whose fetch is still in flight
- **WHEN** `onUnreadCount(1)` and then `onUnreadCount(2)` are reported, and then the in-flight fetch completes
- **THEN** no fetch starts while the refresh is in flight AND exactly one trailing `loadFirstPage()` runs after it completes AND its result is shown

#### Scenario: A queued reload is skipped when the settled load already holds the rows

- **GIVEN** a ViewModel whose construction load is still in flight, whose first report (0) was recorded, and whose next report (1) was queued
- **WHEN** the construction load settles holding 1 unread row
- **THEN** no trailing `loadFirstPage()` runs (one invocation in total)

#### Scenario: A rise during the initial load queues a trailing reload

- **GIVEN** a ViewModel whose construction load is still in flight and whose first report (0) was recorded
- **WHEN** `onUnreadCount(1)` is reported and the construction load then completes
- **THEN** one trailing `loadFirstPage()` runs (two invocations in total)

## MODIFIED Requirements

### Requirement: ApiClient, Repository, ViewModel wired as Koin singletons behind a testable seam

`NotificationsApiClient` and `NotificationsRepository` SHALL be registered in the commonMain Koin `mobileModule`. `NotificationsRepository` SHALL be bound behind a `NotificationsFlow` interface (`single<NotificationsFlow> { get<NotificationsRepository>() }`), so a `FakeNotificationsFlow` can drive the screen tests. This mirrors the Global/Nearby seam.

The `NotificationsViewModel` SHALL be resolved via `viewModel { … }` scoped to the shell NavEntry, so it survives bottom-nav section switches without re-fetch, mirroring the `HomeRoute`-scoped feed ViewModels. It SHALL:
- load the first page once, on first composition of the Notifikasi section;
- re-fetch on pull-to-refresh / retry;
- re-fetch when the shell's unread count changes and exceeds the loaded unread rows, per § "A changed unread count that exceeds the loaded unread rows reloads the list".

#### Scenario: Koin registers the notifications graph behind the flow interface

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/di/MobileModule.kt`
- **THEN** `mobileModule` declares singletons for `NotificationsApiClient` and `NotificationsRepository` AND binds `single<NotificationsFlow> { get<NotificationsRepository>() }`

#### Scenario: ViewModel loads once on construction and reloads on refresh/retry

- **GIVEN** a commonTest `NotificationsViewModel` over a `FakeNotificationsFlow`
- **WHEN** the ViewModel is constructed
- **THEN** `loadFirstPage()` is invoked exactly once AND a subsequent `reload()` invokes `loadFirstPage()` a second time

#### Scenario: Re-entering the section with an unchanged unread count does not re-fetch

- **GIVEN** `NotificationsScreen` composed with an unread count of 1 over a `FakeNotificationsFlow`, after its first load
- **WHEN** the section leaves composition and is composed again with the same unread count
- **THEN** the fetch count stays at 1
