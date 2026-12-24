## Context

The shell (`AppShellScreen`) owns the one `Scaffold`: a 64 dp logo bar on Beranda, an 80 dp `NavigationBar`, and a body with the open section. `HomeScreen` draws the feed tab row and a pager. The guest home is a second shell that reuses the same pieces. The approved mockups and their measured sizes are the target for look and motion; behavior on `main` wins where they differ.

What must keep working: sections and feeds return as they were left (`keep-section-position`), Android back on a section selects Beranda, a tap on the open section scrolls up, predictive back, edge to edge, one inset owner, and a sideways swipe that is no tap (`sidewaysSwipeIsNoTap`).

## Goals / Non-Goals

**Goals:** the frame, its motion, and the shared top bar with few parameters.

**Non-Goals:** post rows, loading skeletons, empty and error states, the look of the search field and results, and the bars of all other screens. They follow in the changes that own those screens. Tablet layout is a later change.

## Decisions

### D1: Bars that hide shrink, they do not float

A hidden bar gives its height back to the layout (`Modifier.layout`), and a scroll up of the finger first takes the bars away and only then scrolls the list. That is how Material 3's own `enterAlways` bars work.

- The content moves with the finger 1:1, as in the mockup.
- The saved scroll position of a feed does not know about the bars, so `keep-section-position` and `PinToTopOnPrepend` stay as they are.
- The composer button and the snackbar follow the bottom bar without code of their own, because the `Scaffold` padding changes.

One detail: the list node keeps its place on the screen, clipped, with its own top padding for the part of the bars that is shown (`movesHidingBars` + `behindHidingBars`). Compose 1.11 measures a fling against the list's own position and adds the list's movement once more, so a list that moved with the bars was flung at twice the speed of the finger. A test on the guest feed guards this.

*Alternative:* bars that float over a full-height list. Then every list, state, refresh indicator and snackbar needs the bar height as padding, and "first visible row" means a row under a bar. Rejected.

*Why not `TopAppBarScrollBehavior`:* it settles by how much is hidden, not by the last direction, and knows one bar. The state here is one offset for three bars, about 60 lines (`ui/components/HidingBars.kt`).

**Rules.** The offset runs from 0 to 96 dp (logo bar and tabs). The bottom bar, 48 dp plus the gesture area, moves in proportion. Only a feed that can still scroll down hides the bars. When the finger and the fling are done, a half-hidden set of bars settles within 200 ms in the last direction. The bars come back at once when the section changes, and animated on a tap on Beranda, when the pager moves, and when the list leaves the screen. They do not hide while TalkBack or VoiceOver runs, as the Material guidance asks: a control that is gone cannot be found by swiping.

The feed list itself connects to the bars (`PostFeedList`, through `LocalHidingBars`), because it knows whether it can scroll. The local is set by `HomeScreen` and the guest home only, so the same list on a profile leaves the bars alone.

### D2: Cari is a section, `SearchRoute` goes

`Section.Cari` sits between Home and Notifikasi. `SearchScreen` loses its `Scaffold`, its back button and `onBack`. Android back selects Beranda by the existing rule. `SearchViewModel` now lives as long as `HomeRoute`, so the query and results stay, as for every section.

Two things need care. The first is the tier: it was read each time the route opened. It is now read again each time the section opens, unless the viewer is already known Premium. Otherwise a viewer whose Premium started elsewhere would keep seeing the upsell.

The second is the countdown of the search limit: it ran in the composition and would start again at the full wait on every return. The ViewModel now holds a monotonic time mark of the answer.

A back stack saved by an older build that contains `SearchRoute` cannot be decoded. The app is not released, and the restore falls back to a fresh start only on the developer's own devices. Accepted.

### D3: The feed tab row is our own

