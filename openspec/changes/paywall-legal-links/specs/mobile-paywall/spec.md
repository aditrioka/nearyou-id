## MODIFIED Requirements

### Requirement: PaywallScreen renders the frame-17 paywall surface and is navigation-free

The mobile app SHALL ship a composable `PaywallScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/paywall/PaywallScreen.kt`), mapped from the `PaywallRoute` `NavKey` by the `appEntryProvider`, rendering the paywall per the canonical mockup (frame 17, `dev/mockups/nearyou-screens-mockup.html`, binding for look/layout per docs/11 §2.8). It renders:
- the app's 48 dp top bar with a close (X) affordance;
- a Premium hero (the `workspace_premium` premium-accent icon + a "NearYouID Premium" heading);
- the benefit list (§ "The paywall benefit set");
- the plans, one row each with a radio mark, below each other (§ "Pricing, anchors, and savings are derived");
- the text button "Pulihkan pembelian" below the plans (§ "The Premium page restores an earlier purchase");
- the links "Ketentuan Layanan" and "Kebijakan Privasi" below it (§ "The Premium page links to the terms and the privacy policy");
- a full-width primary "Aktifkan Premium" CTA;
- the renewal sentence (§ "The paywall states price, period and automatic renewal");
- the disclosure footer (§ "The disclosure footer").

An error, pending or restore message, the CTA, the renewal sentence and the disclosure SHALL stay in view at the bottom while hero, benefits, plans, the restore button and the two links scroll above them. Where that would leave too little room for the content (landscape, very large text), they scroll along with it.

In a plan row the store price SHALL be the largest amount. A plan name and a price SHALL NOT break inside a word or a number at any font scale up to 2; the "Paling hemat" mark moves below the name instead. A screen reader SHALL hear a row in one go, as one of a group of single choices.

The hero subheadline SHALL be tailored to the route's `PaywallEntry` while always presenting the full Premium offering. The mapping is exhaustive over the enum with no `else` branch, each subheadline via `stringResource`:

| Entry | Subheadline key |
|---|---|
| `LIKE_CAP` | `paywall_subhead_like_cap` |
| `SEARCH_GATE` | `paywall_subhead_search` |
| `USERNAME` | `username_premium_gate_body` (the `docs/03-UX-Design.md` § Premium Username Customization paywall copy, "Ganti username adalah fitur Premium.") |
| `CHAT_CAP` | `paywall_subhead_chat_cap` |
| `REPLY_CAP` | `paywall_subhead_reply_cap` |
| `POST_CAP` | `paywall_subhead_post_cap` |
| `EDIT_GATE` | `paywall_subhead_edit` |
| `RADIUS_GATE` | `paywall_subhead_radius` |
| `TIMELINE_CAP` | `paywall_subhead_timeline_cap` ("Baca timeline tanpa batas") |
| `IMAGE_ATTACH` | `paywall_subhead_default` |

`IMAGE_ATTACH` deliberately keeps the generic `paywall_subhead_default` headline. Image upload is a Month-6 feature behind the `image_upload_enabled` flag (default `false`, docs/05), and docs/01 + docs/03 § Paywall & Premium Disclosure forbid advertising image upload before it ships. A photo-led headline would promise a feature a buyer may not receive. A later change MAY tailor it once the image launch is live.

`PaywallScreen` SHALL be navigation-free: it holds no back-stack reference; its close affordance invokes a hoisted `onClose` lambda and a successful purchase, or "Lanjut" after a restore, invokes a hoisted `onPurchaseComplete` (or equivalent return) lambda. No hardcoded UI string literals SHALL appear in the screen source (every `Text` / `contentDescription` resolves via `stringResource(Res.string.<name>)`); colors and typography SHALL come from `NearYouTheme` tokens (no hex literals); the screen SHALL render under both light and dark schemes.

#### Scenario: The paywall renders the frame-17 surface and is navigation-free

- **GIVEN** `PaywallScreen` composed for `PaywallRoute(entry = LIKE_CAP)` over a Content state with loaded packages under `NearYouTheme`
- **THEN** the rendered tree contains the Premium hero, the benefit list, the three pricing cards, a primary CTA labelled `stringResource(Res.string.cta_activate_premium)`, and a close affordance bound to the hoisted `onClose` AND the screen holds no back-stack reference (navigation is delivered via the hoisted lambdas only)

#### Scenario: Large text keeps names whole and the CTA in view

