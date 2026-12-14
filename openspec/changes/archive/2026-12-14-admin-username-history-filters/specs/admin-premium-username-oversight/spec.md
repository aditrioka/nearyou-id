## ADDED Requirements

### Requirement: The username_history viewer filters by user and date range

The `username_history` viewer on `GET /admin/username-oversight` SHALL accept the query parameters `user`, `from`, and `to` in addition to the existing `q` search, each constraining the history list and all of them composing with logical AND (per `docs/07-Operations.md` § Premium Username Change Oversight: "filter by user, date range; search by old/new username").

- `user` SHALL select a single account. A value that parses as a UUID SHALL match `username_history.user_id` exactly. Any other value SHALL match the rows of the account whose **current** `users.username` equals the value case-insensitively (an exact match, not a substring).
- `from` and `to` SHALL be `YYYY-MM-DD` calendar days interpreted in **UTC** and SHALL bound `changed_at`. `from` SHALL be inclusive from the start of that UTC day. `to` SHALL be inclusive of the whole UTC day via an exclusive `< to + 1 day` (UTC) upper bound. This matches the `admin-actions-log-viewer` date-boundary convention.

The filters SHALL apply to the `username_history` viewer only. The flagged-candidate queue and the 30-day-hold list SHALL be unaffected by them. All filter values SHALL be bound as query parameters, never string-interpolated into SQL. The newest-first `(changed_at DESC, id DESC)` order and the fixed-page-size keyset pagination SHALL be unchanged under any filter combination.

#### Scenario: User filter by username matches the account's current handle case-insensitively
- **GIVEN** an authenticated session AND user A with `username = 'budi_kopi'` owning a `username_history` row AND user B owning a different `username_history` row
- **WHEN** `GET /admin/username-oversight?user=BUDI_KOPI` is served
- **THEN** the history list SHALL contain user A's row AND SHALL NOT contain user B's row

#### Scenario: User filter by UUID matches user_id
- **GIVEN** an authenticated session AND users A and B each owning a `username_history` row
- **WHEN** `GET /admin/username-oversight?user=<A's id>` is served
- **THEN** the history list SHALL contain only user A's row

#### Scenario: User filter is an exact match, not a substring
- **GIVEN** an authenticated session AND a user with `username = 'budi_kopi'` owning a `username_history` row
- **WHEN** `GET /admin/username-oversight?user=budi` is served
- **THEN** that row SHALL NOT appear AND the response status SHALL be 200

#### Scenario: A user filter matching no account renders the empty state
- **GIVEN** an authenticated session
- **WHEN** `GET /admin/username-oversight?user=no_such_account_zz` is served
- **THEN** the response status SHALL be 200 AND the history section SHALL render its empty-state message

#### Scenario: Date range bounds changed_at by whole UTC days
- **GIVEN** an authenticated session AND one user's `username_history` rows with `changed_at` at `2026-11-30T23:59:59Z`, `2026-12-01T00:00:00Z`, `2026-12-05T23:59:59Z`, and `2026-12-06T00:00:00Z`
- **WHEN** `GET /admin/username-oversight?user=<that user>&from=2026-12-01&to=2026-12-05` is served
- **THEN** the history list SHALL contain the `2026-12-01T00:00:00Z` and `2026-12-05T23:59:59Z` rows AND SHALL NOT contain the `2026-11-30T23:59:59Z` or `2026-12-06T00:00:00Z` rows

#### Scenario: A single-sided range is open on the other side
- **GIVEN** an authenticated session AND one user's `username_history` rows changed on `2026-11-01` and on `2026-12-10`
- **WHEN** `GET /admin/username-oversight?user=<that user>&from=2026-12-01` is served
- **THEN** only the `2026-12-10` row SHALL appear
- **AND WHEN** `GET /admin/username-oversight?user=<that user>&to=2026-11-30` is served
- **THEN** only the `2026-11-01` row SHALL appear

#### Scenario: Filters compose with the old/new handle search
- **GIVEN** an authenticated session AND user A owning two `username_history` rows, `kopibudi → budi_kopi` and `teh_manis → es_teh`, AND user B owning a row `kopibudi2 → budi_lain`
- **WHEN** `GET /admin/username-oversight?q=kopi&user=<A's id>` is served
- **THEN** only user A's `kopibudi → budi_kopi` row SHALL appear

#### Scenario: Filters do not affect the flagged queue or the holds list
- **GIVEN** an authenticated session AND a user A AND a pending `username_flagged` row for user B AND a `username_history` row of user B still under hold (`released_at > NOW()`)
- **WHEN** `GET /admin/username-oversight?user=<user A's id>` is served
- **THEN** the flagged-candidate section SHALL still render user B's flag AND the 30-day-hold section SHALL still list user B's held handle

#### Scenario: Keyset pagination holds under a user filter
- **GIVEN** an authenticated session AND one user owning more `username_history` rows than the fixed page size
- **WHEN** `GET /admin/username-oversight?user=<that user>` is served AND the client follows the history "older" control
- **THEN** the first page SHALL contain exactly the page-size number of rows AND the older page SHALL contain only that user's strictly older rows with no first-page row repeated

### Requirement: Malformed history filter inputs are ignored, never an error

The system SHALL tolerate malformed `user` / `from` / `to` values without a 4xx or 5xx and without executing attacker-controlled SQL. An unparseable `from` or `to` (not a valid `YYYY-MM-DD` date, or a year outside 1..9999 such as the ISO extended-year form `+300000-01-01`, which would otherwise overflow the `timestamptz` range) SHALL cause that single bound to be ignored while the remaining filters still apply. A blank `user` SHALL be ignored, never bound as an empty-string match. A non-UUID `user` SHALL be bound as a literal username, length-capped above the 60-character `username` column and never truncated into the matchable range, so an over-long value matches no account instead of a prefix. A `from` later than `to` SHALL NOT be rejected: it SHALL render the history empty state with HTTP 200. A value containing SQL metacharacters SHALL be treated as a literal filter value.

