## MODIFIED Requirements

### Requirement: The composer FAB stays at the home level and pushes onto the root back stack

The **Home section** SHALL render a single **icon-only** `FloatingActionButton` (the composer affordance) — visible across all three feed tabs of the Home section — that invokes the injected `onOpenComposer` lambda, which appends `PostCreationRoute` to the **root** back stack (above the shell), so the composer overlays the entire surface including the bottom bar. The FAB SHALL render a Material **icon** (per `mobile-design-system` § "Material 3 icons are the canonical navigation and action affordance") with a `contentDescription` sourced via `stringResource(Res.string.cta_post)` — it SHALL NOT display a visible text label (it is a `FloatingActionButton`, NOT an `ExtendedFloatingActionButton`). It SHALL be a circle of 56 dp in `primary` with an `onPrimary` icon, on the guest home as well. The FAB MUST NOT be duplicated per feed tab; it pushes onto the root back stack only. The FAB belongs to the Home section (it is NOT shown on the Cari, Notifikasi, Pesan or Profil sections; Pesan's only button is its own new-message button, `chat_new_message`) and is NOT hosted by a nested `Scaffold` inside `HomeScreen` (the single Scaffold is the shell's; the FAB is rendered in the Home section's inset-free body or the shell's FAB slot gated on the Home section). When the bottom bar hides (§ "The bars hide while a feed is read"), the FAB SHALL move down with it and stay above the system navigation area.

#### Scenario: FAB is icon-only and present on every Home feed tab

- **GIVEN** the Home section composed over a test root back stack (or with a recording `onOpenComposer` callback)
- **WHEN** the FAB is activated while the Nearby feed tab is selected, and again while the Global feed tab is selected
- **THEN** a single `FloatingActionButton` (icon-only — a Material icon with `contentDescription` = `stringResource(Res.string.cta_post)`, no visible text label) is present in both cases AND each activation appends `PostCreationRoute` to the root back stack (or invokes the recording callback)

#### Scenario: FAB is a circle in the main color

- **WHEN** the composer button is drawn in the light and in the dark theme
- **THEN** it is 56 dp wide and high AND its edge at the middle of a side is `primary` AND its corner is not painted

#### Scenario: FAB is absent on the other sections

- **GIVEN** the shell composed with the Cari, the Notifikasi, the Pesan and the Profil section selected in turn
- **THEN** no composer `FloatingActionButton` (`contentDescription` = `cta_post`) is rendered in any case (the FAB belongs to the Home section only) AND on Pesan the only floating button is the new-message button (`chat_new_message`)
