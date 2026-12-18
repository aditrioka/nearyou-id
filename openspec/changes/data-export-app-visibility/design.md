## Context

`DataExportGatherRepository` builds the user's own-data bundle for the `docs/06` § Data Export Scope Matrix. `data-export-moderation-fidelity` (#604, #659) aligned the chat category with the chat data plane and left two questions open: whether `follows.csv` should mirror the in-app follow lists (#668), and whether chat read state belongs in the export (#682). The operator answered both on 2026-12-18.

The in-app reads this change compares against:

| Surface | Read | Hidden or deleted counterparty |
|---|---|---|
| Follower / following list | `JdbcUserFollowsRepository.listFollowers` / `listFollowing`: INNER `JOIN visible_users` on the other account, plus `user_blocks` exclusion in both directions | Row absent |
| Block list | `JdbcUserBlockRepository.listOutbound`: LEFT `JOIN visible_users` | Row kept, name masked as "Akun Dihapus" |
| Conversation list | `CONVERSATION_LIST_SELECT`: LEFT `JOIN visible_users` | Row kept, name masked |
| Notification list | `JdbcNotificationRepository.listByUser`: LEFT `JOIN visible_users` | Row kept, actor name absent |

## Goals / Non-Goals

**Goals**
- `follows.csv` holds the same relationships the app shows the requester, in both directions.
- The requester's own data stays complete when the requester is the hidden account.
- The follow list and the read-state file say nothing about a hidden account beyond what the app already shows the requester.
- The requester's own chat read state is exported, and the other participant's never is.

**Non-Goals**
- Any change to the in-app lists, the chat API or the read-state writer.
- Any change to which rows or columns `blocks.csv`, `chat_messages.csv` or `notifications.csv` carry (only the hash values change, D8). Each already matches its in-app surface (table above).
- A migration, or an app or admin change.

## Decisions

### D1: Copy the in-app follow rule into the gather query

`SQL_FOLLOWS` stays one query over both directions. It joins the other account of each edge to `visible_users` and excludes a pair with a `user_blocks` row in either direction. That is exactly the predicate of the two in-app list queries with `profileId = viewerId = requester`.

The block half matters only for a leftover edge: blocking deletes both follow edges in the same transaction (`user-blocking`). The in-app query carries it anyway, so the export does too. One rule, not a near copy.

Rejected: calling `UserFollowsRepository.listFollowers` / `listFollowing` from the gather. It would check out a second pooled connection while the gather holds one, load profile fields the export must not carry, and bend a page-sized contract into an unbounded read. `SQL_CHAT` set the precedent of copying a data-plane rule. To stop the copy from drifting, a test compares the export with the real in-app repository for the same seeded accounts.

### D2: The rule tests the other account, never the requester

The in-app self path reads raw `users` for the requester, so a hidden user keeps their own lists. The join here is on the other account only, with the same effect. A hidden requester's `follows.csv` is complete, and looks like anyone else's.

### D3: Deleted counterparties leave too

`visible_users` also drops soft-deleted accounts, as the app does. An export-only exception that keeps deleted accounts would be a second rule to maintain and would make the archive differ from the app again. It is a guard, not a common case: `users.deleted_at` is set only by the hard-delete worker, which removes the account's follow and block rows in the same transaction. During the 30-day grace period the account is still visible in the app and in the export.

### D4: The block list keeps every row

The follow rule does not carry over. The in-app block list deliberately keeps a hidden account's row, because the owner needs it to unblock, and masks only the name. `blocks.csv` has `blocked_id_hash,created_at` and no name. So it already shows exactly the blocks the app shows, and dropping a row would create a difference instead of removing one. A test compares it with the real `listOutbound`.

### D5: Read state is its own small file

`chat_read_state.csv` with `conversation_id,last_read_at`. The alternative, a column on `chat_messages.csv`, would repeat one value on every message of a conversation and would have no row at all for a conversation without exportable messages. `conversation_id` already links the two files. The peer hash is not repeated: `chat_messages.csv` has it. Accepted limit: a conversation with no exportable message has only its `conversation_id`, with nothing in the archive that says who the other person is. The operator asked for the requester's own read state, not for a list of contacts.

The query reads `conversation_participants` with `user_id = {requester}` and nothing else. The other participant's row is never joined or selected, so no later serializer change can expose it. `last_read_at` is nullable, and NULL becomes an empty field.

### D6: One row per participant row, with no visibility filter

The conversation list in the app keeps a conversation whose partner is hidden, so the read-state file keeps it too. The value is the requester's own action. The query does not filter on `left_at`, like `chat_messages.csv`: it is the requester's data either way.

### D7: README wording, `schema_version` unchanged

The README says the follow list is "sesuai daftar di aplikasi" (matches the list in the app). It is true for every user, so it is the same text for every user and tells no one anything about a particular account. The read-state line says that an empty value means no read was ever recorded (a thread opened before #681 has none, so "never opened" would be wrong) and that the other person's read state is not included. `schema_version` stays 1, the precedent of the `redacted` column.

### D8: Peer hashes are specific to the export owner (found while reviewing)

The spec already required that a peer's hash differs between two users' exports, but the hash input was the peer id alone. The input is now `"<requester_id>:<peer_id>"`, with the same key. Both ids are fixed-format UUIDs, so the separator is unambiguous. Within one export the hash stays stable, so the files still link up. Nothing stores these hashes, so there is nothing to migrate.

## Risks / Trade-offs

- **Completeness under UU PDP.** The export leaves out edges the database holds: those with an account hidden by moderation. (Deletion and blocking remove their follow rows, so those cases leave nothing to omit.) The right of access argues for listing them, and the moderation stealth rule argues against it. The operator chose the app's view. `docs/06` and `docs/08` record that the rule needs a legal check before launch.
- **The copied rule can drift from the in-app query.** Mitigation: the parity test runs the real in-app repository against the same data.
- **An archive delivered before the change keeps its old contents.** Accepted: links live 24 hours and all data is synthetic before launch.
