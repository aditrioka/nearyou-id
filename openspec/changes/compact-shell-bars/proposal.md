## Why

The app's frame takes a lot of the screen: a 64 dp logo bar, a 104 dp bottom bar and, on Sekitar, a radius slider that is always there. On a 411x914 dp phone the first Sekitar post starts at 251 dp. Opening a screen fades for 700 ms, the Navigation 3 default. The approved redesign (mockups of 24 December 2026) makes the frame compact, lets it step aside while reading, and gives the screens a short directional motion.

This is the first of two changes for that redesign. It builds the frame and the shared top bar every other screen will use. The post rows, the feeds' states and the guest feed follow in the next one.

## What Changes

- **One 48 dp top bar component** (`ui/components`) with a title, a logo, a back button and actions as options. Beranda and the guest home use it now; the other screens move to it in their own changes.
- **Bottom bar: five icons without labels, 48 dp plus the system gesture area:** Beranda, Cari, Notifikasi, Pesan, Profil. Every icon keeps its name for screen readers.
- **Cari becomes a section.** The search icon in the Beranda bar goes away. **BREAKING** (internal): `SearchRoute` and `onOpenSearch` are removed. Search itself stays Premium only and looks the same below the bar.
- **Feed tabs:** the Sekitar tab names the radius ("Sekitar 20 km"). A tap on the open Sekitar tab opens a sheet with the radius slider, which no longer takes space above the feed. The rules for free and Premium users stay. At large text the tab row scrolls sideways instead of shrinking its labels.
- **The bars hide while reading.** On Beranda and the guest home, the logo bar, the feed tabs and the bottom bar follow the finger 1:1 when a feed is scrolled down, and return on the first scroll up. They stay while a screen reader is on.
- **Screen transitions:** a screen opens from the right in 250 ms and closes in 220 ms. Changes of the whole stack (sign-in, sign-out) fade.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-design-system`: the shared 48 dp top bar; icon-only bottom bar items and readable feed tabs; which bars a section may draw.
- `mobile-home-tab-host`: five sections with Cari; the feed tab row with the radius; the bars that hide; no `onOpenSearch`.
- `mobile-search`: the Cari surface is a section body, not a pushed route.
- `mobile-nearby-radius-slider`: the slider lives in a sheet opened from the Sekitar tab.
- `mobile-nearby-timeline`: the older-position notice sits below the tabs (no radius control there any more).
- `mobile-guest-browse`: the guest frame follows; search opens the login wall from the bottom bar.
- `mobile-app-scaffold`: the navigation host's transitions.
- `mobile-paywall`, `mobile-premium-username`: no longer name `SearchRoute` as a precedent.

## Impact

- `:mobile:app` common code: `App.kt`, `screens/shell`, `screens/home`, `screens/routing`, `screens/guest` (frame only), `screens/search` (location only), `screens/timeline/NearbyTimelineScreen.kt` (radius control), `ui/components`. One small expect/actual pair for "is a screen reader on".
- `:shared:resources`: three strings, two icons, two text styles.
- Docs: `docs/03-UX-Design.md`, `docs/11-Engineering-Standards.md` § 2.3 and § 2.8, the screens mockup board and its README.
- No backend, wire, schema or dependency change. No admin surface. Shared code uses no Compose 1.12 API (Android stays on 1.11.1).