- **GIVEN** `PaywallScreen` in the Content state on a 411 × 914 dp window at font scale 2
- **THEN** "Mingguan", "Bulanan" and "Tahunan" are each on one line AND the CTA and the renewal sentence are displayed without scrolling AND every plan can be scrolled into view

#### Scenario: Everything can be reached in a low window

- **GIVEN** `PaywallScreen` in the Content state with a pending message on an 891 × 411 dp landscape window at font scale 2
- **WHEN** the user scrolls to the end
- **THEN** the CTA, the renewal sentence and the disclosure can be displayed

#### Scenario: No hardcoded UI strings and token-only styling

- **WHEN** inspecting `PaywallScreen.kt`
- **THEN** every user-visible text resolves via `stringResource(Res.string.<name>)` AND the source contains no hex color literals (theme tokens only) AND the screen renders without crash under `NearYouTheme` light and dark

#### Scenario: The hero headline is tailored to the entry-context

- **GIVEN** `PaywallScreen` composed once for `PaywallRoute(entry = LIKE_CAP)` and once for `PaywallRoute(entry = SEARCH_GATE)`, both in the Content state
- **THEN** the two renderings present a different hero headline (the entry-context tailoring) AND both still present the full benefit list and pricing cards (the contextual hero leads, it does not narrow the offering)

#### Scenario: Every new cap/gate entry renders its own headline

- **GIVEN** `PaywallScreen` composed in the Content state for each of `CHAT_CAP`, `REPLY_CAP`, `POST_CAP`, `EDIT_GATE`, `RADIUS_GATE`, `TIMELINE_CAP`, and `USERNAME`
- **THEN** each rendering shows its mapped subheadline (`paywall_subhead_chat_cap`, `paywall_subhead_reply_cap`, `paywall_subhead_post_cap`, `paywall_subhead_edit`, `paywall_subhead_radius`, `paywall_subhead_timeline_cap`, `username_premium_gate_body` respectively) AND none shows `paywall_subhead_default`

#### Scenario: The image-attach entry does not advertise image upload

- **GIVEN** `PaywallScreen` composed in the Content state for `PaywallRoute(entry = IMAGE_ATTACH)`
- **THEN** the hero shows `paywall_subhead_default` AND the rendered tree contains no node advertising image/photo upload

## REMOVED Requirements

### Requirement: Terms and privacy links on the Premium page are deferred

**Reason**: Both texts have been published on `nearyou.id` since 25 December 2026 (#773), so the blocker is gone.

**Migration**: Replaced by "The Premium page links to the terms and the privacy policy" (below).

## ADDED Requirements

### Requirement: The Premium page links to the terms and the privacy policy

In the Content state the Premium page SHALL show two links below "Pulihkan pembelian": "Ketentuan Layanan" (`legal_terms`), which opens `https://nearyou.id/ketentuan-layanan`, and "Kebijakan Privasi" (`legal_privacy_policy`), which opens `https://nearyou.id/kebijakan-privasi`. Names and addresses SHALL be the ones the sign-up page and Pengaturan use, from the same resources and constants. Apple asks for both links in an app with auto-renewing subscriptions (App Review Guidelines 3.1.2(c) and 5.1.1(i)).

Both links SHALL stay usable while a payment is pending. Each SHALL be at least 48 dp high, and with large text the second moves below the first instead of being cut off. When no app on the device can open the address, a tap SHALL do nothing and the app stays open. The other states of the page, which have nothing to buy, show no links.

#### Scenario: Each link opens its own page

- **GIVEN** the Premium page in the Content state
- **WHEN** the user taps "Ketentuan Layanan" and then "Kebijakan Privasi"
- **THEN** `https://nearyou.id/ketentuan-layanan` and `https://nearyou.id/kebijakan-privasi` are opened, in that order AND the Premium page is still there with its plans

#### Scenario: No app can open the address

- **GIVEN** a device without an app for web addresses
- **WHEN** the user taps either link
- **THEN** nothing opens AND the app stays on the Premium page

#### Scenario: The links stay while a payment is pending

- **GIVEN** a purchase whose payment is pending
- **THEN** both links are shown, and "Pulihkan pembelian" is not

#### Scenario: Nothing to buy, no links

- **WHEN** the Premium page is not available, failed to load, or shows the restored message
- **THEN** it contains neither link

#### Scenario: The links can be reached with large text

- **GIVEN** the Premium page in the Content state at font scale 2 on a 360 × 800 dp window, on a 360 × 640 dp window with a pending message, or on an 891 × 411 dp landscape window
- **WHEN** the user scrolls
- **THEN** each link can be displayed in full AND is at least 48 dp high