Material's `PrimaryTabRow` gives three equal widths, and "Sekitar 20 km" with its arrow does not fit a third of 360 dp. `PrimaryScrollableTabRow` derives the underline from the intrinsic width, which a minimum tab width breaks. The row is therefore a `Row` of `selectable` tabs with `Role.Tab`: shares of 1.35, 1 and 1, at least as wide as the text, in a horizontal scroll. At normal text it fills the width and does not scroll; at 200% the labels keep their size and the row scrolls. The underline is drawn once and follows the pager position.

This replaces the shared shrinking label size (`rememberSharedLabelSize`) in the tabs, and the bottom bar has no labels left, so it goes there too. The profile header and Notifikasi keep using it.

### D4: The radius sheet

A tap on the Sekitar tab while it is open opens the sheet. The whole tab is the target, so it is 48 dp high and one stop for a screen reader ("Sekitar 20 km", action "Ubah radius"). Without location permission there is no radius: the tab says "Sekitar" and a tap does nothing.

The sheet is drawn by `NearbyTimelineScreen`, where the ViewModel with the radius, the tier and the upsell already is. `HomeScreen` holds the two values both sides need as saveable state: the radius to show, and whether the sheet is open. The rules do not change: a free user's thumb goes back to 20 km and the upsell dialog shows. New is the sentence and the "Aktifkan Premium" button in the sheet for a known free viewer, in the wording of the dialog.

The notice about an older position stays where it is, now directly below the tabs.

### D5: Transitions in one file

`screens/routing/NavTransitions.kt` holds the three `NavDisplay` specs.

- Open: the new screen slides in from the right over 250 ms, the old one stays and gets a light veil.
- Close: the top screen slides out over 220 ms and the veil lifts.
- Predictive back: the same shape, driven by the finger.
- A change of the whole stack (`replaceAll`) is not a step to the side: 200 ms fade.

Android's "remove animations" and iOS "Reduce Motion" reach Compose as an animator scale of 0, so all of this ends at once without extra code.

### D6: The top bar component wraps Material's

`NearYouTopBar(title, navigationIcon, actions, centered)` is `TopAppBar` or `CenterAlignedTopAppBar` with `expandedHeight = 48.dp` and the app's colors. Title position (16 dp, or 56 dp after a button), insets and 48 dp targets come from Material. `TopBarTitle` and `TopBarLogo` fill the slot. A slot instead of a `String` lets search put its field there and a chat its avatar and name.

Two text styles are added to the theme (`topBarTitle` 17 sp bold, `feedTab` 15 sp) because Material has no role with these sizes. The 1 dp lines use `surfaceContainerHighest`, the token closest to the mockup's line in both schemes.

### D7: Sheet motion

Material sheets take their timing from `MaterialTheme.motionScheme`. The radius sheet gets one with 250 ms in and 200 ms out through a wrapper (`NearYouBottomSheet`) that later sheets can use.

## Standards conformance

- Navigation (docs/11 § 2.3): sections stay state, not routes. § 2.3 gains the transitions and the hiding bars.
- State (§ 2.2): no new ViewModel. The radius and tier stay in `NearbyTimelineViewModel`, the bar offset is UI state.
- Platform code (§ 2.5): one expect/actual pair, `rememberScreenReaderOn`.
- `docs/11` § 2.3 and § 2.8 name the one pattern for the top app bar, screen transitions, hiding bars and bottom sheets.

**Layers (docs/12):** mobile only. No wire field, no backend and no admin surface; nothing is deferred.

## Risks / Trade-offs

- [The content moves by up to 96 dp in 200 ms when the bars settle or return] → the same as in Material 3 apps, and only after a gesture. The alternative costs far more (D1).
- [Layout runs on each frame while the bars move] → the list is laid out on each scroll frame anyway. Checked on an emulator with a long feed.
- [Icons without labels are harder to learn] → the operator's decision. Each icon keeps its spoken name, and the filled glyph marks the open section.
- [The shared pieces also change the guest home before its own redesign] → intended: the guest frame must look like the signed-in one.
