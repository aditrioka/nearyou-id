## Why

The feeds spend their height on boxes instead of posts. Each post is an outlined card with its own margins, a name line, a handle line, a location line and an edited line, so a 411x914 dp phone shows two posts at a time. While a feed loads, a spinner, a text and grey blocks show together. An empty or failed feed is one grey sentence. Outside Indonesia, Sekitar says the connection is broken although it is fine.

This is the second of two changes for the approved redesign (mockups of 24 December 2026). The first, `compact-shell-bars`, built the frame. This one builds the rows inside it and the shared pieces the remaining screens will use.

## What Changes

- **A post is a flat row** with a 1 dp line below it. Avatar left; name, Premium star, `@handle` and age on one line; then text, image, and one line with city, distance and "Diedit …".
- **Three evenly spaced actions:** reply left, like in the middle, DM right. A count of zero shows no number. The row can show a like count; it is optional and stays empty in this change (see Impact).
- **Loading shows rows only:** grey rows as high as real posts, without spinner or visible text. Screen readers still hear "Sedang memuat postingan…".
- **Empty and failed states** have an icon, a title, a text and a button, in the middle between the tabs and the bottom bar.
- **New state on Sekitar outside Indonesia,** with a button to Global, instead of the connection error.
- **User row, native ad and login sheet** follow the same measures. The composer button is a blue circle.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-post-card`: the flat row, the one-line identity, the action order, the optional like count, the edited label in the location line.
- `mobile-design-system`: loading rows without a spinner; the shared look of list states; the shared user row.
- `mobile-nearby-timeline`: an outcome and a state for a position outside Indonesia.
- `mobile-home-tab-host`: the composer button's shape and colors.
- `mobile-ads`: the native ad is a flat row like a post.

## Impact

- `:mobile:app` common code: `ui/components` (post card, identity, feed list, list states, user row, native ad), `screens/timeline`, `screens/guest`, the composer button in `screens/home`, and the Nearby outcome in `timeline`.
- Screens that use the shared pieces change with them and keep their own layout until their own change: search results, the shared post in chat, follow lists, the new-message list, notifications, chat and profile states.
- `:infra:admob`: the platform views of the native ad get the row's layout and colors.
- `:shared:resources`: two strings, two icons, four text styles.
- Docs: `docs/03-UX-Design.md`, `docs/11-Engineering-Standards.md` § 2.1, the screens mockup board and its README.
- **Deferred, declared as a requirement:** the app does not read a like count yet. The server already sends it (`feed-like-count`, PR #757); the change that maps it into the app (issue #756) fills `PostCardModel.likeCount`.
- No backend, wire, schema or dependency change here. No admin surface. Shared code uses no Compose 1.12 API (Android stays on 1.11.1).
