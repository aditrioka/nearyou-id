## Context

The screens own their logic in ViewModels that this change does not touch. What changes is the composables in `screens/chat` and `screens/notifications`, and one display field in the notification projection.

What must keep working: the kept position of both section lists, `PinToTopOnPrepend`, pull to refresh from every state, the thread's tail follow and load-older (#565), the notification prompt of the first chat, one spoken element per row with at most five parts (VoiceOver), and the sideways swipe that is no tap.

## Goals / Non-Goals

**Goals:** the look of mockup images 07, 08 and 09, and a newest message that the keyboard never covers.

**Non-Goals:** tablet columns, the shared-post card, Cari's layout, other text fields, new server data.

## Decisions

### D1: One pill field for search and chat

The Material `TextField` is at least 56 dp high and has no slot that keeps a button inside a 48 dp pill. `PillTextField` in `ui/components` wraps `BasicTextField`: a rounded `surfaceContainerHigh` background, `rowText`, a placeholder, and slots before and after the text. It is at least 48 dp high, so the whole field and its buttons are full touch targets. For search the background is drawn 4 dp in from the top and bottom, so it looks 40 dp high and still fits the 48 dp top bar.

`SearchField` keeps its parameters, tags and behavior and loses `shape` and `colors`, which only the conversation list used.

*Alternative:* the Material field with a decoration box and its own paddings. It needs the experimental `DecorationBox` with fourteen arguments to reach the same picture. Rejected.

### D2: The thread is a reversed list

`LazyColumn(reverseLayout = true)` holds the newest message as item 0. A reversed list keeps its bottom edge in place when its height changes, so opening the keyboard, a banner or the shared-post preview moves the messages up with the input in the same frame. It also makes older pages an append at the end, which cannot move the reader.

The tail follow stays, with item 0 as its target: a new newest row scrolls to it, and a list that came back shorter after process death starts there again. The first positioning disappears, because a reversed list starts at its newest item. A short thread still starts at the top of the screen (`Arrangement.spacedBy(3.dp, Alignment.Top)`). Its rows fade in but have no placement animation (`animateItem(placementSpec = null)`): the list counts from its bottom, so the animation would throw a short thread up and back at every height change.

*Alternative:* keep the list and scroll by the height difference when the viewport changes. It corrects one frame late and has to treat the end of the list differently from the middle. Rejected.

### D3: Message groups

A pure function decides whether a row is the last of its group. It is, when any of these is true:

- there is no newer row;
- the newer row is from the other person;
- the newer row starts a day;
- the newer row's read state differs, so the double tick marks exactly the messages that were read;
- the newer row came more than 15 minutes later.

The last rule is not in the mockup, whose messages are 7 minutes apart. Without it a message from the morning and one from the evening would share the evening's time.

Only the last row draws the time and the tail corner. The result needs only the two neighbors, so it is computed where the list is built and is no field of the row model.

### D4: The thread header keeps the bar at 48 dp

Two lines of 15 and 12 sp need 35 dp at normal text and 70 dp at 200%. The shared bar is 48 dp at every text size. The header's text therefore grows up to 1.35 times and no further. The bar's other option, a higher bar for one screen, would break the rule that all bars have one height. The full name is in the profile, one tap away.

### D5: The notification row

The row shows the type icon in its own 28 dp column. When the copy names a person, that person's 30 dp avatar and the time share the first line and the text follows. Otherwise the text and the time share the first line. The copy decides, not the server field: a system notice such as a hidden post names nobody, so it shows no avatar even if an actor name arrives. `NotificationRow` gets `actorUsername` next to `actorName`: both are display strings, and the avatar color comes from the username everywhere in the app. The two UUIDs stay out of the model.

Unread rows have `primary` at 7% as background. The "Baru" heading above them says the same in words, so the state does not depend on color alone.

While a tapped row is being resolved, its progress circle takes the place of the type icon, so nothing in the row moves.

### D6: "Tandai semua dibaca" as an icon

The bar has room for the title and one icon at every text size, so the wrapping header and its rule go. The button keeps its name as content description and is shown only while there are rows, as before.

### D7: Empty states

The conversation list's empty text says "Ketuk tombol Pesan baru untuk memulai". The round button has that name only for screen readers, so the state gets a button with the words on it. The other empty states get an icon and no button, because there is no next step to offer there.

## Standards conformance

- Reuse first (`docs/11` § 2.1): `NearYouTopBar`, `ListStates`, `UserRow`, `LetterAvatar`, `PremiumBadgeIcon`. `PillTextField` is new and replaces two field looks; the section's list names it.
- State (§ 2.2): no ViewModel, flow or navigation change.
- Tokens: the shared text styles; no new color.

**Layers (docs/12):** mobile only. Every value on screen is already sent by the server.

## Preflight

- **Human-required tasks:** none. No credential, console or store step.
- **Cohesion:** `actor_username` is shipped (`in-app-notifications`), and the DTO already reads it.
- **Tests:** every scenario maps to a Robolectric or common test. The keyboard, look and motion are checked on the emulator (`tasks.md` § 6).

## Risks / Trade-offs

- [A reversed list turns every index around] → the #565 tests (older page, chip of an earlier day, realtime while scrolled up, process death) stay and are rewritten against message texts instead of indexes.
- [`SearchField` changes on Cari before its own redesign] → the owner of that change was told; its call site and tests stay as they are.
- [A single-line bubble is 36 dp high] → Compose widens the long-press target to 48 dp, and the bubble has no other action.
- [A reply composer that looks like the chat input stays separate for now] → it belongs to the change that redesigns post detail, which can take `PillTextField`.
