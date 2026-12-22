## Context

- `conversation_participants.last_read_at` (V15) is each person's read cursor. `PATCH /api/v1/chat/{id}/read` moves it to `NOW()` and never moves it back. The thread calls it after every first-page load and after every partner message that arrives while the thread is open (`mobile-chat` § "An open thread marks the conversation read"). The unread badge counts the partner's messages after it.
- No response carries the other person's cursor. The export lists only your own (`docs/06`, operator decision 2026-12-18, #682).
- Realtime: the send route publishes one `chat_message` event per message on `realtime:conversation:<id>`, after the commit, through `ChatRealtimeClient` with the service-role key. Clients may only receive on that channel: the V45 `participants_can_subscribe` policy is `FOR SELECT`, so a client cannot fake an event.
- The app subscribes through the vendor-free `ChatRealtimeSubscriber` seam. `docs/11` § Pattern Registry already says read receipts build on that seam.
- Operator decision (2026-12-18, STG-9 scope note § 7, option B):
  - read receipts with one Settings switch that works both ways, on by default;
  - if either person turns it off, neither sees ticks;
  - the server sends only how far your own messages were read, never the other person's cursor;
  - nothing for a hidden or deleted partner;
  - receipts stop at a block;
  - live update over the existing chat channel, only when the value moves.

## Goals / Non-Goals

**Goals:** the frame-5 double tick, the switch with its both-ways rule stored on the server, live update, and an explicit rule for block, masked, deleted and departed partners and for reads before V51.

**Non-Goals:**
- a "sent/delivered" single tick;
- ticks in the conversation list;
- the online dot;
- pushing a switch change live to open threads;
- an admin view of the switch.

## Decisions

### D1. A second cursor that only receipts read

V51 adds `conversation_participants.receipt_read_at TIMESTAMPTZ` (NULL for every existing row) next to `last_read_at`.

Mark-read moves `last_read_at` exactly as today. In the same statement it moves `receipt_read_at` to `GREATEST(receipt_read_at, NOW())`, but only when both of these hold:
- the reader's `read_receipts_enabled` is TRUE;
- no `user_blocks` row exists in either direction between the two people.

Otherwise `receipt_read_at` stays as it is. Receipts are computed from `receipt_read_at` only. `last_read_at` keeps its one job, the unread badge.

The scope note sketched one `users` column, with receipts read from `last_read_at` capped at the block time. That sketch fails three cases:
1. You turn the switch off, read, then turn it on. `last_read_at` already covers those reads, so they would show at once. The rule "whoever turns it off does not send them" would be broken.
2. Messages read before V51 were read under the shipped promise that the other person never learns when you read. `last_read_at` would show them all on the day V51 ships.
3. A cap at the block's `created_at` disappears when the block is removed (unblock deletes the row). All reads made during the block would then show.

The second cursor fixes all three with one nullable column and no backfill. Each of the three cases is a scenario in `chat-read-receipts`. This is a schema detail inside the approved behaviour, and it is called out to the hub because it differs from the note's "one column".

### D2. What the server sends: one message time, never the cursor

`partner_read_through` is the largest `created_at` among the caller's own messages in the conversation with `created_at <= partner.receipt_read_at`, or nothing. It equals the `created_at` of a real message the caller sent, so it says which message was read, not when.

The client ticks every own message with `createdAt <= partner_read_through`. Comparing times, rather than looking up a message id, also works when the read message is outside the loaded page: an older value simply ticks nothing that is loaded.

The value is formatted exactly like a message row's `created_at`, so the two compare equal. It covers redacted messages too: it is only a time bound.

The query uses an existing index, `chat_messages_conv_idx (conversation_id, created_at DESC)` or `chat_messages_sender_idx (sender_id, created_at DESC)` at the planner's choice: a backward scan from the bound that stops at the first own message. No new index. An EXPLAIN test pins that it never plans a sequential scan of `chat_messages`. Its canonical shape, for docs/05 § "Read receipts":

```sql
SELECT m.created_at
  FROM conversation_participants p
  JOIN visible_users vu ON vu.id = p.user_id AND vu.read_receipts_enabled
  JOIN chat_messages m
    ON m.conversation_id = p.conversation_id
   AND m.sender_id = :caller
   AND m.created_at <= p.receipt_read_at
 WHERE p.conversation_id = :conversation_id
   AND p.user_id <> :caller
   AND p.left_at IS NULL
   AND (SELECT u.read_receipts_enabled FROM users u WHERE u.id = :caller)
   AND NOT EXISTS (
         SELECT 1 FROM user_blocks b
          WHERE (b.blocker_id = :caller AND b.blocked_id = p.user_id)
             OR (b.blocker_id = p.user_id AND b.blocked_id = :caller))
 ORDER BY m.created_at DESC
 LIMIT 1;
```

