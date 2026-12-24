## MODIFIED Requirements

### Requirement: ConsentScreen renders the three consent toggles, explainers, and continue CTA

The mobile app SHALL ship a screen `ConsentScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/consent/ConsentScreen.kt`) reached after age-gate signup success. The screen SHALL display: (a) a title via `stringResource(Res.string.consent_title)`; (b) an explainer via `stringResource(Res.string.consent_explainer)`; (c) three Material 3 toggle rows — Analytics (`consent_analytics_label` + `consent_analytics_desc`), Crash Reporting (`consent_crash_label` + `consent_crash_desc`), Ads Personalization (`consent_ads_label` + `consent_ads_desc`) — each a `Switch` with its label + description text; (d) a primary continue CTA via `stringResource(Res.string.consent_cta_continue)`. No hardcoded UI string literals SHALL appear in the screen source. The screen SHALL render under `NearYouTheme`, in light and dark.

The look: the shared 48 dp top bar with the centered logo and no back control; the title, a heading, and the explainer start at the left edge; the three toggles are drawn like the switch rows of Pengaturan, the whole row being the target; the continue CTA is a wide button at the bottom, with the error above it and the skip affordance below it when they apply. The content SHALL scroll when it does not fit, so the CTA is always reachable.

#### Scenario: Initial render shows title, three toggles, and the continue CTA

- **WHEN** a Compose UI test (Robolectric `runComposeUiTest`, in `androidUnitTest` per the repo's established screen-test sourceset) renders `NearYouTheme { ConsentScreen(...) }` against a fresh composition
- **THEN** the rendered tree contains a node whose text matches the runtime value of `stringResource(Res.string.consent_title)` AND nodes whose text matches each of `consent_analytics_label`, `consent_crash_label`, `consent_ads_label` AND a clickable node whose text matches `stringResource(Res.string.consent_cta_continue)`

#### Scenario: No hardcoded UI strings in ConsentScreen source

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/consent/ConsentScreen.kt`
- **THEN** every `Text(...)` / `contentDescription = ...` / similar UI-string-bearing call site sources its text via `stringResource(Res.string.<name>)`; zero literal string arguments appear in such call sites

#### Scenario: The continue CTA stands at the bottom

- **GIVEN** a 411 × 914 dp screen at font scale 1.0
- **WHEN** `ConsentScreen` is shown
- **THEN** the CTA ends less than 48 dp above the bottom of the screen AND nothing scrolls

#### Scenario: The continue CTA is reachable at large text

- **GIVEN** a 360 × 640 dp screen at font scale 2.0
- **WHEN** the user scrolls to the CTA
- **THEN** the whole CTA is visible AND a tap submits the choices once

#### Scenario: The whole consent row toggles

- **WHEN** the user taps the label "Laporan crash"
- **THEN** the Crash Reporting toggle changes AND the other two do not
