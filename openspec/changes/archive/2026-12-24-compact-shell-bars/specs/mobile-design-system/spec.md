## RENAMED Requirements

- FROM: `### Requirement: Navigation and tab labels are visible in selected and unselected states`
- TO: `### Requirement: Bottom-bar icons and tab labels are readable in both states`

## MODIFIED Requirements

### Requirement: The app shell owns a single Scaffold and window insets

The authenticated `:mobile:app` surface SHALL apply window insets in exactly **one** place: the app section shell's `Scaffold` (`AppShellScreen`), running edge-to-edge (the Android entry's `enableEdgeToEdge()` plus the shell `Scaffold`'s `contentWindowInsets`). For the **shell-rendered section surfaces**, the shell `Scaffold`'s `topBar` slot hosts the Home section's logo bar (`mobile-home-tab-host` § "Bottom navigation is a top-level section shell"). A section other than Home MAY place the shared top bar (§ "One 48 dp top bar for every screen") as the first element of its own body: the shell has consumed the system-bar insets there, so the bar adds none and insets stay applied exactly once. No other top app bar SHALL be used in the shell body. Root-stack **overlay** screens pushed above `HomeRoute` (e.g. `PostDetailScreen`'s back bar, audit rationale 06-#4) are outside the shell body and continue to own their own surface chrome; this requirement governs the shell and everything rendered inside its body. The **guest surface** follows the same rule with its own owner: `GuestHomeScreen` (`mobile-guest-browse`) declares the only `Scaffold` and top app bar of the guest home, and its feed content is inset-free. The two shells are never composed together. Every composable rendered inside the shell body — section content, the Home feed tab host, and each feed/timeline screen — SHALL be **inset-free**: it MUST NOT wrap its body in its own `Scaffold`, and it MUST consume the shell's `innerPadding` (via `Modifier.padding(innerPadding)` + `Modifier.consumeWindowInsets(innerPadding)`) so system-bar insets are applied once and not re-applied deeper. This is the substrate fix for the nested-Scaffold defect (a Compose `Scaffold` applies but does not consume insets, so nesting them re-adds the status-bar inset and re-owns content padding).

#### Scenario: Only the shell declares a Scaffold

- **WHEN** inspecting `screens/shell/AppShellScreen.kt`, `screens/home/HomeScreen.kt`, `screens/timeline/NearbyTimelineScreen.kt`, `screens/timeline/GlobalTimelineScreen.kt`, `screens/search/SearchScreen.kt`, `screens/notifications/NotificationsScreen.kt`, and `screens/chat/ConversationListScreen.kt`
- **THEN** exactly one `Scaffold` is declared among these files (in `AppShellScreen`) AND none of them calls a Material `TopAppBar` directly; `HomeScreen` and the timeline content composables declare no top bar at all

#### Scenario: The feed surface applies the system-bar inset exactly once under the shell app bar

- **GIVEN** the authenticated shell composed edge-to-edge with the Home section + a feed tab selected
- **THEN** the shell app bar sits below the status-bar inset, the top of the feed tab row aligns flush under the shell app bar, and no additional status-bar-height gap is introduced by a nested Scaffold or TopAppBar (a single system-bar inset is applied by the shell `Scaffold`)

#### Scenario: The guest home declares one Scaffold

- **WHEN** inspecting the files under `screens/guest/`
- **THEN** exactly one `Scaffold` is declared, in `GuestHomeScreen.kt`, AND the guest feed content declares no `Scaffold` and no `TopAppBar`

### Requirement: Material 3 icons are the canonical navigation, action, and card affordance

Bottom-navigation sections, primary actions (the composer FAB), and post-card affordances (location, like, reply) in `:mobile:app` SHALL use Material 3 icon glyphs as their affordance — NOT brand-tinted placeholder dots. The icon glyphs SHALL be delivered as bundled vector-drawable assets in `:shared:resources` (the `logo_brand_*.xml` idiom) accessed via `painterResource(Res.drawable.*)`, so the app ships exactly the glyphs it uses without the heavy `material-icons-extended` artifact. The prior "no material-icons dependency / brand-dot" idiom is superseded for these affordances. As of `mobile-timeline-card-redesign`, the post **time** label renders as plain text in the card's identity header (after the @-handle, per mockup frames 1 + 19) — the clock glyph is REMOVED from the card affordance set (`docs/03-UX-Design.md` § canonical glyph list is amended in the same PR). **Feed tabs are the exception: they are text-only** above an underline (NO icon, NO dot). The one glyph in the row is the down arrow after the radius on the Sekitar tab, which says that the tab opens a sheet (`mobile-home-tab-host` § "The feed tab row names the radius and fits its labels").