The caller's own switch is an own-row read of raw `users`, so a shadow-banned caller still gets their value. A SQL comment says so; it needs no lint annotation, because `RawFromPostsRule` matches only `posts`.

### D3. Who sees it

The value is present only when all of these hold:
1. The caller's `read_receipts_enabled` is TRUE.
2. The other active participant (`left_at IS NULL`) is in `visible_users`, so they are neither shadow-banned nor deleted.
3. That participant's `read_receipts_enabled` is TRUE.
4. No `user_blocks` row exists in either direction between the two.
5. Their `receipt_read_at` covers at least one of the caller's messages.

| Situation | Result |
|---|---|
| Both switches on | Ticks up to the other person's shared cursor. |
| Either switch off | No value, in either direction. Turning a switch back on shows ticks up to the cursor, which moved only while that reader's switch was on. |
| Other person shadow-banned or deleted (the conversation masks them as "Akun Dihapus") | No value. A hidden person's actions stay invisible, as with their messages and the unread count. |
| Other person left the conversation | No value (no active partner row). |
| Block, either direction | No value for either person, so nothing about reading crosses the block, not even a switch flip. The cursor also stops moving (D1). After an unblock, the ticks earned before the block come back. Reads made during the block never show; the next mark-read is a real read at that time. |
| You are shadow-banned, the other person is not | You still see their receipts. A banned person's experience must look normal (invisible-actor model). |
| You are shadow-banned and read the other person's messages | Your cursor moves as usual, but the other person sees no value while the ban lasts (row 3 seen from their side). If the ban is lifted, those reads show, as your messages do. |
| Other person suspended | They cannot call mark-read, so their cursor simply stays where it was. |

A switch change takes effect on the next load of the message list. An open thread does not get a live "switch changed" event (non-goal). New receipt events stop at once, because the publish checks both switches (D5).

Turning a switch off hides the ticks that were already shown as well. That follows the operator's "neither sees ticks", and the other person may notice. This is accepted. A block looks the same as a switch turned off, so the ticks do not reveal a block.

### D4. Mark-read keeps one UPDATE and its 404 contract

The caller's row is locked, its old `receipt_read_at` is read, and the UPDATE moves both cursors in one transaction. Zero rows updated still gives the same bodiless `404`. Leaving `receipt_read_at` alone during a block does not change the `204`: marking your own history read stays allowed after a block.

In the same transaction, the server computes the value the other person would see, from the caller's old and new `receipt_read_at`: the newest of the other person's messages at or before each cursor. When the cursor did not move, it skips that work.

The implementation must not depend on Postgres 18's `RETURNING OLD`. The local gate runs PostGIS 16, and Supabase runs an older major. Canonical shape:

```sql
-- 1. lock the caller's row and read the old shared cursor (no row → rollback, 404)
SELECT receipt_read_at FROM conversation_participants
 WHERE conversation_id = :conversation_id AND user_id = :caller AND left_at IS NULL
 FOR UPDATE;

-- 2. move both cursors
UPDATE conversation_participants cp
   SET last_read_at = GREATEST(cp.last_read_at, NOW()),
       receipt_read_at = CASE
         WHEN (SELECT u.read_receipts_enabled FROM users u WHERE u.id = :caller)
          AND NOT EXISTS (
                SELECT 1
                  FROM conversation_participants o
                  JOIN user_blocks b
                    ON (b.blocker_id = :caller AND b.blocked_id = o.user_id)
                    OR (b.blocker_id = o.user_id AND b.blocked_id = :caller)
                 WHERE o.conversation_id = cp.conversation_id AND o.user_id <> :caller)
         THEN GREATEST(cp.receipt_read_at, NOW())
         ELSE cp.receipt_read_at
       END
 WHERE cp.conversation_id = :conversation_id AND cp.user_id = :caller AND cp.left_at IS NULL
RETURNING cp.receipt_read_at;

-- 3. only when old <> new: the newest message of the other person at or before each cursor
SELECT m.created_at FROM chat_messages m
 WHERE m.conversation_id = :conversation_id AND m.sender_id = :other AND m.created_at <= :cursor
 ORDER BY m.created_at DESC
 LIMIT 1;
```

The block check looks at the other participant whether or not they left. The comment on `ChatRepository.markRead` that says "no fan-out" is rewritten, because the call can now publish.

