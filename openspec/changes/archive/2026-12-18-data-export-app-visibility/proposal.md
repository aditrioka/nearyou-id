## Why

Two open decisions about the account data export (`account-data-export`, the UU PDP right of access and portability) were settled by the operator on 2026-12-18.

- **Follow list (#668).** `follows.csv` lists every follow edge the requester is part of. The in-app follower and following lists read through `visible_users` and leave out accounts that moderation hides. The export and the app therefore disagree about the same user's relationships. `docs/06` § Data Export Scope Matrix did not say which one is right.
- **Chat read state (#682).** Since `chat-unread-badge` (#272), opening a thread writes the user's own `conversation_participants.last_read_at`. It is user-generated data, and the export does not cover it, although `notifications.csv` already exports read state.

## What Changes

- **The follow list mirrors the app (#668, operator decision 2026-12-18).** `SQL_FOLLOWS` applies the same rule the in-app lists apply (`JdbcUserFollowsRepository.listFollowers` / `listFollowing`): the other account must be in `visible_users`, and no block may exist between the pair in either direction. The rule tests only the other account, so the requester's own list stays complete when the requester is the hidden account. `follows.csv` keeps its three columns.
- **In practice only hidden accounts drop out.** The copied rule also excludes deleted accounts and blocked pairs, but account deletion and blocking already remove the follow rows. Copying the rule exactly gives one rule, not a second export-only variant.
- **The block list keeps the same rows.** The in-app block list keeps the row of a hidden account (it masks only the name), because the row is the owner's unblock handle. `blocks.csv` carries a hashed id and a timestamp, with no name to mask, so it already shows the same blocks as the app. A test pins that.
- **New file `chat_read_state.csv` (#682, operator decision 2026-12-18)** with the columns `conversation_id,last_read_at`: one row per conversation the requester takes part in, from the requester's own participant row. A conversation that was never marked read has an empty `last_read_at`. The other participant's read state is never selected. This supersedes the earlier "no", which applied to PR #681 only.
- **Hashed ids are now specific to each export owner**, as the spec already requires (found while reviewing this change). Within one export a person still has the same hash in every file.
- **README and manifest.** The README lists the new file and says that the follow list matches the app. The manifest picks the new file up automatically.
- **Docs.** `docs/06` § Data Export Scope Matrix records both decisions, and notes that the follow-list rule needs a legal check (UU PDP access right) before launch. `docs/08` Open Decision 6 carries that check next to the SLA check.

## Capabilities

### New Capabilities

_None._

### Modified Capabilities

- `account-data-export`, MODIFIED: the scope-matrix requirement names the follow-list rule, the block-list rule and the chat read-state category, and its peer-hash formula includes the requester.
- `account-data-export`, ADDED: "Follow list export mirrors the in-app follow lists", "Block list export keeps every block the requester made" and "Chat read state export carries only the requester's own read state".

## Impact

- **Backend code**: `account/DataExportGatherRepository.kt` (the follow query, a new read-state query and row type), `account/PeerIdHasher.kt` (the requester in the hash input) and `account/DataExportArchiveService.kt` (the new file and the README). No route, DTO, worker or DI change.
- **User-facing archive contract**: one new file, and fewer `follows.csv` rows for a user with a hidden counterparty, and hashed ids that differ from those in archives made before this change. `schema_version` stays 1: the change is additive plus a scope correction, and nothing parses these files programmatically.
- **Schema**: none. No migration.
- **Mobile / admin**: none. The app only enqueues an export and reads its status, and the admin queue shows request metadata (`docs/12`: no other layer is affected).
- **Smoke script**: `dev/scripts/smoke-account-data-export.sh` pins the exact entry list, so it gains the new file and its header check.
- **Tests**: a new DB spec for both decisions, plus the entry-list and peer-hash assertions in `DataExportWorkerTest` and the two-owner case in `PeerIdHasherTest`.
- Closes #668. Closes #682.
