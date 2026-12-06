## Why

Two notification types still dead-end on tap: the row is marked read and nothing opens. `mobile-notifications-list` keeps them behind a negative-guard requirement ("Actor-less and reply-target deep-linking is deferred") so a later change has something to MODIFY. Both are blocked on a missing backend read:

1. **`target_type = "reply"`** (`post_auto_hidden` on a reply). There is no reply → parent-post read, so the client cannot build a `PostDetailRoute`. The recipient is the reply's author, who cannot see which thread their hidden reply was in.
2. **`chat_message_redacted`** (`target_type = "message"`, `actor_user_id = NULL`). With no actor, the client cannot resolve the thread partner via `user-profile-read`. Opening the thread with a blank top bar would mislabel a live conversation.

`docs/03-UX-Design.md` § In-App Notification List already says tapping "deep-links to the target post/reply/profile". This change ships the two backend reads and the mobile mapping that close the gap. It burns down follow-up [#379](https://github.com/aditrioka/nearyou-id/issues/379).

## What Changes

- **Backend `GET /api/v1/replies/{reply_id}/post`** (new, `single-post-read`). It resolves a reply the caller can see to its parent post and returns that post in the existing `SinglePostResponse` projection (no new DTO, no coordinates).
  - The reply gate mirrors the canonical reply-list predicates: not soft-deleted; shadow-ban author bypass; auto-hidden author bypass; bidirectional `user_blocks` NOT-IN on the reply author.
  - The parent then goes through the shipped single-post read unchanged: `visible_posts` + bidirectional block NOT-IN, own-content self arm, no `display_location`/`actual_location`.
  - Every unresolvable cause returns the one constant `404 {"error":{"code":"post_not_found"}}` body, so the caller cannot tell whether the reply or the post is the hidden one.
- **Backend `GET /api/v1/conversations/{conversation_id}`** (new, `chat-conversations`). It returns one conversation in the existing list-item shape (`{conversation, partner}`), using the same SELECT as the list endpoint narrowed to `c.id = ?`.
  - It applies the same active-participant joins and the same `visible_users` + COALESCE partner masking.
  - It keeps the list's documented posture of no block filter (`docs/02` "existing conversations remain visible in history").
  - An unknown conversation, or a caller who is not an active participant, gets the same bodiless `404` the sibling chat routes return for an unknown conversation, so the read does not reveal whether the conversation exists.
  - There is no per-endpoint rate limit, matching the list endpoint.
- **Mobile resolver** (the one shared `NotificationNavigation.kt` resolver; the in-app list and the push tap both inherit it):
  - `reply` target → fetch the parent post via the new read → post detail, focused on the reply (`focusReplyId = target_id`). If the read fails, show the existing non-blocking "Postingan tidak tersedia" affordance and do not navigate.
  - `chat_message_redacted` (message target, no actor, `body_data.conversation_id`) → fetch the conversation by id → chat thread with the partner identity from the read. If it fails, show a new non-blocking "Percakapan tidak tersedia" affordance (same mechanism, conversation copy) and do not navigate.
  - `post`-target `post_replied` → also focuses its reply via the existing `body_data.reply_id` (a catalog field the client ignored until now).
  - `chat_message` (actor present) is unchanged.
- **Post detail reply focus**: `PostDetailRoute` gains an optional `focusReplyId` (defaulted `null`, so older serialized back stacks still decode). When that reply appears in the loaded replies, the detail list scrolls to it once. This is best effort: there is no auto-paging, and there is no highlight because no mockup frame defines one.
- **Unavailable signal**: the notifications VM's `postUnavailable: StateFlow<Boolean>` becomes `targetUnavailable: StateFlow<UnavailableTarget?>` (`POST` / `CONVERSATION`). It is still a nullable consumed-once field (docs/11 §2.2), with copy chosen by kind.
- **Negative guards flipped**: the deferral requirement is RENAMED + MODIFIED into a positive requirement. `replyTargetAutoHidden_doesNotNavigate` and `chatMessageRedacted_noActor_doesNotNavigate` become positive navigation and unavailable tests. The `mobile-push-message-handling` mapping that named these two as no-destination examples is MODIFIED to match.
- **No Flyway migration. No new library. No change to the notifications wire or the `body_data` catalog**: both resolutions use fields already on the row. `docs/05` § Notifications gains one sentence naming the two resolution reads.

## Capabilities

### New Capabilities

<!-- None. Both backend reads extend existing capabilities (single-post-read, chat-conversations). -->

### Modified Capabilities

- `single-post-read`: ADD `GET /api/v1/replies/{reply_id}/post` (reply-gated parent-post read, same projection and the same leak-safe 404).
- `chat-conversations`: ADD `GET /api/v1/conversations/{conversation_id}` (single-conversation read for an active participant, list-item shape, bodiless 404, not rate-limited).
- `mobile-notifications-list`:
  - MODIFY the deep-link resolution requirement (reply → parent post with focus; redacted chat → conversation read; `post_replied` focus).
  - MODIFY the tap requirement (unavailable affordance per target kind).
  - MODIFY the single-`uiState` requirement (`targetUnavailable` signal).
  - RENAMED + MODIFIED "Actor-less and reply-target deep-linking is deferred" → a positive requirement.
- `mobile-push-message-handling`: MODIFY "Tapping a push deep-links to the in-app destination via the shared resolver" (reply and redacted-chat mapping inherited from the shared resolver; new no-destination examples).
- `mobile-post-detail`: MODIFY the `PostDetailRoute` field-set requirement (adds the defaulted `focusReplyId`); ADD "Post detail scrolls to a focused reply once".

## Impact

- **Backend**:
  - `post/SinglePostRoutes.kt` (route) and `post/PostReadService.kt` (`getByReplyId`).
  - `infra/supabase/.../SinglePostRepository.kt` and `JdbcSinglePostRepository.kt` (`findVisibleReplyParentId`, a reply-gate SQL literal carrying the four block tokens).
  - `chat/ChatRoutes.kt`, `chat/ChatService.kt`, `chat/ChatRepository.kt` (`findMyConversation`, reusing the list SELECT).
- **Mobile**:
  - `post/SinglePostApiClient.kt` (`fetchReplyParentPost`, sharing the full-projection decode).
  - `chat/ConversationsApiClient.kt` (`getConversation`).
  - `notifications/NotificationsFlow.kt` and `NotificationsRepository.kt` (`resolveReplyParent`, `resolveConversationPartner`).
  - `screens/notifications/NotificationNavigation.kt`, `NotificationsViewModel.kt`, `NotificationsScreen.kt`.
  - `screens/home/HomeScreen.kt` (`PostDetailTarget.focusReplyId`), `screens/routing/NavKeys.kt` and `AppEntryProvider.kt` (route field), `screens/post/PostDetailScreen.kt` (scroll-once).
  - `di/MobileModule.kt` (repository wiring).
  - `:shared:resources` `notifications_conversation_unavailable`.
- **Docs**: `docs/05-Implementation.md` § Notifications (resolution reads).
- **Admin**: N/A. These are viewer-scoped reads with no moderation surface; chat redaction and report triage already ship (docs/12 §3: no deferred layer).
- **Coordination**: PR #615 (post self-delete) touches `PostDetailScreen`/`PostDetailReplies`. This change adds one scroll effect and one route field there and rebases on `origin/main` after #615 merges. A self-deleted parent post or reply collapses to the 404 → "Postingan tidak tersedia".