#### Scenario: Navigation, action, and card affordances render Material icon drawables, not dots

- **WHEN** inspecting `screens/shell/AppShellScreen.kt` (section items), `screens/home/HomeScreen.kt` (composer FAB), and the shared `ui/components` post card
- **THEN** each section item, the composer FAB, and each post-card affordance (location / like / reply) renders a Material icon via `painterResource(Res.drawable.<icon>)` (or an `ImageVector` icon) AND no such affordance is a `Box(...).background(..., CircleShape)` placeholder dot

#### Scenario: Card time label is text-only in the identity header

- **WHEN** the shared post card is rendered
- **THEN** the time label appears as text in the identity header row AND no clock icon node is rendered on the card

#### Scenario: Feed tabs are text-only with an underline indicator (no icons)

- **WHEN** inspecting the `screens/home/HomeScreen.kt` feed-tab composable
- **THEN** each feed tab renders its `stringResource` label as text above one underline for the open tab AND renders no `CircleShape` dot AND no icon other than the radius arrow on Sekitar

### Requirement: Bottom-bar icons and tab labels are readable in both states

Bottom-bar icons SHALL use `onSurface` in both states; the open section is marked by its glyph (filled, or thicker where no filled form exists) and by the selected state for screen readers, never by color alone. The bar has no visible labels, so every item SHALL carry its section's name as `contentDescription`. Feed tab labels SHALL use `onSurface` when selected and `onSurfaceVariant` otherwise. No icon or label SHALL use a color that can disappear into the background: icons clear 3:1 and labels WCAG AA (≥ 4.5:1) against the bar's `surface`, in light and dark. The Notifikasi dot and the Pesan number SHALL use `error` / `onError`.

#### Scenario: Contrast in both states and both schemes

- **WHEN** the bottom bar and the feed tab row are composed under `NearYouTheme` light and dark
- **THEN** the icon color clears 3:1 and both label colors clear 4.5:1 against `surface` — a contrast check, not a mere inequality

#### Scenario: Every icon has a name

- **WHEN** the bottom bar is composed
- **THEN** each of its items has a non-empty content description from `:shared:resources`

## ADDED Requirements

### Requirement: One 48 dp top bar for every screen

`:mobile:app` SHALL have one top bar component in `ui/components`, used by the shell's logo bar and by every screen that shows a top bar. It SHALL wrap the Material 3 top app bar and offer only these options: a title slot, a navigation icon slot, an actions slot, and centering the title. Its height SHALL be 48 dp below the status bar at every font size. Its background SHALL be `surface`, also when content is scrolled under it.

- A text title SHALL use the `topBarTitle` text style, stay on one line, end in an ellipsis when it does not fit, and be a heading for screen readers. It starts 56 dp from the edge after a navigation icon and 16 dp from the edge without one.
- The logo SHALL be 28 dp high.
- Every button in the bar SHALL have a touch target of at least 48 dp.

The bar SHALL apply only insets that nothing above it has consumed, so it works on a pushed screen and inside a section without a parameter for it. Screens that still draw another top bar SHALL move to this component when their look is next changed; until then this requirement does not apply to them.

#### Scenario: Height and title position
- **WHEN** the bar is composed with a title, once with and once without a back button, at font scale 1.0 and 2.0
- **THEN** it is 48 dp high each time AND the title starts at 56 dp and at 16 dp

#### Scenario: Insets are applied once
- **GIVEN** a status bar inset of 24 dp
- **WHEN** the bar is composed at the top of a window, and inside a parent that has consumed that inset
- **THEN** it is 72 dp high in the first case and 48 dp in the second

#### Scenario: A long title keeps the actions
- **WHEN** the bar has a title wider than the screen and one action
- **THEN** the title is one line with an ellipsis AND the action is fully visible

### Requirement: Sheets open in 250 ms and close in 200 ms

Bottom sheets built with the shared `NearYouBottomSheet` SHALL open in 250 ms and close in 200 ms, on the `surfaceContainerLow` color with a drag handle. They SHALL close on a drag down, a tap outside and system back. Where the system asks for less motion they SHALL appear and disappear at once. A sheet that is still built with the plain Material component SHALL move to the shared one when its look is next changed.

#### Scenario: Opening and closing time
- **GIVEN** a shared sheet and a test clock
- **WHEN** it is opened, and later dismissed
- **THEN** it is at rest after 250 ms AND gone after 200 ms

#### Scenario: Back closes the sheet
- **GIVEN** an open sheet
- **WHEN** system back is pressed
- **THEN** the sheet closes AND nothing else changes
