## Why

The app has no tablet layout. On a 1280x800 dp tablet every page is as wide as the window: lines of text run over 1,250 dp, one photo fills the screen, and in Pesan the name stands at the left edge and the time at the right one. The approved redesign (mockups 20 and 21 of 24 December 2026) gives a tablet the layout of X on the web: a side bar, one column of 600 dp, and two columns for Pesan.

This is the last change of the redesign. The phone layout stays as it is.

## What Changes

- **A window counts as a tablet** when both its width and its height are at least 600 dp. A phone in landscape keeps the phone layout. A tablet in a narrow split screen gets it too.
- **Side bar.** On a tablet the bottom bar becomes a bar at the start edge: the logo, the five sections with their badges, and the composer button (in Pesan: the new-message button). It stays in place on every page of a signed-in user. A tap on a section closes the pages above it. While a post or the profile is being written, it does not answer.
- **One column.** Every page stands in a column of at most 600 dp in the middle of the rest of the window, with a line on each side. A post opens in the same column.
- **Motion.** On a tablet a page fades in over the old one instead of sliding across the window.
- **Pesan in two columns** from 840 dp of window width: the list on the left (400 dp), the open conversation on the right. A narrower tablet shows one column.
- **The guest home** has the same side bar; its items open the login sheet as before.
- **Feeds.** On a tablet the feed tabs stay while a feed is read: there is no other bar to hide.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-app-scaffold`: the tablet window, the page column, the motion on a tablet.
- `mobile-home-tab-host`: the side bar in place of the bottom bar, the logo bar and the composer button; no hiding bars on a tablet.
- `mobile-guest-browse`: the guest home on a tablet.
- `mobile-chat`: two columns in Pesan.

## Impact

- `:mobile:app` common code: the navigation host (moves from `App.kt` to `screens/routing`), `screens/shell`, `screens/home`, `screens/guest`, `screens/chat`.
- `:shared:resources`: one string for the empty right column of Pesan.
- Docs: `docs/03-UX-Design.md`, `docs/11-Engineering-Standards.md`, the screens mockup board and its README.
- Order: Pesan in two columns builds on `flat-chat-and-notifications` (PR #762) and lands after it. The final check covers every screen, so this change is merged after the other screen changes (PRs #759, #761, #762).
- Mobile only: no backend, wire, schema or admin change, and no new dependency. Shared code uses no Compose 1.12 API (Android stays on 1.11.1).
