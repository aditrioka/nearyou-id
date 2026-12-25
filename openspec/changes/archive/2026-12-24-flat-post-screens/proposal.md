## Why

The feeds got their new look with `flat-post-rows`, but the screens behind them did not. Post detail still has a 64 dp title bar and loose replies, so a phone shows five replies where eight fit. The composer spreads its tools over the middle of the screen, does not open the keyboard, and throws a draft away without asking when you tap ✕ or go back.

The server sends the public like count with every post since `feed-like-count` (PR #757), but the app does not read it. The feeds show a heart without a number, and post detail shows none until a second request answers.

## What Changes

- **Like count in the feeds and on post detail.** Every post list reads `like_count` and shows it next to the heart. The number follows the like button, and goes back when the like fails. Post detail opens with the number of the card that opened it. Closes issue #756.
- **Post detail** in the look of the approved mockup: 48 dp bar, larger post text, three evenly spaced actions, flat reply rows like the feed, and the reply field with its send icon in one pill.
- **Composer:** ✕ and "Posting" in the bar, the keyboard opens by itself, and image, location, privacy note and character count stand in one bar above the keyboard.
- **New: a question before a draft is lost.** ✕, system back and the back gesture ask "Buang postingan ini?" when there is text.
- **Edit and edit history** in the same look. The history becomes a bottom sheet, so system back closes it instead of leaving the post.
- **Two small fixes from the review of PR #758:** the dot before "Diedit …" no longer stays alone at the end of a line, and the empty Mengikuti feed says "Sekitar", the name on the tab, instead of "Nearby".

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `post-likes`: the deferred requirement for the app's like count becomes the shipped one.
- `mobile-post-card`: the hosts fill the like count; how the location line breaks.
- `mobile-post-detail`: top bar, header, action row, reply rows, reply field, the like count in the route.
- `mobile-post-creation`: the composer layout, the keyboard on entry, the question before a draft is lost.
- `mobile-post-editing`: the look of the editor; the history as a bottom sheet.
- `mobile-image-attachment`: the attach action is an icon in the bar above the keyboard.
- `mobile-following-timeline`: the text of the empty feed.
- `mobile-search`: the like count in the target of a result tap.

## Impact

- `:mobile:app` common code: `screens/post`, the like count in the timeline, guest and single-post DTOs with their mappings, `PostDetailRoute`, and two shared pieces (`PostCard`, `PostIdentity`).
- `:shared:resources`: four new strings, one changed string, two removed strings, two text styles.
- Docs: `docs/03-UX-Design.md`, frames 6 and 7 of the screens mockup board.
- No backend, wire, schema or dependency change. No admin surface. Shared code uses no Compose 1.12 API (Android stays on 1.11.1).
