# admin-moderation-queue Specification

## Purpose

The admin Moderation Queue viewer (`GET /admin/moderation-queue`) is the review surface for every `moderation_queue` row, whether or not a user reported the target. The Report Queue starts from `reports`, so rows written by automated flags with no report behind them (Layer-3 OpenAI moderation under the historical trigger name `perspective_api_high_score`, Layer-2 `uu_ite_keyword_match`, `area_spam`, login-source-spread `anomaly_detection`, `admin_flag`) were never shown anywhere; this surface closes that gap (#624, #438). It renders a session-gated (any admin role), keyset-paginated, newest-first card list over `moderation_queue` with parameterized `status` / `trigger` / `target_type` filters, the target's current state, the escaped `notes`, the report count and the report queue's deep-links, using HTMX partial swaps with a plain-`GET` fallback; the listing itself writes nothing. The two triggers that own a dedicated surface and resolution contract, `username_flagged` (Username oversight) and `csam_detected` (CSAM detection log), are excluded. In-row actions reuse `POST /admin/moderation-queue/{id}/resolve` (capability `admin-report-queue`) and return to this page with its filters kept. The page also hosts the "Flag for review" form, which posts to `POST /admin/moderation-queue/flag`, the sole writer of `admin_flag` rows (`admin-flag-for-review`): a write-role admin queues a post, reply, user or chat message (chat: owner/admin only) with a required note, under its own 30-per-hour cap and one `moderation_queue_flagged` audit row; a flag enforces nothing until it is resolved here.
## Requirements
### Requirement: Authenticated GET /admin/moderation-queue lists moderation_queue rows

The system SHALL serve `GET /admin/moderation-queue` as an authenticated route wired INSIDE the `authenticate(ADMIN_AUTH_NAME)` block. Any authenticated admin role (`owner`, `admin`, `moderator`, `read_only`) SHALL be able to view it; an unauthenticated (or expired, revoked, or idle-timed-out) request SHALL redirect 302 to `/admin/login` and disclose no `moderation_queue` content. The page SHALL list `moderation_queue` rows, one card per row, whether or not any `reports` row exists for the same target, newest first (`ORDER BY created_at DESC, id DESC`). The listing SHALL extend the shared admin layout and render the "Moderation queue" sidebar item as active.

#### Scenario: A report-less queue row is listed
- **GIVEN** an authenticated admin session AND a `pending` `moderation_queue` row (`trigger = 'perspective_api_high_score'`, `target_type = 'post'`) with no `reports` row for that post
- **WHEN** `GET /admin/moderation-queue` is served
- **THEN** the response status SHALL be 200 AND the page SHALL contain a card for that queue row showing its trigger, target type, target id, and status

#### Scenario: Every admin role can view the listing
- **GIVEN** an authenticated session for each of the roles `owner`, `admin`, `moderator`, `read_only`
- **WHEN** each requests `GET /admin/moderation-queue`
- **THEN** each response status SHALL be 200

#### Scenario: Unauthenticated request redirects to login
- **WHEN** `GET /admin/moderation-queue` is requested without a valid admin session
- **THEN** the response status SHALL be 302 with `Location: /admin/login` AND the body SHALL contain no queue row

#### Scenario: An anomaly user row is listed with its notes
- **GIVEN** an authenticated admin session AND a `pending` row with `target_type = 'user'`, `trigger = 'anomaly_detection'`, and a non-PII `notes` summary
- **WHEN** `GET /admin/moderation-queue` is served
- **THEN** that row's card SHALL render the `notes` text AND a deep-link to `/admin/users?q=<target_id>`

### Requirement: Triggers with a dedicated surface are excluded from the listing

The listing SHALL exclude rows whose `trigger` is `username_flagged` (owned by `admin-premium-username-oversight`, resolved there with `accept_flagged_username` / `reject_flagged_username`) or `csam_detected` (an already-enforced fixed-policy takedown, owned by the CSAM surfaces). The exclusion SHALL be part of the query itself, not a default filter, so no filter combination can list those rows. Every other trigger value SHALL be listed.

#### Scenario: Excluded triggers never appear
- **GIVEN** an authenticated admin session AND `pending` rows with `trigger = 'username_flagged'` and `trigger = 'csam_detected'`
- **WHEN** `GET /admin/moderation-queue` is served, with no filter and with `trigger=username_flagged`
- **THEN** neither row's card SHALL be rendered in either response

#### Scenario: Every other trigger is listed
- **GIVEN** an authenticated admin session AND one `pending` row each for `auto_hide_3_reports`, `perspective_api_high_score`, `uu_ite_keyword_match`, `area_spam`, `anomaly_detection`, and `admin_flag`
- **WHEN** `GET /admin/moderation-queue` is served
- **THEN** all six rows SHALL be rendered

### Requirement: Keyset pagination over (created_at, id) with a fixed page size

The listing SHALL page with a keyset over `(created_at, id)` DESC, reusing the `admin-actions-log-viewer` cursor codec (`ActionLogCursor`), with a fixed page size of 50. It SHALL fetch `pageSize + 1` rows to decide whether an older page exists and SHALL NOT use `OFFSET` or a total-count query. When an older page exists the page SHALL render a "Load older" link carrying the active filters and the cursor. A malformed or absent cursor SHALL fall back to the first page.

#### Scenario: The older page continues without overlap
- **GIVEN** an authenticated admin session AND 51 in-scope queue rows
- **WHEN** the first page is served and its "Load older" link is followed
- **THEN** the first page SHALL render 50 rows AND the second page SHALL render the remaining 1 row AND no row SHALL appear on both pages

#### Scenario: A malformed cursor falls back to the first page
- **WHEN** an authenticated admin requests `GET /admin/moderation-queue?cursor=not-a-cursor`
- **THEN** the response status SHALL be 200 AND the first page SHALL render

### Requirement: Composable, parameterized filtering that never errors

The listing SHALL accept the optional filters `status`, `trigger`, and `target_type`, composed with `AND`. Every filter value SHALL be bound as a JDBC parameter, never interpolated into SQL. Each value SHALL be trimmed, a blank value SHALL be ignored, and each value SHALL be truncated to its column width (`status` 16, `trigger` 32, `target_type` 16). An out-of-enum value SHALL be bound as a literal that matches no row; it SHALL NOT produce a 4xx or 5xx. The active filters SHALL be echoed back into the filter form, the "Load older" link, and the in-row resolution forms.

#### Scenario: Filters compose
- **GIVEN** an authenticated admin session AND in-scope rows of mixed status, trigger, and target type
- **WHEN** `GET /admin/moderation-queue?status=pending&trigger=area_spam&target_type=post` is served
- **THEN** only `pending` `area_spam` rows with `target_type = 'post'` SHALL be rendered

#### Scenario: An injection-shaped filter value is inert
- **WHEN** an authenticated admin requests `GET /admin/moderation-queue?trigger=x'%20OR%20'1'='1`
- **THEN** the response status SHALL be 200 AND zero rows SHALL be rendered AND the `moderation_queue` row count SHALL be unchanged

### Requirement: Each row shows its target's state and its report count

Each card SHALL render, from one query (no per-row lookups):
- the queue row's `trigger`, `priority`, `status`, `created_at` (UTC), and, when resolved, its `resolution`;
- the target type and id, with the offending user resolved per `target_type` (`post` → author, `reply` → author, `user` → itself, `chat_message` → sender, by `LEFT JOIN`) as a deep-link to `/admin/users?q=<user_id>`, or the bare target id when the target row no longer exists;
- the target's state: `gone` when the target row no longer exists; otherwise `deleted` when a user/post/reply has `deleted_at` set; otherwise `redacted` when a chat message has `redacted_at` set; otherwise `auto-hidden` when a post/reply has `is_auto_hidden = TRUE`; otherwise `visible`;
- the `notes` text when present;
- the number of `reports` rows for the same `(target_type, target_id)`;
- for a `post` target, a link to `/admin/posts/<target_id>/edits`; for a `chat_message` target, a link to `/admin/chat-messages/<target_id>`.

#### Scenario: An AutoHide post shows as auto-hidden
- **GIVEN** an authenticated admin session AND a post with `is_auto_hidden = TRUE` and a `pending` `perspective_api_high_score` queue row for it
- **WHEN** `GET /admin/moderation-queue` is served
- **THEN** that row's card SHALL show the state `auto-hidden` AND a link to `/admin/posts/<post_id>/edits`

#### Scenario: A deleted target shows as deleted
- **GIVEN** an authenticated admin session AND a queue row whose post has `deleted_at` set
- **WHEN** `GET /admin/moderation-queue` is served
- **THEN** that row's card SHALL show the state `deleted`

#### Scenario: The report count is shown
- **GIVEN** an authenticated admin session AND a queue row whose target has 2 `reports` rows
- **WHEN** `GET /admin/moderation-queue` is served
- **THEN** that row's card SHALL show a report count of 2

### Requirement: All rendered values are HTML-escaped

Every dynamic value rendered by the listing (including `notes`, the echoed filter values, and every hidden input) SHALL be HTML-escaped by Pebble autoescape; no `raw` filter SHALL be applied to any value.

#### Scenario: A script in notes is escaped
- **GIVEN** an authenticated admin session AND a queue row whose `notes` is `<script>alert(1)</script>`
- **WHEN** `GET /admin/moderation-queue` is served
- **THEN** the response SHALL contain `&lt;script&gt;` AND SHALL NOT contain the literal `<script>alert(1)</script>`

### Requirement: The GET listing never mutates state

Serving `GET /admin/moderation-queue` (full page or fragment) SHALL perform no write: no `moderation_queue`, target, or `users` mutation and no `admin_actions_log` row. Only GET SHALL be wired on the bare collection path.

#### Scenario: Viewing writes nothing
- **GIVEN** an authenticated admin session AND snapshots of the `admin_actions_log` and `moderation_queue` row states
- **WHEN** `GET /admin/moderation-queue` is served
- **THEN** both snapshots SHALL be unchanged

#### Scenario: POST on the bare collection is not routed
- **WHEN** an authenticated admin sends `POST /admin/moderation-queue`
- **THEN** the response SHALL be a 404 or 405 AND nothing SHALL be written

### Requirement: HTMX partial-swap with a plain-GET fallback

A request carrying `HX-Request: true` SHALL receive only the swappable `#moderation-queue-table` fragment (no layout shell); any other request SHALL receive the full page, which includes the same fragment and carries the CSRF token for the no-JS forms. The filter form SHALL work as a plain `GET` navigation without JavaScript.

#### Scenario: HTMX request receives only the fragment
- **WHEN** an authenticated admin requests `GET /admin/moderation-queue` with `HX-Request: true`
- **THEN** the response SHALL contain the `moderation-queue-table` fragment AND SHALL NOT contain the layout's `<html` shell

#### Scenario: Plain request receives the full page
- **WHEN** an authenticated admin requests `GET /admin/moderation-queue` without `HX-Request`
- **THEN** the response SHALL contain the full layout AND the fragment

### Requirement: In-row resolution controls reuse the queue resolution endpoint and return to this surface

Each card of a `pending` row SHALL render a resolution form posting to `POST /admin/moderation-queue/{id}/resolve` (the `admin-report-queue` endpoint, unchanged in its session → CSRF → write-role gate order, resolution allowlist, enforcement, `ban_author` owner/admin tier, destructive-action cap, atomicity, idempotency, and `moderation_queue_resolved` audit row). The form SHALL carry the session CSRF token (as a hidden `_csrf` field on the full-page render), the active filters as hidden inputs, and a hidden `surface=moderation-queue` field, and SHALL make the immediate, destructive nature of the author resolutions clear (explicit labels and an `hx-confirm` step). The form SHALL offer `hide` only for `post` / `reply` targets, and SHALL label `keep` as "dismiss, no action" on `user` / `chat_message` targets. A resolved row SHALL show its `resolution` and no form. When the endpoint receives `surface=moderation-queue`, every outcome SHALL return to this surface: a successful resolution SHALL re-render the re-queried `#moderation-queue-table` fragment for an HTMX request, or 303-redirect to `/admin/moderation-queue` with the submitted filters preserved for the no-JS path; a no-op or in-band rejection SHALL re-render the fragment (HTMX) or the full page (no-JS) with its outcome message. Without that field the endpoint SHALL keep returning to `/admin/reports` as before. The `surface` field SHALL select the response view only; it SHALL NOT change authorization or enforcement.

#### Scenario: Keep restores an auto-hidden post from this surface
- **GIVEN** an authenticated `moderator` with a valid CSRF token AND a `pending` `perspective_api_high_score` row for a post with `is_auto_hidden = TRUE` and no reports
- **WHEN** the client posts `resolution=keep` and `surface=moderation-queue` to `POST /admin/moderation-queue/{id}/resolve` without `HX-Request`
- **THEN** the response SHALL be 303 with a `Location` starting `/admin/moderation-queue` AND the post's `is_auto_hidden` SHALL be `FALSE` AND the queue row SHALL be `resolved` with `resolution = keep` AND exactly one `moderation_queue_resolved` audit row SHALL be written with `resolved_by` / `admin_id` = the acting admin

#### Scenario: HTMX resolution re-renders this surface's fragment
- **GIVEN** an authenticated write-role admin with a valid CSRF token AND a `pending` `area_spam` row for a visible post
- **WHEN** the client posts `resolution=hide` and `surface=moderation-queue` with `HX-Request: true`
- **THEN** the response status SHALL be 200 AND the body SHALL be the `moderation-queue-table` fragment AND the post's `is_auto_hidden` SHALL be `TRUE`

#### Scenario: The filters survive the no-JS redirect
- **GIVEN** an authenticated write-role admin resolving a row from `/admin/moderation-queue?status=pending&trigger=area_spam`
- **WHEN** the no-JS resolution succeeds
- **THEN** the 303 `Location` SHALL carry `status=pending` and `trigger=area_spam`

#### Scenario: An in-band rejection stays on this surface
- **GIVEN** an authenticated `moderator` with a valid CSRF token AND a `pending` in-scope row
- **WHEN** the client posts `resolution=ban_author` and `surface=moderation-queue` with `HX-Request: true`
- **THEN** the response SHALL be the `moderation-queue-table` fragment carrying the ban-tier message AND the row SHALL stay `pending` AND no audit row SHALL be written

#### Scenario: A row owned by another surface is rejected from this surface
- **GIVEN** an authenticated write-role admin with a valid CSRF token AND a `pending` `username_flagged` row (not listed here, reached by a crafted POST)
- **WHEN** the client posts `resolution=keep` and `surface=moderation-queue` with `HX-Request: true`
- **THEN** the response SHALL be the `moderation-queue-table` fragment carrying the owned-elsewhere message AND the row SHALL stay `pending` AND no audit row SHALL be written

#### Scenario: A read_only admin sees the form but cannot resolve
- **GIVEN** an authenticated `read_only` admin with a valid CSRF token AND a `pending` in-scope row
- **WHEN** the client posts `resolution=keep` and `surface=moderation-queue`
- **THEN** the request SHALL be rejected by the write-role gate AND the row SHALL stay `pending` AND no audit row SHALL be written

#### Scenario: Only pending rows carry a form, and hide only on content targets
- **GIVEN** an authenticated admin session AND a `pending` `anomaly_detection` user row, a `pending` `area_spam` post row, and a `resolved` row
- **WHEN** `GET /admin/moderation-queue` is served
- **THEN** the post row's form SHALL offer `hide` AND the user row's form SHALL NOT offer `hide` AND SHALL label `keep` as a dismissal AND the resolved row SHALL render its resolution and no resolution form

#### Scenario: Without the surface field the report-queue behaviour is unchanged
- **GIVEN** an authenticated write-role admin with a valid CSRF token AND a `pending` row
- **WHEN** the client resolves it without a `surface` field and without `HX-Request`
- **THEN** the response SHALL be 303 with a `Location` starting `/admin/reports`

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