### D5. Live update: one event, only when the value moves

After the commit, mark-read calls `ChatRealtimeClient.publishReadReceipt(conversationId, ReadReceiptBroadcast(conversationId, readerId, readThrough))` only when all of these hold:
- the value the other person sees moved and is non-null;
- no block exists in either direction. The publish query checks this itself and does not rely on the cursor having stayed put;
- the other person is an active participant and is in `visible_users`, with their switch on (read through `visible_users`);
- the caller is not shadow-banned (`viewer.isShadowBanned`, the same principal field the send route uses).

A shadow-banned or deleted participant gets no live event. The value is a time of that participant's messages, which the reader never received. The reader's own client listens on the same channel, so the event would tell the reader when the hidden participant wrote. A shadow-banned participant still sees receipts on the next load of their message list (D3).

The event is `read_receipt` on the same channel as `chat_message`. Its payload has exactly `conversation_id`, `reader_id` and `read_through`, and never either cursor.

Publishing uses the same adapter transport and the same 4-attempt retry. A failure is a WARN log `chat_read_receipt_publish_failed` and the `204` stands. No outbox is added: the next message-list load carries the value anyway. The call is wrapped in the same `chat.realtime.publish` span name as the message publish, with `realtime.event = "read_receipt"`. So the `observability-otel-foundation` rules for Realtime publish spans apply without a change to that spec.

**Rate limit.** Mark-read stays free of a rate limit. The value moves only past a message the other person sent after the reader's previous shared cursor. So read-receipt publishes per conversation never outnumber the other person's sends, which can at most double a conversation's broadcast traffic. Premium has no daily send cap, so this is the real bound. This holds across switch toggles and block/unblock, because the value only moves past a newer message. Repeated calls that move nothing publish nothing.

**Push.** None. Receipts create no `notifications` row and no FCM message.

### D6. App: one subscription, two event kinds

`ChatRealtimeSubscriber.subscribe(conversationId)` returns `Flow<ChatRealtimeEvent>`. `ChatRealtimeEvent` is a sealed interface, and both `ChatMessageInbound` and a new `ReadReceiptInbound(conversationId, readerId, readThrough: Instant)` implement it. The Supabase implementation listens for both `chat_message` and `read_receipt` on the one channel it already joins, and merges the two flows.

The per-event decode and the merge are a pure function over the two raw payload flows, so they are unit-tested with `flowOf` and a bad receipt drops only itself. The one channel join is checked on the device (task 9.3), because the Supabase client is built inside the implementation. This is the registered realtime-consumer seam carrying a second event kind, not a second seam. `docs/11` gets a one-line update in this PR.

`ChatThreadViewModel` keeps `partnerReadThrough: Instant?`:
- A first-page load (initial, resync, pull-to-refresh) that has no value clears it to null, so a switch turned off clears the ticks. A load that has a value raises it to the later of the two values. The server value never moves backwards, so a refresh that was in flight while a live event arrived cannot take back a newer tick.
- A `read_receipt` event raises it to the larger of the two values, and only when `readerId` is the other person. Your own event, and any event that arrives before the viewer id is known, are ignored. Its `read_through` refers to the other person's messages, so applying it to your own would tick the wrong bubbles.
- A first-page load without a value does not clear a value that a live event set after that load's request started. Without this, a refresh answered just before the other person's first read would remove the tick that event had just shown.
- A block from the thread menu clears it at once. The server shares nothing across a block, so every load that starts after it agrees; a load already in flight when it landed counts as having no value.
- Older-page loads do not touch it.

The value is folded into the rows (`ChatMessageRow.isRead`) by a pure function. So the pinned `combine(_historyOutcome, initialLoad, _rows)` signature of `mobile-chat` § "ChatThreadScreen renders the 1:1 thread" stays as it is.

**Marking read only while the thread is on screen.** Today the thread marks read after every load and on every partner message, and its realtime loop lives in `viewModelScope`. So it also marks read while the profile or a post sits on top of it, or while the app is in the background. Before receipts that only cleared your own badge. Now it would show "Dibaca" to the other person for messages nobody saw, and an instant tick would also signal that the app is running.

So the ViewModel tracks whether the thread is shown: `ChatThreadScreen` forwards `ON_RESUME` / `ON_PAUSE` (the `LifecycleEventEffect` idiom of `ConversationListScreen`) and reports leaving composition. A trigger while not shown sets one pending flag. The next `ON_RESUME` sends one mark-read. The realtime loop and the message merge keep running. This is a MODIFIED `mobile-chat` § "An open thread marks the conversation read". It also stops the badge-only side effect, which had the same flaw.

