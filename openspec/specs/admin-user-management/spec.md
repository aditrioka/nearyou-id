# admin-user-management Specification

## Purpose

The `admin-user-management` capability is the admin panel's per-user **profile + history browse surface** — the read-only `GET /admin/users/{id}` page that complements the state-changing `admin-user-moderation` actions. It renders a target user's identity (`id`, `username`, `display_name`, `bio` (autoescaped, line breaks kept, `—` when empty), premium status, account age, `private_profile_opt_in`) and current moderation state (`is_banned`, `suspended_until`, `is_shadow_banned`), a merged newest-first **history timeline** combining `admin_actions_log` (admin actions against the user) and `username_history`, the moderation action controls (suspend / unban / warn, each carrying the session CSRF token), and the acting admin's live destructive-action quota chip. The page is session-gated (any admin role MAY view), strictly read-only (writes no `admin_actions_log` row, mutates nothing), and safe against malformed / unknown / SQL-metacharacter `{id}` (a 4xx or inline empty-state, never a 500 or 404). The user-lookup result on `admin-user-moderation` deep-links here. It is the browse half of admin user management; the account-state mutations live in `admin-user-moderation`.
## Requirements
### Requirement: Authenticated GET /admin/users/{id} renders the per-user profile page

The system SHALL serve `GET /admin/users/{id}` as an authenticated route wired INSIDE the `authenticate(ADMIN_AUTH_NAME)` block established by `admin-login`, so the session middleware gates it. Any authenticated admin role (`owner`/`admin`/`moderator`/`read_only`) MAY view the page. On a valid session and a `{id}` that resolves to a user, it SHALL return HTTP 200 with an HTML page that extends the shared admin base layout (`admin-panel-scaffold`) and renders the profile block, the action-history view, and the action controls (per the requirements below). The route SHALL be **read-only** — serving it SHALL NOT write any `admin_actions_log` row and SHALL NOT mutate any table. Reads of `users`, `admin_actions_log`, and `username_history` in the admin module are permitted (the admin module is exempt from the `visible_*`-view + block-exclusion lint); all lookups SHALL use parameterized JDBC, never string-interpolated SQL.

#### Scenario: Authenticated request for an existing user returns the profile page

- **GIVEN** an authenticated admin session AND a user with a known UUID
- **WHEN** the client sends `GET /admin/users/<that-uuid>` carrying the valid `__Host-admin_session` cookie
- **THEN** the response status SHALL be 200
- **AND** the response body SHALL contain the base-layout structural sections (header, nav, footer) AND the profile block for that user

#### Scenario: Serving the profile page writes no audit row and mutates nothing

- **GIVEN** an authenticated admin session AND a known count of `admin_actions_log` rows
- **WHEN** `GET /admin/users/<uuid>` is served
- **THEN** the `admin_actions_log` row count SHALL be unchanged AND no `users` / `username_history` row SHALL be inserted, updated, or deleted

#### Scenario: Unauthenticated request redirects to the login page

- **WHEN** a client sends `GET /admin/users/<uuid>` with no `__Host-admin_session` cookie (or an invalid / expired / revoked / idle-timed-out session)
- **THEN** the response status SHALL be 302 AND the `Location` header SHALL be `/admin/login` AND no profile content SHALL be served

### Requirement: The profile block renders the user's identity and current moderation state

The profile block SHALL display the target user's `id` (UUID), `username`, `display_name`, `bio` (the user-written profile text, set via `profile-edit`; an em dash when `NULL`, line breaks preserved), `is_premium`, `created_at` (account age), and `private_profile_opt_in`, together with the current moderation state `is_banned`, `suspended_until`, and `is_shadow_banned`. Every rendered value SHALL pass through Pebble autoescape (no `| raw`).

#### Scenario: Identity and moderation state are rendered

- **GIVEN** an authenticated session AND a user with `is_banned = TRUE`, `suspended_until = <a future instant>`, `is_premium = TRUE`
- **WHEN** the client sends `GET /admin/users/<that-uuid>`
- **THEN** the rendered body SHALL display that user's `username` and `display_name` AND its `is_banned` / `suspended_until` / `is_shadow_banned` state AND its `is_premium` status

#### Scenario: A username containing markup is HTML-escaped

- **GIVEN** an authenticated session AND a user whose `display_name` contains `<script>alert(1)</script>`
- **WHEN** the profile page is served
- **THEN** the rendered body SHALL contain the escaped form (no executable `<script>` element from the `display_name` value)

#### Scenario: The bio is rendered escaped, and a missing bio shows a placeholder

