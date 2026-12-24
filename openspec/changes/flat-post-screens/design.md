## Context

`flat-post-rows` built the rows, the states and the 48 dp bar. This change uses them on the screens behind a post. The measures come from the approved mockups of 24 December 2026 (post detail, composer, dark look). Edit and edit history have no picture and follow the same rules.

What must keep working: one `Scaffold` per screen that owns the insets, the reply field directly above the keyboard, the scroll to a focused reply, the single `uiState` per ViewModel, no `rememberCoroutineScope` in the four post-detail files, and no text literals.

## Goals / Non-Goals

**Goals:** the like count wherever a post is shown, and the new look of five surfaces, built from the shared pieces.

**Non-Goals:** likes on replies (#570), a question before an unsaved *edit* is lost, tablet columns, a like count on search results and on a post shared in chat (their wires do not carry it).

## Decisions

### D1: The like count is optional from the wire to the pixel

Every DTO decodes `like_count` as `Int? = null`. A missing key means "not known", never zero, so an older server shows no wrong number. The type is the one of `reply_count`.

The count changes with the like state in one shared function: plus or minus one only when the state really changes, and not at all when it is not known. It has no lower limit, so that the way back always ends at the number before; a number of zero or less is simply not shown. The like controller of the feeds writes the wanted state twice (at the tap and when the server answers), and a refresh in between may bring server data that already contains the like. "Only when the state changes" is right in all of these cases, and it makes the way back after a failure the same function with the old state.

### D2: Post detail starts with the card's number

`PostDetailRoute` gets `likeCount: Int? = null`, with a default so that a saved back stack still opens. The existing request for the count stays: it corrects a stale number and is the only source for a post opened from chat. Two rules are new:

- A failed request keeps the number it has. Before, it could only leave the number away.
- An answer that arrives after the user pressed like does not replace a known number, because it may be older than the tap.

*Alternative:* take the number from the freshness read and drop the count request. It would save one request, but it changes what a failed or an old answer means for the like state too. Not needed here.

### D3: One action for card and detail

The card's action (glyph, number, 48 dp target, spoken label with the count) becomes shared inside the module, and the detail row uses it three times with its own text size. So the detail drops its own like button. The number is no longer a node of its own for screen readers: "Suka, 12 suka" is said once, as on the card. A count of zero shows no number; the line "0 balasan" is right below.

The order is the card's: reply, like, share. The reply part is not a button, as before.

### D4: Two text fields: a pill for replies, a plain one for writing

A Material `TextField` has a fixed inner padding and a minimum height of 56 dp, which fits none of the three mockup fields. The reply field is `PillTextField`, the pill that search, chat and replies share; its commit is cherry-picked unchanged from `flat-chat-and-notifications`, and the send icon stands in its trailing slot. It has no `enabled` parameter, so the reply field gives up its focus while a reply is being sent. `PlainTextField` is `BasicTextField` with the theme's colors and a placeholder, for the composer and the editor, which have no pill. In both, the placeholder is part of the field's node, so a screen reader hears it as before.

### D5: The bar above the keyboard

The composer's bottom bar holds the privacy note, and below it image, location and count in one row. The image icon is always there and disabled while the tier is not known, while an image uploads and while one is attached. So the row does not move. Error texts stay in the scrolling part under the text, because a bar with an error at 200% text would leave no room for the field on a small phone; the screen scrolls to a new error.

The count is a number with a ring. The ring is decoration, the number says it.

### D6: The question before a draft is lost

"Draft" means the text is not blank. An image alone does not ask, because the approved text speaks about writing. The dialog's state is UI state of the screen, not of the ViewModel, and is not saved: after a rotation the draft is still there and the question can be asked again. `NavigationBackHandler` is enabled only while there is a draft, so without one the back gesture keeps its preview. It is off while the composer is not the last entry of the back stack (`docs/11` § 2.3), so it never takes the back that is meant for the paywall over it.

While a post is on its way to the server, nothing is asked and the composer closes at once, as before this change. The question says "Tulisanmu belum diposting", and by then nobody can promise that.

The two buttons stand below each other at full width, as in the mockup, in a Material `AlertDialog`.

### D7: Edit history is a sheet

It was a full-screen surface drawn over the post, without back handling: system back left the post. `NearYouBottomSheet` closes on back, on a tap outside and on a drag, and needs no code for it. Its states are the shared ones.

### D8: The location line breaks before a dot

`FlowRow` treats the dot as an item of its own, so it can end a line. A small `Layout` places a part together with the dot before it, and leaves the dot out when the part starts a line. It is used for both dots, the one before the distance and the one before "Diedit …".

## Standards conformance

- Reuse first (`docs/11` § 2.1): bar, sheet, states, avatar, name line and action come from `ui/components`. The reply pill is the shared `PillTextField`. New are only `PlainTextField`, the bar button and the counter, all shared by at least two screens of this change.
- State (§ 2.2): no new ViewModel and no new flow.
- Tokens: two text styles, 17/24 for the post on its own page and 18/26 for writing.

**Layers (docs/12):** mobile only. The server part of the like count shipped in PR #757; this change closes its deferred requirement. Admin shows no like counts.

## Preflight

- **Human-required tasks:** none. No credential, console or store step.
- **Cohesion:** the wire field exists on every post read the app uses (`post-likes` § "Post reads carry the public like count").
- **Tests:** every scenario maps to a common, Robolectric or iOS test; look and motion to the emulator check in `tasks.md` § 7.

## Risks / Trade-offs

- [A shadow-banned reader sees their own like as given next to a number without it] → known and accepted in `feed-like-count`.
- [The number of a feed does not change when the user likes the post on post detail] → the like state behaves the same today; both are fresh after the next load.
- [A `Layout` instead of `FlowRow` for a rare line break] → it is 20 lines and has a test at 200% text.
