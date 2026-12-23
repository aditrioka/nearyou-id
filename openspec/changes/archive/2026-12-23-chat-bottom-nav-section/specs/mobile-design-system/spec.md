## MODIFIED Requirements

### Requirement: The app shell owns a single Scaffold and window insets

The authenticated `:mobile:app` surface SHALL apply window insets in exactly **one** place: the app section shell's `Scaffold` (`AppShellScreen`), running edge-to-edge (the Android entry's `enableEdgeToEdge()` plus the shell `Scaffold`'s `contentWindowInsets`). For the **shell-rendered section surfaces**, the shell `Scaffold`'s `topBar` slot is the only place a top app bar may exist (as of `mobile-timeline-card-redesign` it hosts the Home section's centered brand-logo `CenterAlignedTopAppBar` per `mobile-home-tab-host` § "Bottom navigation is a top-level section shell") — a `topBar` on the single shell Scaffold keeps insets applied exactly once. Root-stack **overlay** screens pushed above `HomeRoute` (e.g. `PostDetailScreen`'s back bar, audit rationale 06-#4) are outside the shell body and continue to own their own surface chrome; this requirement governs the shell and everything rendered inside its body. The **guest surface** follows the same rule with its own owner: `GuestHomeScreen` (`mobile-guest-browse`) declares the only `Scaffold` and top app bar of the guest home, and its feed content is inset-free. The two shells are never composed together. Every composable rendered inside the shell body — section content, the Home feed tab host, and each feed/timeline screen — SHALL be **inset-free**: it MUST NOT wrap its body in its own `Scaffold` or `TopAppBar`, and it MUST consume the shell's `innerPadding` (via `Modifier.padding(innerPadding)` + `Modifier.consumeWindowInsets(innerPadding)`) so system-bar insets are applied once and not re-applied deeper. This is the substrate fix for the nested-Scaffold defect (a Compose `Scaffold` applies but does not consume insets, so nesting them re-adds the status-bar inset and re-owns content padding).

#### Scenario: Only the shell declares a Scaffold

- **WHEN** inspecting `screens/shell/AppShellScreen.kt`, `screens/home/HomeScreen.kt`, `screens/timeline/NearbyTimelineScreen.kt`, `screens/timeline/GlobalTimelineScreen.kt`, `screens/notifications/NotificationsScreen.kt`, and `screens/chat/ConversationListScreen.kt`
- **THEN** exactly one `Scaffold` is declared among these files (in `AppShellScreen`) AND the only top app bar among them is the one in that Scaffold's `topBar` slot; `HomeScreen`, the timeline content composables, the Notifikasi section content (`NotificationsScreen`) and the Pesan section content (`ConversationListScreen`, as of `chat-bottom-nav-section`) declare no `Scaffold` and no `TopAppBar`

#### Scenario: The feed surface applies the system-bar inset exactly once under the shell app bar

- **GIVEN** the authenticated shell composed edge-to-edge with the Home section + a feed tab selected
- **THEN** the shell app bar sits below the status-bar inset, the top of the feed tab row aligns flush under the shell app bar, and no additional status-bar-height gap is introduced by a nested Scaffold or TopAppBar (a single system-bar inset is applied by the shell `Scaffold`)

#### Scenario: The guest home declares one Scaffold

- **WHEN** inspecting the files under `screens/guest/`
- **THEN** exactly one `Scaffold` is declared, in `GuestHomeScreen.kt`, AND the guest feed content declares no `Scaffold` and no `TopAppBar`

### Requirement: User-facing labels are single-language Bahasa Indonesia

All user-facing labels across `:mobile:app` SHALL be a single language — Bahasa Indonesia — with no mixed English/Indonesian within the same surface, and all SHALL be sourced via `:shared:resources` `stringResource(Res.string.<name>)`. In particular the feed tab labels (previously English: "Nearby"/"Following"/"Global") SHALL be Bahasa Indonesia to match the Bahasa Indonesia bottom-nav section labels (Beranda/Notifikasi/Pesan/Profil).

#### Scenario: Feed tabs and nav sections are the same language

- **WHEN** inspecting the rendered feed tab labels and bottom-nav section labels
- **THEN** all are Bahasa Indonesia (no English label remains among the navigation/tab labels) AND each is sourced via `stringResource(Res.string.<name>)`
