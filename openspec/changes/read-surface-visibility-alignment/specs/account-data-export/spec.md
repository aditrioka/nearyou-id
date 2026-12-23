## ADDED Requirements

### Requirement: Likes export mirrors the in-app liked list

`likes.csv` SHALL contain the likes the in-app liked list shows the requester (`profile-post-lists`, `GET /api/v1/user/liked-posts`), plus every like on the requester's own posts, and no others. (Operator decision 2026-12-23: a like on a shadow-banned author's post is left out, and a like on an own post always stays. The list's other rules: design decision of `read-surface-visibility-alignment`.)

- **Posts by others.** The like SHALL be exported only when the liked list would show the post: it is in `visible_posts`, no `user_blocks` row exists between the requester and the author in either direction, and the author is not effectively private unless the requester follows them (the canonical formula, including the 72 h grace term). All of the list's rules apply, not a selection of them, so the file and the app never disagree about a post by someone else.
- **The requester's own posts.** A like on a post the requester authored SHALL always be exported, whatever the state of the post (deleted and auto-hidden included, as `posts.csv` includes them) and whatever the state of the requester.
- **Current state.** Like the app, the rule reads current state: when the liked list shows the post again, the row is back with its original timestamp.

The archive MUST NOT say that a like was left out, or why. Apart from the generation time, the README text SHALL be the same for every user; it says that the file matches the list in the app. `likes.csv` SHALL keep exactly the columns `post_id,created_at`, ordered oldest-first.

#### Scenario: The export equals the in-app liked list
- **GIVEN** the requester liked posts by a normal, a suspended, a deleted, a shadow-banned, a followed private and an unfollowed private author, an author the requester blocked, an author who blocked the requester, an auto-hidden post and a soft-deleted post of a normal author, and an own post
- **WHEN** the requester's export is gathered AND the in-app liked list is read for the same requester
- **THEN** the like rows equal the in-app list, by post and like time: the posts of the normal, the suspended, the deleted and the followed private author, and the own post

#### Scenario: A row returns when the post is visible again
- **GIVEN** an export of the requester left out a like because the post's author was shadow-banned
- **WHEN** the author is not shadow-banned any more AND the requester's export is gathered again
- **THEN** the like is exported with its original timestamp

#### Scenario: Likes on own posts always stay
- **GIVEN** the requester is shadow-banned and has liked an own normal post, an own auto-hidden post and an own soft-deleted post, and a post by a visible author
- **WHEN** the requester's export is gathered
- **THEN** all four likes are exported

#### Scenario: The archive text does not depend on what was left out
- **GIVEN** a requester whose only like, whose only `chat_message` notification and whose only follow edge belong to one shadow-banned account, and a second user with no data
- **WHEN** both archives are serialized
- **THEN** neither the liked post's id, the message's id nor the account's id or peer hash appears in the likes, notifications or follows file AND the README and the manifest of the two archives are equal, apart from the user id and the generation time

### Requirement: Notifications export mirrors the in-app notification list

`notifications.csv` SHALL contain the notifications the in-app list shows the requester (`in-app-notifications`): it SHALL apply the same shared rule as `GET /api/v1/notifications` for `chat_message` and `chat_message_redacted` rows ("Chat notifications follow the visibility of the chat message"), so a chat notification is exported exactly when its message is in the requester's thread and in `chat_messages.csv`. Every other row SHALL be exported as before. The columns `type,target_type,target_id,created_at,read` and the oldest-first order SHALL NOT change.

#### Scenario: The export equals the in-app notification list
- **GIVEN** the requester has `chat_message` rows from a normal, a shadow-banned and a deleted sender, a `chat_message_redacted` row about a shadow-banned sender's message and one about an own message, `post_liked` and `followed` rows from a shadow-banned actor, and a system row
- **WHEN** the requester's export is gathered AND the in-app notification list is read for the same requester
- **THEN** the exported rows equal the in-app list, by type, target, timestamp and read state AND the shadow-banned sender's `chat_message` row and the `chat_message_redacted` row about their message are in neither

#### Scenario: A hidden requester's notifications are complete
- **GIVEN** the requester is shadow-banned and has `chat_message` rows from a visible sender and a `chat_message_redacted` row about an own message
- **WHEN** the requester's export is gathered
- **THEN** all rows are exported

## MODIFIED Requirements

### Requirement: Export scope matrix matches the canonical Data Export Scope Matrix

The export archive — a ZIP of **JSON + CSV** files per the canonical Format column — SHALL include exactly the categories marked **Included** in `docs/06-Security-Privacy.md` § Data Export Scope Matrix (the canonical authority for this contract) and SHALL exclude those marked out of scope.

