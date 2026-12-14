## ADDED Requirements

### Requirement: Authenticated POST /admin/moderation-queue/flag enqueues an admin_flag row behind CSRF and the role gates

The system SHALL serve `POST /admin/moderation-queue/flag` as an authenticated route wired INSIDE the `authenticate(ADMIN_AUTH_NAME)` block. An unauthenticated request SHALL redirect 302 to `/admin/login` and write nothing. The handler SHALL apply its gates in this order, and SHALL stop at the first that fails:

1. **CSRF.** `AdminCsrfGate.validateCsrf`. A missing or mismatched token SHALL return 403 and write one `admin_csrf_violation` audit row, and nothing else.
2. **Write role.** `AdminRoleGate.requireWriteRole` (`owner`, `admin`, `moderator`). A `read_only` session SHALL receive 403 and nothing SHALL be written.
3. **Input validation**, on the CSRF-consumed form body read exactly once:
   - `target_type` SHALL map onto the server-side allowlist `post`, `reply`, `user`, `chat_message`. Any other value SHALL return 400.
   - `target_id` SHALL parse as a UUID. A malformed value SHALL return 400.
   - `note` SHALL be trimmed. It SHALL return 400 when it is blank, missing, or has no visible character (`visibleText`). It SHALL return 400 when it is longer than 500 characters, counted in UTF-16 code units (the unit the form's `maxlength` counts, so client and server agree).
   No out-of-allowlist value SHALL reach a database CHECK as a 5xx, and every value SHALL be bound as a JDBC parameter, never interpolated into SQL.
4. **Chat tier.** When `target_type = 'chat_message'`, `AdminRoleGate.requireOwnerOrAdmin` SHALL also pass. A `moderator` session SHALL receive 403 and nothing SHALL be written.
5. **Repository transaction.** It applies the `moderation-queue` admin_flag upsert, the rate cap and the audit row.

The bare collection `POST /admin/moderation-queue` SHALL remain unrouted.

#### Scenario: A moderator flags a post
- **GIVEN** an authenticated `moderator` session with a valid CSRF token AND an existing post
- **WHEN** the client posts `target_type=post`, `target_id=<post_id>` and `note=spam ring, check author` to `POST /admin/moderation-queue/flag`
- **THEN** the response SHALL be 303 AND a `pending` `admin_flag` row SHALL exist for the post with that note

#### Scenario: A missing CSRF token is rejected and audited
- **GIVEN** an authenticated write-role session
- **WHEN** the client posts a valid flag without a CSRF token
- **THEN** the response SHALL be 403 AND one `admin_csrf_violation` audit row SHALL be written AND no `moderation_queue` row SHALL be written

#### Scenario: A read_only session cannot flag
- **GIVEN** an authenticated `read_only` session with a valid CSRF token
- **WHEN** the client posts a valid flag
- **THEN** the response SHALL be 403 AND no `moderation_queue` or `admin_actions_log` row SHALL be written

#### Scenario: A moderator cannot flag a chat message, an admin can
- **GIVEN** an existing chat message AND valid CSRF tokens
- **WHEN** a `moderator` session posts `target_type=chat_message` for it, and then an `admin` session posts the same
- **THEN** the moderator's response SHALL be 403 with no write AND the admin's response SHALL be 303 with a pending `admin_flag` row for the chat message

#### Scenario: Invalid input is rejected before any write
- **GIVEN** an authenticated write-role session with a valid CSRF token
- **WHEN** the client posts, in turn:
  - `target_type=dm`;
  - a `target_id` of `not-a-uuid`;
  - a blank `note`;
  - a `note` made only of zero-width spaces;
  - a `note` of 501 characters
- **THEN** each response SHALL be 400 AND no `moderation_queue` or `admin_actions_log` row SHALL be written

#### Scenario: A 500-character note is accepted
- **GIVEN** an authenticated write-role session with a valid CSRF token AND an existing user
- **WHEN** the client flags the user with a `note` of exactly 500 characters
- **THEN** the response SHALL be 303 AND the row's `notes` SHALL be that note

#### Scenario: A flag on a target that does not exist writes nothing
- **GIVEN** an authenticated write-role session with a valid CSRF token
- **WHEN** the client posts `target_type=reply` with a well-formed UUID that matches no `post_replies` row
- **THEN** the response SHALL render the Moderation Queue page with a "no such target" message AND no `moderation_queue` or `admin_actions_log` row SHALL be written

#### Scenario: An id of another type is not found
- **GIVEN** an authenticated write-role session with a valid CSRF token AND an existing post `<P>`
- **WHEN** the client posts `target_type=user` and `target_id=<P>`
- **THEN** the response SHALL render the "no such target" message AND no row SHALL be written

#### Scenario: Every target type can be flagged
- **GIVEN** an authenticated `owner` session with a valid CSRF token AND an existing post, reply, user and chat message
- **WHEN** the client flags each of them
- **THEN** four `pending` `admin_flag` rows SHALL exist, one per `(target_type, target_id)`

### Requirement: A flag writes one immutable audit row and has no other side effect

Each flag that inserts or reopens a row SHALL write, in the same transaction, exactly one `admin_actions_log` row with these fields:

| Field | Value |
|---|---|
| `admin_id` | the acting admin |
| `action_type` | `moderation_queue_flagged` |
| `target_type` | `moderation_queue` |
| `target_id` | the queue row id |
| `reason` | the note |
| `before_state` | `NULL` for an insert; `{"status": "resolved", "resolution": <prior resolution>}` for a reopen |
| `after_state` | `{"status": "pending", "trigger": "admin_flag", "target_type": <type>, "target_id": <id>, "user_id": <offending user id>}` |
| `ip`, `user_agent` | from the request |

The offending user SHALL be resolved per target type: a post or reply resolves to its author, a user to itself, a chat message to its sender. A no-op (the flag is already pending) or a rejection SHALL write no audit row.

A flag SHALL NOT:
- change the target's content, visibility, or account state;
- send any notification;
- appear in the flagged user's data export.

The `account-data-export` moderation-actions allowlist excludes `moderation_queue_flagged`. Because the `after_state.user_id` convention applies, the flag SHALL appear in the flagged user's admin profile history (`admin-user-management`).

#### Scenario: A flag on a reply writes the audit row naming its author
- **GIVEN** an authenticated `admin` session with a valid CSRF token AND a reply by user `U`
- **WHEN** the admin flags the reply with note `N`
- **THEN** exactly one `admin_actions_log` row SHALL be written with:
  - `action_type = 'moderation_queue_flagged'`, `target_type = 'moderation_queue'` and `target_id` = the queue row id;
  - `reason = N` and `before_state` NULL;
  - `after_state` naming `trigger = admin_flag`, `target_type = reply`, the reply id and `user_id = U`

#### Scenario: A reopen records the prior resolution
- **GIVEN** an `admin_flag` row for a user target resolved with `keep`
- **WHEN** an admin flags the user again
- **THEN** the audit row's `before_state` SHALL be `{"status": "resolved", "resolution": "keep"}`

#### Scenario: A chat flag leaves the message and its redaction state unchanged
- **GIVEN** an unredacted chat message by user `U`
- **WHEN** an owner flags the message
- **THEN** the message's `content` and `redacted_at` SHALL be unchanged AND no notification SHALL be inserted for `U`

#### Scenario: A repeat flag on a pending row writes no audit row
- **GIVEN** a `pending` `admin_flag` row for a post
- **WHEN** an admin flags the same post again
- **THEN** the response SHALL render the Moderation Queue page with an "already flagged" message AND the `admin_actions_log` row count SHALL be unchanged

#### Scenario: A flag leaves the target, notifications and the export untouched
- **GIVEN** a visible post by user `U` AND snapshots of the post row, `U`'s `users` row and `U`'s `notifications`
- **WHEN** an admin flags the post AND then `U`'s data export moderation actions are gathered
- **THEN** the post's `is_auto_hidden` and content SHALL be unchanged AND `U`'s `users` row SHALL be unchanged AND no notification SHALL be inserted for `U` AND the gathered moderation actions SHALL NOT contain the flag

#### Scenario: The flag shows in the flagged user's profile history
- **GIVEN** a post by user `U` that an admin flagged
- **WHEN** an admin views `GET /admin/users/<U>`
- **THEN** the history timeline SHALL contain a `moderation_queue_flagged` entry with the note as its reason

### Requirement: Flagging has its own per-admin cap of 30 per trailing hour

The flag action SHALL be capped at **30 flags per acting admin per trailing one-hour window**. The cap SHALL be counted from `admin_actions_log` rows with `admin_id =` the acting admin, `action_type = 'moderation_queue_flagged'` and `created_at > NOW() - INTERVAL '1 hour'`, and checked on the write's connection inside its transaction. Like its sibling per-surface caps it is a soft cap with a ±1 concurrency tolerance and no `FOR UPDATE` on the ledger.

At or over the cap, the flag SHALL be rejected with no `moderation_queue` write and no audit row, and the Moderation Queue page SHALL render with a "quota exceeded" message (never a 5xx).

The cap SHALL be distinct from the destructive-action budget: flags neither count toward the 20/hour destructive cap nor are blocked by it.

#### Scenario: The 31st flag in an hour is rejected
- **GIVEN** an admin with 30 `moderation_queue_flagged` audit rows in the trailing hour
- **WHEN** the admin flags a new target
- **THEN** the response SHALL render the Moderation Queue page with a quota message AND no `moderation_queue` row SHALL be written for the target AND no audit row SHALL be written

#### Scenario: The destructive budget does not block a flag
- **GIVEN** an admin at the 20/hour destructive cap with no flags in the trailing hour
- **WHEN** the admin flags a target
- **THEN** the flag SHALL be applied AND the admin's destructive-action count SHALL be unchanged

#### Scenario: Older flags fall out of the window
- **GIVEN** an admin whose 30 `moderation_queue_flagged` rows are all older than one hour
- **WHEN** the admin flags a new target
- **THEN** the flag SHALL be applied

### Requirement: The flag response lands on the Moderation Queue

A flag that inserts or reopens a row SHALL respond `303` with `Location: /admin/moderation-queue?status=pending&trigger=admin_flag`, whether or not the request carries `HX-Request`. An in-band outcome SHALL respond 200 with the full Moderation Queue page (also when the request carries `HX-Request`), filtered to `status=pending&trigger=admin_flag`, carrying an outcome message. The in-band outcomes are:
- already flagged and pending;
- no such target;
- quota exceeded.

The flag forms SHALL be plain POST forms carrying the session CSRF token as a hidden `_csrf` field; they need no `hx-confirm`, because a flag enforces nothing.

#### Scenario: Success redirects to the filtered queue where the row is listed
- **GIVEN** an authenticated write-role session with a valid CSRF token AND an existing user
- **WHEN** the client flags the user AND follows the redirect
- **THEN** the first response SHALL be 303 to `/admin/moderation-queue?status=pending&trigger=admin_flag` AND the followed page SHALL list the new `admin_flag` row with its note escaped

#### Scenario: A reopen also redirects
- **GIVEN** a resolved `admin_flag` row for a user target
- **WHEN** a write-role admin flags the user again with a valid CSRF token
- **THEN** the response SHALL be 303 to `/admin/moderation-queue?status=pending&trigger=admin_flag`

#### Scenario: An in-band outcome is the full page even under HX-Request
- **GIVEN** a pending `admin_flag` row for a user target
- **WHEN** a write-role admin flags the user again with a valid CSRF token AND the header `HX-Request: true`
- **THEN** the response SHALL be 200 with the full Moderation Queue page (not the table fragment) carrying the already-pending message

#### Scenario: A flagged row is resolved through the existing endpoint
- **GIVEN** a pending `admin_flag` row for a user target
- **WHEN** a write-role admin posts `resolution=keep` and `surface=moderation-queue` to `POST /admin/moderation-queue/{id}/resolve`
- **THEN** the row SHALL be `resolved` with `resolution = keep` AND one `moderation_queue_resolved` audit row SHALL be written

### Requirement: The Moderation Queue page renders a flag-for-review form

The full `GET /admin/moderation-queue` page SHALL render a "Flag for review" form posting to `/admin/moderation-queue/flag`. The form SHALL contain:
- a `target_type` select offering exactly `post`, `reply`, `user` and `chat_message` to an `owner` or `admin` session, and `post`, `reply` and `user` to any other role (the chat tier is owner/admin, so a moderator is never offered a value that would 403);
- a `target_id` text input;
- a required `note` input limited to 500 characters;
- the `_csrf` hidden field.

A hint SHALL state that chat messages need the owner/admin role. Every echoed value SHALL be autoescaped. The HTMX table fragment SHALL NOT include the form.

#### Scenario: The full page carries the flag form
- **GIVEN** an authenticated `owner` session
- **WHEN** `GET /admin/moderation-queue` is served without `HX-Request`
- **THEN** the body SHALL contain a form posting to `/admin/moderation-queue/flag` with a `target_type` select offering `post`, `reply`, `user` and `chat_message`, a `target_id` input, a `note` input and a `_csrf` hidden field

#### Scenario: A moderator is not offered the chat_message type
- **GIVEN** an authenticated `moderator` session
- **WHEN** `GET /admin/moderation-queue` is served without `HX-Request`
- **THEN** the flag form's `target_type` select SHALL offer `post`, `reply` and `user` AND SHALL NOT offer `chat_message`

#### Scenario: The HTMX fragment does not carry the flag form
- **WHEN** `GET /admin/moderation-queue` is served with `HX-Request: true`
- **THEN** the body SHALL NOT contain a form posting to `/admin/moderation-queue/flag`
