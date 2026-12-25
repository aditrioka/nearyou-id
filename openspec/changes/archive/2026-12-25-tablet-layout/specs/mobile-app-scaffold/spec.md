## ADDED Requirements

### Requirement: A tablet window shows pages in one column

A window SHALL count as a **tablet window** when its width and its height are both at least 600 dp. The app SHALL decide this from the size of its own window, in one place, and SHALL follow a change of that size (rotation, split screen, a resized window) without losing the open page or its state.

In a tablet window every page SHALL stand in a column of at most 600 dp in the middle of the space beside the side bar (`mobile-home-tab-host` § "A side bar replaces the bottom bar on a tablet"), or in the middle of the window where there is no side bar. The pages of a signed-in user and of the guest home SHALL have a 1 dp line on both sides of the column, from below the status bar to the bottom edge. The space beside the column SHALL have the surface color. A bottom sheet SHALL be as wide as the column and in line with it. A page SHALL NOT need code of its own for this. Pesan with two columns (`mobile-chat`) is the only page that uses the whole width.

In any other window, a phone in landscape included, pages SHALL use the full width as before.

#### Scenario: A page stands in the middle of a tablet

- **GIVEN** a signed-in user in a window of 1280 x 800 dp
- **WHEN** Beranda is shown, and then a post is opened
- **THEN** both pages are 600 dp wide and start at 380 dp: 80 dp of side bar, then the middle of the remaining 1200 dp

#### Scenario: An upright tablet uses the same column

- **GIVEN** a window of 800 x 1280 dp
- **THEN** Beranda is 600 dp wide and starts at 140 dp

#### Scenario: A sheet stands in line with the page

- **GIVEN** Beranda in a window of 1280 x 800 dp
- **WHEN** the radius sheet is opened
- **THEN** the sheet is 600 dp wide and starts at 380 dp, like the page

#### Scenario: A sheet in the narrowest tablet window is not cut off

- **GIVEN** Beranda in a window of 600 x 960 dp
- **WHEN** the radius sheet is opened
- **THEN** the sheet is 520 dp wide and starts at 80 dp, like the page

#### Scenario: Pages without a session have the column too

- **GIVEN** a window of 1280 x 800 dp and no session
- **WHEN** the sign-in page is shown
- **THEN** it is 600 dp wide, in the middle of the window, without lines and without a side bar

#### Scenario: A phone keeps its layout

- **GIVEN** a window of 411 x 914 dp, and one of 914 x 411 dp
- **THEN** pages are as wide as the window AND no side bar is shown

#### Scenario: A resized window keeps the page

- **GIVEN** an open post with a typed reply in a tablet window
- **WHEN** the window becomes 400 dp wide and then wide again
- **THEN** the post is still open AND the typed reply is still there

## MODIFIED Requirements

### Requirement: NavDisplay scopes per-entry saveable state and ViewModels via entry decorators

The `NavDisplay` SHALL include, in its `entryDecorators` (in this order), `rememberSaveableStateHolderNavEntryDecorator()` so each `NavEntry` receives its own `SaveableStateRegistry` (per-screen `rememberSaveable` state — e.g. the composer draft — is scoped to its entry and retained while that entry remains in the back stack) **and** `rememberViewModelStoreNavEntryDecorator()` (from the `org.jetbrains.androidx.lifecycle:lifecycle-viewmodel-navigation3` artifact) so each `NavEntry` receives its own `ViewModelStore`. A screen MAY scope a `ViewModel` to its entry via `viewModel { … }`; that ViewModel SHALL survive the entry going off-screen (e.g. while another destination is on top) and SHALL be cleared only when the entry is popped off the back stack. The Nearby feed is the first such screen (its load state is held in a `HomeRoute`-scoped ViewModel so returning from the composer does not re-fetch — see `mobile-nearby-timeline`; a successful post re-fetches explicitly through the HomeRoute feed reload key, not through a lost ViewModel — see `mobile-post-creation`).

#### Scenario: NavDisplay wires both entry decorators

- **WHEN** inspecting the `NavDisplay` declaration in `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/routing/AppNavHost.kt`, which `App()` calls
- **THEN** its `entryDecorators` list includes `rememberSaveableStateHolderNavEntryDecorator()` AND `rememberViewModelStoreNavEntryDecorator()`

#### Scenario: The per-entry ViewModel-store artifact is declared

- **WHEN** inspecting the version catalog (`gradle/libs.versions.toml`) and `mobile/app/build.gradle.kts`
- **THEN** the `org.jetbrains.androidx.lifecycle:lifecycle-viewmodel-navigation3` dependency is declared (pinned to the project's `androidx-lifecycle` version) and added to the `:mobile:app` `commonMain` dependencies

### Requirement: Screens open and close with a short directional motion

`NavDisplay` SHALL use the app's own transitions instead of its 700 ms default:

- **Open** (a screen is pushed): the new screen slides in from the right edge over 250 ms. The screen below stays in place and is dimmed lightly.
- **Close** (a screen is popped): the top screen slides out to the right over 220 ms, and the dimming of the screen below goes away.
- **Predictive back**: the same movement as Close, driven by the finger; a cancelled gesture puts the screen back.
- **The whole stack changes** (`replaceAll`: sign-in, sign-out, an expired session): a fade of 200 ms, because this is no step to the side.

In a tablet window (§ "A tablet window shows pages in one column") a page SHALL NOT slide: a pushed page fades in over the old one in 200 ms, a popped page fades out in 200 ms, and predictive back drives that fade. The side bar and the page below SHALL stay in place.

Where the system asks for less motion (Android "Remove animations", iOS "Reduce Motion"), the change SHALL be immediate. The transitions SHALL be defined once, in `screens/routing`, and no entry SHALL bring its own.

#### Scenario: Push and pop take their written time
- **GIVEN** the app's `NavDisplay` transitions over a test back stack and a test clock
- **WHEN** a screen is pushed
- **THEN** half way it stands between the right edge and its place while the old screen is still drawn at its own place AND after 250 ms only the new screen is composed
- **AND WHEN** it is popped **THEN** after 220 ms only the old screen is composed

#### Scenario: A new root fades
- **WHEN** the stack is replaced by another root
- **THEN** the new screen is never drawn at a sideways offset AND after 200 ms only it is composed

#### Scenario: A tablet fades
- **GIVEN** a tablet window
- **WHEN** a page is pushed and popped again
- **THEN** neither page is ever drawn at a sideways offset AND each change is done after 200 ms
