# Design: mobile-post-card-send-message

## Context

Every seam this change needs already ships:

- `ChatFlow.createOrReturn` → `CreateConversationOutcome`, called today by the other-user profile "Kirim pesan" (`profile-send-message`).
- `ChatFlow.send(conversationId, content, embeddedPostId)`, used today by the share-to-chat picker (`mobile-chat-embedded-posts`).
- `EmbeddedPostCard`, the frame-5 compact card rendered from an `EmbeddedPostSnapshot`.
- The timeline card-action machinery: `PostFeedList` per-item `xxxActionOf`, the VM-side authorship gate, per-VM shared controllers (`TimelineReportController` / `TimelineBlockController` / `TimelineDeleteController`) and `TimelineActionsOverlay` for dialogs and one-shot snackbars.

This change wires them together. It adds no backend, admin or string work.

## D1 — Card affordance: a nullability-gated middle action

`PostCard` gains `onSendMessage: (() -> Unit)? = null`. When non-null, a `send` affordance renders between the reply and like affordances, matching frame 1 (`.actions` row; annex: 20 dp glyphs, all `--on-surface-variant`):

- the outlined `ic_send` glyph at 20 dp, tinted `onSurfaceVariant`;
- a `clip(shapes.small)` + `clickable` + `minimumInteractiveComponentSize()` box, the like affordance's treatment, giving the ≥48 dp target;
- `contentDescription` = `chat_send` ("Kirim pesan"), the existing resource the chat send button uses;
- test tag `POST_CARD_SEND_ACTION_TAG`.

When null, no node renders: no icon, no disabled placeholder. One parameter carries both eligibility and the callback, as `onReport` / `onBlock` / `onDelete` do. Own posts, non-feed hosts and an unbound `ChatFlow` all pass null. The card stays presentation-only and UUID-free: the host binds the author id by closure.

**Why the card's send DMs the author while post-detail's send shares.** Post-detail's frame-7 `send` is "Bagikan ke chat", the existing-conversation picker. The card's frame-1 `send` is "kirim pesan", the author DM that frame 5's caption describes ("preview di atas chat box … saat masuk via tombol kirim-pesan"). Both use the same glyph because both mean "send this post into a chat"; they differ in recipient because the detail screen already has a share surface and the card does not. This follows the mockup as drawn; there is no product conflict to settle.

## D2 — Feed threading: `sendMessageActionOf`

`PostFeedList` gains `sendMessageActionOf: (T) -> (() -> Unit)? = { null }`, threaded to `onSendMessage`. This is the shipped `blockActionOf` shape, and the default keeps every caller source-compatible.

## D3 — `TimelineChatController`: one implementation, per-VM instances

New `ui/timeline/TimelineChatController(chatFlow: ChatFlow?, scope: CoroutineScope)`, Compose-free and commonTest-testable:

- `actionFor(authorUserId, embed: PendingPostEmbed): (() -> Unit)?` returns null when `chatFlow` is null (the fail-safe unbound case), otherwise a closure that starts the call.
- The call ignores a tap while one is already in flight. The endpoint is idempotent, but a double tap must not push two threads. It runs `createOrReturn(authorUserId)` on the host scope and maps the outcome exhaustively:
  - `Ready(id)` → `openChat = PostChatTarget(id, embed)`;
  - `Blocked` → `TimelineChatMessage.BLOCKED` (`chat_send_blocked`);
  - `RecipientNotFound` → `UNAVAILABLE` (`profile_action_user_unavailable`; neutral, with no block, shadow-ban or deletion hint);
  - `SelfConversation`, `Error`, `NetworkError` and `SessionExpired` → `FAILED` (`profile_action_failed`). `SelfConversation` is unreachable because own posts get no action; `SessionExpired` is already re-routed by the Auth plugin.

  These are exactly `ProfileViewModel.onSendMessage`'s buckets, so the two entry points agree.
- `openChat` and `chatMessage` are one-shot `StateFlow`s cleared by `onChatOpened()` / `onMessageShown()`, per docs/11 § 2.2: events are state, not a `Channel`.
- The pure mapping `timelineChatMessage(outcome)` is unit-tested on its own.

`createOrReturn` is not wrapped in `NonCancellable`. It is idempotent, its result only drives navigation, and `ProfileViewModel` does the same. A popped host has nothing left to navigate.

**Why a controller and not a host-level call.** Four hosts (Nearby, Global, Following, profile lists) need identical state. The registered pattern for cross-feed card-action state is the per-VM shared controller; a host-level call would be a second pattern.

## D4 — Host gating

Each host VM exposes `sendMessageActionFor(postId, selfUserId)`. It returns null when the self id is unresolved (fail-closed), when the post has left the loaded set, or when the raw DTO's `authorUserId` equals the self id. Otherwise it returns `chatController.actionFor(post.authorUserId, PendingPostEmbed(post.id, snapshot))`. The snapshot is built from the raw DTO's public display fields (`authorUsername`, `authorDisplayName`, `content`, `cityName`, `createdAt`, `editedAt`), which is exactly the server snapshot's key set. It carries no coordinate and no UUID.

| Host | Send action |
|---|---|
| Nearby / Global / Following | every non-authored post |
| Self profile "Postingan" | none (all own posts) |
| Self profile "Disukai" | non-authored posts |
| Other-user profile "Postingan" | every post (all by the profile owner, never the viewer) |