**Included** (the requester's own data): user profile (name/bio/username, current state — JSON); username change history (own — CSV: old + new + changed_at); date of birth (JSON); hashed Google/Apple ID (JSON, self-reference); analytics-consent history (JSON); posts active (CSV — incl. the user's own `actual_location`, `city_name`, timestamp); posts soft-deleted in grace (CSV, marked `deleted_at`); post edit history (own — CSV, all versions); likes given (CSV — the likes the in-app liked list shows, plus every like on the requester's own posts, see "Likes export mirrors the in-app liked list"); replies given (CSV); follow list (CSV, peer id hashed — only the relationships the in-app follow lists show, see "Follow list export mirrors the in-app follow lists"); block list (CSV, blocked id hashed — every block the requester made, see "Block list export keeps every block the requester made"); chat messages **sent and received** (CSV: conversation_id + content + timestamp + **peer_id hashed** + `redacted` marker — an admin-redacted message is masked and a shadow-banned peer's messages are withheld, see "Chat export applies the chat data plane redaction and shadow-ban rules"); **own** chat read state (CSV: conversation_id + last_read_at, see "Chat read state export carries only the requester's own read state"); reports submitted by the user (CSV: target hashed + reason + timestamp); notifications received (CSV: type + target + timestamp + read state — the rows the in-app notification list shows, see "Notifications export mirrors the in-app notification list"); moderation actions applied to the user (CSV: action_type + timestamp, admin_id omitted — an allowlist of enforcement actions incl. report-queue enforcement, see "Moderation actions are an enforcement allowlist that includes report-queue enforcement"); session history (CSV: fingerprint, IP — 90-day window only); premium subscription history (CSV: tier + start/end + source paid|referral).

**Excluded** (MUST NOT appear): reports received about the user (affects third parties), attestation verdicts, admin audit log about the user, CSAM detection archive, `rejected_identifiers` hash, another participant's chat read state, the `users.is_shadow_banned` column itself, and — overriding the "moderation actions applied" inclusion — any **shadow-ban** status or shadow-ban moderation entry, including the lift of a shadow ban (the shadow-ban stealth invariant wins: the export MUST NOT reveal that the user is or was shadow-banned).

Every included peer reference (follow / block / chat / report target) MUST be a **server-keyed HMAC** — `HMAC-SHA256(export-peer-hash-secret, "<requester_id>:<peer_id>")`, the secret resolved via the bare-slot `secrets.resolve("export-peer-hash-secret")` (the invite-code-HMAC precedent; the deploy binds the env-namespaced slot) — NOT a bare digest of the raw id. A bare `SHA256(uuid)` is brute-forceable over enumerable user ids AND identical across every user's export, which would let two colluding users confirm a shared counterparty; the secret key makes peer references non-reversible, and the requester id in the input makes them non-correlatable across exports, so no other user's identity is exposed. Within one export a peer SHALL have the same hash in every file, so the follow, block, chat and report files link up.

Scope-matrix reads are own-content raw reads — they intentionally read the user's real data, including the user's own `actual_location` (NOT the HMAC-fuzzed `display_location`) and the user's own block list — so the repository sites carry the own-content allowlist annotations: `@AllowRawPostsRead`, `@AllowMissingBlockJoin`, and **`@AllowActualLocationRead`** for the own-`actual_location` read (the specific token `CoordinateJitterRule` requires to exempt a non-admin `actual_location` read — naming only the first two would fail the detekt lane). Three reads carry the visibility rule of their in-app list instead of a plain own-row read: the follow list (`visible_users`), the likes (`visible_posts`) and the notifications (the shared chat visibility rule).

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

### Requirement: Block list export keeps every block the requester made

`blocks.csv` SHALL contain one row for every `user_blocks` row with the requester as blocker, whatever the blocked account's state. The in-app block list (`user-blocking`, `GET /api/v1/blocks`) keeps the row of every blocked account, whatever its state, and replaces the name only for a deleted one. `blocks.csv` carries no name (`blocked_id_hash,created_at`), so both show the same blocks, and the follow-list rule MUST NOT be applied here. A block someone else made against the requester MUST NOT appear.

#### Scenario: Hidden and deleted blocked accounts stay in the block list
- **GIVEN** the requester blocked a normal, a shadow-banned and a soft-deleted account, and a fourth account blocked the requester
- **WHEN** the requester's export is gathered AND the in-app block list is read for the same requester
- **THEN** the block rows are exactly the three accounts the requester blocked, equal to the in-app list by account and timestamp
