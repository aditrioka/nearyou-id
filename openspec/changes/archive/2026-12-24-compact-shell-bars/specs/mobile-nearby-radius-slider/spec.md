## MODIFIED Requirements

### Requirement: Four-position Nearby radius slider

The Nearby radius SHALL be chosen with a discrete 4-position control with positions **10 / 20 / 50 / 100 km**, defaulting to **20 km** on entry. The control SHALL live in a bottom sheet titled `radius_sheet_title` ("Radius Sekitar"), opened by a tap on the Sekitar feed tab while the Nearby feed is open (`mobile-home-tab-host` § "The feed tab row names the radius and fits its labels"). The feed itself SHALL show no radius control: the Sekitar tab names the selected radius. The sheet SHALL show, from top to bottom: the title with the value under the thumb beside it; the slider; the four positions as labels under it, the first with "Terdekat" and the last with "Terjauh"; and, for a viewer known to be Free, what Premium adds (§ "Free tier is anchored to 20 km with a Premium upsell").

The selected position SHALL be held in `NearbyTimelineViewModel` state and SHALL drive the `radius_m` query parameter of the Nearby fetch. The value beside the title SHALL follow the thumb while it is dragged; the selection SHALL be made when the thumb is released. The sheet SHALL stay open after a selection. The control SHALL be a Material 3 `Slider` (or `Slider`-family) substrate already on the classpath — no new `libs.versions.toml` entry — with a touch target of at least 48 dp, and a screen reader SHALL hear its value in kilometres and be able to change it.

#### Scenario: Default position on entry
- **WHEN** the Nearby surface is first composed
- **THEN** the Sekitar tab names 20 km AND the initial Nearby fetch uses `radius_m=20000`

#### Scenario: Positions are exactly the four product values
- **WHEN** inspecting the radius-control position model
- **THEN** the selectable positions are exactly `{10000, 20000, 50000, 100000}` metres (10/20/50/100 km), with no intermediate/continuous values

#### Scenario: The feed has no radius control of its own
- **GIVEN** the Nearby feed with posts and no sheet open
- **THEN** no slider is composed

#### Scenario: The sheet opens from the Sekitar tab and closes
- **GIVEN** the Nearby feed open
- **WHEN** the Sekitar tab is tapped
- **THEN** the sheet shows the slider at the selected position; AND **WHEN** system back is pressed **THEN** the sheet closes AND the feed is as it was

#### Scenario: A selection updates the tab
- **GIVEN** a Premium viewer with the sheet open
- **WHEN** the viewer selects 50 km
- **THEN** the sheet stays open AND the Sekitar tab names 50 km

#### Scenario: A selection during a load is not lost
- **GIVEN** a Premium viewer with the sheet open, and the feed still loading at 50 km
- **WHEN** the viewer selects 100 km
- **THEN** the Sekitar tab names 100 km AND one fetch at 100 km follows when the first one has landed

#### Scenario: The sheet does not open by itself
- **GIVEN** the pager on its way from Sekitar to another feed
- **WHEN** the Sekitar tab is tapped
- **THEN** the Nearby feed opens again AND no sheet is open, then or on a later visit

### Requirement: Free tier is anchored to 20 km with a Premium upsell

For a Free viewer, the radius control SHALL remain anchored at 20 km: any attempt to select a non-20 km position SHALL snap the control back to 20 km AND surface the Premium upsell. The upsell is the shipped `RadiusPremiumUpsellDialog`, a countdown-less Free-upsell dialog: the radius gate is not time-bounded, so it is deliberately distinct from the daily-cap `DailyCapUpsellDialog`.

Its CTAs:
- "Aktifkan Premium" SHALL dismiss it AND invoke the Nearby surface's hoisted `onActivatePremium(PaywallEntry.RADIUS_GATE)`. `appEntryProvider` wires that to push `PaywallRoute(RADIUS_GATE)` onto the root back stack, so the paywall headline leads with the radius benefit.
- "Tutup" SHALL only dismiss.

