## Why

Mockup frame 5 shows where the chat partner is ("Jakarta Selatan") under their name and a three-dot menu in the thread header. The app has neither ([#590](https://github.com/aditrioka/nearyou-id/issues/590)). Without the menu, a person who is being harassed in a chat has to leave the thread and find the other person's profile before they can block or report them. And the one-time notification prompt only appears after the user sends a message: someone who only receives messages, or who only shares a post through the share picker, is never asked. So they never get a push for a reply.

This is the second of four changes that finish the missing chat elements of frames 2 and 5 (STG-9). The operator approved the scope on 2026-12-18, including the city as an explicit exception to the rule that location comes only from `display_location`.

## What Changes

- **Partner city.** `GET /api/v1/conversations/{id}` carries an optional `partner.location_city`. It comes from the rule the profile header ships (`user-profile-read` § "The header location is the newest visible post's city"), and that rule is moved into one SQL fragment that both reads use, with the person lookup and the block check inside it. It is absent when the partner is private and the caller does not follow them, when either person has blocked the other, and when the partner is hidden or deleted. The list endpoint does not carry it. The thread header shows a pin and the city under the name, with no distance. Without a city it shows the `@username`, as today.
- **Thread identity from the server.** The thread reads its conversation by id on entry, so the header shows the partner's current name, badge and city, not only what the route carried.
- **Thread menu.** A three-dot button in the header opens "Lihat profil", "Blokir @{username}" and "Laporkan". These reuse the profile's block and report seams, dialogs and copy. "Laporkan" reports the user. After a block, the thread stays open with its history, shows the send-blocked banner, and the menu keeps only "Laporkan". "Lihat profil" goes back to the profile when the thread was opened from it. A hidden or deleted partner gets no menu.
- **Notification prompt.** The one-time rationale and permission request also appear the first time a thread shows a stored message: one the user received, sent or shared. Today only a send in the thread triggers it. The requirement is renamed "First-message notification-permission prompt"; its text now states the shipped `NOT_DETERMINED` check, and its first-send scenario starts from an install that has not seen the prompt.

Not in this change: read receipts and their setting (next change), the Pesan bottom tab, the online dot, distance to a person, and message-text search.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `chat-conversations`: the by-id read carries `partner.location_city`.
- `mobile-chat`: the thread header reads the conversation by id and shows the city; the header menu with "Lihat profil", "Blokir" and "Laporkan"; the notification prompt also follows a received or shared message.

## Impact

- **Backend:** `ChatRepository` (by-id query), `ChatRoutes`, `ChatDtos`, and `JdbcUserProfileReader`, whose city expression moves into a shared fragment. No migration. No new endpoint.
- **Wire:** additive. `partner.location_city` is absent when there is no city to show.
- **Mobile:** `ConversationsApiClient` DTO, `ChatFlow` / `ChatRepository` (a partner read), `ChatThreadViewModel`, `ChatThreadScreen`, `ChatThreadBars`, `BackStackExtensions` and the `AppEntryProvider` thread entry (opens the profile), one string.
- **Docs:** `openspec/project.md` (the city exception, under "Coordinate fuzzing"), `docs/02` § 5, `docs/03` (thread header, block and report entry points, notification prompt), `docs/05` (by-id read), `docs/06` (where a person's city appears), the mockup board's frame 5 tags. Two dates of the reserved-display-names decision are corrected on the way (`docs/06` and that change's archived proposal say 2026-12-20; it was 2026-12-18).
- **Admin:** none. A report from the menu is a `user` report, which the report queue already handles.
