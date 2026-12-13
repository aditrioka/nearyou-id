## 1. Backend (design D1, D2)

- [ ] 1.1 `ChatRepository`: add the `unread_count` projection (design D1) to `CONVERSATION_LIST_SELECT` (shared by `listMyConversations` + `findMyConversation`); `ConversationListRow.unreadCount: Int`; map the column
- [ ] 1.2 `ChatRepository.markRead(conversationId, viewerId): Boolean` — the single `GREATEST(last_read_at, NOW())` UPDATE scoped to the caller's active row; true iff one row updated
- [ ] 1.3 `ChatService.markRead` pass-through (no rate limiter, no block check, no emit/publish)
- [ ] 1.4 `ChatRoutes`: `PATCH /api/v1/chat/{conversation_id}/read` → 204 / bodiless 404 / 400 `invalid_uuid` / 401; KDoc route list updated
- [ ] 1.5 `ChatDtos`: `ConversationListItemDto.unreadCount` (`@SerialName("unread_count")`); `toListItemDto` maps it
- [ ] 1.6 docs/05 § Direct Messaging: document the mark-read write + the unread-count projection and its block / shadow-ban / redaction rules
- [ ] 1.7 docs/03: the Pesan list row's unread treatment (badge, 99+, time emphasis, clears on open)

## 2. Backend tests (database-tagged, one test per spec scenario)

- [ ] 2.1 New `ChatUnreadRouteTest`: `unread_count` on the list (after last_read_at, NULL = all, own messages excluded both ways, redacted excluded, block A→B and B→A → 0 with row kept, shadow-banned partner → 0, shadow-banned caller still counts, cap 100, partner's read state has no effect + no `last_read_at` key in the body); a statement-counting `DataSource` proxy pins that `listMyConversations` issues ONE statement for a multi-row page
- [ ] 2.2 Same spec: `GET /api/v1/conversations/{id}` carries the same `unread_count` as the list row
- [ ] 2.3 Same spec: `PATCH …/read` → 204 + empty body + count 0; a later partner message counts again; idempotent + monotonic; only the caller's row written; allowed after a block; non-participant / left / unknown → 404 with no row changed; malformed → 400 `invalid_uuid`; unauthenticated → 401
- [ ] 2.4 Same spec: mark-read with a Free caller past the daily send cap → 204 and the rate limiter never consulted (spy limiter)

## 3. Mobile data layer (design D3)

- [ ] 3.1 `ConversationsApiClient.ConversationListItemDto.unreadCount` (`@SerialName("unread_count")`, default 0)
- [ ] 3.2 `ChatMessagesApiClient.markRead(conversationId): Boolean` — `PATCH /api/v1/chat/{id}/read`, 204 = true, anything else / transport = false (no body logging)
- [ ] 3.3 `ChatFlow.markRead` + `ChatRepository.markRead` (status-only diagnostic log on failure); `FakeChatFlow` records calls

## 4. Mobile UI (design D3–D5)

- [ ] 4.1 `ChatThreadViewModel`: conflated `markRead` after each `Loaded` history resync and each partner realtime inbound; network leg under `withContext(NonCancellable)`
- [ ] 4.2 `ConversationRow.unreadCount` + projection; `ConversationListViewModel.onThreadOpened` (edits `_outcome`) + `onResumed` (first skipped, silent reload, in-flight guard)
- [ ] 4.3 `ConversationListScreen`: `LifecycleEventEffect(ON_RESUME)` → `onResumed`; row tap → `onThreadOpened` then `onOpenThread`
- [ ] 4.4 `ConversationRowItem`: trailing column (time + M3 `Badge`, primary / onPrimary, 6dp gap), unread time primary + bold, "99+" over 99, a11y content description; strings `chat_unread_overflow` + `chat_unread_count_a11y` in `:shared:resources`
- [ ] 4.5 `mobile-ui-foundation` checklist pass on the row (tokens, strings, a11y, touch target unchanged, light + dark)

## 5. Mobile tests

- [ ] 5.1 `ConversationsApiClientTest`: `unread_count` parsed; absent → 0
- [ ] 5.2 `ChatMessagesApiClientTest`: mark-read request shape (PATCH, path, no body); 204 → true; 404 / 500 / transport → false
- [ ] 5.3 `ChatThreadViewModelTest`: mark on successful initial load; none on failed load; mark on partner inbound; none on own echo; burst conflates to one trailing call
- [ ] 5.4 `ConversationListUiStateTest`: row carries `unreadCount`, no UUID property
- [ ] 5.5 `ConversationListViewModelTest`: `onThreadOpened` zeroes one row only; first `onResumed` no refetch; second `onResumed` refetches with `isRefreshing` never true and no `Loading`
- [ ] 5.6 `ConversationListScreenTest`: badge "3" + a11y description on an unread row; no badge at 0; "99+" at 100; row tap fires `onOpenThread` and clears the badge

## 6. Gates + verification

- [ ] 6.1 `./gradlew ktlintCheck :mobile:app:ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test :mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest` green (orchestrator Gradle turn, `--no-daemon`)
- [ ] 6.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` green locally
- [ ] 6.3 Local E2E (slot A: Ktor 8181 / PG 54331 / Redis 63791): a second user sends messages via the API, the badge shows the count, opening the thread clears it; SEBELUM/SESUDAH evidence, never committed
- [ ] 6.4 Staging check (branch deploy, operator's signed-in account): same flow; staging writes only with operator approval via the orchestrator
- [ ] 6.5 Review: four lenses (general / security-and-invariant / OpenSpec / test-coverage) as two waves of two sub-agents; findings tallied in the PR body
- [ ] 6.6 Archive: sync the deltas; refresh the `mobile-chat` Purpose line (it says "with no backend change"; the list now carries the unread badge)
