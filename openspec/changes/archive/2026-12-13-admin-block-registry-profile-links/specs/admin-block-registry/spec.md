## MODIFIED Requirements

### Requirement: Authenticated GET /admin/blocks renders the block-pairs table

The system SHALL serve `GET /admin/blocks` as an authenticated route, wired INSIDE the `authenticate(ADMIN_AUTH_NAME)` block established by the `admin-login` capability so the session middleware gates it. On a valid session it SHALL return HTTP 200 with an HTML page that extends the shared admin base layout (per `admin-panel-scaffold`) and renders a table of `user_blocks` pairs ordered newest-first (`created_at DESC, blocker_id DESC, blocked_id DESC`). Each rendered row SHALL display: the blocker username, the blocked username, `created_at` (rendered in UTC), and a "Bidirectional?" indicator. Usernames SHALL be resolved by joining `user_blocks` to `users` on both `blocker_id` and `blocked_id`. The route SHALL be read-only — it SHALL NOT write any `admin_actions_log` row, and it SHALL NOT mutate any table.

#### Scenario: Authenticated request renders the table with block-pair rows

- **GIVEN** an authenticated admin session AND at least one row exists in `user_blocks`
- **WHEN** the client sends `GET /admin/blocks` carrying the valid `__Host-admin_session` cookie
- **THEN** the response status SHALL be 200
- **AND** the response body SHALL be Pebble-rendered HTML that contains the blocker user's `username` AND the blocked user's `username` for the existing row
- **AND** the rendered HTML SHALL contain the base-layout structural sections (header, nav, footer)

#### Scenario: Unauthenticated request redirects to the login page

- **WHEN** a client sends `GET /admin/blocks` with no `__Host-admin_session` cookie (or an invalid / expired / revoked / idle-timed-out session)
- **THEN** the response status SHALL be 302
- **AND** the `Location` header SHALL be `/admin/login`
- **AND** no block-registry table content SHALL be served

#### Scenario: Rows are ordered newest-first

- **GIVEN** an authenticated session AND three `user_blocks` rows with strictly increasing `created_at` values
- **WHEN** `GET /admin/blocks` is served
- **THEN** the row with the latest `created_at` SHALL appear before the others in the rendered table (newest-first `created_at DESC, blocker_id DESC, blocked_id DESC` order)

#### Scenario: Each username deep-links to the per-user profile page

- **GIVEN** an authenticated session AND a `user_blocks` row whose blocker has username `sari.menyapa` and user id `<blocker-id>`
- **WHEN** `GET /admin/blocks` is served and the row is rendered
- **THEN** the blocker username SHALL be rendered as a link to `/admin/users/<blocker-id>` (the `admin-user-management` per-user profile page), and the blocked username likewise to `/admin/users/<blocked-id>`
- **AND** the row SHALL NOT link to the `/admin/users?q=` username lookup
- **AND** following each link with the same session SHALL render that user's profile page, showing their username

### Requirement: Block relationships are surfaced for dispute-resolution context only

The system SHALL surface block-pair relationships ("who blocked whom") solely for the dispute-resolution / support-ticket context described in [`docs/07-Operations.md`](../../../docs/07-Operations.md) § Block User Registry. Serving this view SHALL NOT notify either user in a pair, SHALL NOT change either user's block state, and SHALL NOT cross-link a row to any surface beyond the username deep-links to the per-user profile page `/admin/users/{id}`. The bidirectional block-enforcement semantics in the product path are unaffected by this read surface.

#### Scenario: Viewing a block pair notifies neither user

- **GIVEN** an authenticated session AND a `user_blocks` row `(A → B)` AND a known count of `notifications` rows for users A and B
- **WHEN** `GET /admin/blocks` is served and the `(A → B)` row is rendered
- **THEN** no `notifications` row SHALL be written for user A or user B (the registry is a passive read surface; neither party is informed their block was viewed)
