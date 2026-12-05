## 1. Pre-flight

- [x] 1.1 Confirm no substrate change: no `gradle/libs.versions.toml` edit, no Flyway migration, no new module (so the Dockerfile COPY list and the README module list are unaffected).
- [ ] 1.2 Re-confirm on the rebased branch base that `SinglePostResponse`, `PostReadService.getById`, `ConversationListItemDto`, `PostDetailRoute`, `PostDetailTarget`, and the shared `NotificationNavigation.kt` resolver are unchanged by PR #615 (or reconcile if #615 merged first).

## 2. Backend — reply → parent post read (`single-post-read`, design D1)

- [x] 2.1 `SinglePostRepository.findVisibleReplyParentId(viewerId, replyId): UUID?` + `JdbcSinglePostRepository` impl: ONE SQL literal over `post_replies pr` with `LEFT JOIN visible_users vu`, `pr.id = ?`, `pr.deleted_at IS NULL`, `(vu.id IS NOT NULL OR pr.author_id = ?)`, `(pr.is_auto_hidden = FALSE OR pr.author_id = ?)`, and both `user_blocks` NOT-IN subqueries on `pr.author_id` (lint tokens co-located; allowlist annotation with the reply-list own-content rationale).
- [x] 2.2 `PostReadService.getByReplyId(viewerId, replyId)`: the reply gate, then the unchanged `getById`; either miss → `PostNotFoundException`.
- [x] 2.3 `GET /api/v1/replies/{reply_id}/post` in `SinglePostRoutes.kt`: 400 `invalid_request` on a non-UUID; 401 unauth; the constant `POST_NOT_FOUND_BODY` via `respondText` on any miss; 200 `SinglePostResponse`.
- [x] 2.4 Integration test `ReplyParentPostRoutesTest` (`@Tags("database")`, autoClose pool): every scenario in the `single-post-read` delta. Covers visible reply; own auto-hidden reply; other-viewer auto-hidden; soft-deleted reply (own + other); shadow-banned reply author (other vs self); block V→B and B→V on the reply author; parent soft-deleted / auto-hidden / shadow-banned author / blocked post author; unknown / malformed / unauth. Also pins byte-identical 404 bodies across causes and asserts no coordinate key on the 200 body.

## 3. Backend — conversation by-id read (`chat-conversations`, design D2)

- [x] 3.1 `ChatRepository.findMyConversation(viewerId, conversationId): ConversationListRow?`, reusing the list SELECT (extracted to one shared literal, so the list and by-id reads cannot drift) + `WHERE c.id = ?`; same `@allow-no-block-exclusion: chat-history-readable-after-block` marker.
- [x] 3.2 `ChatService.getMyConversation` (on `dbDispatcher`) + `GET /api/v1/conversations/{conversation_id}` in `ChatRoutes.kt`: 400 on a non-UUID (the existing `respondInvalidUuid`), 401 unauth, bodiless 404 on miss, 200 `ConversationListItemDto`.
- [x] 3.3 Route tests in `ChatFoundationRouteTest` (or a sibling spec): every scenario in the `chat-conversations` delta. Covers participant 200 with partner fields (nested snake_case); shadow-banned partner masked; block both directions still 200; non-participant / left / unknown → 404 with an empty body; malformed → 400; unauth → 401.

## 4. Mobile — data layer

- [x] 4.1 `SinglePostApiClient.fetchReplyParentPost(replyId)`: `GET /api/v1/replies/{replyId}/post`, sharing the full-projection decode path with `fetchFullPost` (one private helper; `CancellationException` rethrown; non-200 / IO → `Unavailable`).
- [x] 4.2 `ConversationsApiClient.getConversation(conversationId)`: `GET /api/v1/conversations/{id}` → `ConversationApiResult.Success(ConversationListItemDto)` / `Unavailable` (non-200 / IO; `CancellationException` rethrown; never logs).
- [x] 4.3 `NotificationsFlow.resolveReplyParent(replyId): PostTargetResolution` + `resolveConversationPartner(conversationId): PartnerResolution`. Implement both in `NotificationsRepository` (diagnostics carry status / outcome type only) and in `FakeNotificationsFlow`. Wire `ConversationsApiClient` into the `NotificationsRepository` Koin binding.

## 5. Mobile — resolver, VM, screen (`mobile-notifications-list`, design D3/D4)

- [x] 5.1 `resolveNotificationNavIntent` updates:
  - `"reply"` → `OpenReply(target_id)`.
  - `"message"` + actor NULL + `conversation_id` → `OpenRedactedChat(conversationId)`.
  - `"post"` → `OpenPost(postId, focusReplyId = body_data.reply_id)` (string, non-blank).
  - `chat_message` is unchanged.
