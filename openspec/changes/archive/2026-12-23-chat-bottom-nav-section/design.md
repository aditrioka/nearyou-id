## Context

The authenticated shell (`AppShellScreen`, the `HomeRoute` entry) is one `Scaffold` with a three-item `NavigationBar` (Home / Notifikasi / Profil). The selected section is a `@Serializable` `Section` enum in `rememberSaveable`, and the body swaps on it, so every `viewModel { }` inside resolves to the `HomeRoute` store and survives section switches (`mobile-home-tab-host`, docs/11 § Pattern Registry "navigation"). The Notifikasi item carries an unread badge owned by the shell-scoped `AppShellViewModel`, which re-reads `GET /api/v1/notifications/unread-count` at four fixed moments and is never polled.

The conversation list (`ConversationListScreen`, mockup frame 2) is a root-stack overlay: the Home app bar's chat icon pushes `ConversationListRoute`, the screen owns a `Scaffold` with a back arrow and the new-message button, and its `ConversationListViewModel` is scoped to that route. A row tap pushes `ChatThreadRoute`; the button pushes `NewMessageRoute`.

The board draws the end state: frames 1 to 4 have four sections, Beranda / Notifikasi / Pesan / Profil, the Pesan item carries "2" (frame 2 has two unread rows), and frame 1's Home app bar has no chat icon. Frame 2 also draws a bell with a count in the Pesan app bar; the operator ruled that out on 2026-12-18. Frame 21's caption ties the guest top bar and bottom sections to the running app ("mengikuti app yang sudah jalan"), which now has four sections.

## Goals / Non-Goals

**Goals**
- Pesan as the third of four sections, showing the existing list inside the shell.
- An unread number on the Pesan item that always agrees with the row badges.
- One way into the list.
- The guest bar matching the signed-in bar.

