## MODIFIED Requirements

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
- **THEN** the queue row SHALL be `resolved` with `resolution = keep` AND the `chat_messages` row SHALL be unchanged AND exactly one `moderation_queue_resolved` audit row SHALL be written

#### Scenario: hide on a user target is rejected
- **GIVEN** a `moderation_queue` row with `target_type = 'user'`
- **WHEN** the queue row is resolved with `resolution=hide`
- **THEN** the resolution SHALL be rejected with a message AND no queue mutation, no target write, and no audit row SHALL occur
