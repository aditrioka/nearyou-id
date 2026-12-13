## ADDED Requirements

### Requirement: Queue rows owned by another surface are not resolved here

`POST /admin/moderation-queue/{id}/resolve` SHALL reject, with no write, a pending queue row whose `trigger` is `username_flagged` (resolved only in Username oversight with `accept_flagged_username` / `reject_flagged_username`) or `csam_detected` (the record of an already-enforced CSAM takedown, kept on the CSAM log): the queue row stays `pending`, no target or user is changed, and no `admin_actions_log` row is written. The rejection SHALL be in-band, like the other guard outcomes, with a message naming the owning page. The check SHALL read the trigger under the same `FOR UPDATE` lock as the status, and the trigger set SHALL be the one the `admin-moderation-queue` listing and the dashboard count exclude. When a report's representative queue row has one of these triggers, the report-queue row SHALL render no queue-resolution form, only a pointer to the owning page; the report-decision form is unaffected.

#### Scenario: keep on a username_flagged row is rejected
- **GIVEN** a write-role session AND a `pending` `username_flagged` queue row on a user
- **WHEN** the admin POSTs `resolution=keep` to `/admin/moderation-queue/{id}/resolve`
- **THEN** the response SHALL carry the owned-elsewhere message AND the queue row SHALL stay `pending` AND no `admin_actions_log` row SHALL be written

#### Scenario: An author action on a csam_detected row is rejected
- **GIVEN** a write-role session AND a `pending` `csam_detected` queue row on a post
- **WHEN** the admin POSTs `resolution=suspend_author_7d` for it
- **THEN** the post author SHALL NOT be suspended AND the queue row SHALL stay `pending` AND no `admin_actions_log` row SHALL be written

#### Scenario: The report queue offers no dead-end form
- **GIVEN** a pending report on a user whose representative `moderation_queue` row is `username_flagged`
- **WHEN** `GET /admin/reports` is served
- **THEN** that report's row SHALL render the report-decision form AND SHALL NOT render a queue-resolution form for that queue row AND SHALL render a pointer to Username oversight

## MODIFIED Requirements

### Requirement: Authenticated moderation-queue resolution endpoint performs the named enforcement

The system SHALL serve `POST /admin/moderation-queue/{id}/resolve` as an authenticated route wired INSIDE the `authenticate(ADMIN_AUTH_NAME)` block. On a valid session with a valid CSRF token and a sufficiently-roled admin (per the role-gating requirement), it SHALL accept a `resolution` form field constrained to the enforcement subset `{keep, hide, suspend_author_7d, ban_author, shadow_ban_author}`.

In ONE database transaction, it SHALL:
- set `moderation_queue.status = 'resolved'` + `resolution` + `resolved_by` + `resolved_at`;
- **perform the enforcement that resolution names** (per the content-resolution and author-resolution requirements);
- write exactly one `admin_actions_log` row with `action_type = 'moderation_queue_resolved'` (`target_type = 'moderation_queue'`, `target_id` = the queue id).

That row's `after_state` SHALL record both the `resolution` value and the enforcement effect. For an **author resolution** (`suspend_author_7d`, `ban_author`, `shadow_ban_author`), the `after_state` SHALL also record `user_id`: the resolved author's id as a canonical lowercase UUID string. This is the `after_state.user_id` convention, through which the enforcement appears in that user's `admin-user-management` profile history. A **content resolution** (`keep`, `hide`) enforces nothing on an account (on a post or reply it toggles visibility; `keep` on a `user` or `chat_message` target dismisses with no enforcement), so its `after_state` SHALL NOT carry a `user_id` key.

The transition SHALL apply only to a queue row currently in `status = 'pending'`.

The values `delete`, `accept_flagged_username`, and `reject_flagged_username` are OUT OF SCOPE and SHALL be rejected (see the malformed/out-of-scope requirement):
- `delete` is not in the in-row action set (`docs/07-Operations.md` § Core Features lists Hide/Dismiss/Suspend/Ban/Shadow-ban).
- The username resolutions are owned by the future Premium Username Change Oversight feature.

#### Scenario: A pending queue item is resolved and the resolution is recorded
- **GIVEN** an authenticated write-role admin session with a valid CSRF token AND a `moderation_queue` row with `status = 'pending'` for a `post` target
- **WHEN** the client sends `POST /admin/moderation-queue/{id}/resolve` with `resolution=hide`
- **THEN** that queue row's `status` SHALL become `resolved` AND `resolution` SHALL be `hide` AND `resolved_by` + `resolved_at` SHALL be set
- **AND** exactly one `admin_actions_log` row with `action_type = 'moderation_queue_resolved'` SHALL be written whose `after_state` records `resolution = hide` AND carries no `user_id` key