- **GIVEN** an authenticated session AND a user whose `bio` is `Suka <b>kopi</b>`, and another user whose `bio` is `NULL`
- **WHEN** each profile page is served
- **THEN** the first body contains the escaped `Suka &lt;b&gt;kopi&lt;/b&gt;` in the Profile card AND the second shows the placeholder in the Bio row

### Requirement: The action-history view merges admin_actions_log and username_history, newest-first

The page SHALL render a history view combining (a) the target user's admin-action rows and (b) the user's `username_history` rows (`old_username`→`new_username`, `changed_at`). Both sources SHALL be ordered newest-first. The history view SHALL be read-only.

Source (a) SHALL be every `admin_actions_log` row WHERE `(target_type = 'user' AND target_id = {id}) OR (after_state ->> 'user_id') = {id}`. It SHALL surface the same columns the audit-log viewer shows: time, the acting admin resolved to a human-readable identity, action type, reason, and a `before_state`→`after_state` disclosure.

The second arm is the `after_state.user_id` convention: an audit row keyed to another object (a `moderation_queue` row, an `appeal`, a `deletion_request`) names the account it affected in `after_state.user_id`. That arm SHALL surface:
- report-queue author enforcement (`moderation_queue_resolved` with an author resolution);
- appeal decisions (`appeal_approved`, `appeal_rejected`);
- hard-delete expedites (`deletion_request_expedited`);
- moderation-queue flags (`moderation_queue_flagged`, capability `admin-moderation-queue`), naming the account the flagged target belongs to: the post or reply author, the user itself, or the chat message sender. A flag enforces nothing; it appears so an operator reading the profile sees that the account's content was flagged and why (the note is the row's `reason`).

A row matching both arms SHALL appear once. A row that does not target `('user', {id})` SHALL NOT appear when its `after_state` names a different user or names no user. That includes content-only queue resolutions (`keep` / `hide`), which carry no `user_id`.

The `after_state` arm SHALL be served by an index: the partial expression index `admin_actions_after_user_idx` on `admin_actions_log ((after_state ->> 'user_id')) WHERE (after_state ->> 'user_id') IS NOT NULL`. The read SHALL NOT require a sequential scan of `admin_actions_log`.

#### Scenario: Prior admin actions against the user appear in the history

- **GIVEN** an authenticated session AND a user who was previously suspended (one `admin_actions_log` row with `action_type = 'user_suspended'`, `target_type = 'user'`, `target_id = <user>`)
- **WHEN** the client sends `GET /admin/users/<that-uuid>`
- **THEN** the history view SHALL include a row for that suspend action showing its action type, the acting admin, and a state disclosure

#### Scenario: Username changes appear in the history

- **GIVEN** an authenticated session AND a user with one `username_history` row (`old_username = 'budi'`, `new_username = 'budi_jakarta'`)
- **WHEN** the profile page is served
- **THEN** the history view SHALL include that username change (`budi` → `budi_jakarta`) with its `changed_at`

#### Scenario: A user with no history renders an empty history view, not an error

- **GIVEN** an authenticated session AND a freshly-created user with no `admin_actions_log` and no `username_history` rows
- **WHEN** the profile page is served
- **THEN** the response status SHALL be 200 AND the history view SHALL render an empty-state indicator (no rows) rather than an error

#### Scenario: A ban applied through the report queue appears in the author's history

- **GIVEN** an authenticated session AND user `A` who authored a post AND a `pending` `moderation_queue` row for that post
- **WHEN** an owner/admin resolves the queue row with `resolution = ban_author` AND the client then sends `GET /admin/users/<A>`
- **THEN** the history view SHALL include a `moderation_queue_resolved` row whose state disclosure shows `resolution` `ban_author` (the row is keyed `target_type = 'moderation_queue'` but its `after_state.user_id` is `A`)

#### Scenario: An appeal approval (the unban) appears in the appellant's history

- **GIVEN** an authenticated session AND a banned user `A` with a `pending` appeal
- **WHEN** an owner/admin approves the appeal AND the client then sends `GET /admin/users/<A>`
- **THEN** the history view SHALL include an `appeal_approved` row

#### Scenario: An appeal rejection appears in the appellant's history

- **GIVEN** an authenticated session AND a banned user `A` with a `pending` appeal
- **WHEN** an owner/admin rejects the appeal AND the client then sends `GET /admin/users/<A>`
- **THEN** the history view SHALL include an `appeal_rejected` row

#### Scenario: Any audit row naming the user in after_state.user_id appears, once

