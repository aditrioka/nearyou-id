## MODIFIED Requirements

### Requirement: Notifications list wires cursor load-more

`NotificationsViewModel` SHALL append subsequent notification pages via the shared load-more controller following `mobile-design-system` § "Canonical list load-more (infinite-scroll) pattern": scrolling near the end of the notifications `LazyColumn` (tag `notificationsList`) issues a follow-up `GET /api/v1/notifications` carrying the retained `cursor` (and the same `unread` filter the first page used), appends the page's notification rows below the existing list, advances the cursor, stops at a null cursor (end-reached), and shows the load-more footer / non-destructive retry-on-error per the canonical pattern. The in-place **mark-read** and **mark-all-read** optimistic mutations SHALL continue to operate over the GROWN list (a row from any appended page can be marked read, and mark-all-read flips every loaded row including appended ones). The unread-badge count remains the shell's separate concern, read by `AppShellViewModel` per `mobile-home-tab-host` (not recomputed here). The PII discipline (no `actor_user_id` / `target_id` / `body_data` rendered beyond the existing row copy; none logged) is unchanged on appended rows.

#### Scenario: Scrolling near the end issues a cursor-bearing follow-up

- **GIVEN** the notifications list loaded with a first page whose `Loaded.nextCursor = "c1"` AND a MockEngine/fake capturing requests
- **WHEN** the user scrolls near the end of the list
- **THEN** exactly one follow-up `GET /api/v1/notifications` is issued carrying `cursor=c1`

#### Scenario: Load-more preserves the first-page unread filter

- **GIVEN** the notifications first page was fetched with a specific `unread` filter value (the default unfiltered request in the shipped UI)
- **WHEN** load-more issues the follow-up `GET /api/v1/notifications`
- **THEN** the follow-up carries the SAME `unread` filter value the first page used — a regression that drops or changes `unread` on a later page (silently mixing read rows into an unread-filtered list) is rejected by an explicit assertion

#### Scenario: The second page appends below the first and advances the cursor

- **GIVEN** a fake returning a second page of notification rows with `nextCursor = "c2"` for `cursor = "c1"`
- **WHEN** load-more completes
- **THEN** the second page's rows are appended below the first page (page-1 rows retained) AND the list's current cursor is `"c2"`

#### Scenario: Mark-read works on an appended row and survives append

- **GIVEN** the notifications list with a first page and an appended second page (both holding unread rows)
- **WHEN** an unread row from the appended second page is tapped (mark-read) AND, separately, mark-all-read is invoked
- **THEN** the tapped appended row flips to read in place AND mark-all-read flips every loaded row (first- and second-page) to read AND no appended row is lost or reordered by the mutation

#### Scenario: A null cursor stops further load-more

- **GIVEN** the notifications list whose latest page returned `nextCursor = null`
- **WHEN** the user scrolls to the end again
- **THEN** no further `GET /api/v1/notifications` request is issued AND no load-more footer spinner is shown (end-reached)

#### Scenario: A load-more failure keeps the loaded rows and offers retry

- **GIVEN** the notifications list with a loaded first page AND a load-more fetch that fails (network/5xx)
- **THEN** the first-page rows remain rendered AND a non-destructive load-more error footer with a retry control is shown AND retry re-issues the `cursor`-bearing follow-up for the same cursor

