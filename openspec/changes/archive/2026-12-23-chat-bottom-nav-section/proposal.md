## Why

Mockup frames 1 to 4 draw four bottom-nav sections: Beranda, Notifikasi, **Pesan** and Profil, with the number of unread conversations on the Pesan item. The app has three sections. The conversation list is a screen pushed over the shell from a chat icon in the Home app bar, so it hides the bottom bar, and nothing outside the list says that a message is waiting ([#590](https://github.com/aditrioka/nearyou-id/issues/590) item c, "Chat as a bottom-nav section with the app-bar bell").

This is the last of four changes that finish the missing chat elements of frames 2 and 5 (STG-9). On 2026-12-18 the operator chose Pesan as the fourth bottom tab with an unread number, and no extra bell: frame 2 draws a bell with a count in the Pesan app bar, which duplicates the Notifikasi item and is not built.

## What Changes

- **Pesan is a bottom-nav section.** The bar reads Beranda / Notifikasi / Pesan / Profil (frames 1 to 4). Pesan shows the conversation list inside the shell, under the bottom bar, like Notifikasi and Profil. The list keeps everything it has today: search, the new-message button, paging, pull-to-refresh, the row badges and the re-read on return. It loses its back arrow, because it is no longer pushed. Its header is the title "Pesan" with no actions, so there is no bell.
- **The Pesan item shows a number.** The number is how many of your conversations have unread messages, by the same rule as the row badges, so the two never disagree. It shows only above 0, and above 99 it reads "99+". The number stays while Pesan is selected, like the Notifikasi badge. The Notifikasi badge does not change.
- **A count endpoint.** `GET /api/v1/conversations/unread-count` returns `{ "count": n }`: the caller's active conversations whose `unread_count` (the list's rule: partner messages since the caller last read, none from a blocked or shadow-banned partner, none redacted) is above 0, capped at 100. Like the list and the Notifikasi count, it is not rate-limited.
- **When the number is read.** The shell reads it when it is created, on each push arrival, on each return to the foreground or from a pushed screen (a thread, "Pesan baru"), and when you leave the Pesan section: the same moments as the Notifikasi count, with Pesan in place of Notifikasi. It is never polled. When the number changes while the list is open and names conversations the list lacks, the list re-reads itself silently, as Notifikasi does.
- **One way in.** The chat icon leaves the Home app bar, since Pesan in the bar is the way in, and `ConversationListRoute` is removed. The search icon stays. A thread opened from Pesan, or "Pesan baru", is still pushed over the shell, and back returns to Pesan.
- **Guest home.** The guest bar follows the signed-in bar (frame 21's caption ties both bars to the running app): it gains Pesan, which opens the existing chat login sheet ("Masuk untuk mengirim pesan") without changing the selection, and the guest app bar loses its chat icon.
- **Shipped text this replaces:**
  - `mobile-home-tab-host`: three sections, and the Home app bar's "Pesan" action.
  - `mobile-chat`: the list is reached through `ConversationListRoute`, has a back arrow and is pushed onto the root stack.
  - `mobile-guest-browse`: the guest top bar's chat action and the three-section guest bar.
  - `mobile-design-system`: the files that may not declare a `Scaffold` gain the list screen; the nav labels gain Pesan.

Not in this change: the online dot, message-text search, the bell in the Pesan app bar, a number on the Notifikasi badge, live (realtime) updates of the Pesan number.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `chat-conversations`: ADDED `GET /api/v1/conversations/unread-count`.
- `mobile-home-tab-host`:
  - the section shell has four sections, Pesan third;
  - ADDED the Pesan section with its unread number and the moments it is read;
  - REMOVED the Home app bar's "Pesan" action.
- `mobile-chat`: the list renders as the Pesan section body (no back arrow, no `Scaffold`, no app-bar actions); `ConversationListRoute` is retired from the routes.
- `mobile-guest-browse`: the guest bar gains Pesan (the chat login sheet); the guest top bar keeps only search.
- `mobile-design-system`: the single-`Scaffold` rule names the list screen; the nav-label language rule names Pesan.

## Impact

- **Backend:** `ChatRepository` (one count query over the list's own select), `ChatService`, `ChatRoutes`, `ChatDtos`. No migration, no new secret, no new dependency.
- **Wire:** additive only, one new read route.
- **Mobile:**
  - `screens/shell/` (`Section`, `AppShellScreen`, `AppShellViewModel`);
  - `screens/chat/ConversationListScreen` (section body) and `ConversationListViewModel` (hears the shell's count, the Notifikasi pattern);
  - `chat/ConversationsFlow` and its API client (the count);
  - `screens/routing/` (`NavKeys`, `AppNavSerialization`, `AppEntryProvider`);
  - `screens/guest/GuestHomeScreen`;
  - strings and the `chat_bubble` nav vectors in `:shared:resources`.
  - Not touched: `ChatThreadViewModel.kt` and the realtime subscriber (STG-52 works there).
- **Docs:** `docs/03` (Chat List, its unread badge, the guest wall line), `docs/05` (the chat endpoint list), the mockup board (the frame 1, 2 and 21/22 tags and the guest bars).
- **Admin:** none.
- **Staging:** no migration. No branch deploy: branch deploys and staging writes go through the hub with the operator's yes, and the read route carries no data risk. The merge deploys it; after the merge, a staging smoke: 401 without a token, 200 `{count}` with one.
- **Base:** branched from `chat-read-receipts` (PR #738) and rebased onto `main` once #738 merges. The `mobile-chat` blocks it modifies are byte-identical on `main`, so the rebase does not change them.
