## MODIFIED Requirements

### Requirement: The app shell owns a single Scaffold and window insets

The authenticated `:mobile:app` surface SHALL apply window insets in exactly **one** place: the app section shell's `Scaffold` (`AppShellScreen`), running edge-to-edge (the Android entry's `enableEdgeToEdge()` plus the shell `Scaffold`'s `contentWindowInsets`). In a tablet window the horizontal insets are the exception: the navigation host applies and consumes them around the side bar and the page column (`mobile-app-scaffold` § "A tablet window shows pages in one column"), so the shell and every page below find none left. For the **shell-rendered section surfaces**, the shell `Scaffold`'s `topBar` slot hosts the Home section's logo bar (`mobile-home-tab-host` § "Bottom navigation is a top-level section shell"). A section other than Home MAY place the shared top bar (§ "One 48 dp top bar for every screen") as the first element of its own body: the shell has consumed the system-bar insets there, so the bar adds none and insets stay applied exactly once. No other top app bar SHALL be used in the shell body. Root-stack **overlay** screens pushed above `HomeRoute` (e.g. `PostDetailScreen`'s back bar, audit rationale 06-#4) are outside the shell body and continue to own their own surface chrome; this requirement governs the shell and everything rendered inside its body. The **guest surface** follows the same rule with its own owner: `GuestHomeScreen` (`mobile-guest-browse`) declares the only `Scaffold` and top app bar of the guest home, and its feed content is inset-free. The two shells are never composed together. Every composable rendered inside the shell body — section content, the Home feed tab host, and each feed/timeline screen — SHALL be **inset-free**: it MUST NOT wrap its body in its own `Scaffold`, and it MUST consume the shell's `innerPadding` (via `Modifier.padding(innerPadding)` + `Modifier.consumeWindowInsets(innerPadding)`) so system-bar insets are applied once and not re-applied deeper. This is the substrate fix for the nested-Scaffold defect (a Compose `Scaffold` applies but does not consume insets, so nesting them re-adds the status-bar inset and re-owns content padding).

#### Scenario: Only the shell declares a Scaffold

- **WHEN** inspecting `screens/shell/AppShellScreen.kt`, `screens/home/HomeScreen.kt`, `screens/timeline/NearbyTimelineScreen.kt`, `screens/timeline/GlobalTimelineScreen.kt`, `screens/search/SearchScreen.kt`, `screens/notifications/NotificationsScreen.kt`, and `screens/chat/ConversationListScreen.kt`
- **THEN** exactly one `Scaffold` is declared among these files (in `AppShellScreen`) AND none of them calls a Material `TopAppBar` directly; `HomeScreen` and the timeline content composables declare no top bar at all

#### Scenario: The feed surface applies the system-bar inset exactly once under the shell app bar

- **GIVEN** the authenticated shell composed edge-to-edge with the Home section + a feed tab selected
- **THEN** the shell app bar sits below the status-bar inset, the top of the feed tab row aligns flush under the shell app bar, and no additional status-bar-height gap is introduced by a nested Scaffold or TopAppBar (a single system-bar inset is applied by the shell `Scaffold`)

#### Scenario: The guest home declares one Scaffold

- **WHEN** inspecting the files under `screens/guest/`
- **THEN** exactly one `Scaffold` is declared, in `GuestHomeScreen.kt`, AND the guest feed content declares no `Scaffold` and no `TopAppBar`

#### Scenario: A tablet window applies the horizontal insets once

- **WHEN** a page is shown in a tablet window that has a horizontal system inset, such as a cutout
- **THEN** the side bar and the page column lie beside the inset AND the page itself adds no horizontal inset of its own