**Non-Goals**
- A bell, or any action, in the Pesan header.
- A number on the Notifikasi badge (it stays a dot).
- Realtime updates of the Pesan number. The app has no per-user realtime channel; the number follows the same re-read moments as the Notifikasi badge.
- The online dot and message-text search (#590, deliberate omissions).
- Any change to `ChatThreadViewModel.kt` or the realtime subscriber (STG-52 works there).

## Decisions

### D1. A fourth section, third in the bar

`Section` gains `Pesan`, declared between `Notifikasi` and `Profil` so the enum reads in bar order. The enum is saved by name, so a selection saved before this change (`Home`, `Notifikasi`, `Profil`) still restores. The bar item uses the Material `chat_bubble` glyph, outlined when unselected and filled when selected (bundled vectors, the D4/D10 icon rule), with the label `section_chat` ("Pesan") and its own icon description. The colors are the shell's `nearYouNavigationBarItemColors()`.

### D2. The list becomes a section body

When Pesan is selected the shell body renders `ConversationListScreen` in place of a pushed route. To live inside the shell it follows the section-body contract of `NotificationsScreen` and `HomeScreen`:
- no `Scaffold` and no `TopAppBar` of its own (the single-`Scaffold` rule in `mobile-design-system`);
- an in-body header in the Notifikasi style (a row with 16/8dp padding and the title in `titleLarge`, `NotificationsScreen`), so switching between the two sections does not shift the content; the title is "Pesan", with no navigation icon and no actions;
- the new-message button overlaid at the bottom end of the body (the `ComposerFab` placement in `HomeScreen`);
- `imePadding()` under the shell's consumed insets, so the search field lifts above the keyboard by the keyboard height less the bottom bar it covers.

The screen loses `onBack`. Its `ConversationListViewModel` gains only the count bridge (D6); it now resolves to the `HomeRoute` store, so the loaded list, the search text and the scroll position survive section switches, and the list loads only the first time Pesan is shown. Its `LifecycleEventEffect(ON_RESUME)` stays: a lifecycle observer added while the host is resumed receives the resume at once, so each return to the section after the first is a silent re-read under the existing `onResumed()` contract, just like a return from a thread.

### D3. One way in: the Home chat icon and `ConversationListRoute` go

With Pesan in the bar, the Home app-bar chat icon would be a second door to the same screen. (Frame 1 draws no app-bar actions at all; search stays because it has no other door.) The icon and its `chat_open_action` string go; the search icon stays. `ConversationListRoute` has no caller left, so the `NavKey`, its `SerializersModule` registration, its `entry<>` and the comments that link it are removed. The row-tap and new-message callbacks move to `AppShellScreen`, which already hoists `onOpenChatThread` for notification deep links; the call site adds `onNewMessage`. A thread or "Pesan baru" opened from Pesan is still pushed onto the root stack, and back returns to the shell with Pesan still selected. A chat notification still pushes the thread over whichever section is selected.

### D4. The number: conversations with unread messages, counted by the server

The number is how many conversations have at least one unread message, not how many messages. Frames 1 to 4 show "2" while frame 2 has two unread rows (2 and 1 messages), and a message total would add up row counts that are each capped at 100.

The server counts it. The list pages 50 rows at a time, so the app cannot sum it, and the shell should not load the list to draw a badge. `GET /api/v1/conversations/unread-count` wraps the list's own select, so there is one definition of "unread":

```sql
SELECT COUNT(*) FROM (
  SELECT 1 FROM ( <CONVERSATION_LIST_SELECT> ) l
   WHERE l.unread_count > 0
   LIMIT 100
) capped
```

The query inherits the list's rules unchanged:
- only conversations both people are still in;
- a block in either direction, or a shadow-banned partner, counts 0;
- redacted messages never count.

It also inherits the list's lint posture: `BlockExclusionJoinRule` checks the shared `CONVERSATION_LIST_SELECT` literal on its own, where it passes on the bidirectional `user_blocks` pair inside the unread `CASE`; the wrapper reads no protected table, so the count function carries no `@allow-no-block-exclusion` marker (one would only exempt a future read added there). A conversation that has no messages has nothing unread, so the list's "shown only to the opener" rule needs no copy here. A soft-deleted partner is not zeroed: the list shows that row as a deleted account with its unread count, and the count includes it the same way. The response is `{ "count": n }` with `n` capped at 100, the `UNREAD_COUNT_CAP` convention ("100" means "100 or more"); the app shows "99+" above 99, reusing `chat_unread_overflow`.

The literal route `/api/v1/conversations/unread-count` sits beside `/api/v1/conversations/{conversation_id}`; Ktor's router prefers the constant segment, and a test pins that. The route is mounted under `authenticate(AUTH_PROVIDER_USER)` with the other chat routes, so the ban and suspension gates apply. It is not rate-limited, like the list and `GET /api/v1/notifications/unread-count` (`docs/05`: chat GET endpoints are not per-endpoint rate-limited); a test pins that behaviourally, many calls in a row and never a 429 (the `PostDeleteRoutesTest` precedent).

Cost: one full traversal of the caller's active conversations, with the unread probe (bounded by `LIMIT 100` matching rows on `chat_messages_conv_idx`) per conversation: about the cost of paging the whole list in one request. The outer `LIMIT 100` stops early only once 100 conversations qualify. It runs only at the shell's re-read moments (D5). `ponytail:` full traversal per call; if it measures slow, prefilter on `c.last_message_at > me.last_read_at` (every insert bumps `last_message_at` in the same transaction, so the result cannot change).

### D5. Who reads the number, and when

`AppShellViewModel` owns it beside the Notifikasi count, through a new `ConversationsFlow.unreadConversationCount(): Int?` (`null` on any failure). It reads at:
- construction;
- each push arrival on `NotificationArrivalSignal` (every typed push, chat pushes included), excluding the value current at construction, with a burst during an in-flight read conflated to at most one trailing read;
- each `ON_RESUME` after the first: a foreground return, or a pop from a thread or "Pesan baru";
- the Pesan section leaving composition (a `DisposableEffect` `onDispose`, the Notifikasi idiom): a switch to another section, or a screen pushed over the shell from Pesan (a thread, "Pesan baru"). The push case reads before the thread's mark-read, so it changes nothing; the return's resume re-read then corrects the number. Notifikasi already pays the same extra read.

Arrivals and resumes read both counts. Leaving Notifikasi reads only the notification count; leaving Pesan reads only the chat count. The two reads are independent: each count has its own arrival collector, so one failing or stalling leaves the other alone. Within one count, reads may overlap (an arrival during the construction read) and the last to finish wins; this is how the Notifikasi count behaves today, and the next trigger corrects a stale value. Nothing derives the number locally and nothing polls it.

`AppShellUiState` gains `chatUnreadCount` beside `unreadCount`; the Pesan item shows the badge when it is above 0.

### D6. The list hears the shell's count

`docs/11` § 2.3 registers one pattern for "a shell-owned signal that the server holds newer data for a section": Notifikasi gets its badge count as a parameter and reloads when the count changed and exceeds the unread rows it holds (`mobile-notifications-list` § "A changed unread count that exceeds the loaded unread rows reloads the list"). Pesan reuses it, or the badge and an open list could disagree: a push lands while Pesan is open, the number rises, and the list does not move until the next resume.

`AppShellScreen` passes `chatUnreadCount` to `ConversationListScreen`, which forwards it with `LaunchedEffect(viewModel, count) { viewModel.onUnreadConversationCount(count) }`. The rule is the Notifikasi rule with two substitutions:
- the baseline is the number of loaded rows with `unreadCount > 0`;
- the reload is the list's existing silent re-read (`onResumed()`'s path), which follows the cursor over every loaded row and replaces the list once, not a page-1 reload.

The first report is only recorded; an unchanged count, or one the loaded unread rows cover, reads nothing; a qualifying report during an in-flight read queues one trailing re-read, which runs only if the settled list still falls short. A section return already runs one silent re-read on its resume, so the count reported on entry usually lands during it and is settled by it.