- **GIVEN** an authenticated session AND user `A` AND one `admin_actions_log` row with `action_type = 'deletion_request_expedited'`, `target_type = 'deletion_request'`, `target_id = <some request id>`, and `after_state.user_id = <A>` AND one row with `target_type = 'user'`, `target_id = <A>`, and `after_state.user_id = <A>` (matching both arms)
- **WHEN** the client sends `GET /admin/users/<A>`
- **THEN** the history view SHALL include each of the two rows exactly once

#### Scenario: A flag on the user's post appears in the author's history

- **GIVEN** an authenticated session AND user `A` who authored a post
- **WHEN** an admin flags the post through `POST /admin/moderation-queue/flag` with a note AND the client then sends `GET /admin/users/<A>`
- **THEN** the history view SHALL include a `moderation_queue_flagged` row whose reason is the note (the row is keyed `target_type = 'moderation_queue'` but its `after_state.user_id` is `A`)

#### Scenario: A content-only queue resolution does not appear in the author's history

- **GIVEN** an authenticated session AND user `A` who authored a post AND a `pending` `moderation_queue` row for that post
- **WHEN** the queue row is resolved with `resolution = hide` AND the client then sends `GET /admin/users/<A>`
- **THEN** the history view SHALL NOT include a `moderation_queue_resolved` row (a content resolution acts on the post, not the account, and carries no `after_state.user_id`)

#### Scenario: Another user's enforcement does not leak into the history

- **GIVEN** an authenticated session AND users `A` and `B` AND a report-queue `ban_author` resolution whose resolved author is `B` AND an approved appeal of `B`
- **WHEN** the client sends `GET /admin/users/<A>`
- **THEN** the history view SHALL include neither the `moderation_queue_resolved` row nor the `appeal_approved` row (both name `B`)

#### Scenario: The after_state.user_id index exists with the expected shape

- **WHEN** the migration set has been applied
- **THEN** `pg_indexes` SHALL contain `admin_actions_after_user_idx` on `admin_actions_log`, indexing `(after_state ->> 'user_id')` with the partial predicate `(after_state ->> 'user_id') IS NOT NULL`

#### Scenario: The widened history read is index-served

- **GIVEN** the index `admin_actions_after_user_idx`
- **WHEN** the history read's `admin_actions_log` predicate (both arms) is planned against `admin_actions_log` with sequential and plain index scans disabled (`SET enable_seqscan = off`, `SET enable_indexscan = off`), which leaves only bitmap paths, and those need an index condition on each `OR` arm
- **THEN** the plan SHALL be a BitmapOr using `admin_actions_after_user_idx` (the `after_state` arm) AND `admin_actions_target_idx` (the `target_type`/`target_id` arm) AND SHALL NOT contain a sequential scan of `admin_actions_log`

### Requirement: The profile page surfaces the action controls and the destructive-quota chip

