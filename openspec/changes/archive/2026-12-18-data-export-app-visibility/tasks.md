## 1. Follow list mirrors the app (#668; design D1-D3)

- [x] 1.1 `DataExportGatherRepository.SQL_FOLLOWS`: INNER `JOIN visible_users` on the other account of the edge, plus the two `user_blocks` exclusions. `gatherFollows` binds the requester id for each placeholder. Direction mapping, order and the three CSV columns stay as they are.
- [x] 1.2 Update the class KDoc and the query comment: the follow read is the one category that resolves the counterparty through `visible_users`, and why.

## 2. Own chat read state (#682; design D5, D6)

- [x] 2.1 `ChatReadStateExportRow(conversationId, lastReadAt?)`, `SQL_CHAT_READ_STATE` (`conversation_participants WHERE user_id = ?`, ordered by `joined_at, conversation_id`), `gatherChatReadState`, and `DataExportBundle.chatReadState`.
- [x] 2.2 `DataExportArchiveService`: `chat_read_state.csv` with the header `conversation_id,last_read_at`, right after `chat_messages.csv`. NULL becomes an empty field.
- [x] 2.3 README: list the new file (empty = no read recorded, the other person's read state not included) and say the follow list matches the app.
- [x] 2.4 Found while reviewing: `PeerIdHasher.hash(ownerId, peerId)` puts the requester into the hash input, as the spec requires (design D8).

## 3. Docs and smoke script

- [x] 3.1 `docs/06-Security-Privacy.md` § Data Export Scope Matrix: the follow-list row (rule, decision, legal check before launch), the block-list row (kept as in the app), and a new "Chat read state (own)" row.
- [x] 3.2 `docs/08-Roadmap-Risk.md` Open Decision 6: the follow-list legal check next to the SLA check. `docs/05-Implementation.md` § Unread Count + Mark-Read: the caller's own value is in the data export.
- [x] 3.3 `dev/scripts/smoke-account-data-export.sh`: 17 documented entries, and the `chat_read_state.csv` header check.

## 4. Tests (one per spec'd scenario; DB)

- [x] 4.1 New `account/DataExportAppVisibilityTest`, follow list:
  - a hidden follower and a hidden followee are absent, and the unrelated rows keep their direction, hash and timestamp;
  - a hidden counterparty's hash appears in no file, and the README is the same text as without one;
  - the rows come back once the account is visible again;
  - a deleted counterparty is absent in both directions;
  - a leftover edge with a block in either direction is absent;
  - a hidden requester's `follows.csv` is complete in both directions;
  - parity: for a mix of normal, hidden, deleted, suspended, private and blocked accounts, the rows equal the in-app followers and following lists from the real `JdbcUserFollowsRepository`.
- [x] 4.2 Same spec, block list: a hidden and a deleted blocked account stay in `blocks.csv`, which equals the in-app list from the real `JdbcUserBlockRepository`.
- [x] 4.3 Same spec, read state (written through the real `ChatRepository.markRead`):
  - a conversation marked read carries the requester's own timestamp, one never marked read an empty value;
  - the other participant's read state appears in no file of the requester's archive, and is in their own;
  - a conversation with a hidden or deleted partner, or one the requester left, keeps the requester's row;
  - the header, the README line and the manifest entry.
- [x] 4.4 `DataExportWorkerTest`: the entry list gains `chat_read_state.csv`. The peer-hash test uses a separate account for the block, since a followed and blocked pair is no longer exported as a follow.
- [x] 4.5 Peer hashes: `PeerIdHasherTest` covers two owners, and `DataExportAppVisibilityTest` covers one hash per peer across the follow, block, chat and report files, and different hashes in two exports.

## 5. Verification

- [x] 5.1 Local gate per `docs/13` § 5 on fresh containers (Postgres 54344, Redis 63844).
- [x] 5.2 Local E2E: a local backend produces an export before and after the change for the same synthetic accounts. SEBELUM/SESUDAH evidence goes to the session notes folder and is never committed.
- [x] 5.3 `openspec validate data-export-app-visibility --strict`.
- [x] 5.4 At archive: refresh the Purpose of `openspec/specs/account-data-export/spec.md` by hand (follow-list rule, own read state). Deltas do not touch it.
