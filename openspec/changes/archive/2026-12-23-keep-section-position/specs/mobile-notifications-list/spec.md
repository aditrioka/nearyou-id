## MODIFIED Requirements

### Requirement: Mark-all-read action

The screen SHALL provide a "mark all read" action (labelled `stringResource(Res.string.notifications_mark_all_read)`, "*Tandai semua dibaca*") that flips every row that is loaded at the tap to read and issues `PATCH /api/v1/notifications/read-all`. After the `{ "marked_read": <Int> }` 200 response those rows SHALL stay read, also when a load has replaced the list since the tap.

A row that a load or a further page brings while the request runs SHALL NOT be flipped by the app, because it may be newer than the request. Instead, one silent reload (§ "A changed unread count that exceeds the loaded unread rows reloads the list") SHALL ask the server which rows are read. It SHALL run after the 200 response when a load or a further page is still in flight or the list holds an unread row, and it SHALL wait for a load that is in flight to settle.

#### Scenario: Mark-all-read flips loaded rows to read

- **GIVEN** a rendered list with at least one unread row AND `PATCH /api/v1/notifications/read-all` returns 200 `{ "marked_read": 3 }`
- **WHEN** the mark-all-read action is activated
- **THEN** a `PATCH /api/v1/notifications/read-all` request is issued AND every loaded row renders as read

#### Scenario: A notification that arrives right after the tap stays unread

- **GIVEN** a list with a reload in flight that brings an unread row the server held before the tap
- **WHEN** the mark-all-read action is activated, `PATCH /api/v1/notifications/read-all` returns 200, and a new notification arrives before the reload is answered
- **THEN** after one more silent reload the older row renders as read AND the new notification renders as unread (`NotificationsViewModelTest.aRowThatArrivesAfterMarkAllRead_staysUnread_inTheReloadThatWasRunning`)

### Requirement: A changed unread count that exceeds the loaded unread rows reloads the list

`AppShellScreen` SHALL pass the shell's unread-badge count (`AppShellUiState.unreadCount`) to `NotificationsScreen(unreadCount = …)`. The screen SHALL forward it to the entry-scoped ViewModel with `LaunchedEffect(viewModel, unreadCount) { viewModel.onUnreadCount(unreadCount) }`, the same parameter → VM bridge as the feed ViewModels' `onFeedReloadKey`.

`NotificationsViewModel.onUnreadCount(count)` SHALL behave as follows:
- **The first report SHALL only be recorded.** The construction load is already current.
- **On a later report, it SHALL reload the list, starting at page 1, when both hold:**
  - (a) the count differs from the previously reported count;
  - (b) the count exceeds the number of unread rows in the loaded outcome.
- **An unchanged count SHALL NOT re-fetch**, except after a failed reload (below). A plain section switch therefore costs no request.
- **A count the loaded unread rows already cover SHALL NOT re-fetch.**
- **A qualifying report that arrives while a load or refresh is in flight SHALL queue exactly one trailing reload.** It SHALL NOT start a concurrent fetch. The trailing reload runs when that load settles, and only if the last reported count still exceeds the settled load's unread rows.

**The reload SHALL cover the loaded rows and SHALL be silent**, because the user may be reading far down (`mobile-home-tab-host` § "A section returns as it was left"):
- It SHALL follow the cursor until it holds the last loaded row or a row older than it, or until the list ends. It SHALL then replace the list once, so a user further down stays on the row they were reading.
- `isRefreshing` SHALL stay false and the list SHALL stay mounted. A pull or a retry during the reload is absorbed.
- Load-more SHALL keep working while the reload runs, and paging SHALL be reset only when the list is replaced. A further page that is in flight at that moment, or had failed, SHALL be requested again with the new cursor.
- A row that is read in the loaded list SHALL stay read in the new one, so a row the user opened during the reload does not turn unread again.
- When any of its requests fails with a retryable error, a loaded list that has rows SHALL stay as it is, and the next report for which (b) holds SHALL reload even if the count has not changed. A list without rows SHALL show the error state. An expired session SHALL be handled as in every other load.

A pull-to-refresh and a retry SHALL still fetch page 1 only and reset paging.

The baseline is the loaded unread rows, not the previous count. The shell count is re-read only on leaving Notifikasi, on resume and on push arrival, so it stays stale-high while rows are read in the section. A push after reading everything here can report a count lower than the last one and still name rows the list lacks.

Two limits are accepted:
- **A net-zero change between reports does not reload.** For example, one row is read on another device while one new notification arrives.
- **A pull-to-refresh can return a row as unread while its mark-read PATCH is still in flight.** The next reload corrects it.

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

#### Scenario: A reload keeps a user in a later page in place

- **GIVEN** a list with two loaded pages of 20 rows, more on the server, and row 33 as the first visible row
- **WHEN** 1 new notification arrives and a qualifying count is reported
- **THEN** the list is replaced once, after the reload has read 3 pages AND it holds the new row and all 40 rows it had AND row 33 is still the first visible row AND `isRefreshing` was never true

#### Scenario: A reload stops although loaded rows have disappeared

- **GIVEN** a list with two loaded pages, a long history behind them, and a server that no longer returns the first and the last loaded row
- **WHEN** a qualifying count is reported
- **THEN** the reload stops at the first page that holds a row older than the last loaded one AND the two rows are gone from the list

#### Scenario: A reload of a short list costs one request

- **GIVEN** a complete list of 5 rows
- **WHEN** a qualifying count is reported
- **THEN** exactly one `loadFirstPage()` and no `loadMore(...)` call is made

#### Scenario: A failed reload keeps the rows and is tried again

- **GIVEN** a list with two loaded pages
- **WHEN** a qualifying count of 3 is reported and the reload fails, once on page 1 and once on page 2
- **THEN** each time the loaded rows stay on screen and no error state is shown AND the next report of 3 starts a new reload

#### Scenario: A failed reload of an empty list shows the error state

- **GIVEN** a list that loaded empty
- **WHEN** a qualifying count is reported and the reload fails
- **THEN** the error state with its retry is shown, not "Belum ada notifikasi"

#### Scenario: Paging goes on during and after a reload

- **GIVEN** a reload in flight
- **WHEN** the user scrolls to the end of the list, and separately a further page is still in flight or has failed when the reload lands
- **THEN** in the first case the next page is requested AND in the others it is requested once with the new cursor and no retry footer stays

#### Scenario: A row read during a reload stays read

- **GIVEN** a reload whose first page has returned a row as unread and whose second page is still in flight
- **WHEN** the user opens that row, its mark-read request succeeds, and the reload lands
- **THEN** the row is shown as read
