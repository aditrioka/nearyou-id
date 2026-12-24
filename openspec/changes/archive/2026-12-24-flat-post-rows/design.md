## Context

`PostCard`, `PostFeedList` and `ListStates` are already the only implementations of a post, a feed and a list state (`docs/11` § 2.1). Six screens draw posts through them and ten draw list states. So the redesign is a change inside a few files, and every other screen changes with them.

What must keep working: the kept scroll position of every feed, `PinToTopOnPrepend`, hiding bars, pull to refresh from every state, the sideways swipe that is no tap, one profile target per post for screen readers, and at most five spoken texts per tappable element (VoiceOver).

## Goals / Non-Goals

**Goals:** the look of the mockups for posts, feeds, states, user rows and ads, with components that need few parameters.

**Non-Goals:** the layout of post detail, chat, search, notifications, profile and settings (their own changes), the like count itself (server and mapping), tablet columns.

## Decisions

### D1: The row, and who gives way on the name line

A small `Layout` places name, star, handle and age. Weights in a `Row` cannot express the order that the mockup asks for: the age always shows in full, the star too, then the name, and the handle takes what is left. Below 48 dp of room the handle is not drawn; at 200% text that is the normal case. The name then shortens only when it does not fit beside the age.

`PostIdentityText` is that line, so the search result and the shared post in chat get it too.

### D2: Two touch areas for the profile, one stop for a screen reader

The avatar and the name line no longer form a rectangle: the text starts right under the name. One rectangle over both would take the taps meant for the first line of the text. The name line is the profile target with the spoken label. The avatar opens the profile as well and is left out of the accessibility tree, as it was before.

Compose widens a small target to 48 dp. The name line includes the row's 10 dp top padding, so that widening reaches 9 dp into the text and not 14.

### D3: Actions sit on fixed places

Reply starts at the text column's left edge, the like glyph is centered in the column, DM ends at its right edge. The glyphs keep their places when a count appears or DM is missing. Each target is at least 48 dp square, with the 20 dp glyph 14 dp inside, so the outer targets reach 14 dp past the column. The row takes 41 dp of height and its 48 dp targets reach 7 dp up into the line above, which has no targets.

`likeCount` is nullable. `null` and zero both mean no number, so the row is right before and after the server sends one.

### D4: City, distance and "Diedit" in one wrapping line

A `FlowRow` holds the pin with the city, the distance and the edited label as separate texts. They stay separate because tests, VoiceOver's five parts and the label's own color need them apart. At large text the line wraps instead of cutting something off.

### D5: One message, first sentence as title

The approved states have a title and a text. The app has one string per state, and `docs/03`, several specs and many tests pin those strings ("Area kamu belum ramai. Sementara lihat dari seluruh Indonesia dulu?"). `ListMessageContent` draws the first sentence as the title and the rest as the text, and speaks the whole string as one node. So no string is split in two, no screen has to change to get the new look, and what a screen reader says stays the same. A caller can still pass its own title.

*Alternative:* a title and a text string per state. Twenty new strings and edits in screens that other changes own, for the same picture. Rejected.

The rule reads ". " as the end of the first sentence. Two texts contain user input (a search query, a chat filter). Input with ". " in it would move the break, which costs nothing but looks. Accepted.

An icon is optional and has two sizes: the 68 dp circle alone, or the same circle inside two rings when the state fills the whole list. Buttons are a slot, because the guest feed has two and the read limit has one that changes.

### D6: Loading rows

`ListLoadingState(showSkeleton = true)` draws rows with the measures of a post, in line heights that follow the text size. They fill the screen from the top and carry the loading text and an indeterminate progress for screen readers. Lists that are not posts keep the spinner until their own change.

### D7: Outside Indonesia

The server already answers `400 location_out_of_bounds`, and the client already reads the error code for the radius gate. The repository maps that code to a new outcome `OutsideRegion`, before the general `400`. This is the second result that is keyed on a code, after `radius_premium_only`.

### D8: Native ad

The ad's texts must be platform views inside the ad SDK's own view, or impressions and clicks do not count. So the row is laid out twice, in Android and in UIKit, from one small style object: the "Bersponsor" label and four colors. The label moves into the platform view because it stands on the headline's line. Fonts are the system's.

## Standards conformance

- Reuse first (`docs/11` § 2.1): no new list, card or state component. The section's list of shared pieces is updated.
- State (§ 2.2): no new ViewModel; one new outcome and one new UI state on Nearby.
- Vendor fence: only `:infra:admob` touches ad SDK types.
- Tokens: sizes that Material lacks become three text styles next to `topBarTitle` and `feedTab`.

**Layers (docs/12):** mobile only. The like count is deferred with a named dependency (the server sends it since PR #757; the app mapping is issue #756) and declared in `mobile-post-card`.

## Preflight

- **Human-required tasks:** none. No credential, console or store step.
- **Cohesion:** the `location_out_of_bounds` answer is shipped (`nearby-timeline`); `likeCount` is optional and stays empty until the app reads `like_count` (#756).
- **Tests:** every scenario maps to a Robolectric or common test; look and motion to the emulator and simulator check in `tasks.md` § 7.

## Risks / Trade-offs

- [Other screens change look before their own redesign] → intended by the shared components. Each one is checked once on the emulator so nothing overlaps or is cut off.
- [The avatar is a target that a screen reader does not list] → the name line right beside it does the same.
- [The ad row cannot be checked against live ads: ads are off on staging] → checked with the SDK's test ads on a local backend, if they load; otherwise reported as not checked.
- [The skeleton can be taller than the screen] → it is clipped at the list's edge, like posts.