- [x] 5.2 `NotificationNavTargetResolver`: `Resolution.PostUnavailable` → `Resolution.Unavailable(UnavailableTarget)`. Reply → `Post(target with focusReplyId)` or `Unavailable(POST)`; redacted → `ChatThread(read partner)` or `Unavailable(CONVERSATION)`. `PushTapNavigationEffect` treats `Unavailable` as no-navigation.
- [x] 5.3 `NotificationsViewModel`: `postUnavailable` / `onPostUnavailableConsumed` → `targetUnavailable: StateFlow<UnavailableTarget?>` / `onTargetUnavailableConsumed()`; dispatch the new intents through the fetch-following branch (resolving indicator, supersede).
- [x] 5.4 `NotificationsScreen`: render the affordance copy by kind; add `notifications_conversation_unavailable` ("Percakapan tidak tersedia") to `:shared:resources` `strings.xml`; rename the tag to `NOTIFICATION_TARGET_UNAVAILABLE_TAG`.

## 6. Mobile — post-detail focus (`mobile-post-detail`, design D5)

- [x] 6.1 `PostDetailTarget.focusReplyId: String? = null` → `toRoute()` / `AppEntryProvider` → `PostDetailRoute.focusReplyId: String? = null`.
- [x] 6.2 `PostDetailContent`: one `LaunchedEffect` that, once replies are `Content` and contain `focusReplyId`, `scrollToItem(FIXED_LEADING_ITEMS + index)`; a `rememberSaveable` consumed flag (no repository / flow call in the effect).

## 7. Mobile tests

- [x] 7.1 `NotificationNavIntentTest`: the reply / redacted / `post_replied`-focus / blank-`reply_id` / missing-field mappings.
- [x] 7.2 `NotificationsViewModelNavTest`: flip `replyTargetAutoHidden_doesNotNavigate` and `chatMessageRedacted_noActor_doesNotNavigate` into positive navigation tests. Add the unavailable-by-kind tests (reply 404 → `POST`, conversation 404 → `CONVERSATION`, consumed once) and the `post_replied` focus test. Assert redacted chat issues no `resolvePartner` call; update the existing `postUnavailable` tests to `targetUnavailable`.
- [x] 7.3 `PushTapNavSignalTest` / push routing: a reply-target push resolves to the focused post route; a redacted push resolves to the thread; a failed read produces no navigation.
- [x] 7.4 `SinglePostApiClient` MockEngine test: `fetchReplyParentPost` path, mixed-case parse, 404 / 500 / IO → `Unavailable`. `ConversationsApiClient` MockEngine test: `getConversation` path, nested parse, 404 / IO → `Unavailable`.
- [x] 7.5 `NotificationsScreenTest` (Robolectric): a failed redacted-chat tap renders "Percakapan tidak tersedia"; the existing post-unavailable test still renders "Postingan tidak tersedia".
- [x] 7.6 `PostDetailScreenTest` (Robolectric): focused reply below the fold scrolls into view; one-shot (scroll to top, recomposition, no re-scroll); missing id leaves the header displayed; `PostDetailRoute` serialization test for a payload predating `focusReplyId`.

## 8. Docs

- [x] 8.1 `docs/05-Implementation.md` § Notifications: one sentence naming the two resolution reads (`reply` → `GET /api/v1/replies/{id}/post`; actor-less `chat_message_redacted` → `GET /api/v1/conversations/{id}`).

## 9. Verification (pre-archive gates)

- [ ] 9.1 Gate on fresh throwaway DB containers (docs/13 §5): `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`, plus `:mobile:app:ktlintCheck :mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest` (and the staging / prod flavor unit-test variants).
- [ ] 9.2 Review: four lenses (security-invariant paths touched), at most 2 sub-agents in flight; apply the findings; record `Review findings applied: …` in the PR body.
- [ ] 9.3 Android emulator device verification (local backend seeded with a reply-target `post_auto_hidden` and a `chat_message_redacted` row): tap each → lands on the parent post scrolled to the reply / the thread with the partner name; the unavailable paths show their copy. Screenshots go in the PR body. iOS is covered by the CI `ios-test` lane (operator 2026-12-06).
- [ ] 9.4 Post-merge (operator): a staging smoke on the automatic `main` deploy. The new routes answer 401 unauth / 404 on a random UUID, and a seeded reply-target notification deep-links on a device.
- [ ] 9.5 At archive: rewrite the Purpose lines of `openspec/specs/mobile-notifications-list/spec.md` ("the reply-target and actor-less cases stay non-navigating (#379)") and `openspec/specs/mobile-post-detail/spec.md` ("reply targets stay non-navigating") — the delta sync does not touch Purpose text.