A resume with a pending mark first loads the first page and marks read from that load's `Loaded` outcome, or waits for a first-page load already in flight. Mark-read moves the cursor to the server's `NOW()`, not to the newest message the app holds. If the OS suspended the app and its socket died, messages sent meanwhile are only on the server until the realtime loop notices and resyncs, which can take seconds (longer once STG-58's growing resubscribe wait lands). A bare mark on resume would show "Dibaca" for them and clear their unread badge. The only exception is the initial load finishing just before the first resume: nothing was hidden in between, so that pending mark is sent at once. If the load on resume fails, the flag stays for the next resume or the next successful load. A bounded mark-read (the client sending the newest message it rendered) would close the remaining milliseconds window too, but it changes the API, and the `ChatRepository.markRead` KDoc already names it as the upgrade path.

**A rejoin after a drop reloads the first page (found on the device, task 9.3).** On Android, a background app loses its network at once and is then frozen. supabase-kt notices the dead socket later, reconnects and rejoins the channel on its own, so the subscription flow never fails and the REST resync of the reconnect loop never runs. Whatever was broadcast while the socket was down (a message, a receipt) is gone, and the thread showed neither until it was reopened. `main` has the same gap. So the subscriber also emits a vendor-free `ChatRealtimeRejoined` each time the channel is subscribed on a connected socket again after the first join (from `channel.status`: the SDK's reconnect sets the channel UNSUBSCRIBED before it rejoins; the detection itself is a pure function over joined/not-joined states). The first join is not reported: the thread's own first-page load runs just before it. The ViewModel answers it with one first-page resync beside the running subscription. That load is an ordinary first-page load: it sets the receipt value and, while shown, marks read; while hidden it leaves the mark pending for the return.

### D7. The tick

An own, server-confirmed row whose `createdAt <= partnerReadThrough` draws a `done_all` icon after its time label, at the time label's size and tone. The icon's TalkBack/VoiceOver label is "Dibaca". A redacted own message is ticked like any other, because the value is only a time bound. These rows never show the icon:
- the other person's rows;
- an optimistic row that still has its client id;
- a failed send.

There is no single "sent" tick. If unread messages showed one tick and receipts-off showed none, the app would show at a glance that you turned receipts off. With no tick in both cases, the app does not show it. In any two-way scheme a person can still guess from ticks that never appear, and the reader's own `read_receipt` event (published only when the other person's switch is on) tells a client that reads the channel the same thing. The app ignores your own event. This is accepted: it reveals nothing that the missing ticks do not already reveal. The icon is a new `ic_done_all` vector drawable in `:shared:resources` (Material Symbols, the same source as the existing icons).

### D8. Settings row

PRIVASI gets a switch row "Tanda dibaca" with the `done_all` icon and the subtitle "Kalau dimatikan, kamu juga tidak melihat tanda dibaca orang lain". It goes after "Tampilkan preview pesan chat di notifikasi", next to the other chat setting.

It works for every tier and has no Premium gate. It copies the hide-distance seam (`HideDistanceApiClient` → `HideDistanceRepository` → `SettingsViewModel` toggle with a re-tap guard, an optimistic value, rollback and a snackbar), without the upsell branch.

The seed is `GET /api/v1/user/read-receipts`. Until that read succeeds, the switch is disabled and shows nothing as chosen: a failed read must not show "off" for a setting that is on by default. Opening Settings again reads it again.

### D9. V51 and the view

```sql
ALTER TABLE users ADD COLUMN IF NOT EXISTS read_receipts_enabled BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE conversation_participants ADD COLUMN IF NOT EXISTS receipt_read_at TIMESTAMPTZ;
CREATE OR REPLACE VIEW visible_users AS
    SELECT <the view's current columns, in order, named one by one>, u.read_receipts_enabled
    FROM users u
    WHERE u.deleted_at IS NULL AND u.is_shadow_banned = FALSE;
```

The V25 `SELECT u.*` form would now also append V42's `banned_at` and `ban_origin`, which V42 deliberately kept out of the view. So the column list is written out. It is copied from `information_schema.columns` of `visible_users` on a database migrated to V50. Before the operator applies V51 to staging, the same list is read from staging's `visible_users` (read-only) and compared, because staging's Flyway history has differed from a fresh one before. A mismatch would fail the migration and roll it back, not change the view silently. A test pins the list:
- the view's columns are the V50 columns plus `read_receipts_enabled` at the end;
- `banned_at` and `ban_origin` are absent;
- the filter is unchanged.

The `main_app` grants survive `CREATE OR REPLACE VIEW`. The whole migration can be re-applied: the column adds use `IF NOT EXISTS`, and re-creating the same view changes nothing.

`read_receipts_enabled` is not one of the allowlisted privacy flags in `openspec/project.md` (only `private_profile_opt_in` is), so its single writer needs no `@allow-privacy-write` marker. `hide_distance_opt_in` is in the same position.

### D10. Messages read before V51

Every existing participant row starts with `receipt_read_at = NULL`, so no message read before V51 ever shows a tick. Ticks begin the first time each reader opens the thread after V51, with their switch on. This keeps the promise those reads were made under.

The project is pre-launch, so production will start with V51 in place. On staging, ticks appear only after the synthetic accounts open their threads again.

### D11. Export, admin and docs

- **Export.** `chat_read_state.csv` gains a third column, the requester's own `receipt_read_at`. It records how far their reading was shown to the other person, so it is their personal data, and `docs/06` says the user's own read state is exported (`account-data-export` MODIFIED). The other person's two cursors are still never read. The switch is not exported, in line with the other privacy switches (`private_profile_opt_in`, `hide_distance_opt_in`).
- **The partner's read state.** It is still not exported. The `docs/06` row's reason is reworded, because the API now returns how far your own messages were read.
- **Admin.** Admin has no surface for this. The admin chat views are unaffected.

## Pattern Registry (docs/11)

| Concern | Pattern used |
|---|---|
| Backend layering | Routes → Service → JDBC Repository, the existing chat stack and the hide-distance pair. |
| Mobile data | ApiClient → Repository, copying `HideDistanceApiClient` / `HideDistanceRepository`. |
| State holder | Route-scoped `ViewModel` with one `uiState`; the thread's pinned `combine` is unchanged (D6). |
| Realtime | The registered realtime-consumer seam, extended with a second event kind (D6). `docs/11` is updated in the same PR; no second pattern. |
| Settings switch | The existing `SettingsViewModel` toggle with a re-tap guard, an optimistic value and rollback. |

## Risks / Trade-offs

- **Someone watching the open thread sees roughly when the other person read.** This is inherent in live receipts, and the operator chose live update. The stored time is never sent.
- **Send and mark-read can race.** A message's `created_at` is its send transaction's start. A message whose transaction began before a mark-read and committed after it can count as read. The unread count already behaves this way; the window is milliseconds.
- **The explicit view column list can drift from `users`.** The V51 test pins the list. The next `users` column that the view needs must be added the same way, and the V51 header says so.
- **A private channel only protects against forged events if Realtime refuses public joins.** The claim that a client cannot fake an event rests on the channels being private (V45). It already holds for `chat_message`. The project-level Realtime setting that allows public channel access is checked read-only on staging before V51 goes there (Preflight, human-required).
- **A first join that comes late is not reported.** The SDK fetches the realtime token while it connects, so a thread opened offline subscribes without failing: its first-page load fails, and the first join comes only once the network is back. No resync follows it, so the thread stays on its error state until the next manual reload. The same holds when the socket drops between the subscribe and the first join. `main` has the same gap; it sits with the handling of a failed token on an SDK connect (STG-52).
- **A channel the server closes stays silent.** In supabase-kt 3.6.0 a server `phx_close` removes the channel and the SDK does not rejoin it, and a channel error gives up after five join attempts. Neither fails the flow, so the thread falls back to REST without a resync or a resubscribe until it is reopened. Supabase closes a channel this way when its token expires (`realtime_channel.ex`, the token check), so an open thread is expected to stop receiving live events after about an hour: expected from the source, being measured on staging. `main` has the same gap; it goes to STG-52 with the late first join above.
- **A rejoin costs one first-page load.** Each drop and rejoin adds one REST load, the same as the reconnect loop's own resync. A flapping connection is bounded by the SDK's own reconnect delay (seconds), not by this code.
- **The thread now listens for two broadcast events on one channel.** If the SDK delivered only the first registered event, ticks would go stale until the next load. A test with both event kinds is in tasks (the `:infra:supabase-realtime` parse test plus the on-device check).

## Migration Plan

1. V51 is additive: two columns and the view rebuild.
2. The backend reads and writes the new columns.
3. The app reads `partner_read_through` when it is present. An app older than this change ignores the new field and the new event.
4. Rollback means reverting the backend and app. The columns can stay, because nothing else reads them.
5. Staging gets V51 only with the operator's yes.

## Open Questions

None. All product choices were settled on 2026-12-18, and D1 is a schema detail inside them.
