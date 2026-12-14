## ADDED Requirements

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

## MODIFIED Requirements

### Requirement: The action-history view merges admin_actions_log and username_history, newest-first

The page SHALL render a history view combining (a) the target user's admin-action rows and (b) the user's `username_history` rows (`old_username`→`new_username`, `changed_at`). Both sources SHALL be ordered newest-first. The history view SHALL be read-only.

Source (a) SHALL be every `admin_actions_log` row WHERE `(target_type = 'user' AND target_id = {id}) OR (after_state ->> 'user_id') = {id}`. It SHALL surface the same columns the audit-log viewer shows: time, the acting admin resolved to a human-readable identity, action type, reason, and a `before_state`→`after_state` disclosure.

The second arm is the `after_state.user_id` convention: an audit row keyed to another object (a `moderation_queue` row, an `appeal`, a `deletion_request`) names the account it affected in `after_state.user_id`. That arm SHALL surface:
- report-queue author enforcement (`moderation_queue_resolved` with an author resolution);
- appeal decisions (`appeal_approved`, `appeal_rejected`);
- hard-delete expedites (`deletion_request_expedited`).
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