### D7. The badge, and while Pesan is selected

The Pesan badge is an M3 `Badge` with the number ("99+" above 99) and a screen-reader text, "{n} percakapan belum dibaca" / "Lebih dari 99 percakapan belum dibaca" (new strings; the row badge's strings say "pesan", which would misstate the unit). The text is the nav item's own `stateDescription`, not the `Badge`'s: M3 clears the icon slot's semantics when the item has a label, so a badge description never reaches TalkBack or VoiceOver. The shipped Notifikasi dot had the same gap and moves the same way. It stays while Pesan is selected. The board leaves the active item's badge out in both frame 2 and frame 4, but the shipped Notifikasi badge stays while selected, and the two items should behave alike.

The fourth item leaves each label less room, so at font scale 2.0 "Beranda" and "Notifikasi" wrapped mid-word and pushed their icons out of the bar. The labels are now one line at one shared size: the largest at which all four fit, never below the label's normal size (at a font scale below 1.0, never below its scaled size). Compose's step-based auto-size alone gives each label its own size (7.9, 6.6, 11.5 and 12 sp at scale 2.0 on a 360 dp bar), and a custom `TextAutoSize` cannot lay out another text: `performLayout` ignores the text it is given. So `SharedLabelSize` measures all four labels with a `TextMeasurer` and hands every item the same size.

### D8. No bell

The Pesan header has no actions (operator, 2026-12-18). Frame 2's bell is not built; the Notifikasi item is the way to notifications. The tag on frame 2 says so.

### D9. Guest home

`GuestHomeScreen` reuses `SectionBar` and `HomeBrandTopBar`, so it gets the fourth item for free and must handle it: tapping Pesan opens the existing `GuestWallAction.Chat` sheet ("Masuk untuk mengirim pesan") without changing the selection, as Notifikasi and Profil do. The guest bar shows no badge. Because `HomeBrandTopBar` loses its chat icon (D3), the guest top bar keeps only search, and the gated-action table's "Chat" row moves from the top-bar action to the Pesan section. No guest request is added.

### D10. Docs and board

- `docs/03`:
  - § Chat List (Pesan): Pesan is a bottom-nav section, and its item shows the number of conversations with unread messages.
  - § Chat List Unread Badge: the nav number uses the same rule.
  - The guest wall line gains Pesan.
- `docs/05`: the chat endpoint list gains the count route.
- The mockup board:
  - frame 1 and frame 2 tags move from "Usulan" to shipped; frame 1's tag notes that the app shows a dot on Notifikasi (the frame draws "3") and keeps the search icon;
  - frame 2's tag notes that the bell is not built;
  - frames 21 and 22 draw the four-item guest bar and the guest top bar without the chat icon.

## Pattern Registry (docs/11)

No new pattern.
- **Navigation:** a fourth section follows the section-shell pattern: a `Section` value, a `when` branch, no section `NavKey`.
- **State:** the badge follows the shell-scoped `AppShellViewModel` badge pattern (fixed re-read moments, no polling), and the list hears it through the registered shell-signal pattern (§ 2.3, D6).
- **Data:** the count follows the existing `ConversationsFlow` → API client layering.
- **Backend:** route → service → repository.

Retiring `ConversationListRoute` removes a route; it adds none.

## Risks / Trade-offs

- **A back stack saved with the list open cannot be decoded by the new build.** `rememberNavBackStack` has no decode guard, so restoring a saved `ConversationListRoute` would throw. Saved state is not expected to cross an app update (Android drops the task's saved state when the package is replaced; the iOS app keeps none across launches); task 7.3 checks the Android case by updating an install with the list open. The app is pre-launch, so a guard or a kept dead route is not worth adding unless that check fails.
- **Two reads per arrival or resume.** Each push arrival and each resume now reads both counts. Both are single-row reads and neither is polled.
- **The number can trail a message that arrives while the app stays in the foreground on another screen with no push.** Chat pushes reach Android; iOS records no arrivals until its push lane is live (#258). The next resume, section switch or push corrects it. A live number would need a per-user realtime channel, which is out of scope.
- **One message lights both badges.** Each message also writes a `chat_message` notification row (`chat-conversations`), so Notifikasi and Pesan both show it, and reading the thread does not mark that notification read. This is today's behaviour for Notifikasi and the board draws both badges together (frames 1 to 4); merging them is out of scope.
- **The list's view model now lives as long as the shell.** It holds at most the rows already loaded; it was already alive for as long as the list was open.

## Migration Plan

No migration. The count route and the app change ship together; an older app build never calls the route, and the new build needs it only for the badge (a failed read shows no badge).

## Decisions to confirm

The three product calls, recommended above and to be confirmed by the hub before code:
- the Home chat icon goes (D3);
- the number counts conversations, not messages (D4);
- the badge stays while Pesan is selected (D7).
