## 1. Backend (design D1–D5)

- [x] 1.1 `ChatRepository`: add `viewer_id` to `CONVERSATION_LIST_SELECT`; wrap the list and by-id queries in the lateral last-message read (design D1) inside one function carrying `// @allow-no-block-exclusion: chat-history-readable-after-block`; `ConversationListRow.lastMessage: LastMessagePreview?`; map the columns; update the SELECT's KDoc (the "a preview needs its own predicate" warning)
- [x] 1.2 `ChatRepository.listMyConversations(viewerId, cursor, limit, query)`: the empty-conversation rule (D5), the literal, case-insensitive name filter on `visible_users` (D4), each WHERE clause parenthesised so the keyset `OR` cannot widen them
- [x] 1.3 `ChatRoutes`: parse and normalise `q` (drop U+0000, trim, max 60 characters → `400 invalid_request`, NFKC, one leading `@`, blank = none); pass it on; KDoc route list
- [x] 1.4 `ChatService.listMyConversations` pass-through; `ChatDtos`: `LastMessageDto` + `ConversationListItemDto.lastMessage` (absent when null); `toListItemDto` maps it
- [x] 1.5 docs/05 § Direct Messaging: the last-message read, the search filter and the empty-conversation rule

## 2. Backend tests (database-tagged, one test per spec scenario)