The page SHALL render the moderation action controls — the existing suspend and unban controls (posting to `/admin/users/{id}/suspend` and `/admin/users/{id}/unban`, owned by `admin-user-moderation`), the warning control (posting to `/admin/users/{id}/warn`), and the NEW ban / shadow-ban / un-shadow-ban controls (posting to `/admin/users/{id}/ban`, `/admin/users/{id}/shadow-ban`, and `/admin/users/{id}/shadow-unban`, owned by `admin-user-moderation`) — each a CSRF-protected POST form carrying the session CSRF token as a hidden field (matching the page's existing no-JS plain-form pattern for suspend/warn/unban). The ban / shadow-ban / un-shadow-ban controls SHALL reflect the target's current state: the **ban** control is offered when the target is not already permanently banned, the **shadow-ban** control is offered when `is_shadow_banned = FALSE`, and the **un-shadow-ban** control is offered when `is_shadow_banned = TRUE` (the shadow-ban and un-shadow-ban controls are mutually exclusive for a given state). The ban control SHALL be presented only to `owner` / `admin` sessions (the role tier that may permanently ban); the shadow-ban / un-shadow-ban controls SHALL be presented to all write roles. The page SHALL ALSO render the acting admin's live **destructive-action quota chip** showing the current count against the cap (e.g. "3/20 this hour"), sourced from the `admin-destructive-action-rate-limit` count for the acting admin.

#### Scenario: The action controls and quota chip render

- **GIVEN** an authenticated `owner`/`admin` session AND a target user with `is_banned = FALSE`, `is_shadow_banned = FALSE`
- **WHEN** the profile page is served
- **THEN** the rendered body SHALL contain a suspend control posting to `/admin/users/<id>/suspend`, an unban control posting to `/admin/users/<id>/unban`, a warning control posting to `/admin/users/<id>/warn`, a ban control posting to `/admin/users/<id>/ban`, and a shadow-ban control posting to `/admin/users/<id>/shadow-ban`, each with a `_csrf` hidden field
- **AND** the rendered body SHALL display a destructive-action quota indicator showing the acting admin's current destructive-action count against the cap of 20

#### Scenario: A shadow-banned target shows the un-shadow-ban control instead of shadow-ban

- **GIVEN** an authenticated write-role session AND a target user with `is_shadow_banned = TRUE`
- **WHEN** the profile page is served
- **THEN** the rendered body SHALL contain an un-shadow-ban control posting to `/admin/users/<id>/shadow-unban` (with a `_csrf` hidden field) AND SHALL NOT offer a shadow-ban control for that target

#### Scenario: A moderator session is not offered the permanent-ban control

- **GIVEN** an authenticated `moderator` session AND a target user with `is_banned = FALSE`
- **WHEN** the profile page is served
- **THEN** the rendered body SHALL NOT contain a ban control posting to `/admin/users/<id>/ban` (permanent ban is owner/admin only) AND SHALL still contain the shadow-ban control

### Requirement: A malformed {id} path segment is handled safely

The system SHALL tolerate a malformed `{id}` path segment on `GET /admin/users/{id}` without a 500 and without any state change. A `{id}` that does not parse as a UUID SHALL be rejected with an inline error / 4xx response (the exact code is implementation-defined — 400 or a re-rendered error page — but it SHALL NOT be a 500 and SHALL NOT mutate any table).

#### Scenario: Non-UUID id renders safely, not a 500

- **GIVEN** an authenticated admin session
- **WHEN** the client sends `GET /admin/users/not-a-uuid`
- **THEN** the response status SHALL NOT be 500 (it SHALL be a 4xx / inline error) AND no table SHALL be mutated

#### Scenario: SQL-metacharacter id is treated as a literal

- **WHEN** an authenticated client sends `GET /admin/users/%27%3B+DROP+TABLE+users%3B--` (URL-encoded `'; DROP TABLE users;--`)
- **THEN** the response status SHALL NOT be 500 AND the `users` table SHALL still exist and be queryable afterward

### Requirement: A {id} resolving to no user renders an inline empty-state, not a 404

A well-formed UUID `{id}` that matches no `users` row SHALL render an inline empty-state ("no matching user") with HTTP 200 — never a 404 or 500.

#### Scenario: Unknown but well-formed UUID shows the empty-state

- **GIVEN** an authenticated session AND no user with the queried UUID
- **WHEN** the client sends `GET /admin/users/<a-random-unused-uuid>`
- **THEN** the response status SHALL be 200 AND the rendered body SHALL contain an empty-state indicator ("no matching user") rather than an error page or a 404

### Requirement: The user-lookup result deep-links to the profile page

The `GET /admin/users?q=` lookup result (the `admin-user-moderation` lookup surface, `users-result.peb`) SHALL deep-link a resolved user to `/admin/users/{id}` so a moderator can reach the full profile + history page from the lookup.

#### Scenario: A resolved lookup links to the profile page

- **GIVEN** an authenticated session AND a user resolvable by the lookup
- **WHEN** the client sends `GET /admin/users?q=<that-uuid>`
- **THEN** the rendered result fragment SHALL contain a link whose target is `/admin/users/<that-uuid>`

### Requirement: The profile page renders a flag-for-review control

The profile page SHALL render a "Flag for review" control in its Actions card when the `{id}` resolves to a user. The control SHALL be a plain POST form to `/admin/moderation-queue/flag` (capability `admin-moderation-queue`) carrying hidden `target_type=user` and `target_id=<id>`, a required `note` input limited to 500 characters, and the session CSRF token as a `_csrf` hidden field. It SHALL be rendered for every admin role, like the page's other action controls; the flag route's role gate enforces the tier. Serving the page SHALL still write nothing. A `moderation_queue_flagged` audit row naming the user in `after_state.user_id` SHALL appear in the page's history timeline through the existing `after_state` arm.

#### Scenario: The profile page offers the flag control
- **GIVEN** an authenticated admin session AND a user `<id>`
- **WHEN** `GET /admin/users/<id>` is served
- **THEN** the body SHALL contain a form posting to `/admin/moderation-queue/flag` with hidden `target_type` = `user` and `target_id` = `<id>`, a `note` input and a `_csrf` hidden field

#### Scenario: An unknown user renders no flag control
- **GIVEN** an authenticated admin session AND a well-formed UUID matching no user
- **WHEN** `GET /admin/users/<uuid>` is served
- **THEN** the body SHALL render the inline empty state AND SHALL NOT contain a form posting to `/admin/moderation-queue/flag`

