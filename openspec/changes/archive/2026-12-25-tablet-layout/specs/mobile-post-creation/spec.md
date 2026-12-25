## MODIFIED Requirements

### Requirement: A home-surface FAB opens the composer; existing routing and the Nearby screen are unchanged

`HomeScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/home/HomeScreen.kt`) SHALL render a single **icon-only** `FloatingActionButton` at the **home (tab-host) level** that, when activated, appends `PostCreationRoute` to the **root** navigation back stack (above `HomeRoute`, so the composer overlays the entire surface including the `NavigationBar`). On a tablet window the button of the side bar opens the composer instead, and `HomeScreen` SHALL render no FAB (`mobile-home-tab-host` § "A side bar replaces the bottom bar on a tablet"). The FAB SHALL display a Material **icon** (per `mobile-design-system` § "Material 3 icons are the canonical navigation and action affordance") with a `contentDescription` sourced via `stringResource(Res.string.cta_post)`, and SHALL NOT display a visible text label — it is a `FloatingActionButton`, NOT an `ExtendedFloatingActionButton`. The FAB MUST NOT be hosted by a nested `Scaffold` inside `HomeScreen` (the single inset-owning `Scaffold` is the app section shell's, per `mobile-design-system` § "The app shell owns a single Scaffold and window insets"). `HomeScreen` SHALL host the Nearby/Following/Global **tab host** as its body (per the `mobile-home-tab-host` capability + the `mobile-nearby-timeline` § "HomeScreen hosts NearbyTimelineScreen" requirement); the Nearby feed is rendered as the Nearby tab's content. The authenticated path SHALL continue to route to `HomeRoute` (the `mobile-auth-signin` routing **target** is unchanged). The FAB is shared across all three tabs (one composer affordance), is not duplicated per tab, and pushes onto the root back stack only. `NearbyTimelineScreen` SHALL remain **navigation-free** — it holds no back-stack reference; the FAB + root-back-stack append live at the home (tab-host) level. `NearbyTimelineScreen` MAY receive a hoisted `onSeeGlobal` lambda (the empty-state "lihat Global" tab-switch CTA from `mobile-nearby-timeline`), which is host-level tab state, NOT a back-stack reference — so the navigation-free property is preserved.

#### Scenario: HomeScreen renders an icon-only compose FAB that pushes the composer onto the root stack

- **WHEN** a test composes the `HomeScreen` tab-host composable under `NearYouTheme` over a test root back stack (or with a recording navigate-to callback) and activates the compose FAB (with any tab selected)
- **THEN** a single `FloatingActionButton` node is present, rendering a Material icon with `contentDescription` = `stringResource(Res.string.cta_post)` and NO visible text label, AND activating it appends `PostCreationRoute` to the **root** back stack (the composer surface becomes the current entry, overlaying the tab bar)

#### Scenario: The composer FAB is not an ExtendedFloatingActionButton and not in a nested Scaffold

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/home/HomeScreen.kt`
- **THEN** the composer affordance is a `FloatingActionButton` (icon-only), NOT an `ExtendedFloatingActionButton` with a `Text` label, AND it is not hosted by a `Scaffold` declared inside `HomeScreen` (the single Scaffold is the shell's)

#### Scenario: NearbyTimelineScreen remains navigation-free

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/timeline/NearbyTimelineScreen.kt`
- **THEN** `NearbyTimelineScreen` holds no back-stack reference and contains no FAB; the FAB + back-stack append live at the home (tab-host) level. Any navigation it triggers is via a hoisted lambda (`onSeeGlobal` tab switch) — a host-level tab-state callback, NOT a back-stack push/pop

#### Scenario: The side bar's button takes the place of the FAB on a tablet

- **WHEN** Beranda is shown in a tablet window
- **THEN** exactly one node is described as `stringResource(Res.string.cta_post)`, in the side bar, AND activating it appends `PostCreationRoute` to the root back stack
