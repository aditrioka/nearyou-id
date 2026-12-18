## MODIFIED Requirements

### Requirement: Export scope matrix matches the canonical Data Export Scope Matrix

The export archive — a ZIP of **JSON + CSV** files per the canonical Format column — SHALL include exactly the categories marked **Included** in `docs/06-Security-Privacy.md` § Data Export Scope Matrix (the canonical authority for this contract) and SHALL exclude those marked out of scope.

**Included** (the requester's own data): user profile (name/bio/username, current state — JSON); username change history (own — CSV: old + new + changed_at); date of birth (JSON); hashed Google/Apple ID (JSON, self-reference); analytics-consent history (JSON); posts active (CSV — incl. the user's own `actual_location`, `city_name`, timestamp); posts soft-deleted in grace (CSV, marked `deleted_at`); post edit history (own — CSV, all versions); likes given (CSV); replies given (CSV); follow list (CSV, peer id hashed — only the relationships the in-app follow lists show, see "Follow list export mirrors the in-app follow lists"); block list (CSV, blocked id hashed — every block the requester made, see "Block list export keeps every block the requester made"); chat messages **sent and received** (CSV: conversation_id + content + timestamp + **peer_id hashed** + `redacted` marker — an admin-redacted message is masked and a shadow-banned peer's messages are withheld, see "Chat export applies the chat data plane redaction and shadow-ban rules"); **own** chat read state (CSV: conversation_id + last_read_at, see "Chat read state export carries only the requester's own read state"); reports submitted by the user (CSV: target hashed + reason + timestamp); notifications received (CSV: type + target + timestamp + read state); moderation actions applied to the user (CSV: action_type + timestamp, admin_id omitted — an allowlist of enforcement actions incl. report-queue enforcement, see "Moderation actions are an enforcement allowlist that includes report-queue enforcement"); session history (CSV: fingerprint, IP — 90-day window only); premium subscription history (CSV: tier + start/end + source paid|referral).

**Excluded** (MUST NOT appear): reports received about the user (affects third parties), attestation verdicts, admin audit log about the user, CSAM detection archive, `rejected_identifiers` hash, another participant's chat read state, the `users.is_shadow_banned` column itself, and — overriding the "moderation actions applied" inclusion — any **shadow-ban** status or shadow-ban moderation entry, including the lift of a shadow ban (the shadow-ban stealth invariant wins: the export MUST NOT reveal that the user is or was shadow-banned).

Every included peer reference (follow / block / chat / report target) MUST be a **server-keyed HMAC** — `HMAC-SHA256(export-peer-hash-secret, "<requester_id>:<peer_id>")`, the secret resolved via the bare-slot `secrets.resolve("export-peer-hash-secret")` (the invite-code-HMAC precedent; the deploy binds the env-namespaced slot) — NOT a bare digest of the raw id. A bare `SHA256(uuid)` is brute-forceable over enumerable user ids AND identical across every user's export, which would let two colluding users confirm a shared counterparty; the secret key makes peer references non-reversible, and the requester id in the input makes them non-correlatable across exports, so no other user's identity is exposed. Within one export a peer SHALL have the same hash in every file, so the follow, block, chat and report files link up.

Scope-matrix reads are own-content raw reads — they intentionally read the user's real data, including the user's own `actual_location` (NOT the HMAC-fuzzed `display_location`) and the user's own block list — so the repository sites carry the own-content allowlist annotations: `@AllowRawPostsRead`, `@AllowMissingBlockJoin`, and **`@AllowActualLocationRead`** for the own-`actual_location` read (the specific token `CoordinateJitterRule` requires to exempt a non-admin `actual_location` read — naming only the first two would fail the detekt lane). The follow-list read is the one category whose counterparty is resolved through `visible_users`.

#### Scenario: Archive contains the canonical Included categories
- **WHEN** a user's export archive is produced
- **THEN** it contains files for profile, username-change history, DOB, hashed Google/Apple ID, analytics-consent history, posts (active + soft-deleted-in-grace), post edit history, likes given, replies given, follow list, block list, chat messages, own chat read state, reports submitted, notifications received, moderation actions applied, session history, and subscription history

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
- **THEN** each is a keyed HMAC (`HMAC-SHA256(export-peer-hash-secret, "<requester_id>:<peer_id>")`) — never a raw id and never a bare `SHA256` of the id — so it is neither reversible by id-enumeration nor identical to the same peer's hash in another user's export

#### Scenario: A peer hash links files of one export but not two exports
- **GIVEN** two users who each follow `P`, block `Q`, and have chatted with and reported both
- **WHEN** both users' exports are gathered
- **THEN** within each export `P` and `Q` each have one hash across the follow, block, chat and report files AND `P`'s and `Q`'s hashes differ between the two exports

## ADDED Requirements

### Requirement: Follow list export mirrors the in-app follow lists

`follows.csv` SHALL contain the follow relationships the in-app follower and following lists show the requester (`follow-system`: `GET /api/v1/users/{requester}/followers` and `/following`, called by the requester), and no others (operator decision 2026-12-18, #668). For each `follows` edge the requester is part of, in either direction, the row SHALL be exported only when the OTHER account is in `visible_users` AND no `user_blocks` row exists between the pair in either direction. A shadow-banned or soft-deleted counterparty is therefore left out, as in the app. The rule is current state, like the app: once the counterparty is visible again, the row returns.

The rule SHALL test the other account only, never the requester. When the requester is shadow-banned, their own follow list SHALL stay complete.

The archive MUST NOT say that a relationship was left out, or why. Apart from the generation time, the README text SHALL be the same for every user. `follows.csv` SHALL keep exactly the columns `direction,peer_id_hash,created_at`, ordered oldest-first.

#### Scenario: A hidden account is absent in both directions and unrelated rows are unchanged
- **GIVEN** the requester follows `V` and `H1`, and is followed by `V` and `H2`, where `H1` and `H2` are shadow-banned and `V` is not
- **WHEN** the requester's export is gathered
- **THEN** the follow rows are exactly `following V` and `follower V`, with the edges' own timestamps

#### Scenario: Nothing in the archive points at the hidden account
- **GIVEN** the requester's only relationship with `H` is a follow edge, and `H` is shadow-banned
- **WHEN** the archive is serialized
- **THEN** neither `H`'s raw id nor `H`'s peer hash appears in any file AND the README and the manifest equal those of an archive without a hidden counterparty, apart from the user id and the generation time

#### Scenario: The row returns when the account is visible again
- **GIVEN** an export of the requester left out the shadow-banned account `H`
- **WHEN** `H`'s shadow ban is lifted AND the requester's export is gathered again
- **THEN** the follow rows contain `H` with the original edge timestamp

#### Scenario: A deleted account is absent in both directions
- **GIVEN** the requester follows `D` and is followed by `D`, and `D` is soft-deleted
- **WHEN** the requester's export is gathered
- **THEN** the follow rows contain no row for `D`

#### Scenario: A leftover edge between a blocked pair is absent
- **GIVEN** a `follows` row between the requester and `B1` where the requester blocked `B1`, and one between the requester and `B2` where `B2` blocked the requester
- **WHEN** the requester's export is gathered
- **THEN** the follow rows contain neither `B1` nor `B2`

#### Scenario: A hidden requester keeps a complete follow list
- **GIVEN** the requester is shadow-banned, follows `V` and is followed by `V`
- **WHEN** the requester's export is gathered
- **THEN** the follow rows contain both edges

#### Scenario: The export equals the in-app lists
- **GIVEN** the requester has edges in both directions with a normal, a shadow-banned, a soft-deleted, a suspended and a private account, plus a leftover edge with a blocked one
- **WHEN** the requester's export is gathered AND the in-app followers and following lists are read for the same requester
- **THEN** the `follower` rows equal the in-app followers list and the `following` rows equal the in-app following list, by account and timestamp

### Requirement: Block list export keeps every block the requester made

`blocks.csv` SHALL contain one row for every `user_blocks` row with the requester as blocker, whatever the blocked account's state. The in-app block list (`user-blocking`, `GET /api/v1/blocks`) keeps the row of a shadow-banned or soft-deleted account and masks only its name. `blocks.csv` carries no name (`blocked_id_hash,created_at`), so both show the same blocks, and the follow-list rule MUST NOT be applied here. A block someone else made against the requester MUST NOT appear.

#### Scenario: Hidden and deleted blocked accounts stay in the block list
- **GIVEN** the requester blocked a normal, a shadow-banned and a soft-deleted account, and a fourth account blocked the requester
- **WHEN** the requester's export is gathered AND the in-app block list is read for the same requester
- **THEN** the block rows are exactly the three accounts the requester blocked, equal to the in-app list by account and timestamp

### Requirement: Chat read state export carries only the requester's own read state

The archive SHALL contain `chat_read_state.csv` with exactly the columns `conversation_id,last_read_at` (operator decision 2026-12-18, #682): one row per `conversation_participants` row of the requester, with the requester's own `last_read_at`. A conversation the requester never marked read (`last_read_at IS NULL`) SHALL have an empty value. The file SHALL be listed in `manifest.json`, and the README SHALL explain the empty value and that the other person's read state is not included.

The other participant's `last_read_at` MUST NOT be read by the export or appear in any file, which matches the chat API (`chat-conversations`: the partner's `last_read_at` is never in a response). A conversation whose partner is shadow-banned or deleted SHALL keep the requester's row, as the in-app conversation list keeps the conversation.

#### Scenario: Own read state is exported, and a conversation never marked read is empty
- **GIVEN** the requester takes part in conversations `X` and `Y` AND marked `X` read through the chat read endpoint's repository AND never marked `Y` read
- **WHEN** the archive is serialized
- **THEN** `chat_read_state.csv` has the header `conversation_id,last_read_at`, a row for `X` with the requester's stored `last_read_at`, and a row for `Y` with an empty value AND `manifest.json` lists the file AND the README explains it

#### Scenario: The other person's read state is absent
- **GIVEN** a conversation where the other participant marked it read and the requester did not
- **WHEN** the requester's and the other participant's archives are serialized
- **THEN** the requester's `chat_read_state.csv` has one row for the conversation, with an empty value AND the other participant's timestamp appears in no file of the requester's archive AND it does appear in the other participant's own `chat_read_state.csv`

#### Scenario: A hidden or deleted partner, or leaving, does not drop the requester's row
- **GIVEN** the requester marked three conversations read: one with a shadow-banned partner, one with a deleted partner, and one the requester has left
- **WHEN** the requester's export is gathered
- **THEN** the read state contains all three conversations with the requester's `last_read_at`
