## MODIFIED Requirements

### Requirement: Export scope matrix matches the canonical Data Export Scope Matrix

The export archive — a ZIP of **JSON + CSV** files per the canonical Format column — SHALL include exactly the categories marked **Included** in `docs/06-Security-Privacy.md` § Data Export Scope Matrix (the canonical authority for this contract) and SHALL exclude those marked out of scope.

**Included** (the requester's own data): user profile (name/bio/username, current state — JSON); username change history (own — CSV: old + new + changed_at); date of birth (JSON); hashed Google/Apple ID (JSON, self-reference); analytics-consent history (JSON); posts active (CSV — incl. the user's own `actual_location`, `city_name`, timestamp); posts soft-deleted in grace (CSV, marked `deleted_at`); post edit history (own — CSV, all versions); likes given (CSV); replies given (CSV); follow list (CSV, peer id hashed); block list (CSV, blocked id hashed); chat messages **sent and received** (CSV: conversation_id + content + timestamp + **peer_id hashed** + `redacted` marker — an admin-redacted message is masked and a shadow-banned peer's messages are withheld, see "Chat export applies the chat data plane redaction and shadow-ban rules"); reports submitted by the user (CSV: target hashed + reason + timestamp); notifications received (CSV: type + target + timestamp + read state); moderation actions applied to the user (CSV: action_type + timestamp, admin_id omitted — an allowlist of enforcement actions incl. report-queue enforcement, see "Moderation actions are an enforcement allowlist that includes report-queue enforcement"); session history (CSV: fingerprint, IP — 90-day window only); premium subscription history (CSV: tier + start/end + source paid|referral).

**Excluded** (MUST NOT appear): reports received about the user (affects third parties), attestation verdicts, admin audit log about the user, CSAM detection archive, `rejected_identifiers` hash, the `users.is_shadow_banned` column itself, and — overriding the "moderation actions applied" inclusion — any **shadow-ban** status or shadow-ban moderation entry, including the lift of a shadow ban (the shadow-ban stealth invariant wins: the export MUST NOT reveal that the user is or was shadow-banned).

Every included peer reference (follow / block / chat / report target) MUST be a **server-keyed HMAC** — `HMAC-SHA256(export-peer-hash-secret, peer_id)`, the secret resolved via the bare-slot `secrets.resolve("export-peer-hash-secret")` (the invite-code-HMAC precedent; the deploy binds the env-namespaced slot) — NOT a bare digest of the raw id. A bare `SHA256(uuid)` is brute-forceable over enumerable user ids AND identical across every user's export, which would let two colluding users confirm a shared counterparty; the keyed HMAC makes peer references non-reversible and non-correlatable across exports, so no other user's identity is exposed.

Scope-matrix reads are own-content raw reads — they intentionally read the user's real data, including the user's own `actual_location` (NOT the HMAC-fuzzed `display_location`) and the user's own block list — so the repository sites carry the own-content allowlist annotations: `@AllowRawPostsRead`, `@AllowMissingBlockJoin`, and **`@AllowActualLocationRead`** for the own-`actual_location` read (the specific token `CoordinateJitterRule` requires to exempt a non-admin `actual_location` read — naming only the first two would fail the detekt lane).

#### Scenario: Archive contains the canonical Included categories
- **WHEN** a user's export archive is produced
- **THEN** it contains files for profile, username-change history, DOB, hashed Google/Apple ID, analytics-consent history, posts (active + soft-deleted-in-grace), post edit history, likes given, replies given, follow list, block list, chat messages, reports submitted, notifications received, moderation actions applied, session history, and subscription history

#### Scenario: Chat export includes sent and received with the peer hashed
- **WHEN** a user who participated in a conversation requests an export
- **THEN** the chat file contains the user's sent AND received messages for that conversation with `conversation_id`, content, timestamp, and the peer's id as a one-way **hash** (never the peer's raw id or username)

#### Scenario: Posts export the user's own actual location
- **WHEN** the posts file in a user's archive is inspected
- **THEN** it carries the user's own `actual_location` + `city_name` (own-data; NOT the fuzzed `display_location`)

#### Scenario: Out-of-scope categories are excluded
- **WHEN** a user's archive is inspected
- **THEN** it contains no reports-received-about-the-user, no attestation verdicts, no admin audit log, no CSAM archive, and no `rejected_identifiers` hash

#### Scenario: Shadow-ban stealth is preserved
- **WHEN** a shadow-banned user requests and receives an export
- **THEN** no file reveals the shadow-ban — the moderation-actions file omits any shadow-ban entry (queue `shadow_ban_author`, direct `user_shadow_banned`, and a later `user_shadow_unbanned`) AND the profile file omits the `is_shadow_banned` column (the stealth invariant overrides the "moderation actions applied" inclusion)

#### Scenario: No other user's personal data leaks into the archive
- **WHEN** user A's export is produced while user B also has data
- **THEN** no raw identifier or content of B appears (peer references are hashed; only A's own messages within A's own conversations are present)

#### Scenario: Peer ids are keyed-HMAC hashed, not bare digests
- **WHEN** the follow / block / chat / report peer references in the archive are inspected
- **THEN** each is a keyed HMAC (`HMAC-SHA256(export-peer-hash-secret, peer_id)`) — never a raw id and never a bare `SHA256` of the id — so it is neither reversible by id-enumeration nor identical to the same peer's hash in another user's export

## ADDED Requirements

### Requirement: Moderation actions are an enforcement allowlist that includes report-queue enforcement

The "moderation actions applied to the user" category SHALL be read from `admin_actions_log` with two arms, both bound to the requester's id. Both arms are allowlists, so any audit type not named here stays out until deliberately added (operator decision 2026-12-13):

- **Direct**: `target_type = 'user' AND target_id = {id} AND action_type IN ('user_warned', 'user_suspended', 'user_banned', 'user_unbanned', 'system_unban_applied')`. A suspension that ends on its own (`system_unban_applied`, written by the suspension-unban worker) SHALL be exported as `user_unbanned`, the same lift an admin unban gives. Admin bookkeeping (`subscription_grace_expedite`, `referral_manual_grant`, `privacy_flip_resolved`, `username_flag_resolved`), the premium-lapse privacy flip (`system_privacy_flip_applied`), `csam_takedown`, `user_shadow_banned` and `user_shadow_unbanned` MUST NOT appear, even though they are logged against the user.
- **Report queue**: `action_type = 'moderation_queue_resolved' AND (after_state ->> 'user_id') = {id} AND (after_state ->> 'resolution') IN ('suspend_author_7d', 'ban_author')`. This arm uses the `after_state.user_id` convention: a queue author resolution names the enforced author in `after_state.user_id`.

The queue arm's resolution filter SHALL be an allowlist. `shadow_ban_author`, the content-only resolutions (`keep` / `hide`, which carry no `user_id`), and any resolution not on the list MUST NOT appear.

A queue row SHALL be exported under the label the equivalent direct admin action uses: `suspend_author_7d` → `user_suspended`, `ban_author` → `user_banned`. The moderation-actions file MUST NOT carry `moderation_queue_resolved`, a raw resolution value, or anything else that reveals that a report or the moderation queue triggered the enforcement.

Other audit rows that name the user in `after_state.user_id` are not moderation actions for the export: appeal decisions (`appeal_approved`, `appeal_rejected`) and `deletion_request_expedited` MUST NOT appear. The appeal decision reaches the user through their `appeal_decided` notification in the notifications file. A chat redaction (`admin_chat_redaction`) is logged against the message, not the user, and is not a moderation action here either: both participants see it as `redacted = true` in the chat file.

Shadow-ban stealth SHALL hold on every path: no shadow-ban entry appears, whether it is a queue `shadow_ban_author`, a direct `user_shadow_banned`, or the lift of a shadow ban (`user_shadow_unbanned`). As a backstop, the read SHALL also drop any row whose `action_type` contains `shadow`, so a shadow-ban type added to an allowlist by mistake still stays out.

Each audit row SHALL appear at most once (the two arms are disjoint on `action_type`). Rows are ordered oldest-first. `moderation_actions.csv` SHALL keep exactly the columns `action_type,created_at` (`admin_id` omitted).

The read SHALL be index-served: the direct arm by `admin_actions_target_idx` and the queue arm by the partial expression index `admin_actions_after_user_idx`. It MUST NOT require a sequential scan of `admin_actions_log`. Queue rows logged before `after_state.user_id` existed are not backfilled (the log is append-only).

#### Scenario: A suspension applied through the report queue appears as user_suspended
- **GIVEN** user `A` authored a post AND a `pending` `moderation_queue` row for that post
- **WHEN** an admin resolves the queue row with `resolution = suspend_author_7d` AND `A`'s export is gathered
- **THEN** the moderation actions contain exactly one row, with `action_type = 'user_suspended'`

#### Scenario: A ban applied through the report queue appears as user_banned
- **GIVEN** user `A` authored a post AND a `pending` `moderation_queue` row for that post
- **WHEN** an owner/admin resolves the queue row with `resolution = ban_author` AND `A`'s export is gathered
- **THEN** the moderation actions contain exactly one row, with `action_type = 'user_banned'`

#### Scenario: A shadow ban applied through the report queue never appears
- **WHEN** a queue row for `A`'s post is resolved with `resolution = shadow_ban_author` AND `A`'s export is gathered
- **THEN** the moderation actions are empty

#### Scenario: A direct shadow ban and its lift never appear
- **GIVEN** `admin_actions_log` rows `user_shadow_banned` and `user_shadow_unbanned` with `target_type = 'user'`, `target_id = A`
- **WHEN** `A`'s export is gathered
- **THEN** the moderation actions are empty

#### Scenario: A content-only queue resolution does not appear
- **WHEN** a queue row for `A`'s post is resolved with `resolution = hide` AND `moderation_queue_resolved` rows with `resolution` `hide` and `keep` name `A` in `after_state.user_id` AND `A`'s export is gathered
- **THEN** the moderation actions are empty (the resolution allowlist, not the absent `user_id`, keeps them out)

#### Scenario: Another user's enforcement does not leak
- **GIVEN** user `B` was banned through the report queue AND warned directly
- **WHEN** user `A`'s export is gathered
- **THEN** `A`'s moderation actions are empty AND `B`'s own export contains `user_banned` and `user_warned`

#### Scenario: Direct and queue enforcement merge oldest-first without duplicates
- **GIVEN** `A` was warned directly, then suspended through the queue, then banned by a direct row that also names `A` in `after_state.user_id`
- **WHEN** `A`'s export is gathered
- **THEN** the moderation actions are exactly `user_warned`, `user_suspended`, `user_banned` in that order

#### Scenario: CSAM takedown and admin bookkeeping are not exported
- **GIVEN** `admin_actions_log` rows with `target_type = 'user'`, `target_id = A` for `user_warned`, `csam_takedown`, `user_suspended`, `subscription_grace_expedite`, `referral_manual_grant`, `privacy_flip_resolved`, `username_flag_resolved`, `user_banned`, `user_unbanned` (in that order)
- **WHEN** `A`'s export is gathered
- **THEN** the moderation actions are exactly `user_warned`, `user_suspended`, `user_banned`, `user_unbanned`

#### Scenario: A suspension that expires on its own appears as user_unbanned
- **GIVEN** `A` was suspended (`user_suspended`) AND the suspension elapsed
- **WHEN** the suspension-unban worker lifts it AND a `system_privacy_flip_applied` row is logged against `A` AND `A`'s export is gathered
- **THEN** the moderation actions are exactly `user_suspended`, `user_unbanned`

#### Scenario: Appeal decisions and deletion expedites are not moderation actions
- **GIVEN** `appeal_approved`, `appeal_rejected` and `deletion_request_expedited` rows whose `after_state.user_id` is `A`
- **WHEN** `A`'s export is gathered
- **THEN** the moderation actions are empty

#### Scenario: The moderation-actions file keeps its shape and carries the label
- **WHEN** `A`, banned through the queue, receives the archive
- **THEN** `moderation_actions.csv` has the header `action_type,created_at`, one data row starting with `user_banned`, and contains neither `moderation_queue` nor `ban_author`

#### Scenario: The moderation-actions read is index-served
- **WHEN** the production predicate is planned against `admin_actions_log` with sequential and plain index scans disabled AND the competing `admin_actions_type_idx` dropped inside the rolled-back transaction
- **THEN** the plan is a `BitmapOr` over `admin_actions_target_idx` and `admin_actions_after_user_idx`, with no `Seq Scan on admin_actions_log`

### Requirement: Chat export applies the chat data plane redaction and shadow-ban rules

A chat message an admin redacted (`chat_messages.redacted_at IS NOT NULL`) SHALL be exported with `content` empty (NULL in the gathered row) and a `redacted` marker set to `true`, in the archive of **both** participants: the sender and the recipient (operator decision 2026-12-13, matching the chat data plane, which returns `content = null` for a redacted message). The mask SHALL be applied in the gather query, so the redacted text never leaves the database on the export path. The redaction reason MUST NOT be exported. A message that is not redacted SHALL be exported with its content intact and `redacted = false`.

The chat category SHALL also apply the chat data plane's shadow-ban visibility rule: a message whose sender is currently shadow-banned is exported only to that sender (`cm.sender_id = {id} OR NOT EXISTS (shadow-banned sender)`), so a recipient's archive cannot reveal a peer's shadow ban. The rule reads raw `users`, not `visible_users`, so a tombstoned sender's messages stay exported, as they stay visible in-app.

`chat_messages.csv` SHALL have exactly the columns `conversation_id,peer_id_hash,direction,content,created_at,redacted`, where `redacted` is `true` or `false`. The archive README SHALL explain that a message removed by a moderator has empty content and `redacted = true`.

#### Scenario: A redacted message is masked in both participants' exports
- **GIVEN** a conversation between `S` and `R` with three messages, the second of which (sent by `S`) an admin redacted
- **WHEN** `S`'s and `R`'s exports are each gathered and serialized
- **THEN** in each, the chat rows' contents are the first message, NULL, the third message, AND their `redacted` values are `false`, `true`, `false`, AND neither the redacted text nor the redaction reason appears in any file of either archive, AND the README explains `redacted = true`

#### Scenario: A shadow-banned sender's messages reach only the sender's own export
- **GIVEN** a conversation between a shadow-banned user `S` and user `R`, with one message from each
- **WHEN** `R`'s and `S`'s exports are gathered
- **THEN** `R`'s chat rows contain only `R`'s own message (and `S`'s text appears in no file of `R`'s archive) AND `S`'s chat rows contain both messages

#### Scenario: The chat file carries the redaction marker column
- **WHEN** the archive of a participant in a conversation with one redacted message is inspected
- **THEN** `chat_messages.csv` has the header `conversation_id,peer_id_hash,direction,content,created_at,redacted`, the redacted row has an empty `content` field and `redacted = true`, and every other row ends with `redacted = false`
