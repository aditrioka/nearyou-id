# mobile-ads Specification

## Purpose
The `:mobile:app` + `:infra:admob` ad-serving surface — the Free-tier monetization pillar's first vertical slice. It defines the vendor-SDK-fenced `AdProvider` seam (Google Mobile Ads + UMP fenced in `:infra:admob` per invariant #16, with Android Gradle + iOS cocoapods-cinterop actuals at full parity), the UMP consent gate that runs before any ad load, the stored `ads_personalization` → personalized/non-personalized request mapping (`npa` fallback), the timeline native-ad placement interleaved every `timeline_frequency` posts into Nearby/Following/Global via the canonical `PostFeedList<T>` seam (the "Bersponsor" ad, which looks like a post row), premium suppression, and data minimization (no precise location on any ad request) — all gated by the server `ads-config` read and failing safe to no ads, never error chrome. It also owns the explicit deferral guards: chat thread never shows ads (permanent), and interstitials (#442), profile-banner/chat-list placements (#443), and AppLovin MAX mediation (#444) are out of this slice.
## Requirements
### Requirement: Vendor-SDK-fenced `:infra:admob` ad-provider seam

Ad serving SHALL be exposed to `:mobile:app` through a vendor-SDK-free commonMain `AdProvider` interface (initialize, request UMP consent + report consent state, load a native ad as a vendor-free `NativeAdContent`, dispose) living in a new root-level KMP module `:infra:admob`, alongside the single Google Mobile Ads + UMP SDK implementation. `:mobile:app` SHALL depend on the interface only; the Google Mobile Ads / UMP SDK SHALL NOT appear on the `:mobile:app` compile classpath (invariant #16, the `vendor-sdk-leakage-scan` contract). This follows the established vendor-SDK `:infra` seam (docs/11 §2.6, `:infra:supabase-realtime` / `:infra:revenuecat`) — it SHALL NOT introduce a parallel pattern.

#### Scenario: The Google Ads SDK does not leak into the app module

- **WHEN** the `:mobile:app` compile classpath is inspected (or the vendor-SDK leakage scan runs)
- **THEN** no `com.google.android.gms.ads` / UMP SDK symbol is present — only the `:infra:admob` `AdProvider` interface and vendor-free models

#### Scenario: The app consumes ads only via the interface

- **WHEN** a screen displays an ad
- **THEN** it does so through the injected `AdProvider` interface and `NativeAdContent`, never a Google SDK type

### Requirement: UMP consent gate before any ad loads

When ads are enabled for the viewer, on the first ad-eligible session the client SHALL request UMP consent information and SHALL present the UMP consent form when UMP reports it is required (UU PDP / docs/01 § Privacy Compliance), before any ad is loaded. A consent-request failure SHALL degrade to no ads (fail-safe), never blocking the feed.

#### Scenario: Consent form shown when required

- **WHEN** ads are enabled for a Free viewer and UMP reports consent is required
- **THEN** the UMP consent form is presented before any native ad is requested

#### Scenario: Consent flow failure shows no ads, never an error

- **WHEN** the UMP consent request fails
- **THEN** no ad is loaded and the feed renders normally with no error chrome

### Requirement: Stored `ads_personalization` consent governs personalized vs non-personalized ads

The client SHALL honor the user's stored `users.analytics_consent.ads_personalization` (the consent-screen toggle, default OFF): when `false` or declined the ad request SHALL be **non-personalized** (the mandatory fallback, docs/01); when `true` and UMP consent is granted, personalized ads MAY be requested. The non-personalized path SHALL be enforced by the client request configuration (manual `npa` extra) and SHALL NOT rely solely on UMP regional behavior.

#### Scenario: Personalization OFF forces non-personalized ads

- **WHEN** a Free viewer with `ads_personalization = false` is served an ad
- **THEN** the ad request is non-personalized

#### Scenario: Personalization ON allows personalized ads

- **WHEN** a Free viewer with `ads_personalization = true` and granted UMP consent is served an ad
- **THEN** a personalized ad request is permitted

### Requirement: Timeline native-ad placement every N posts

When ads are enabled for the viewer, native ads SHALL be interleaved into the Nearby, Following, and Global feeds once every `timeline_frequency` posts (the `ads-config` value, 5–7 per docs/01 § Placement), rendered through the canonical `PostFeedList<T>` / `ui/components` list seam (docs/11 §2.1) as a sealed feed item with a stable `key` + `contentType` (docs/11 §2.4). The native ad SHALL look like a post row (`mobile-post-card`): no outline, the same paddings, column, line below and background. In place of the avatar it shows the ad's icon as a 40 dp rounded square (nothing when the ad has none), then the headline in bold and, on the same line, a localized sponsored label from `:shared:resources` in `primary` (no hardcoded UI string), the text and the call to action as an outlined pill. A long headline SHALL give way to the label. A screen reader SHALL reach the ad's texts and its call to action. Post-fetch behavior of the feeds SHALL be unchanged.

#### Scenario: Ad slot appears every `timeline_frequency` posts

- **WHEN** a Free viewer with ads enabled scrolls a feed longer than `timeline_frequency` posts
- **THEN** a native-ad slot is rendered after every `timeline_frequency` posts, each showing the localized "Bersponsor" label

#### Scenario: Feed shorter than the frequency shows no ad

- **WHEN** a feed contains fewer than `timeline_frequency` posts
- **THEN** no native-ad slot is rendered

#### Scenario: Ads are placed without changing post fetching

- **WHEN** ad slots are interleaved into a feed
- **THEN** the post list contents and ordering from the timeline endpoint are unchanged — ads are an overlay

#### Scenario: A long headline keeps the label

- **WHEN** a native ad with a headline longer than the line is rendered
- **THEN** the "Bersponsor" label is shown in full

#### Scenario: A screen reader reads the ad

- **WHEN** a screen reader moves through a feed with a native ad
- **THEN** it reads the headline, the "Bersponsor" label, the text and the call to action, the last one as a button

### Requirement: Premium viewers see zero ads

A viewer the server reports as premium SHALL see no ads anywhere: no SDK initialization for ad serving, no UMP form, and no ad slots interleaved into any feed. The server report is the `ads-config` `ads_enabled = false` for premium, which remains the single server-authoritative source that can ENABLE ads.

A confirmed client purchase SHALL also suppress ads. This is the `purchaseConfirmed` signal from the `mobile-premium-entitlement` capability. The signal can only REMOVE ads (the fail-safe direction) and never enables them, so it covers the window before the webhook flips the server tier:

- When `purchaseConfirmed` becomes `true`, the shared `AdFeedController` SHALL stop publishing an ad frequency immediately (any interleaved slots disappear without a cold start), and `loadAd` SHALL return no ad.
- A `prepare()` while `purchaseConfirmed` is `true` SHALL NOT initialize the ad SDK or request UMP consent.

#### Scenario: Premium viewer has no ad slots

- **WHEN** a premium viewer (whose `ads-config` returns `ads_enabled = false`) browses any feed
- **THEN** no native-ad slot appears and no UMP consent form is shown

#### Scenario: A confirmed purchase removes ad slots immediately

- **GIVEN** `AdFeedController` prepared with `ads-config` enabled (a non-null frequency published) AND a `purchaseConfirmed` flow that is `false`
- **WHEN** `purchaseConfirmed` becomes `true`
- **THEN** the published frequency becomes `null` AND `loadAd(...)` returns `null` without calling the ad provider

#### Scenario: A confirmed purchase skips SDK init and UMP on prepare

- **GIVEN** a `purchaseConfirmed` flow that is `true` before the first `prepare()`
- **WHEN** `prepare()` runs
- **THEN** the ad provider is not initialized AND consent is not requested AND the published frequency is `null`

### Requirement: Ad serving is gated by the server `ads_enabled` flag and fails safe

The client SHALL initialize the ad SDK and interleave ad slots ONLY when `ads-config` returns `ads_enabled = true`. When `ads_enabled = false`, or when the `ads-config` fetch fails, the client SHALL show no ads (fail-safe) and SHALL NOT initialize the ad SDK.

#### Scenario: Flag OFF shows no ads

- **WHEN** `ads-config` returns `ads_enabled = false`
- **THEN** the ad SDK is not initialized and no ad slot is rendered

#### Scenario: Config fetch failure fails safe to no ads

- **WHEN** the `GET /api/v1/config/ads` fetch fails
- **THEN** the client renders feeds with no ads and no error chrome

### Requirement: Ads render on both Android and iOS

Both the Android and iOS `AdProvider` actuals SHALL be implemented in this slice. Android uses the Google Mobile Ads + UMP SDK (Gradle); iOS uses cinterop to the `Google-Mobile-Ads-SDK` + `GoogleUserMessagingPlatform` CocoaPods (the KMP cocoapods-plugin binding, fenced in `:infra:admob` — the GoogleSignIn-pod precedent). On both platforms the UMP consent gate, the `ads_personalization` personalized/non-personalized mapping, the timeline native placement, and premium suppression behave identically (subject to the shared `ads_enabled` gating). Neither platform reports ads unavailable when ads are enabled.

#### Scenario: iOS serves ads through the cinterop actual

- **WHEN** ads are enabled for a Free viewer on iOS and UMP consent is satisfied
- **THEN** the iOS `AdProvider` initializes and a native-ad slot renders in the feed, at parity with Android

#### Scenario: Both actuals honor the shared gating

- **WHEN** `ads_enabled = false` (flag OFF or premium) on either Android or iOS
- **THEN** that platform's `AdProvider` shows no ad and runs no UMP form — identical behavior across platforms

### Requirement: Ad requests carry no precise location (data minimization)

Per docs/01 § Privacy Compliance ("share city-level location, not precise coordinates") and the UU PDP data-minimization posture (docs/06), the ad request SHALL NOT pass the device's precise coordinates to the ad SDK — the SDK's location signal SHALL be disabled / no precise `location` set on the request. This holds even when the app holds Precise location permission (used for small-radius Nearby).

#### Scenario: No precise coordinate reaches the ad request

- **WHEN** an ad is requested for a viewer whose app holds Precise location permission
- **THEN** the request carries no precise latitude/longitude — at most city-level signal

### Requirement: The chat thread screen never shows ads (permanent)

The chat thread (1:1 conversation) screen SHALL NEVER display any ad, in this change or any future one (docs/01 — preserve trust). This is a permanent product rule, NOT a deferral, and a future change that adds a placement SHALL NOT weaken it.

#### Scenario: No ad in a chat thread

- **WHEN** a viewer opens a 1:1 chat thread
- **THEN** no ad of any format is rendered

### Requirement: This change ships only the timeline native placement

Ad placements other than the timeline native ad are out of scope for THIS slice and SHALL NOT render: no interstitials (app-open #5/#10/#15 or post-submit), no profile banner, and no chat-list native ad. Each deferred placement is tracked as a `follow-up` issue (docs/12 §3): interstitials → [#442](https://github.com/aditrioka/nearyou-id/issues/442); profile banner + chat-list native → [#443](https://github.com/aditrioka/nearyou-id/issues/443).

#### Scenario: No interstitial on app-open or post-submit

- **WHEN** the app is opened a 5th/10th/15th time, or a post is submitted
- **THEN** no interstitial ad is shown

#### Scenario: No ad on profile or chat list

- **WHEN** a viewer opens a profile screen or the conversation list
- **THEN** no ad is rendered (these placements are deferred)

### Requirement: This change does not add ad mediation

Ad requests SHALL go directly to Google AdMob with no mediation adapter; AppLovin MAX mediation (docs/01 Phase 2+) is out of scope and is tracked as `follow-up` [#444](https://github.com/aditrioka/nearyou-id/issues/444).

#### Scenario: No mediation adapter is wired

- **WHEN** the `:infra:admob` implementation requests an ad
- **THEN** it requests from AdMob directly with no third-party mediation adapter configured

### Requirement: Ad eligibility is re-evaluated per signed-in session

The shared `AdFeedController`'s once-per-session `prepare()` latch (the single-flight `ads-config` fetch + SDK init + UMP gate) SHALL be scoped to the signed-in session, not the process. The session is identified by `PremiumEntitlementSession.sessionKey()`: the user id plus a count of ended sessions (`mobile-premium-entitlement`).

- `prepare()` within the same session it last prepared for SHALL remain a no-op.
- `prepare()` in a new session (any sign-out → sign-in on the same process, including back into the SAME account) SHALL discard the previous session's published frequency and cached ads, then re-evaluate eligibility from a fresh `ads-config` fetch.

So a second account never inherits the first account's ad eligibility. A buyer who signs out and back in as the same account never sees the stale pre-purchase frequency, because the confirmed-purchase signal resets on sign-out.

The published frequency SHALL also be readable synchronously, so a feed re-entering composition seeds its collector with the current value instead of rendering one ad-less frame.

#### Scenario: The same session stays latched

- **GIVEN** `AdFeedController` already prepared in the session for `"u-1"`
- **WHEN** `prepare()` runs again in that session
- **THEN** `ads-config` is not fetched a second time

#### Scenario: A different account re-evaluates

- **GIVEN** `AdFeedController` prepared for account `"u-1"` with a published frequency
- **WHEN** account `"u-2"` is signed in and `prepare()` runs AND `ads-config` now returns disabled
- **THEN** `ads-config` is fetched again AND the published frequency is `null`

#### Scenario: A different account never gets the previous account's cached ad

- **GIVEN** both `"u-1"` and `"u-2"` are ad-eligible AND `"u-1"` loaded an ad for slot `"ad:6"`
- **WHEN** `"u-2"` is signed in, `prepare()` runs, and `"u-2"` loads slot `"ad:6"`
- **THEN** the ad provider is asked for a fresh ad (the `"u-1"` cached ad was dropped)

#### Scenario: A buyer signing back in as the same account re-evaluates

- **GIVEN** `"u-1"` prepared with a published frequency, then purchased (confirmed signal set), then signed out
- **WHEN** `"u-1"` signs back in and `prepare()` runs AND `ads-config` now returns disabled
- **THEN** `ads-config` is fetched again AND the published frequency is `null` (the stale pre-purchase frequency is never re-shown)

