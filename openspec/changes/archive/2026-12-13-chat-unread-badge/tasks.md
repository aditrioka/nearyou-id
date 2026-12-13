## 1. Backend (design D1, D2)

- [x] 1.1 `ChatRepository`: add the `unread_count` projection (design D1) to `CONVERSATION_LIST_SELECT` (shared by `listMyConversations` + `findMyConversation`); `ConversationListRow.unreadCount: Int`; map the column
- [x] 1.2 `ChatRepository.markRead(conversationId, viewerId): Boolean` — the single `GREATEST(last_read_at, NOW())` UPDATE scoped to the caller's active row; true iff one row updated
- [x] 1.3 `ChatService.markRead` pass-through (no rate limiter, no block check, no emit/publish)
- [x] 1.4 `ChatRoutes`: `PATCH /api/v1/chat/{conversation_id}/read` → 204 / bodiless 404 / 400 `invalid_uuid` / 401; KDoc route list updated
- [x] 1.5 `ChatDtos`: `ConversationListItemDto.unreadCount` (`@SerialName("unread_count")`); `toListItemDto` maps it
- [x] 1.6 docs/05 § Direct Messaging: document the mark-read write + the unread-count projection and its block / shadow-ban / redaction rules
- [x] 1.7 docs/03: the Pesan list row's unread treatment (badge, 99+, time emphasis, clears on open)

## 2. Backend tests (database-tagged, one test per spec scenario)

- [x] 2.1 New `ChatUnreadRouteTest`: `unread_count` on the list (after last_read_at, NULL = all, own messages excluded both ways, redacted excluded, block A→B and B→A → 0 with row kept, shadow-banned partner → 0, shadow-banned caller still counts, cap 100, partner's read state has no effect + no `last_read_at` key in the body); a statement-counting `DataSource` proxy pins that `listMyConversations` issues ONE statement for a multi-row page
- [x] 2.2 Same spec: `GET /api/v1/conversations/{id}` carries the same `unread_count` as the list row
- [x] 2.3 Same spec: `PATCH …/read` → 204 + empty body + count 0 + no realtime publish and no notification emit (counting doubles); a later partner message counts again; idempotent + monotonic; only the caller's row written; allowed after a block; non-participant / left / unknown → 404 with no row changed; malformed → 400 `invalid_uuid`; unauthenticated → 401
- [x] 2.4 Same spec: mark-read with a Free caller past the daily send cap → 204 and the rate limiter never consulted (spy limiter)
- [x] 2.5 Same spec: an EXPLAIN of the list SELECT (seq scans off, rolled back) keeps the unread `created_at` bound in an index condition on `chat_messages_conv_idx`, never a filter on `last_read_at`, and never uses `chat_messages_sender_idx`

## 3. Mobile data layer (design D3)

- [x] 3.1 `ConversationsApiClient.ConversationListItemDto.unreadCount` (`@SerialName("unread_count")`, default 0)
- [x] 3.2 `ChatMessagesApiClient.markRead(conversationId): Int?` — `PATCH /api/v1/chat/{id}/read`, returns the status (null = transport failure; no body read or logged)
- [x] 3.3 `ChatFlow.markRead` + `ChatRepository.markRead` (204 = true; else a status-only diagnostic log, -1 = transport); `FakeChatFlow` records calls

## 4. Mobile UI (design D3–D5)

- [x] 4.1 `ChatThreadViewModel`: conflated `markRead` after each `Loaded` history resync and each partner realtime inbound; network leg under `withContext(NonCancellable)`
- [x] 4.2 `ConversationRow.unreadCount` + projection; `ConversationListViewModel.onThreadOpened` (edits `_outcome`; a read in flight at the tap keeps the row zeroed) + `onResumed` (first skipped, silent reload); one page-1 read at a time
- [x] 4.3 `ConversationListScreen`: `LifecycleEventEffect(ON_RESUME)` → `onResumed`; row tap → `onThreadOpened` then `onOpenThread`
- [x] 4.4 `ConversationRowItem`: trailing column (time + M3 `Badge`, primary / onPrimary, 6dp gap), unread time primary + bold, "99+" over 99, a11y content description; strings `chat_unread_overflow` + `chat_unread_count_a11y` + `chat_unread_count_overflow_a11y` in `:shared:resources`
- [x] 4.5 `mobile-ui-foundation` checklist pass on the row (tokens, strings, a11y, touch target unchanged, light + dark)

## 5. Mobile tests

- [x] 5.1 `ConversationsApiClientTest`: `unread_count` parsed; absent → 0
- [x] 5.2 `ChatMessagesApiClientTest`: mark-read request shape (PATCH, path, no body); 204 → true; 404 / 500 / transport → false
- [x] 5.3 `ChatThreadViewModelTest`: mark on successful initial load; none on failed load; mark on partner inbound; none on own echo; burst conflates to one trailing call; none on an older page; marks on pull-to-refresh + resubscribe resync; an in-flight mark completes after the VM is cleared
- [x] 5.4 `ConversationListUiStateTest`: row carries `unreadCount`, no UUID property
- [x] 5.5 `ConversationListViewModelTest`: `onThreadOpened` zeroes one row only; first `onResumed` no refetch; second `onResumed` refetches with `isRefreshing` never true and no `Loading`; a failed re-read keeps the list; an in-flight re-read absorbs a resume and a pull; a read in flight at the tap keeps the row cleared
- [x] 5.6 `ConversationListScreenTest`: badge "3" + a11y description + primary bold time on an unread row; no badge and an onSurfaceVariant non-bold time at 0; "99+" + the overflow description at 100; row tap fires `onOpenThread` and clears the badge; `ON_RESUME` re-read skipping the first resume (LifecycleRegistry)

## 6. Gates + verification

- [x] 6.1 `./gradlew ktlintCheck :mobile:app:ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test :mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest` green (orchestrator Gradle turn, `--no-daemon`)
- [x] 6.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` green locally
- [x] 6.3 Local E2E (slot A: Ktor 8181 / PG 54331 / Redis 63791): a second user sends messages via the API, the badge shows the count, opening the thread clears it and the list re-reads on back from the thread (the Nav3 back path has no unit test; this E2E is its check); the unread time reads primary + bold and a read row's time stays onSurfaceVariant (light + dark); SEBELUM/SESUDAH evidence, never committed
- [x] 6.4 Staging check (branch deploy, operator's signed-in account): same flow; staging writes only with operator approval via the orchestrator
- [x] 6.5 Review: four lenses (general / security-and-invariant / OpenSpec / test-coverage), one sub-agent at a time (account-wide cap shared by parallel sessions); findings tallied in the PR body
- [x] 6.6 Archive: sync the deltas; refresh the `mobile-chat` Purpose line (drop "with no backend change"; name the list badge and the thread's mark-read) and the `chat-conversations` Purpose line (add the unread count and mark-read)
