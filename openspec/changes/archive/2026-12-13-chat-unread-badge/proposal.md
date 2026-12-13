## Why

The Pesan list (`ConversationListScreen`) can't tell a user which conversations hold messages they haven't read. `GET /api/v1/conversations` carries no unread signal, and nothing writes `conversation_participants.last_read_at`. The column has been in the schema since V15 for exactly this purpose. Mockup frame 2 already draws the per-row unread count badge. Tracked as issue #272, deferred from `mobile-chat-screen` (design D8).

## What Changes

- **Backend: mark-read endpoint.** `PATCH /api/v1/chat/{conversation_id}/read` sets the caller's own `conversation_participants.last_read_at` to `GREATEST(last_read_at, NOW())` for an active participant. It answers `204`. An unknown conversation and a conversation the caller isn't an active participant in both get the same bodiless `404` (no existence oracle). The write is idempotent and not rate-limited. No other participant's row is touched, and the partner's `last_read_at` is never exposed (read receipts stay out of scope, #590).
- **Backend: `unread_count` on every conversation row.** `GET /api/v1/conversations` and `GET /api/v1/conversations/{id}` gain an item-level `unread_count` integer, computed in the same query (no N+1). Unread means the partner's messages created after the caller's `last_read_at`, or all of them while it is still NULL. The count is capped at 100.
  - Redacted messages don't count.
  - A partner the caller has blocked, or who has blocked the caller, counts 0 (bidirectional `user_blocks`).
  - A shadow-banned partner counts 0, matching the thread, which hides that sender's messages.
- **No migration.** `last_read_at` exists (V15) and `chat_messages_conv_idx (conversation_id, created_at DESC)` serves the count.
- **Mobile: badge.** Each `ConversationListScreen` row with `unread_count > 0` shows the frame-2 count badge (M3 `Badge`, primary; "99+" over 99), and its time label turns primary and bold. The share-to-chat picker reuses the same row composable, so it shows the same badge.
- **Mobile: clear on open.** `ChatThreadViewModel` marks the thread read after each successful history load and after each realtime message from the partner. A message that arrives while the thread is open therefore never counts as unread. The list clears a tapped row's badge right away and silently re-reads page 1 on each non-first `ON_RESUME`, so the server's counts replace the local edit on return.
- **Docs:** docs/05 § Direct Messaging documents the mark-read write and the unread-count query. docs/03 documents the Pesan row's unread treatment.

## Capabilities

### New Capabilities

_None._

### Modified Capabilities

- `chat-conversations`: the List-conversations and Get-conversation-by-id rows gain `unread_count` with defined unread semantics. Adds the Mark-conversation-read endpoint and its not-rate-limited requirement.
- `mobile-chat`: conversation rows render the unread badge. The thread marks itself read on load and on partner realtime messages. The list clears the opened row and re-reads on resume.

## Impact

- **Backend** (`backend/ktor/.../chat/`): `ChatRepository` (list projection + `markRead`), `ChatService`, `ChatRoutes` (new `PATCH` route), `ChatDtos` (`unread_count`). New DB-backed tests.
- **Mobile** (`mobile/app/.../chat/`, `screens/chat/`): `ConversationsApiClient` DTO, `ChatMessagesApiClient` + `ChatFlow`/`ChatRepository` `markRead`, `ChatThreadViewModel`, `ConversationListViewModel`/`UiState`/`Screen`. Three new CMP strings (`chat_unread_overflow`, `chat_unread_count_a11y`, `chat_unread_count_overflow_a11y`). Fakes and tests.
- **Admin:** none. The admin chat-redaction viewer reads messages, not per-user read state.
- **Wire:** additive. `unread_count` is a new field; older mobile builds ignore it (`ignoreUnknownKeys`). The new route is additive.
- **Data:** existing staging conversations start with `last_read_at = NULL`, so their partner messages show as unread (up to 99+) until opened once. Pre-launch synthetic data, so no backfill.
- Closes #272.
