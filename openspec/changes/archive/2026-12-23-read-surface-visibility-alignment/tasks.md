## 1. Tests first (real Postgres, each seen failing before its fix)

- [x] 1.1 `BlockEndpointsTest`: replace the masking test. A Premium blocked account's row is identical before, during and after the hidden state; a hidden account can be unblocked and leaves the list; a deleted account, and one both deleted and hidden, shows the placeholder with the real `userId`. The counter-block test stays.
- [x] 1.2 `NotificationReadPathTest`, chat visibility rule:
  - a `chat_message` row is absent from the list and the unread list while the sender is hidden, and is back afterwards, still unread, with its `created_at`;
  - the unread count equals the unread list for a visible, a hidden and a deleted sender plus a like by a hidden account;
  - paging with `limit=2` over 5 rows with 2 left out gives 2 + 1 rows and exact cursors;
  - a deleted sender's row stays, without a name, and is counted;
  - a `chat_message_redacted` row: the recipient's is left out and comes back, the sender's own stays;
  - `PATCH /:id/read` on a left-out row is 404, `read-all` returns the number of listed unread rows, and the left-out row comes back unread;
  - a hidden recipient keeps every row from visible senders.
- [x] 1.3 `DataExportAppVisibilityTest`, likes:
  - the rows equal the real `likedPosts` for the mix of authors and post states in the spec;
  - a row returns with its timestamp when the author is visible again;
  - a hidden requester keeps the likes on own normal, auto-hidden and deleted posts, and on a visible author's post.
- [x] 1.4 `DataExportAppVisibilityTest`, notifications: the rows equal the real `listByUser` for the mix in the spec; a hidden requester's file is complete.
- [x] 1.5 `DataExportAppVisibilityTest`, archive text: neither the liked post, the message nor the account appears in the three files, and README and manifest equal those of a user with no data.

## 2. Block list (design D1)

- [x] 2.1 `JdbcUserBlockRepository.listOutbound` joins `users` with `deleted_at IS NULL`; `@AllowMissingBlockJoin` with the reason. Update the comment there and the KDoc in `UserBlockRepository` and `BlockRoutes`.

## 3. Chat notifications (design D2-D4)

- [x] 3.1 `JdbcNotificationRepository.VISIBLE_TO_RECIPIENT_PREDICATE` and its use in `listByUser`, `countUnread`, `markRead`, `markAllRead` and `existsForUser`. Update the class KDoc and `NotificationRepository`'s.

## 4. Data export (design D5-D7)

- [x] 4.1 `SQL_LIKES` with the liked list's rules plus own posts; add the file to the list of private-author gates in `TimelineSelfArmLiteralTest`.
- [x] 4.2 `SQL_NOTIFICATIONS` with the shared predicate. Update the class KDoc and the `SQL_BLOCKS` comment.
- [x] 4.3 README lines for `likes.csv` and `notifications.csv`.

## 5. Docs and verification

- [x] 5.1 `docs/05` § Notifications Schema, § Shadow Ban Implementation and the effective-private gate list; `openspec/project.md` shadow-ban rule; `docs/06` § Data Export Scope Matrix (likes, block list, notifications); `docs/08` Open Decision 6 and the scope line of the pre-launch checklist.
- [x] 5.2 Local gate per `docs/13` § 5 on fresh containers (Postgres 54384, Redis 63884).
- [x] 5.3 Query plans and times of the list, the unread count and the two export reads, before and after, on a large made-up data set. Medians of 5, 50,000 accounts: unread count 0.03 to 0.10 ms (40 unread) and 0.7 to 7.3 ms (5,000 unread), still on `notifications_user_unread_idx`; list 0.09 to 0.13 ms; notifications export 0.04 to 0.11 ms and 2.4 to 8.0 ms; likes export 0.04 to 0.9 ms (40 likes) and 1 to 211 ms (5,000 likes), in the background worker.
- [x] 5.4 Local check on a running server (port 8184) with made-up accounts: the endpoints and one export archive, before and after. Evidence stays outside the repository.
- [x] 5.5 `openspec validate read-surface-visibility-alignment --strict`.
- [x] 5.6 At archive: refresh the Purpose text of `user-blocking`, `account-data-export`, `private-profile` and `in-app-notifications` by hand (block-list names, likes and notifications, the gate list, the chat rule). Deltas do not touch it.
