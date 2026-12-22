## Why

Mockup frame 5 shows a double tick (`done_all`) on your own messages once the other person has read them. The app has no read receipts ([#590](https://github.com/aditrioka/nearyou-id/issues/590) item b). Today the server keeps each person's read cursor (`conversation_participants.last_read_at`, V15) for the unread badge, and it never tells the other person anything: `docs/03` says "There are no read receipts: the partner never learns when you read".

This is the third of four changes that finish the missing chat elements of frames 2 and 5 (STG-9). On 2026-12-18 the operator chose read receipts with one switch in Settings that works both ways. The switch is on by default. Whoever turns it off neither sends receipts nor sees them. The online dot stays out.

## What Changes

- **Double tick in the thread.** Each of your own messages that the other person has read shows `done_all` next to its time. A message that is not read, or that nobody may see receipts for, shows no tick, so "not read yet" and "receipts off" look the same. Nothing changes in the conversation list.
- **One value, not the cursor.** `GET /api/v1/chat/{id}/messages` carries an optional `partner_read_through`: the `created_at` of the newest message you sent that the other person has read. The server never sends the other person's `last_read_at`, so the response says which message was read, not when the chat was opened.
- **A second, shared cursor.** V51 adds `conversation_participants.receipt_read_at`. Mark-read moves it with `last_read_at`, but only while the reader has receipts on and neither person has blocked the other. Receipts are read from this cursor, never from `last_read_at`. As a result:
  - reads made while your switch was off never show later;
  - nothing about reading crosses a block, in either direction;
  - messages read before V51 show no tick until the reader opens the thread again.
- **When the value is absent.** The value is left out when either person has the switch off or a block exists either way. It is also left out when the other person is shadow-banned or deleted (the conversation shows them masked as "Akun Dihapus") or has left the conversation.
- **Marked read only while the thread is on screen.** The thread now marks read only while it is shown. A message that arrives while another screen is on top or the app is in the background waits until the thread is shown again, so the tick never claims a read nobody saw.
- **Live update.** When mark-read moves the value the other person sees, the server publishes a `read_receipt` event on the conversation's existing realtime channel, after the commit. The event carries only `conversation_id`, `reader_id` and `read_through`. It is not sent if the value did not move, a block exists, the recipient has left, has receipts off or is shadow-banned or deleted, or the reader is shadow-banned. Receipts never send a push or create a notification row.
- **The switch.** V51 adds `users.read_receipts_enabled BOOLEAN NOT NULL DEFAULT TRUE`. `GET` and `PATCH /api/v1/user/read-receipts` read and write it for the signed-in user, on every tier, like the hide-distance switch. Settings › PRIVASI gets a "Tanda dibaca" switch row.
- **`visible_users` is rebuilt with the new column**, so the receipt read can read the partner's switch through the view. The V25 `SELECT u.*` rebuild cannot be copied, because it would now also put V42's moderation columns (`banned_at`, `ban_origin`) into the view. V51 names the view's columns explicitly.
- **Export.** `chat_read_state.csv` gains the requester's own `receipt_read_at`. The other person's cursors are still never exported.
- **Shipped text that this replaces:**
  - `docs/03`: "There are no read receipts".
  - `chat-conversations`: mark-read publishes nothing; the partner's read state is in no response.
  - `mobile-chat`: every partner message on an open thread marks it read at once.
  - `chat-realtime-broadcast`: only the send route may publish.

Not in this change: the online dot, the Pesan bottom tab (next change), a "delivered" single tick, and showing ticks in the conversation list.

## Capabilities

### New Capabilities

- `chat-read-receipts`: the two V51 columns and the view rebuild, the switch endpoints, the shared read cursor, the `partner_read_through` rule (both-ways switch, masked/left partner, block, reads before V51), and the fact that receipts send no push and create no notification.

### Modified Capabilities

- `chat-conversations`:
  - the participants schema gains `receipt_read_at`;
  - the message list carries `partner_read_through`;
  - mark-read moves the shared cursor and publishes a `read_receipt` event when the other person's value moves;
  - mark-read is still not rate-limited, with a corrected reason.
- `chat-realtime-broadcast`:
  - `ChatRealtimeClient` gains `publishReadReceipt`;
  - the `read_receipt` event and its payload;
  - the mark-read route becomes the second permitted caller.
- `mobile-chat`:
  - the thread marks read only while it is shown;
  - the realtime seam emits message and read-receipt events;
  - own messages show the tick;
  - receipt events move the ticks live.
- `mobile-settings`: the "Tanda dibaca" switch row joins the backed rows.
- `account-data-export`: `chat_read_state.csv` gains the requester's own `receipt_read_at`; the other person's cursors and the switch are not exported.

## Impact

- **Backend:**
  - migration `V51__chat_read_receipts.sql`;
  - `ChatRepository` (message-list read, mark-read), `ChatService`, `ChatRoutes`, `ChatDtos`;
  - `ChatRealtimeClient` (`:core:domain`) and `SupabaseBroadcastChatClient` (`:infra:supabase`);
  - new `ReadReceiptsRoutes` / `ReadReceiptsRepository` beside the hide-distance pair.
  - No new secret, no new dependency.
- **Wire:** additive only.
  - `partner_read_through` on the message list, absent when there is nothing to show.
  - A new `read_receipt` event on the existing channel.
  - Two new user routes.
- **Mobile:**
  - `:infra:supabase-realtime` (an event type that covers both events, a second broadcast event on the same channel);
  - `ChatMessagesApiClient` DTO, `ChatThreadViewModel`, `ChatMessageList` bubble, a `done_all` vector drawable;
  - a read-receipts API client and repository, `SettingsViewModel` / `SettingsScreen`, and new strings.
- **Docs:**
  - `docs/02` § 5, `docs/03` (unread badge sentence, a new read-receipts section), `docs/05` (users and participants schema, mark-read, message list, realtime events), `docs/06` (the two export rows on read state: your own gains `receipt_read_at`, the partner's is reworded);
  - `docs/04` (the stale `ChatRealtimeClient` sketch, found while writing this);
  - `docs/11` (the realtime-consumer seam now carries two event kinds);
  - the mockup board (frame 5 tag; frame 16 draws the new row).
- **Admin:** none. No operator view or action needs the switch or the receipt.
- **Staging:** V51 reaches staging only with the operator's own yes. No branch deploy is planned.
- **Base:** drafted on top of `chat-thread-header-menu` (PR #730), whose `mobile-chat` requirements the deltas build on. The branch is rebased onto `main` after #730 merges, and only then is the PR opened.
