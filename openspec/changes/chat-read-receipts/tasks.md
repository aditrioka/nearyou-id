## 1. Migration V51 (design D1, D9, D10)

- [ ] 1.1 Read the `visible_users` column list from `information_schema.columns` on a fresh database migrated to V50, and write it into `V51__chat_read_receipts.sql`. The migration adds `users.read_receipts_enabled BOOLEAN NOT NULL DEFAULT TRUE` and `conversation_participants.receipt_read_at TIMESTAMPTZ` (both `IF NOT EXISTS`) and re-creates `visible_users` with the explicit list plus `read_receipts_enabled`. The header explains: why the list is written out (V42's `banned_at` / `ban_origin`), that the next view column must be added the same way, that existing reads show no tick, that nothing is backfilled, and that the migration can be re-applied.
- [ ] 1.2 `MigrationV51SmokeTest` (database), following `MigrationV42SmokeTest`:
  - "Existing rows read the defaults": in a rolled-back transaction, put back the V50 shape (drop the view, drop the two columns, re-create the V50 view), insert a user and a participant row, run the V51 file, then read `TRUE` and `NULL`;
  - "The view gains exactly the switch": pins the V50 list plus `read_receipts_enabled`, and no `banned_at` / `ban_origin`;
  - "The view still hides shadow-banned and deleted users";
  - "Re-applying V51 changes nothing": re-run the file as the migrator in a rolled-back transaction; `pg_get_viewdef('visible_users')` and `main_app`'s SELECT grant on the view are unchanged.
- [ ] 1.3 Confirm that the supabase-parity migrate job and the existing `visible_users` / V25 tests and `MigrationV47SmokeTest` (the `main_app` grants) pass unchanged.
- [ ] 1.4 `chat-conversations` § Conversation schema: "receipt_read_at exists post-V51"; the existing schema scenarios (V15 through V38) pass unchanged: "Schema applies cleanly via Flyway", "V15 installs realtime RLS policy with corrected definition", "Empty-message CHECK rejects fully empty INSERT", "Empty-message CHECK accepts snapshot-only row", "Redaction atomicity CHECK rejects half-set state", "Redaction atomicity CHECK accepts redaction with NULL reason", "Slot CHECK rejects out-of-range values", "Slot partial unique blocks a third active participant", "redacted_by FK exists post-V16 and is validated", "redacted_by deferred-comment text removed post-V16", "embedded_post_edit_id FK is live and validated post-V37", "embedded_post_edit_id deferred-comment text removed post-V37", "embedded-snapshot size CHECK rejects an oversized snapshot", "redacted_by FK rejects INSERT with bogus admin_id", "embedded_post_author_id FK is live post-V38".

## 2. Backend: the switch (spec `chat-read-receipts` § GET and PATCH)

- [ ] 2.1 `ReadReceiptsRepository` (get, update; single-statement `UPDATE` on the principal's row) and `ReadReceiptsRoutes`, copying `HideDistanceRoutes`: 4096-byte body cap, `400` on a bad body, no rate limit. Register them in `Application.kt` next to the hide-distance pair.
- [ ] 2.2 `ReadReceiptsRoutesTest` (database), one test per scenario: "Turning receipts off and on persists", "GET returns the stored switch", "A Free user may change the switch", "Unauthenticated calls are rejected" (both routes), "A malformed body is rejected" (all three bodies), "An oversized body is rejected" (copying `HideDistanceRoutesTest`'s 413 case), "The switch routes are not rate-limited", "The write targets only the caller" (a second user's row is unchanged).

## 3. Backend: the receipt on the message list (design D2, D3)

- [ ] 3.1 `ChatRepository`: the `partner_read_through` query in the canonical shape of design D2. It reads the caller's own `users` switch, the other active participant, `visible_users` for the partner's switch, the two-way `user_blocks` NOT EXISTS, and the backward scan over `chat_messages_conv_idx` bounded by `partner.receipt_read_at`. The own-row `users` read carries the same annotation as `HideDistanceRepository.SQL_SELECT`; add no new lint allowlist entry. An EXPLAIN test, following `ChatUnreadRouteTest`'s, pins that the query never plans a sequential scan of `chat_messages`. `MessageListResponse.partnerReadThrough` (`partner_read_through`) is omitted when null and formatted with the same serializer as a row's `created_at`.
- [ ] 3.2 `ChatReadReceiptsRouteTest` (database), one test per scenario in `chat-read-receipts` § "The message list carries how far your own messages were read, and nothing more":
  - "Both switches on returns the newest read own message"
  - "Either switch off removes the value in both directions"
  - "Turning the switch back on shows the cursor again"
  - "A shadow-banned partner gives no receipt"
  - "A deleted partner gives no receipt"
  - "A partner who left gives no receipt"
  - "A block hides the receipt in both directions" (both directions)
  - "After an unblock the ticks earned before the block come back"
  - "A shadow-banned reader's reads show after the ban is lifted"
  - "A shadow-banned caller still sees the partner's receipts"
  - "No read own message means no value" (all three variants)
  - "Every page carries the same value"
  - "The partner's cursors never leave the server" (checks the message list, the conversation list, the by-id read, the send response, and both broadcast payloads)

  Also `chat-conversations` § List-messages: "The list carries the partner read-through when receipts apply" and "The list omits the field when no receipt applies".
- [ ] 3.3 The existing list-messages tests (`ChatFoundationRouteTest` and the others) pass unchanged: "Active participant sees ordered messages", "Non-participant rejected", "Left-participant rejected", "Unknown conversation id rejected", "Redacted message returns NULL content + redacted_at", "Cursor pagination by (created_at, id)", "Hard cap on page size", "Shadow-banned sender's messages hidden from non-banned viewer", "Shadow-banned sender sees their own messages", "Block added after conversation creation does not hide history", "Cursor boundary at tied created_at", "Malformed cursor returns 400", "Malformed UUID path parameter returns 400", "Unauthenticated call rejected".

## 4. Backend: mark-read, the shared cursor and the publish (design D4, D5)

- [ ] 4.1 `ChatRealtimeClient.publishReadReceipt` and `ReadReceiptBroadcast` in `:core:domain`. Implement them in `SupabaseBroadcastChatClient`: event `read_receipt`, the three-key payload, the shared retry loop, private topic. The interface method has no default body, so every implementer must handle receipts. Update all nine implementers: `NoopChatRealtimeClient` (main source), `FakeChatRealtimeClient` (move it out of `ChatRealtimeBroadcastTest`, where it is private, so the mark-read tests can share it; it records receipt calls and can return a Failure or throw), `FakeChatRealtimeClientNotif`, `FakeEmbedRealtimeClient`, `RecordingRealtimeClient` (`ChatModerationIntegrationTest`), and the four anonymous objects in `ChatRealtimeBroadcastSpanPairingTest`.
- [ ] 4.2 `ChatRepository.markRead`, in one transaction, in the canonical shape of design D4:
  - lock the caller's row and read the old `receipt_read_at`;
  - one UPDATE moving `last_read_at` and, only while the reader's switch is on and no block exists either way, `receipt_read_at`;
  - only when the cursor moved: read the other participant's state (active, in `visible_users`, switch on, no block) and compute the partner-facing value from the old and new cursor.

  Do not use `RETURNING OLD`. Zero rows still gives `404`. Rewrite the KDoc's "no fan-out" note: the call can now publish, and the extra work runs only when the cursor moved.
- [ ] 4.3 `ChatService` / `ChatRoutes`: publish after the commit only under the conditions of `chat-conversations` § Mark-read (value moved and non-null, no block, partner active and in `visible_users` with the switch on, caller not shadow-banned from the principal). Wrap it in `withSpan("chat.realtime.publish", …)` with `supabase.realtime.channel`, `conversation_id` and `realtime.event = "read_receipt"`, the failure span event, and the WARN line `chat_read_receipt_publish_failed`. Keep the `204` on any publish outcome.
- [ ] 4.4 `ChatMarkReadReceiptTest` (database), one test per scenario:
  - `chat-read-receipts` § shared cursor: "Reads made while the switch is off never show later", "A reader with the switch on moves the shared cursor", "A block stops the cursor in either direction" (both directions), "After an unblock the next read moves the cursor again", "Reads before V51 show no tick" (seed `last_read_at` with `receipt_read_at` NULL).
  - `chat-conversations` § Mark-read: "Reading a new partner message publishes once" (with the after-commit check of `ChatRealtimeBroadcastTest`: a separate connection already sees the new `receipt_read_at` when `publishReadReceipt` is called), "The publish check refuses a blocked pair on its own" (a repository test that calls the publish-target query with explicit old and new cursors, each block direction), "No publish when the partner has sent nothing", "A switch flip with no new message publishes nothing", "The published value matches the next message list", "A mark that moves nothing publishes nothing", "No publish when the partner has receipts off", "No publish and no shared move when the reader has receipts off", "No publish for a shadow-banned reader", "No publish when the partner is shadow-banned or deleted" (both cases), "No publish when the partner has left", "A failed publish keeps the 204 and the write" (Failure and thrown exception; captures the WARN line), and the amended "Only the caller's row is written", "Marking read is allowed after a block", "Non-participant, left participant and unknown id all get 404". Those three already live in `ChatUnreadRouteTest` with the no-op double: amend them there with the recording double instead of copying them.
  - § rate limit: "Many marks publish at most once per new partner message", plus the existing "Mark-read unaffected by the daily chat send cap" (re-run `ChatUnreadRouteTest` and `ChatSendRateLimitTest`). The existing `chat-unread-badge` mark-read tests pass unchanged: "Marking read zeroes the caller's unread count", "A partner message after the mark counts again", "Marking read is idempotent and monotonic", "Malformed id and unauthenticated calls are rejected".
  - `chat-read-receipts` § no push: "A receipt creates no notification" (no `notifications` row; the recording FCM double sees nothing).
- [ ] 4.5 `SupabaseBroadcastChatClientTest` (unit, MockEngine): "Read-receipt event goes to the conversation channel", "Read-receipt payload has exactly three keys", "Read-receipt publish retries like a message publish". Route test: "A failed read-receipt publish logs WARN and keeps the 204". Span test (span recorder, following `ChatRealtimeBroadcastSpanPairingTest`): "The read-receipt publish span follows the Realtime publish rules", plus the thrown-exception and success cases.
- [ ] 4.6 `chat-realtime-broadcast` § Privileged publish path: no caller scan exists yet, so add one over `backend/ktor/src/main` for "Only the send and mark-read routes invoke publish" (`.publish(` only in the send handler, `.publishReadReceipt(` only in mark-read). It replaces the base scenario "Only the chat send route invokes publish in this change". The "Future caller without participant check fails review" scenario is a review rule with no test, as before.
- [ ] 4.7 `ChatRealtimeClient` interface scenarios: add a placement test for "Interface lives in :core:domain" (no such test exists yet): `ChatRealtimeClient`, `ReadReceiptBroadcast` and `PublishResult` are under `core/domain/src/main` and import no vendor package. "Vendor SDK isolation enforced" passes unchanged.
- [ ] 4.8 Export: `DataExportArchiveService` writes `chat_read_state.csv` as `conversation_id,last_read_at,receipt_read_at` (the gather query adds the requester's own `receipt_read_at`), and the archive README explains the new column. Tests: the new "The shared read cursor is exported as the requester's own, and the switch is not", and the amended "Own read state is exported, and a conversation never marked read is empty", "The other person's read state is absent" and "A hidden or deleted partner, or leaving, does not drop the requester's row".

## 5. Mobile: realtime seam (design D6)

- [ ] 5.1 `:infra:supabase-realtime`:
  - `ChatRealtimeEvent` sealed interface; `ChatMessageInbound` implements it; new `ReadReceiptInbound`;
  - `subscribe` returns `Flow<ChatRealtimeEvent>`;
  - `SupabaseChatRealtimeSubscriber` merges `broadcastFlow` for `chat_message` and `read_receipt` on the one channel;
  - an unparseable receipt is dropped with a value-free log line.
- [ ] 5.2 Extract the per-event decode and the merge into a pure function over two raw payload flows; `SupabaseChatRealtimeSubscriber` feeds it the two `broadcastFlow`s of its one channel. Tests with `flowOf` (`:infra:supabase-realtime` commonTest, run on Android and iOS): "Both event kinds arrive on one subscription" and "A malformed read-receipt payload is dropped". The single channel join is checked on the device (9.3). The existing seam scenarios pass unchanged: "Interface source file has no vendor import", "Inbound model surfaces embedded fields and omits redaction-reason", "Embedded snapshot decodes to a vendor-free model".
- [ ] 5.3 `ChatThreadViewModel` collects `ChatRealtimeEvent`: messages go through the existing merge unchanged, and receipts go through § "Read-receipt events move the ticks while the thread is open". Update fakes (`FakeChatRealtimeSubscriber`) to emit both kinds.
- [ ] 5.4 Mark read only while shown (`mobile-chat` § "An open thread marks the conversation read"): `ChatThreadScreen` forwards `ON_RESUME` / `ON_PAUSE` with `LifecycleEventEffect` and reports leaving composition (`DisposableEffect`); the ViewModel keeps a shown flag and one pending flag, and sends the pending mark-read on the next resume. A trigger while hidden never becomes the trailing call of an in-flight one, and a receipt event sets no pending flag. "The screen forwards its lifecycle" is a Robolectric test with a `LifecycleRegistry`, following `ConversationListScreenTest`, covering pause, resume, leaving composition and coming back. ViewModel tests, including the two hidden-state cases above: "A partner message while the app is in the background waits for the return", "A partner message while another screen is on top is not marked read", "A resume with nothing pending marks nothing", "The screen forwards its lifecycle", and the amended "A successful initial load marks the thread read" (load-then-resume and resume-then-load). The other existing scenarios pass with a resumed screen: "Mark-read request shape", "A failed load does not mark read", "A partner realtime message on an open thread marks it read", "The viewer's own echo does not mark read", "A burst of partner messages conflates". Existing ViewModel tests that need a resume added: `partnerMessageBeforeTheViewerIdResolvesStillMarksRead`, `olderPageLoadDoesNotMarkRead`, `pullToRefreshAndResubscribeResyncsMarkReadAgain`, `markReadInFlightCompletesAfterTheThreadIsLeft`.

## 6. Mobile: the tick (design D7)

- [ ] 6.1 `ChatMessagesApiClient` DTO gains `partner_read_through` (default null); `ChatFlow` / `ChatRepository` pass it with the first page. `ChatMessagesApiClientTest`: the field present and absent, with a microsecond value that compares equal to a row's `created_at`.
- [ ] 6.2 `ChatThreadViewModel`: `partnerReadThrough` cleared by a Loaded first page without the field (unless a receipt event was applied after that load's request started), raised (never lowered) by a first page with it and by partner events, untouched by older pages; the pure fold sets `ChatMessageRow.isRead` (own, server-confirmed, `createdAt <= value`).
- [ ] 6.3 `ic_done_all` vector drawable in `:shared:resources` (Material Symbols); string `chat_message_read` = "Dibaca". `MessageBubble` draws the icon after the time label, at the time label's size and color, with sizes from `dev/scripts/mockup-measure.sh` on frame 5.
- [ ] 6.4 Tests:
  - fold unit test (commonTest): "The fold is pure and tested", with a row exactly at the value, two rows with the same `createdAt`, a redacted own row (ticked), and an own row confirmed after a receipt arrived (ticked once confirmed);
  - ViewModel tests: "No field means no ticks", "A resync without the field clears the ticks", "A refresh does not take back a newer live tick", "A refresh without the field does not clear a tick that arrived during it", "An older page keeps the value", "A pending or failed own message never shows the tick", "A partner read event ticks a message live", "The viewer's own event is ignored", "An event before the viewer id resolves is ignored", "An older event does not untick";
  - `ChatThreadScreenTest` (Robolectric): "Own messages up to the read-through show the tick" (icon node with the "Dibaca" description on M1 only).
- [ ] 6.5 Any new Robolectric `*ScreenTest` class is added to the Release-variant exclude list in `mobile/app/build.gradle.kts`.

## 7. Mobile: Settings row (design D8)

- [ ] 7.1 `readreceipts/ReadReceiptsApiClient` + `ReadReceiptsRepository`, copying the hide-distance pair, registered in `MobileModule`. `ReadReceiptsApiClientTest` follows `HideDistanceApiClientTest`. `DataExportFlowIosTest` builds `SettingsScreen` with its own Koin module, so give it a `ReadReceiptsRepository` stub too (otherwise it fails at run time on iOS only).
- [ ] 7.2 `SettingsViewModel`: seed (disabled until a successful read), toggle with a re-tap guard, optimistic value, rollback, and an error event. `SettingsScreen`: the PRIVASI row after the chat-preview row, with icon `ic_done_all` and strings `settings_row_read_receipts`, `settings_row_read_receipts_sub` and `settings_read_receipts_error` ("Gagal memperbarui pengaturan. Coba lagi.", the same text as `settings_hide_distance_error` and `settings_private_profile_error`).
- [ ] 7.3 Tests, one per scenario: "The row seeds from the server", "Turning receipts off issues one PATCH", "A failed write reverts and shows the error", "A failed seed leaves the switch disabled", "A Free caller can change it", "A second tap during the write is ignored", plus turning the switch on from off, and re-opening Settings after a failed seed reads again. The existing Settings tests pass with the new row (update any test that counts PRIVASI rows): "A deferred row surfaces "Segera hadir" and writes nothing", "Backed rows navigate to their wired destinations", "Premium caller toggling "Sembunyikan jarak" issues the PATCH", "Premium caller toggling "Profil privat" issues the PATCH", "Free caller sees the upsell on "Profil privat" and issues no write", "A failed "Profil privat" toggle reverts and surfaces an error", "Free caller sees the upsell and issues no write", "A failed toggle reverts and surfaces an error", "The "Ganti username" row pushes UsernameCustomizationRoute outside the cooldown", "The "Ganti username" row is disabled during the proactive cooldown", "Toggling the chat-preview row persists locally and issues no network request", "The chat-preview row seeds from the stored preference", "A buyer in the lag window gets the activating notice on the Premium toggles", "The "Edit profil" row pushes EditProfileRoute", "The "Pertanyaan umum" row pushes FaqRoute".

## 8. Docs and mockup

- [ ] 8.1 `docs/03`:
  - replace "There are no read receipts…" in § Chat List Unread Badge with a pointer;
  - add a § "Chat Read Receipts" section covering the double tick, no single tick, the both-ways switch, what a block, a masked or departed partner and reads before the change do, live update, and the Settings copy.
- [ ] 8.2 `docs/02` § 5 Spec: a read-receipts bullet.
- [ ] 8.3 `docs/05`:
  - the `users` and `conversation_participants` schemas gain the two columns;
  - § Unread Count + Mark-Read loses "there are no read receipts" and gains the shared cursor and the publish;
  - the message-list response gains `partner_read_through`, with the canonical SQL;
  - the realtime section gains the `read_receipt` event.
- [ ] 8.4 `docs/06`: reword the export row "Chat read state of the other participant", since the chat API now returns only how far your own messages were read, when both switches are on. Add a line on the switch under the privacy controls.
- [ ] 8.5 `docs/11` § Pattern Registry, realtime-consumer seam: the subscriber returns `Flow<ChatRealtimeEvent>` with message and read-receipt events, and read receipts are now built on it.
- [ ] 8.6 Mockup board: frame 5 tags the `done_all` ticks as shipped; frame 16 draws the "Tanda dibaca" row in PRIVASI with the strings.xml copy and notes it in the frame text.
- [ ] 8.7 Also fixed: the `docs/04` code block that shows `ChatRealtimeClient` with `subscribe` / `unsubscribe` does not match the shipped interface. It becomes `publish` plus `publishReadReceipt`.

## 9. Gates and verification

- [ ] 9.1 `./gradlew ktlintCheck :mobile:app:ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test :core:domain:test :infra:supabase:test :infra:supabase-realtime:testDebugUnitTest :mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest :mobile:app:testStagingDebugUnitTest :mobile:app:compileProductionReleaseKotlinAndroid --continue` on fresh containers (`docs/13` § 5).
- [ ] 9.2 `./gradlew :mobile:app:iosSimulatorArm64Test :infra:supabase-realtime:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` (docs/13: mobile `:infra` changes run their iOS tests).
- [ ] 9.3 Local end-to-end against a `main` build and this branch, on the Android emulator and the iOS simulator (the STG-9 brief asks for both platforms, which overrides the Android-only default of 2026-12-06), with two seeded accounts and the partner driven by API calls:
  - message and receipt events both arrive over one channel join (the realtime log shows one join);
  - a tick appears live when the partner opens the thread;
  - turning the switch off in Settings, on either side, removes the ticks on the next load;
  - a block hides them on both sides, and an unblock brings back the earlier ones;
  - a partner message that arrives while the app is in the background gets no tick until the thread is shown again, on both platforms (iOS forwards `ON_PAUSE` when the app goes to the background);
  - the Settings row seeds and saves.
- [ ] 9.4 Before/after evidence next to mockup frames 5 and 16 (`evidence/stg9-chat-frames/`), never committed.
- [ ] 9.5 Archive: sync the deltas, ground the new `chat-read-receipts` Purpose, extend the touched Purposes, and run the TBD-Purpose grep.
- [ ] 9.6 Staging: no branch deploy. Before the operator applies V51, compare staging's `visible_users` columns (read-only, `information_schema.columns`) with the V51 list, and check read-only that Realtime does not allow public channel access. V51 reaches staging only with the operator's own yes, and the hub checks the ticks on staging after the merge.
