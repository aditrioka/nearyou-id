## Why

Three server reads disagree with the rest of the app about accounts and content that moderation hides. The operator decided on 2026-12-23 that they follow the app; `design.md` says which details are design decisions of this change.

- **Block list.** A row in `GET /api/v1/blocks` does not always name the account it is about. The person who made the block must always be able to tell.
- **Chat notifications.** A `chat_message` notification is listed, counted and exported independently of its message, so it can point at a message the recipient cannot open.
- **Likes in the data export.** `likes.csv` lists every like in the table. The in-app liked list applies the app's visibility rules. Since 2026-12-18 the follow list in the same archive already matches the app (#668).

## What Changes

- **The block list shows the account as it is.** A blocked account's row carries its current username, display name and Premium flag. The placeholder stays for a deleted account. Unblocking does not change.
- **A chat notification follows its message.** A `chat_message` notification is listed only while the recipient can see the message in the thread. This applies to the list, the unread count, both mark-read endpoints and `notifications.csv`. The rule sits in the SQL, so pages stay full and cursors exact. Nothing is written: the row is back, with its read state, when the message is.
- **The same for `chat_message_redacted`.** The notice "a moderator removed a message" follows its message too. The sender keeps their own notice.
- **`likes.csv` matches the in-app liked list**, with all of the list's rules, plus every like on the requester's own posts.
- **README of the archive.** The lines for likes and notifications say that the file matches the list in the app, as the follow-list line already does; the likes line also names the deleted own posts. The text is the same for every user.
- **Unchanged.** Like, reply, follow and system notifications, all wire formats, all CSV columns.
- **Docs.** `docs/05` (notifications, shadow-ban views, the list of private-author gates), `openspec/project.md` (the block list as an own-content read), `docs/06` § Data Export Scope Matrix, and `docs/08` Open Decision 6, where the pending legal check of the follow list now also names likes and chat notifications.

## Capabilities

### New Capabilities

_None._

### Modified Capabilities

- `user-blocking`, MODIFIED: "GET /api/v1/blocks lists outbound blocks (paginated)" and "Integration test coverage" (list item 11).
- `in-app-notifications`, ADDED: "Chat notifications follow the visibility of the chat message". MODIFIED: the list, unread-count, mark-one-read, mark-all-read, actor-identity and redaction-notice requirements, which name the new rule.
- `private-profile`, MODIFIED: the list of private-author gates names `likes.csv`.
- `mobile-notifications-list`, MODIFIED: the 404 on mark-read no longer includes an already-read row (spec correction below).
- `account-data-export`, ADDED: "Likes export mirrors the in-app liked list" and "Notifications export mirrors the in-app notification list". MODIFIED: the scope-matrix and block-list requirements.

## Impact

- **Backend code**: `JdbcUserBlockRepository.listOutbound`, `JdbcNotificationRepository` (one shared predicate, five statements), `DataExportGatherRepository` (`SQL_LIKES`, `SQL_NOTIFICATIONS`), and two README lines in `DataExportArchiveService`. No route, DTO, worker or DI change.
- **Schema**: none. No migration, no new index.
- **Mobile / admin**: none. The app shows what the server returns, and already treats a 404 on mark-read as "nothing to do". The admin panel does not use these reads (`docs/12`: no other layer is affected).
- **Tests**: DB tests on the three reads, each with a normal, hidden, restored and deleted account, and comparisons of the export with the real in-app repositories.
- **Spec correction on the way**: the mark-one-read requirement says an already-read row answers 404. The shipped endpoint answers 204, and a test pins it. The requirement is restated here, so it now says 204, and so does `mobile-notifications-list`.