#### Scenario: An author resolution records the resolved author in after_state.user_id
- **GIVEN** a `pending` `moderation_queue` row whose resolved author is user `A`
- **WHEN** the queue row is resolved with an author resolution (`suspend_author_7d`, `ban_author`, or `shadow_ban_author`)
- **THEN** the single `moderation_queue_resolved` audit row's `after_state` SHALL record that `resolution` AND `user_id = <A>` (lowercase UUID string) alongside the enforcement effect

#### Scenario: A user-target author resolution records that user itself
- **GIVEN** a `pending` `moderation_queue` row with `target_type = 'user'` and `target_id = <U>`
- **WHEN** the queue row is resolved with `resolution=shadow_ban_author`
- **THEN** the `moderation_queue_resolved` audit row's `after_state.user_id` SHALL be `<U>`

### Requirement: Content resolutions perform the visibility change

When the resolution is a content action and the queue row's `target_type ∈ {post, reply}`, the system SHALL perform the visibility change in the same transaction as the queue resolution: `keep` SHALL set the target's `is_auto_hidden = FALSE` (restoring visibility — the inverse of the V9-era application-level auto-hide writer in `ReportService` and of the Layer 3 AutoHide writer, NOT a DB trigger), and `hide` SHALL set `is_auto_hidden = TRUE`. The toggle SHALL apply to both `posts` (`target_type = 'post'`) and `post_replies` (`target_type = 'reply'`).

When the queue row's `target_type ∈ {user, chat_message}` (no `is_auto_hidden` column):
- `keep` SHALL dismiss the row: it SHALL resolve the queue row (`status = 'resolved'`, `resolution = 'keep'`, `resolved_by`, `resolved_at`) and write the single `moderation_queue_resolved` audit row whose `after_state` is `{"resolution": "keep"}` (no `is_auto_hidden` key and no `user_id` key, since nothing was enforced), and SHALL perform no write to `users`, `chat_messages`, or any other target table. This is the non-punitive close for a flagged account or chat message (for example an `anomaly_detection` false positive).
- `hide` SHALL be rejected with a message and SHALL perform no write (there is no visibility flag to set on a user or chat target).

#### Scenario: keep restores visibility of an auto-hidden post
- **GIVEN** a `moderation_queue` row for a `post` whose `is_auto_hidden = TRUE`
- **WHEN** the queue row is resolved with `resolution=keep`
- **THEN** that post's `is_auto_hidden` SHALL become `FALSE` in the same transaction as the queue resolution

#### Scenario: hide hides a reply target
- **GIVEN** a `moderation_queue` row for a `reply` (`target_type = 'reply'`) whose `is_auto_hidden = FALSE`
- **WHEN** the queue row is resolved with `resolution=hide`
- **THEN** that reply's `post_replies.is_auto_hidden` SHALL become `TRUE`

#### Scenario: keep on a user target dismisses with no enforcement
- **GIVEN** a `pending` `moderation_queue` row with `target_type = 'user'` (for example `trigger = 'anomaly_detection'`) for user `U` (not banned, not shadow-banned) AND a known count of `U`'s `notifications`
- **WHEN** the queue row is resolved with `resolution=keep`
- **THEN** the queue row SHALL be `resolved` with `resolution = keep` AND exactly one `moderation_queue_resolved` audit row SHALL be written whose `after_state` is `{"resolution": "keep"}` with no `user_id` key AND `U`'s `is_banned`, `suspended_until`, and `is_shadow_banned` SHALL be unchanged AND `U`'s `notifications` count SHALL be unchanged

#### Scenario: keep on a chat_message target dismisses with no enforcement
- **GIVEN** a `pending` `moderation_queue` row with `target_type = 'chat_message'` (for example `trigger = 'uu_ite_keyword_match'`)
- **WHEN** the queue row is resolved with `resolution=keep`
- **THEN** the queue row SHALL be `resolved` with `resolution = keep` AND the `chat_messages` row SHALL be unchanged (content kept, not redacted) AND the sender's `is_banned`, `suspended_until`, and `is_shadow_banned` SHALL be unchanged AND exactly one `moderation_queue_resolved` audit row SHALL be written whose `after_state` is `{"resolution": "keep"}`

#### Scenario: hide on a user or chat_message target is rejected
- **GIVEN** a `moderation_queue` row with `target_type = 'user'` or `target_type = 'chat_message'`
- **WHEN** the queue row is resolved with `resolution=hide`
- **THEN** the resolution SHALL be rejected with a message AND no queue mutation, no target write, and no audit row SHALL occur