#### Scenario: An unparseable date bound is ignored while other filters apply
- **GIVEN** an authenticated session AND user A owning a `username_history` row AND user B owning another
- **WHEN** `GET /admin/username-oversight?user=<A's id>&from=not-a-date&to=2026-13-45` is served
- **THEN** the response status SHALL be 200 AND user A's row SHALL appear AND user B's row SHALL NOT (the date bounds are ignored, the user filter still applies)

#### Scenario: An out-of-range year is ignored, never a 5xx
- **GIVEN** an authenticated session AND user A owning a `username_history` row
- **WHEN** `GET /admin/username-oversight?user=<A's id>&from=%2B300000-01-01&to=%2B999999999-12-31` is served
- **THEN** the response status SHALL be 200 AND user A's row SHALL appear (both bounds are ignored)

#### Scenario: An inverted range renders the empty state
- **GIVEN** an authenticated session AND a user owning a `username_history` row changed on `2026-12-03`
- **WHEN** `GET /admin/username-oversight?user=<that user>&from=2026-12-05&to=2026-12-01` is served
- **THEN** the response status SHALL be 200 AND the history section SHALL render its empty-state message

#### Scenario: A blank user value is ignored
- **GIVEN** an authenticated session AND a `username_history` row
- **WHEN** `GET /admin/username-oversight?user=%20%20` is served
- **THEN** the response status SHALL be 200 AND the history list SHALL be the unfiltered newest page

#### Scenario: An over-long or SQL-metacharacter user value is a literal that matches nothing
- **GIVEN** an authenticated session
- **WHEN** `GET /admin/username-oversight` is served with `user` set to a 200-character value, and again with `user` set to `x' OR '1'='1`
- **THEN** each response status SHALL be 200 AND each history section SHALL render its empty-state message AND the `username_history` table SHALL be unchanged

### Requirement: Active history filters are kept in the URL, the form, and both older links

The system SHALL echo the active history filters (`q`, `user`, `from`, `to`) back in their canonical post-parse form and keep them across navigation:

- The history filter form SHALL be repopulated with the canonical values. An ignored malformed date SHALL render as an empty field.
- The form SHALL submit by `GET`, both as an HTMX swap that pushes the filtered URL and as a plain no-JS navigation. A plain `GET` of a filtered URL SHALL reproduce the same filtered view.
- Both the history "older" control and the flagged-queue "older" control SHALL carry every active history filter. Paging either list SHALL never drop the history filters.
- The filter bar SHALL follow the frame-4b responsive contract (`docs/11` § 3.6): a "Filters" disclosure toggle plus active-filter chips showing each active filter.

#### Scenario: The form is repopulated with the canonical filter values
- **GIVEN** an authenticated session
- **WHEN** `GET /admin/username-oversight?user=budi_kopi&from=2026-12-01&to=not-a-date` is served
- **THEN** the history form's `user` field SHALL carry `budi_kopi` AND the `from` field SHALL carry `2026-12-01` AND the `to` field SHALL be empty

#### Scenario: The history older link carries the filters
- **GIVEN** an authenticated session AND one user owning more `username_history` rows than the fixed page size, all changed on `2026-12-02`
- **WHEN** `GET /admin/username-oversight?user=<that user>&from=2026-12-01&to=2026-12-05` is served
- **THEN** the history "older" control's URL SHALL carry `user=<that user>`, `from=2026-12-01`, `to=2026-12-05`, and a `history_cursor`

#### Scenario: The flagged-queue older link carries the history filters
- **GIVEN** an authenticated session AND more pending `username_flagged` rows than the fixed page size
- **WHEN** `GET /admin/username-oversight?q=kopi&user=budi_kopi&from=2026-12-01` is served
- **THEN** the flagged-queue "older" control's URL SHALL carry `q=kopi`, `user=budi_kopi`, `from=2026-12-01`, and a `flags_cursor`

#### Scenario: Active filters render as chips under the disclosure toggle
- **GIVEN** an authenticated session
- **WHEN** `GET /admin/username-oversight?user=budi_kopi&from=2026-12-01` is served
- **THEN** the history filter bar SHALL contain the "Filters" disclosure toggle AND chips for `user: budi_kopi` and `from: 2026-12-01`

#### Scenario: An HTMX filter request returns the fragment with the filters applied
- **GIVEN** an authenticated session AND users A and B each owning a `username_history` row
- **WHEN** `GET /admin/username-oversight?user=<A's id>` is sent with `HX-Request: true`
- **THEN** the body SHALL be the `#username-oversight` fragment without the base-layout header/footer AND SHALL contain user A's row and not user B's

## MODIFIED Requirements

### Requirement: The GET /admin/username-oversight listing never mutates state

Serving `GET /admin/username-oversight` (with any search, filter, or cursor parameters) SHALL NOT write any `admin_actions_log` row and SHALL NOT mutate any table — the listing is strictly read-only. State mutations SHALL be confined to the dedicated POST sub-routes (`/flags/{queue_id}/resolve` and `/holds/{history_id}/release`).

#### Scenario: Serving the listing writes no audit row and mutates nothing
- **GIVEN** an authenticated session AND a known count of `admin_actions_log` rows
- **WHEN** `GET /admin/username-oversight` is served (with and without search/filter/cursor)
- **THEN** the `admin_actions_log` row count SHALL be unchanged AND no `moderation_queue` / `username_history` / `users` row SHALL be inserted, updated, or deleted