- [x] 2.1 New `ChatListPreviewSearchRouteTest`, preview: partner and own newest message; same-timestamp order equals the thread's; 100-character cut with an emoji at the boundary; redacted (no text, no reason in the body); shared post without text (no snapshot in the body); shadow-banned partner's newest skipped; hidden-only conversation listed without the key; shadow-banned caller sees own; block A→B and B→A keep the preview with `unread_count` 0; empty conversation without the key
- [x] 2.2 Same spec: by-id equals the list's `last_message`; by-id on an empty conversation works for the other participant
- [x] 2.3 Same spec: one statement per page (counting `DataSource`); EXPLAIN pins `chat_messages_conv_idx` with the conversation id in the index condition and the preview read above the LIMIT
- [x] 2.4 Same spec, empty conversations: creator only; listed for the other participant after the first send through the route; paging over a mix
- [x] 2.5 Same spec, search: display name part; username, case and `@`; literal `_`, `%` and `\`, also as full-width input (NFKC first); hidden partner by real name and by placeholder text; other people's conversation; message text; blocked partner; blank forms; 61 characters → 400; NUL; paging with a cursor
- [x] 2.6 Existing chat list tests that rely on an empty conversation being listed for both sides: adjust only those whose rule changed, and say which in the PR body

## 3. Mobile data layer

- [x] 3.1 `ConversationsApiClient`: `LastMessageDto`, `ConversationListItemDto.lastMessage = null`; `getConversations(query, cursor)`
- [x] 3.2 `HttpClientFactory`: mask the value of `q` in the debug request log; case in `HttpClientCoordinateMaskTest` (the value is gone and `q=***` is there)
- [x] 3.3 `ConversationsFlow.loadPage(query, cursor)` replaces `loadFirstPage()`; repository and fakes follow

## 4. Mobile UI (design D3, D6–D9)

- [x] 4.1 `ConversationRow` preview projection (redacted / text / shared post, own flag, whitespace collapsed, time from the preview message); `conversationListUiState(outcome, isInitialLoad, query)` with `NoMatches(query)`
- [x] 4.2 `ConversationListViewModel`: search text flow, debounce, supersede, active query, `LoadMoreController`, a silent re-read that covers every loaded row
- [x] 4.3 `ui/components/SearchField.kt` extracted from `SearchScreen` (its look and test tags unchanged) and used by both screens
- [x] 4.4 `ConversationListScreen`: search field, preview line, footer, free space under the last row, `PinToTopOnPrepend`, new-message button (`ic_edit_square`)
- [x] 4.5 `ConversationPickerViewModel` / `Screen`: load-more and footer
- [x] 4.6 `NewMessageRoute` (NavKeys, `navSavedStateConfiguration`, `appEntryProvider`), `NewMessageViewModel`, `NewMessageScreen`; `TimelineChatMessage` copy mapping shared instead of copied
- [x] 4.7 Strings: `chat_preview_own`, `chat_list_search_hint`, `chat_list_no_matches`, `chat_new_message`, `chat_new_message_empty`
- [ ] 4.8 `mobile-ui-foundation` checklist pass (tokens, strings, 48 dp targets, content descriptions, large font, light and dark)
- [x] 4.9 docs/11 § 2.3: the paged case of the silent re-read (skip, or cover every loaded row). docs/02 § 5: filtering one's own conversations by person is free. `chat_list_empty` names the new-message button
- [x] 4.10 docs/03: the Pesan list section (preview, search, paging, new message, empty conversation) and the frame-2 status tags in `dev/mockups/nearyou-screens-mockup.html`

## 5. Mobile tests

- [x] 5.1 `ConversationsApiClientTest`: `last_message` parsed and absent; first-page request without `q` and `cursor`; `q` and `cursor` sent when given
- [x] 5.2 `ConversationListUiStateTest`: every preview case, whitespace, time source, `NoMatches` against `Empty`, no UUID on the row
- [x] 5.3 `ConversationListViewModelTest`: one request after typing; search action; clear; superseded result; search during a silent re-read and during a pull (one indicator); typed and deleted within the wait; whitespace; re-read, refresh and load-more keep the query; append, end, failure and retry; refresh resets; silent re-read covers appended pages, refreshes a later row, keeps the list when a later page fails, re-issues a load-more in flight, takes the fresh cursor when every page was loaded, covers a load-more that lands meanwhile, keeps a tapped later-page row cleared; a search drops a load-more and its footer; a resume during a search is absorbed; 60-character cap; de-duplication; silent whole-list replace; the existing badge and resume scenarios
- [x] 5.4 `ConversationListScreenTest`: second line for each case with colour and weight; handle without time; masked row; search field and no-match copy; footer retry; new-message button with its description; a row moved to the top is visible (a list longer than the screen, unclipped positions); the last row ends above the button; existing tests that read the old empty copy or the old time source follow
- [x] 5.5 `ConversationPickerViewModelTest` + `ConversationPickerScreenTest`: further page appended and pickable; failed page keeps rows
- [x] 5.6 `NewMessageViewModelTest` + `NewMessageScreenTest` (release-variant exclude in `mobile/app/build.gradle.kts`): list, empty, error and retry, missing own id, load-more, not-found, pull-to-refresh, each create-or-return outcome, double tap, no user id on screen
- [x] 5.7 Navigation test under the real `appEntryProvider`: button → `NewMessageRoute`; pick → thread above the list. `NewMessageRoute` and `ConversationListRoute` round trip in commonTest `NavKeySerializationTest`. `PinToTopOnPrependSourceGuardTest` covers the conversation list
- [x] 5.8 `SearchScreenTest` stays green with the extracted field
- [x] 5.9 `iosTest`: one flow test each for the conversation list (preview, search) and "Pesan baru" (pick) on `startFlowTestKoin`

## 6. Gates and verification

- [x] 6.1 `./gradlew ktlintCheck :mobile:app:ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test :mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest :mobile:app:testStagingDebugUnitTest` on fresh containers (PG 54314, Redis 63814), `--no-daemon`, in the hub's Gradle turn
- [x] 6.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64`
- [ ] 6.3 Local end-to-end check with two test accounts against Ktor 8114, on Android and iOS: preview (partner, own, redacted, shared post), search, paging past 50, new message, an empty conversation absent for the other person; before and after next to the mockup frame; evidence stays out of git
- [x] 6.4 Review: four lenses (shadow-ban, block and redaction read path), at most two at a time; tally in the PR body
- [ ] 6.5 Archive: sync the deltas; refresh the `chat-conversations` and `mobile-chat` Purpose lines; close #489; update #590
