## Why

The Pesan list shows who a conversation is with, but not what was said. Mockup frame 2 has a last-message preview, a search field and a new-message button, and the app has none of them ([#590](https://github.com/aditrioka/nearyou-id/issues/590)). Two gaps sit in the same list. The app never asks for a second page, so only the 50 newest conversations can be opened from it. And opening "Kirim pesan" on a profile without sending anything leaves an empty conversation in the other person's list ([#489](https://github.com/aditrioka/nearyou-id/issues/489)).

This is the first of four changes that finish the missing chat elements of frames 2 and 5 (STG-9). The operator approved the whole scope on 2026-12-18.

## What Changes

- **Last-message preview.** Every conversation row from `GET /api/v1/conversations` and `GET /api/v1/conversations/{id}` carries an optional `last_message` object: the newest message the caller may see in that thread, cut to 100 characters. The row shows it under the name, in place of the `@username` ("Kamu: …" for the caller's own message, "Pesan ini telah dihapus" for a moderator-removed one, "Postingan dibagikan" for a shared post without text). It is bold while unread. The row's time label is the time of that same message.
- **Search by person.** `GET /api/v1/conversations?q=` filters the caller's own conversations by the partner's display name or username. The list gets the frame-2 search field ("Cari percakapan"). Message text is not searched.
- **Paging.** The list loads further pages on scroll through the shared `LoadMoreController`. The share-to-chat picker reads the same endpoint and has the same 50-row limit, so it pages too.
- **New message.** A compose button opens "Pesan baru", a list of the people the caller follows. Picking one opens the existing conversation or a new one through the shipped create-or-return call. The copy of the empty list now names that button.
- **Empty conversations (#489).** A conversation with no messages is listed only for the person who created it.

Not in this change: city, menu and notification prompt in the thread header (next change), read receipts, the bottom tab, the online dot, distance, and message-text search.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `chat-conversations`: the list and by-id reads carry `last_message`; the list accepts `q`; the list hides a message-less conversation from the participant who did not create it.
- `mobile-chat`: preview line, search field, load-more, new-message button and the "Pesan baru" screen; the silent re-read covers every loaded page.
- `mobile-search`: the debug request log masks the typed query.
- `mobile-premium-username`: wording only. The username probe no longer compares its logging with the search query, which is masked now.
- `mobile-chat-embedded-posts`: the share-to-chat picker pages through every conversation, and an answer that arrives after the user left it no longer navigates.
- `mobile-design-system`: the shared load-more controller and the pin-to-top helper name the new users.

## Impact

- **Backend:** `ChatRepository` (list query), `ChatRoutes`, `ChatDtos`, `ChatService`. No migration: `chat_messages_conv_idx (conversation_id, created_at DESC)` already serves the preview read.
- **Wire:** additive. `last_message` is absent when there is nothing to show. `q` is optional.
- **Mobile:** `ConversationsApiClient`, `HttpClientFactory` (the debug request log masks `q`), `ConversationsFlow`, `ConversationListViewModel` / `Screen`, `ConversationPickerViewModel` / `Screen`, a new `NewMessageScreen` + ViewModel, one new route, one shared search field composable, strings, one icon.
- **Docs:** `docs/02` (the conversation filter is free), `docs/11` (a silent re-read of a paged list), `docs/03` (Pesan list section), `docs/05` (list query), the mockup board (frame 2: the search field and the new-message button are shipped).
- **Admin:** none. The preview shows a participant their own messages; moderation keeps its own viewer.