Each VM takes `chatFlow: ChatFlow? = null` as its last constructor parameter. Screens pass `getKoin().getOrNull<ChatFlow>()`, the `ProfileScreen` idiom. Production always binds `ChatFlow`; a test Koin graph without it renders no send action instead of failing to resolve.

## D5 — The route carries the pending embed as display nav-args

`ChatThreadRoute` gains `pendingEmbed: PendingPostEmbed? = null`, where `@Serializable data class PendingPostEmbed(postId: String, snapshot: EmbeddedPostSnapshot)`. It is a nested `@Serializable` value, not a polymorphic `NavKey`, so no `SerializersModule` change is needed. The null default keeps every existing route builder and every persisted back stack decoding.

Alternatives considered:

- **Carry only `postId` and read the post in the thread (`PostEditFlow.refreshPost`).** Rejected: it adds a loading state, a failure state and a request just to draw a preview the host already holds.
- **Carry nothing and resolve the conversation in the thread.** Rejected: `ChatThreadViewModel` is keyed on an existing conversation id (`mobile-chat` § create-or-return forbids a thread-side create). It would need a "no conversation yet" phase threaded through history, realtime and mark-read.

PII: the payload is the post's public display fields, the same class of data `PostDetailRoute` already persists (content, city, handle, display name). It holds no author UUID, no coordinate and no message content the user typed. `ChatThreadRoute` still declares no partner user id.

Partner identity for the thread header comes from the post: `partnerUsername` / `partnerDisplayName` are the author's. `partnerIsPremium = false`, because the timeline wire carries no Premium flag, so the header shows no badge for a thread opened from a card. That is the route's documented absent-flag posture.

`PostChatTarget.toRoute()` sits beside `PostDetailTarget.toRoute()` in `AppEntryProvider.kt`, so there is one target→route mapping.

## D6 — Thread: pending-embed state, preview and send

`ChatThreadViewModel` takes `pendingEmbed: PendingPostEmbed? = null` and holds it in a `MutableStateFlow`, exposed read-only.

- **Preview.** `ChatThreadScreen` renders the preview in the bottom bar above the input row (frame 5 `.chatinput.column`: 10 dp gap, the input row's 12 dp side padding). The preview is the shared `EmbeddedPostCard` with `onTap = null`. `EmbeddedPostCard.onTap` becomes nullable and the card is clickable only when it is non-null, so the preview is not a dead tap target. The `rp-close` ✕ is an `IconButton` with the existing `ic_action_clear` glyph at 16 dp on a 24 dp `surfaceContainerHigh` circle, `contentDescription` `cta_close`, aligned top-end. It calls `dismissPendingEmbed()`.
- **Guard.** `canSubmitChat(content, hasEmbed)`: the existing rule still caps content at 2000 code points. When `hasEmbed` is true a blank content is allowed, which sends an embed-only message (the backend stores it with `content = NULL`, `chat-embedded-posts`). The text-bar path without an embed is unchanged.
- **Send.** `send(content)` reads the pending embed. With an embed it calls `flow.send(conversationId, content.takeIf { it.isNotBlank() }, embed.postId)`; without one the call is byte-identical to today (`flow.send(conversationId, content)`). The optimistic `ChatMessage` carries `embeddedPostId` + `embeddedPostSnapshot`, so the bubble shows the card at once, like the share picker's thread.
- **After the send.** `Sent` clears the pending embed: one post, one embed. Every non-`Sent` outcome keeps it, so the retry banner, the cap dialog, or a later send after a `Blocked` banner still carries the post. The user can always ✕ it.
- **A `404` on the embed** (the post became invisible to the sender between the tap and the send) maps to the shipped `SendOutcome.Error` → retry banner. Retrying keeps failing until the user removes the preview. We accept this edge rather than adding a new `SendOutcome` member, and the picker has the same posture.

**Process death.** The route still carries the embed after a successful send. If Android kills the process and restores this back stack, the VM is rebuilt from the route and the preview reappears. Sending again would post the embed a second time, and only on the user's explicit send. We accept that rare, user-gated outcome rather than adding saved-state plumbing.

## D7 — Overlay and navigation one-shots

`TimelineActionsOverlay` gains defaulted params: `chatMessage`, `onChatMessageShown`, `openChat`, `onOpenChat` and `onChatOpened`.

- It renders the chat message into its single `SnackbarHost`, the one the report, block and delete messages already share.
- For the navigation one-shot it runs `LaunchedEffect(openChat) { onOpenChat(it); onChatOpened() }`, so the four hosts carry no duplicated effect.

The hoisted `onOpenPostChat: (PostChatTarget) -> Unit` threads through the same layers as `onOpenProfile`:

- feed screen → `HomeScreen` → `AppShellScreen` → `appEntryProvider`'s `HomeRoute` entry;
- `ProfileScreen` → `ProfilePostsCallbacks` → the self-profile section in `AppShellScreen` and the `ProfileRoute` entry.

A `Ready` can land after the host left composition: the user tapped the card body, or swiped the pager, while the call was in flight. `openChat` then stays set until the host is composed again, and the thread opens when the user returns. This is late, never lost. It is the same posture as `ProfileViewModel`'s "Kirim pesan" one-shot, and the tap was an explicit request to open that chat. Dropping the one-shot on leaving composition would turn a slow network into a silently ignored tap, so the change keeps it.

## Risks

- **Constructor churn.** Four VM constructors gain a defaulted last parameter, so existing tests stay source-compatible.
- **Overlay growth.** The overlay's parameter list keeps growing. All new parameters are defaulted, and the composable stays one concern: the card actions' dialogs and one-shot results.
