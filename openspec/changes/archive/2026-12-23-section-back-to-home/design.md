## Context

- `AppShellScreen` holds the selected `Section` in `rememberSaveable` and swaps the body with `when`. Sections are not routes (docs/11 § 2.3), so the root `NavDisplay` sees one entry and leaves back to the system.
- `NavigationBackHandler` (navigationevent-compose) is the registered way to handle back inside a screen; `OnboardingScreen` uses it. On iOS the same API receives the start-edge swipe.
- `SharedLabelSize` (`chat-bottom-nav-section`) is a `TextAutoSize` that gives equally wide items one font size at which every label fits on one line.
- `ChatThreadViewModel` reads the partner on creation, on a pull and after a block. Its realtime loop reloads the first page by itself after a failure, but never the partner.

## Goals / Non-Goals

**Goals**
- Back on a section lands on Beranda through the same state change as a tap.
- The four defects fixed at their cause, each with a test that fails without the fix where the test setup can show it.

**Non-Goals**
- A history of visited sections (back always goes to Beranda, never to the previous section).
- Any animation for the section change; a tap has none.
- Keeping a section's scroll position or feed tab across a switch. See D2.

## Decisions

### D1: One back handler in the shell, gated on three facts

`AppShellScreen` declares one `NavigationBackHandler` before its `Scaffold`, whose completion sets `selectedSection = Section.Home`, the assignment a tap on Beranda makes. It is enabled only when all three hold:

- **the section is not Beranda.** Otherwise the event falls through and the system closes the app, with its own predictive animation;
- **`HomeRoute` is the top entry of the root stack** (`isTopEntry`, passed by `appEntryProvider`, which owns the stack). Handlers run last-registered first, so the shell's handler beats `NavDisplay`'s own while both are composed. A probe with a real `NavDisplay` showed the effect: back pressed while a pushed screen was still sliding in changed the section underneath and left the pushed screen open. The entry's lifecycle cannot tell the two directions apart, since it is capped at `STARTED` both while a screen opens and while it closes; the stack can. While a pushed screen closes, `HomeRoute` is already on top, so a second back selects Beranda instead of leaving the app;
- **the platform is Android** (the existing `devicePlatform`). iOS has no system back, and its edge swipe would otherwise start switching sections.

A handler inside a section registers later than the shell's and so still wins. Sheets, dialogs and the keyboard receive back in their own window first.

*Alternatives*: making sections `NavKey`s, which docs/11 § 2.3 rules out; handling it in `NavDisplay`'s `onBack`, which does not run for a stack of one.

### D2: Back resets what a tap resets

A tap on another section disposes the old section's content, and with it the list position and the selected feed tab: returning to Beranda shows Sekitar from the top. That is how `main` behaves today (checked with a test). Back takes the same path, so it does the same. Keeping positions would change every section tap and needs a rule for new items that arrive above a kept position (Notifikasi and Pesan reload when their badge rises), so it is a separate decision.

### D3: Reuse `SharedLabelSize` for the feed tabs

`SharedLabelSize` moves unchanged to `ui/components/` with a small `rememberSharedLabelSize(labels, style)`, and `HomeFeedTabRow` passes it to its three labels with `maxLines = 1`. At normal text size the shared size is the `titleSmall` size, so the row does not change.

*Alternative*: Material 3's `PrimaryScrollableTabRow`. It has its own edge padding and minimum tab width, so the row would look different at normal size unless the code measured the labels and switched between two rows. At large sizes "Global" would start off screen. More code, and it reads worse.

`FollowListScreen` and `ProfilePostsSection` have two tabs, each half the width. They are checked on a device at the largest text size on a narrow screen and get the same call only if a label breaks there.

### D4: Clear semantics before the click

On one layout node, `clearAndSetSemantics` clears what comes after it in the modifier chain. `clickable(...).clearAndSetSemantics {}` therefore keeps the click action and drops only the initials: a button without a name. The order is swapped. It is the only `clickable` in `commonMain` with this order.

### D5: A missing partner is read again when a first page loads

A `Loaded` first page proves the connection works. If no partner read has succeeded yet, the ViewModel waits for the read in flight, if any, and reads once more if it failed too. Every automatic recovery goes through the first-page load (the realtime loop, a rejoin, a return to the screen), so one place covers all of them.

- A normal open costs no extra request: the read in flight is awaited, not repeated.
- A pull replaces the read in flight. `readPartner` stores the new read before it cancels the old one: on the immediate main dispatcher the cancel wakes the waiting code at once, and in the other order it would still see the old read and start an extra one.
- A server that keeps refusing the partner read costs at most one extra read per first-page load.
- The rules for masked partners and for a block in this visit stay in `applyPartner`, which every read goes through.

### D6: The badge replaces its number in the spoken row

The badge sets its description with `clearAndSetSemantics` instead of `semantics`, so the merged row has the description and not the digits. Compose for iOS passes VoiceOver only the first five text parts of a clickable element: with a Premium badge the digits were the dropped sixth, without one they were the spoken fifth. The number stays in the unmerged tree, where tests find it.

## Standards conformance

- Navigation: docs/11 § 2.3 as registered (`NavigationBackHandler`, sections as state, no new route). No new pattern; § 2.3 gains one sentence on the top-entry gate from D1.
- UI: the one shared-size pattern is reused, not duplicated, so the Pattern Registry stays as it is.
- State: `ChatThreadViewModel` keeps its one `chrome` signal.

**Layers (docs/12)**: mobile only. No wire field, no backend and no admin surface is involved, and nothing is deferred.

## Risks / Trade-offs

- [A predictive back gesture on a section shows no preview of Beranda] → accepted: a tap has no animation either. On Beranda the system's own back-to-home preview stays, because the handler is off.
- [The feed tab underline keeps the width of the unshrunk label] → checked on a device at the largest size; it never exceeds the tab.
