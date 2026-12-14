# Proposal: mobile-post-card-send-message

## Why

Mockup frame 1 draws three actions on every timeline post card: balas (`mode_comment` + count), **kirim pesan (`send`)** and suka (`favorite`). `mobile-inline-post-actions` shipped reply and like only and recorded the send action as a deliberate deferral (`mobile-post-card` § "Send-message card action is deferred", issue [#238](https://github.com/aditrioka/nearyou-id/issues/238)), because no mobile chat surface existed then. The chat thread (`mobile-chat`), the create-or-return path (`profile-send-message`) and the embedded-post send + context card (`mobile-chat-embedded-posts`) have all shipped since, so the deferral's blocker is gone.

Frame 5's caption defines the flow: the post embed shows as a removable preview above the chat box "saat masuk via tombol kirim-pesan" (when entering through the send-message button), and then inside the sent bubble together with the message text (`docs/02` § Embedded Post Behavior: the snapshot is copied "at chat initiation from a post"). Today a viewer who wants to message an author about a post must open the author's profile and tap "Kirim pesan", which loses the post context.

## What Changes

- **Card.** `PostCard` gains `onSendMessage: (() -> Unit)? = null`. When non-null it renders the `send` affordance between reply and like (frame 1: 20 dp outlined glyph, `onSurfaceVariant`, ≥48 dp touch target, `contentDescription` "Kirim pesan" via the existing `chat_send` resource). When null nothing renders (no dead control). The deferral requirement becomes the fulfilled requirement.
- **Feed threading.** `PostFeedList` gains `sendMessageActionOf: (T) -> (() -> Unit)? = { null }`, the `blockActionOf` shape.
- **Shared controller.** A new `ui/timeline/TimelineChatController`, instantiated per host ViewModel (the `TimelineBlockController` precedent), calls the shipped `ChatFlow.createOrReturn(authorUserId)` and maps `CreateConversationOutcome` exhaustively: `Ready` → an `openChat` one-shot carrying the conversation id and the post as a pending embed; `Blocked` → the `chat_send_blocked` copy; `RecipientNotFound` → the neutral `profile_action_user_unavailable` copy; everything else → `profile_action_failed`. These are the same buckets `ProfileViewModel.onSendMessage` uses. A second tap while a call is in flight is ignored.
- **Hosts.** Nearby, Global, Following and the profile post lists supply the action only for posts the viewer did **not** author, gated on the raw DTO `authorUserId` against `SelfUserIdProvider` (fail-closed while unresolved, the block-kebab gate). `ChatFlow` is resolved fail-safe (`getOrNull`): when it is unbound the action is absent. The one-shot snackbar and the navigation one-shot render through the shared `TimelineActionsOverlay`.
- **Navigation.** `ChatThreadRoute` gains an optional `pendingEmbed: PendingPostEmbed?` (`postId` + the coordinate-free `EmbeddedPostSnapshot` built from the card's public display fields, the `PostDetailRoute` nav-arg precedent). A new hoisted `onOpenPostChat` threads from the hosts to `appEntryProvider`, which pushes the route.
- **Thread composer.** `ChatThreadViewModel` takes the pending embed. `ChatThreadScreen` renders it above the input bar as the shared `EmbeddedPostCard` (non-tappable) with a ✕ that drops it (frame 5 `.reply-preview`). While it is pending, send is allowed with blank text (an embed-only message), and the send carries `embedded_post_id` plus any typed `content` through the existing `ChatFlow.send`. The optimistic bubble shows the card at once. A successful send clears the pending embed; a failed one keeps it for the retry.

## Capabilities

### New Capabilities

(none)

### Modified Capabilities

- `mobile-post-card`: the action-row requirement gains the optional send affordance and its click-target counts. "Send-message card action is deferred" is RENAMED + MODIFIED into "Send-message card action opens a chat with the author".
- `mobile-chat-embedded-posts`: ADDED requirements for starting a chat from a post card (the shared controller, host gating, outcome mapping) and for the thread's pending-embed preview and send.
- `mobile-chat`: MODIFIED "Create-or-return opens or resumes a conversation" (the timeline chat controller is a second caller; the thread VM still is not one), "Send message with client-side guard, optimistic append, and reconcile" (a pending embed rides the text-bar send) and "Chat navigation uses serializable root-stack routes with no PII" (`ChatThreadRoute.pendingEmbed`).

## Impact

- **Mobile only** (`:mobile:app` commonMain plus tests):
  - `ui/components/PostCard.kt`, `ui/components/PostFeedList.kt`
  - new `ui/timeline/TimelineChatController.kt`, `ui/timeline/TimelineActionsOverlay.kt`
  - the Nearby, Global and Following screens and VMs, `HomeScreen`, `AppShellScreen`
  - `ProfileScreen` / `ProfilePostsSection` / `ProfilePostsViewModel`
  - `screens/routing/NavKeys.kt`, `screens/routing/AppEntryProvider.kt`
  - `screens/chat/ChatThreadScreen.kt`, `ChatThreadBars.kt`, `ChatThreadViewModel.kt`, `ChatThreadUiState.kt`, `EmbeddedPostCard.kt`
  - new `chat/PendingPostEmbed.kt` (the route payload, beside the chat seams so `ui/` never imports `screens/`)
- **Docs.** `docs/03-UX-Design.md` § canonical post-card glyphs gains the **send** (paper plane) glyph.
- **No backend change.** `POST /api/v1/conversations` (create-or-return, block-aware 403, self 400, unknown 404) and `POST /api/v1/chat/{id}/messages` with `content` + `embedded_post_id` (the server resolves the post through the sender's visibility, builds the snapshot, and applies the Free 50/day cap) both already ship and are already consumed by profile and the share picker. Verified against `openspec/specs/chat-conversations` and `openspec/specs/chat-embedded-posts`.
- **No admin change.** Embed messages already land in the shipped admin chat-redaction surface.
- **No new strings.** Reuses `chat_send`, `cta_close`, `chat_send_blocked`, `profile_action_user_unavailable`, `profile_action_failed` and `chat_shared_post_label`.
- **Cross-layer cohesion (`docs/12`).** This is the mobile remainder of slices whose backend and admin legs already shipped, so no deferred layer needs declaring.
- The PR carries `Closes #238`.
