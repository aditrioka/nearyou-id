# Tasks: mobile-post-card-send-message

## 1. Card + feed-list seam

- [x] 1.1 `PostCard`: add `onSendMessage: (() -> Unit)? = null`; render the send affordance (outlined `ic_send` 20 dp, `onSurfaceVariant`, `clip(shapes.small)` + `clickable` + `minimumInteractiveComponentSize`, `chat_send` description, `POST_CARD_SEND_ACTION_TAG`) between reply and like iff non-null; update the action-row KDoc (D1)
- [x] 1.2 `PostFeedList`: add `sendMessageActionOf: (T) -> (() -> Unit)? = { null }`, thread `onSendMessage` (D2)

## 2. Shared chat controller + route payload

- [x] 2.1 `chat/PendingPostEmbed.kt`: `@Serializable data class PendingPostEmbed(postId, snapshot: EmbeddedPostSnapshot)`; `NavKeys.kt`: `ChatThreadRoute.pendingEmbed: PendingPostEmbed? = null` + KDoc PII note (D5)
- [x] 2.2 New `ui/timeline/TimelineChatController.kt`: `PostChatTarget(conversationId, embed)`, `TimelineChatMessage { BLOCKED, UNAVAILABLE, FAILED }`, pure `timelineChatMessage(outcome)`, `actionFor(authorUserId, embed)` (null when `ChatFlow` is null), in-flight guard, `openChat` / `chatMessage` one-shots + `onChatOpened` / `onMessageShown` (D3)
- [x] 2.3 `AppEntryProvider.kt`: `PostChatTarget.toRoute()` beside `PostDetailTarget.toRoute()` (partner identity from the snapshot, `partnerIsPremium = false`)

## 3. Hosts

- [x] 3.1 `TimelineActionsOverlay`: defaulted `chatMessage` / `onChatMessageShown` (shared snackbar) and `openChat` / `onOpenChat` / `onChatOpened` (one `LaunchedEffect`) (D7)
- [x] 3.2 `NearbyTimelineViewModel` + screen: `chatFlow: ChatFlow? = null` ctor param, controller instance, `sendMessageActionFor(postId, selfUserId)` (D4), expose the one-shots; screen resolves `getOrNull<ChatFlow>()`, wires `sendMessageActionOf` + overlay; hoist `onOpenPostChat`
- [x] 3.3 Same for `GlobalTimelineViewModel` + screen
- [x] 3.4 Same for `FollowingTimelineViewModel` + screen
- [x] 3.5 `ProfilePostsViewModel` + `ProfilePostsSection` + `ProfilePostsCallbacks` + `ProfileScreen`: per-surface gating (self Postingan none, Disukai non-authored, other-user Postingan all)
- [x] 3.6 Thread `onOpenPostChat` through `HomeScreen` → `AppShellScreen` (Home + self-profile sections) → `appEntryProvider` (`HomeRoute` and `ProfileRoute` entries push `target.toRoute()`)

## 4. Thread pending embed

- [x] 4.1 `EmbeddedPostCard`: `onTap: (() -> Unit)?` — clickable only when non-null; the in-thread caller passes its tap unchanged
- [x] 4.2 `canSubmitChat(content, hasEmbed = false)`: blank allowed iff `hasEmbed`; the 2000-code-point cap always applies
- [x] 4.3 `ChatThreadViewModel`: `pendingEmbed` ctor param + state, `dismissPendingEmbed()`, `send` carries `embeddedPostId` (+ non-blank content) and an optimistic snapshot; `Sent` clears, others keep (D6)
- [x] 4.4 `ChatThreadScreen` / `ChatThreadBars`: pass `route.pendingEmbed` to the VM; render the preview (frame 5: 10 dp above the input row, 12 dp sides) with the top-end close control; `canSend` honours the pending embed

## 5. Tests

- [x] 5.1 `TimelineChatControllerTest` (commonTest): outcome mapping table, `Ready` → `openChat` with the embed, in-flight second tap ignored, null `ChatFlow` → null action, one-shot clears
- [x] 5.2 Host VM gating (commonTest): own vs non-authored post, unresolved self id, no `ChatFlow`; profile-list per-surface table
- [x] 5.3 `PostCardTest`: send affordance present iff supplied, sits between reply and like, five click targets, routes to `onSendMessage` without `onOpen` / `onOpenProfile`, `chat_send` description, ≥48 dp; card-body tap does not fire `onSendMessage`
- [x] 5.4 `ChatThreadViewModelTest`: send with text + embed, embed-only send, dismiss then send has no embed, `Sent` clears / `NetworkError` / `Blocked` / `RateLimited` keep, no-embed send unchanged
- [x] 5.5 `ChatThreadScreenTest`: preview renders non-tappable with the close control, close removes it, send enabled on blank input with an embed, disabled without
- [x] 5.6 `canSubmitChat` unit cases (blank + embed, over-limit + embed)
- [x] 5.7 Nav: `ChatThreadRoute` with `pendingEmbed` round-trips through `navSavedStateConfiguration`; a feed send tap under the real `appEntryProvider` pushes the route (Global feed)
- [x] 5.8 Flip any guard asserting the card has no send affordance (the superseded deferral); add new `*ScreenTest`-shaped files to the Release-variant exclude

## 6. Verification

- [ ] 6.1 Gate: `./gradlew ktlintCheck :mobile:app:ktlintCheck detekt :mobile:app:testStagingDebugUnitTest :mobile:app:testDevReleaseUnitTest` plus `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64`
- [ ] 6.2 Manual verify (verify-loop, local Ktor slot A): card send → thread with preview → send with text → bubble with card; ✕ path; light + dark SEBELUM/SESUDAH evidence
