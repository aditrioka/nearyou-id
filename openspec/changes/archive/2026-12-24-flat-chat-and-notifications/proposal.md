## Why

Chat and Notifikasi still use the old measures. The first conversation starts at 202 dp of a 914 dp screen, because a title row and a 56 dp search field stand above it. In a thread every bubble carries its own time line, so seven short messages fill the screen, and an open keyboard covers the newest one. Notifikasi shows only the type of an event, not who caused it, and its header is a long text button that wraps at large text.

This is one of the changes for the approved redesign (mockups of 24 December 2026). `compact-shell-bars` built the top and bottom bars and `flat-post-rows` the shared rows and states. This one applies them to the chat screens and Notifikasi.

## What Changes

- **One 48 dp top bar** on Pesan, the thread, "Pesan baru", the conversation picker and Notifikasi.
- **Conversation list:** a 40 dp search pill and 44 dp avatars. The time stands on the name line and the unread number on the preview line. The new-message button is a blue circle.
- **Thread:** messages of one person that follow each other form a group with one time below it. The input is one pill with the send button inside.
- **The newest message stays visible** when the keyboard opens.
- **Notifikasi:** flat rows with a thin line. The type icon stands left without a circle, the person's avatar above the text, the time at the right. Unread rows have a light blue background instead of a dot. "Tandai semua dibaca" is an icon button with that name for screen readers.
- **Empty states** have an icon, and the empty conversation list has a "Pesan baru" button.
- **One shared pill field:** the search field and the chat input are built on it, so the search field on Cari becomes the same pill.

What the screens do does not change: loading, sending, search, read state, menus, reports, the notification prompt in the first chat and the sideways swipe stay as they are.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-chat`: the top bars, the conversation row, the search pill, message groups with one time, the read tick per group, the pill input, the list anchored at its newest message, the empty states.
- `mobile-notifications-list`: the top bar with the icon button, the flat row with the actor's avatar, the unread background, the lines between rows, the empty state's icon.

`mobile-chat-embedded-posts` needs no change: the shared-post card keeps its behavior and only its container changes.

## Impact

- `:mobile:app` common code: `screens/chat`, `screens/notifications`, and in `ui/components` the new `PillTextField` and `SearchField`.
- `AppEntryProvider.kt`: one guard on the thread's back arrow. Quick presses emptied the back stack and closed the app (found while checking this change on the emulator; `main` has it too).
- Cari (`mobile-search`) gets the pill through `SearchField` and keeps its layout until its own change.
- `:shared:resources`: no new string and no new icon.
- Docs: `docs/03-UX-Design.md`, `docs/11-Engineering-Standards.md` § 2.1, frames 2, 4 and 5 of the screens mockup board.
- No backend, wire, schema or dependency change, and no admin surface. The actor's username for the avatar color is already in the notifications response. Shared code uses no Compose 1.12 API (Android stays on 1.11.1).