While the sheet is open for a viewer known to be Free (`isPremiumKnown = false`), it SHALL also show the same explanation (`radius_upsell_body`) and an "Aktifkan Premium" button below the slider, so the limit is visible before a drag. The button SHALL close the sheet and push `PaywallRoute(RADIUS_GATE)` like the dialog's. While the tier is not yet known, and for a Premium viewer, neither SHALL show.

The radius upsell MUST NOT open the paywall as `LIKE_CAP`. That entry belongs to the like-cap dialog hosted on the same Nearby surface, which keeps pushing `LIKE_CAP`.

During the post-purchase webhook-lag window (`mobile-premium-entitlement` § "Upsell surfaces show the activating notice during the webhook-lag window") the `RadiusPremiumUpsellDialog` SHALL render the shared `PremiumActivatingDialog` instead (the `premium_activating_title` / `premium_activating_body` copy and a single "Tutup" wired to the dismiss path), with no "Aktifkan Premium" CTA and no `RADIUS_GATE` push. A confirmed purchase already unlocks the client-side gate (§ "On-entry tier resolution and reactive 403 backstop"), so in that window the dialog is raised only by the `radius_premium_only` 403 backstop while the server tier lags. The dialog reads the signal itself, so the Nearby host and `NearbyTimelineViewModel` are unchanged.

A Free viewer's effective `radius_m` SHALL therefore always be `20000`: a non-20 km value SHALL NOT be issued to the backend from a Free session. A viewer whose tier reads as **not Premium** (`is_premium = false`, i.e. `subscription_status != premium_active` per `user-profile-read`) SHALL be treated as Free here. This includes a grace-period `premium_billing_retry` user, by design Decision 6.

#### Scenario: Free drag snaps back and upsells
- **GIVEN** a Free viewer (`isPremiumKnown = false`) on the Nearby surface
- **WHEN** the viewer drags the radius control to 50 km
- **THEN** the control returns to the 20 km position AND the Premium upsell is shown AND no Nearby fetch with `radius_m=50000` is issued

#### Scenario: The radius upsell CTA opens the paywall as RADIUS_GATE
- **GIVEN** the radius upsell shown on the Nearby surface under the real `appEntryProvider`
- **WHEN** "Aktifkan Premium" is tapped
- **THEN** the upsell is dismissed AND the root back stack's top entry is `PaywallRoute(entry = PaywallEntry.RADIUS_GATE)` (NOT `LIKE_CAP`)

#### Scenario: The sheet tells a Free viewer about Premium
- **GIVEN** the sheet open for a viewer with `isPremiumKnown = false`
- **THEN** it shows `radius_upsell_body` and "Aktifkan Premium"; AND **WHEN** the button is tapped **THEN** the sheet is closed AND the paywall opens as `RADIUS_GATE`

#### Scenario: The sheet of a Premium viewer sells nothing
- **GIVEN** the sheet open for a viewer with `isPremiumKnown = true`, and separately with `isPremiumKnown = null`
- **THEN** it shows neither `radius_upsell_body` nor "Aktifkan Premium"

#### Scenario: Free effective radius stays 20 km
- **GIVEN** a Free viewer
- **WHEN** any radius interaction occurs
- **THEN** every Nearby fetch issued in that session carries `radius_m=20000`

#### Scenario: Grace-period user is client-anchored to 20 km (Decision 6)
- **GIVEN** a viewer whose `subscription_status = premium_billing_retry` (so the wire `is_premium = false` and `isPremiumKnown = false`), even though the backend would admit a wider radius for that tier
- **WHEN** the viewer drags the radius control to 50 km
- **THEN** the control returns to 20 km AND the Premium upsell is shown AND no `radius_m=50000` fetch is issued (the client is conservative; the server stays authoritative — the wider radius is simply never requested)

#### Scenario: The radius upsell shows the activating notice after a confirmed purchase
- **GIVEN** `RadiusPremiumUpsellDialog` composed with `premiumActivating = true` and recording `onDismiss` / `onActivatePremium` callbacks
- **WHEN** the dialog renders and "Tutup" is tapped
- **THEN** it shows `premium_activating_title` and `premium_activating_body` AND no "Aktifkan Premium" control AND `onDismiss` fires once AND `onActivatePremium` is never invoked
