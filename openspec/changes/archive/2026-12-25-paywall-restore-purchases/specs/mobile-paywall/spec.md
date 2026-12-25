## ADDED Requirements

### Requirement: The Premium page restores an earlier purchase

In the Content state the Premium page SHALL offer "Pulihkan pembelian" (`paywall_restore`), a text button of at least 48 dp, centered below the plans. A restore SHALL start only from a tap on it.

A tap SHALL first align the RevenueCat identity via `PremiumEntitlementSession.syncIdentity()`. If that returns `false` the store is not asked and the result is `FAILED`. Otherwise the ViewModel calls `PurchaseController.restore()`.

| Result | What the user sees |
|---|---|
| `RESTORED` | The whole page becomes "Premium aktif lagi" with a sentence and the button "Lanjut" (`cta_continue`). No plan, price, buy button or restore button is left. |
| `NOTHING_TO_RESTORE` | "Tidak ada langganan Premium aktif di akun {store} kamu.", where {store} is Google Play or App Store. Informational, not styled as an error. |
| `OTHER_ACCOUNT` | "Langganan ini milik akun NearYouID lain. Masuk dengan akun itu untuk memakainya." Informational. |
| `FAILED` | "Pemulihan gagal. Periksa koneksi, lalu coba lagi.", styled as an error. |
| `CANCELLED` | Nothing. |

- The messages stand above the CTA, where the purchase error stands, and come into view when they appear. A screen reader SHALL announce them and the restored message without moving the focus.
- One message at most is shown: starting a restore or a purchase clears the last one.
- `RESTORED` SHALL invoke `PremiumEntitlementSession.onPurchaseConfirmed()`, so gated surfaces treat it like a confirmed purchase: the client entitlement opens them, and the server's `subscription_status` stays authoritative for server-gated actions. No other result does.
- "Lanjut" SHALL invoke the hoisted return lambda of a purchase. The host SHALL close only the Premium page, also when "Lanjut" or the close button is tapped twice.
- While a restore runs, its button shows the progress, and neither it nor the CTA reacts to a tap. While a purchase runs the restore button does not react either.
- While a purchase is pending the button SHALL NOT be shown: the CTA already checks the status.

#### Scenario: A restored subscription is confirmed on screen

- **GIVEN** the Content state and a `PurchaseController` whose `restore()` returns `RESTORED`
- **WHEN** "Pulihkan pembelian" is tapped
- **THEN** the page shows the restored message and "Lanjut" AND no plan, CTA, renewal sentence or restore button AND `purchaseConfirmed` is `true` AND a tap on "Lanjut" invokes the return lambda once

#### Scenario: Nothing to restore

- **GIVEN** `restore()` returns `NOTHING_TO_RESTORE`
- **WHEN** "Pulihkan pembelian" is tapped
- **THEN** the message names the store account of the device ("Google Play" on Android, "App Store" on an iPhone) AND the plans and the CTA stay AND `purchaseConfirmed` stays `false` AND the return lambda is not invoked

#### Scenario: The subscription belongs to another account

- **GIVEN** `restore()` returns `OTHER_ACCOUNT`
- **WHEN** "Pulihkan pembelian" is tapped
- **THEN** the message says so AND does not say to try again AND `purchaseConfirmed` stays `false`

#### Scenario: A failed restore can be tried again

- **GIVEN** `restore()` returns `FAILED`, then `RESTORED`
- **WHEN** "Pulihkan pembelian" is tapped twice, the second time after the first result
- **THEN** the first tap shows the failure AND the second one shows the restored message

#### Scenario: A failed identity sync does not reach the store

- **GIVEN** a `PremiumEntitlementSession` whose `syncIdentity()` returns `false`
- **WHEN** "Pulihkan pembelian" is tapped
- **THEN** `restore()` is not called AND the failure is shown

#### Scenario: A closed store sheet shows nothing

- **GIVEN** `restore()` returns `CANCELLED`
- **WHEN** "Pulihkan pembelian" is tapped
- **THEN** no message is shown AND the plans and the CTA are as before

#### Scenario: One thing at a time

- **GIVEN** a restore is running
- **WHEN** "Pulihkan pembelian" or the CTA is tapped
- **THEN** the store is not asked again AND no purchase starts AND, the other way round, a restore does not start while a purchase runs

#### Scenario: Only one message

- **GIVEN** a purchase error is shown
- **WHEN** a restore ends with `NOTHING_TO_RESTORE`
- **THEN** only the restore message is shown AND starting a purchase removes it

#### Scenario: No restore while a payment is pending

- **GIVEN** the Content state with `purchasePending = true`
- **THEN** "Pulihkan pembelian" is not shown

#### Scenario: The button can be reached with large text

- **GIVEN** the Content state at font scale 2 on a 360 × 800 dp window and on an 891 × 411 dp landscape window
- **THEN** "Pulihkan pembelian" can be scrolled into view as a whole

#### Scenario: The answer comes into view in a low window

- **GIVEN** the Content state at font scale 2 on an 891 × 411 dp landscape window, scrolled so that "Pulihkan pembelian" stands at the bottom edge
- **WHEN** a restore ends with `NOTHING_TO_RESTORE`
- **THEN** its message is in view as a whole without scrolling

#### Scenario: A second tap closes nothing else

- **GIVEN** the Premium page on top of another page, showing the restored message
- **WHEN** "Lanjut" is tapped twice before the page is gone
- **THEN** only the Premium page is removed from the back stack

### Requirement: Terms and privacy links on the Premium page are deferred

The Premium page SHALL link to the terms of service and to the privacy policy once both are published. Apple asks for both links in an app with auto-renewing subscriptions.

Blocker category (`docs/12-Integration-Contracts.md` § 3): (a) operator-held input. The two texts are drafts (#773) and not published: no page of `nearyou.id` exists yet; tracked in #769. Until then the page SHALL NOT show a link to either: a link that opens a parked page is worse than none.

#### Scenario: No link without a page

- **GIVEN** the Premium page in the Content state
- **THEN** it contains no link or button to terms of service or a privacy policy

### Requirement: Restoring from the App Store is deferred to the apple-paid lane

On an iPhone "Pulihkan pembelian" SHALL restore a subscription bought in the App Store, with the same results as on Android.

Blocker category (`docs/12-Integration-Contracts.md` § 3.1): (d) `apple-paid`. The shared code compiles, links and is tested on iOS with a fake store; checking it against the App Store needs the paid Apple Developer Program (`docs/08-Roadmap-Risk.md` Open Decision #37). Until an iOS build carries a RevenueCat key, its Premium page is in the Unconfigured state.

#### Scenario: An iOS build without a key offers no restore

- **GIVEN** the Premium page on iOS with `fetchOfferings()` returning `Unavailable`
- **THEN** it shows "Premium belum tersedia" AND no "Pulihkan pembelian"

## MODIFIED Requirements

### Requirement: PaywallScreen renders the frame-17 paywall surface and is navigation-free

The mobile app SHALL ship a composable `PaywallScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/paywall/PaywallScreen.kt`), mapped from the `PaywallRoute` `NavKey` by the `appEntryProvider`, rendering the paywall per the canonical mockup (frame 17, `dev/mockups/nearyou-screens-mockup.html`, binding for look/layout per docs/11 §2.8). It renders:
- the app's 48 dp top bar with a close (X) affordance;
- a Premium hero (the `workspace_premium` premium-accent icon + a "NearYouID Premium" heading);
- the benefit list (§ "The paywall benefit set");
- the plans, one row each with a radio mark, below each other (§ "Pricing, anchors, and savings are derived");
- the text button "Pulihkan pembelian" below the plans (§ "The Premium page restores an earlier purchase");
- a full-width primary "Aktifkan Premium" CTA;
- the renewal sentence (§ "The paywall states price, period and automatic renewal");
- the disclosure footer (§ "The disclosure footer").

An error, pending or restore message, the CTA, the renewal sentence and the disclosure SHALL stay in view at the bottom while hero, benefits, plans and the restore button scroll above them. Where that would leave too little room for the content (landscape, very large text), they scroll along with it.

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

### Requirement: The :infra:revenuecat module fences the RevenueCat SDK behind a commonMain PurchaseController interface

The change SHALL introduce a new KMP module `:infra:revenuecat` exposing a vendor-SDK-free commonMain `PurchaseController` interface over plain Kotlin domain models (no RevenueCat type leaks across the module boundary). The interface SHALL provide:

- `suspend fun fetchOfferings(): OfferingsResult`
- `suspend fun purchase(pkg: PaywallPackage): PurchaseResult`
- `suspend fun restore(): RestoreResult`
- an entitlement check (`isPremiumEntitlementActive(): Boolean`), which SHALL read the CURRENT `CustomerInfo` from RevenueCat, not the SDK cache. Its callers are the post-purchase and pending rechecks, which exist because the cached `CustomerInfo` can trail the entitlement grant.
- the identity pair (added by `premium-entitlement-lifecycle`):
  - `suspend fun logIn(appUserId: String): Boolean` binds the RevenueCat app-user id to `appUserId` (`Purchases.logIn`) and returns `true` iff identified. It is a no-op returning `true` when already identified as that id, and returns `false` when the SDK is unconfigured or the call fails.
  - `suspend fun logOut()` returns to an anonymous identity (`Purchases.logOut`). It is a no-op when unconfigured or already anonymous.

  Neither identity method throws across the boundary.

`OfferingsResult` SHALL model `Loaded(packages)`, `Unavailable` (nothing is on sale, a retry does not help) and `Failed` (the prices could not be loaded, a retry may help).

`PurchaseResult` SHALL model `Success(entitlementActive)`, `Cancelled`, `Error(message)`, and `Pending`. `Pending` is the store's payment-pending outcome (the RevenueCat `PaymentPendingError`, e.g. a Play cash / convenience-store / carrier-billing payment awaiting settlement). The production `purchase(...)` SHALL refuse to purchase while the SDK identity is anonymous, returning `Error` rather than making a purchase the backend cannot attribute to a `users.id`.

`RestoreResult` SHALL model `RESTORED` (the Premium entitlement is active afterwards), `NOTHING_TO_RESTORE` (the store answered and it is not), `OTHER_ACCOUNT` (the subscription belongs to another app-user id), `CANCELLED` and `FAILED`. The production `restore()` SHALL return `FAILED`, without asking the store, when the SDK is unconfigured or its identity is anonymous. The Android SDK answers from its cache when the store has no purchases, so `restore()` SHALL return `NOTHING_TO_RESTORE` only after customer info fetched anew also shows no active entitlement; when that fetch fails the result is `FAILED`.

The RevenueCat Kotlin Multiplatform SDK (`purchases-kmp-core`) SHALL be imported ONLY inside `:infra:revenuecat`, declared `implementation`-scoped so the vendor SDK never reaches `:mobile:app`'s compile classpath (invariant #16 — no vendor SDK import outside `:infra:*`). `:mobile:app` SHALL depend only on the `PurchaseController` interface. Platform SDK initialization (the Android `Application` context; the iOS configuration) SHALL be provided via per-platform Koin bindings (the established platform-module pattern, docs/11 §2.5), not an `expect class`. The module SHALL be added to `settings.gradle.kts`, the `purchases-kmp` version pinned in `gradle/libs.versions.toml`, and the module documented in `dev/module-descriptions.txt` with `dev/scripts/sync-readme.sh --write` run.

#### Scenario: The RevenueCat SDK does not leak onto the app compile classpath

- **WHEN** inspecting `:infra:revenuecat`'s and `:mobile:app`'s build files and the `PurchaseController` interface
- **THEN** the `purchases-kmp` dependency is declared in `:infra:revenuecat` as `implementation` (not `api`) AND `PurchaseController`'s signatures reference only plain Kotlin domain models (no RevenueCat SDK type) AND `:mobile:app` does not declare the `purchases-kmp` dependency

#### Scenario: The vendor-SDK-leakage scan stays green

- **WHEN** the `vendor-sdk-leakage-scan` lint runs over the change
- **THEN** no RevenueCat SDK import appears outside `:infra:revenuecat`

#### Scenario: A payment-pending store failure maps to Pending

- **WHEN** the production failure mapping receives a non-cancelled `PaymentPendingError` / a user cancellation / any other store error
- **THEN** it yields `PurchaseResult.Pending` / `PurchaseResult.Cancelled` / a retryable `PurchaseResult.Error` respectively

#### Scenario: A failed fetch differs from nothing on sale

- **WHEN** the production mapping of a fetch error receives a configuration, credentials or purchase-not-allowed error / a network, store or any other error
- **THEN** it yields `OfferingsResult.Unavailable` / `OfferingsResult.Failed` respectively

#### Scenario: The interface carries the identity pair and the Pending result

- **WHEN** inspecting `PurchaseController` and `PurchaseResult`
- **THEN** `PurchaseController` declares `logIn(appUserId: String): Boolean` and `logOut()` AND `PurchaseResult` declares a `Pending` member AND none of these reference a RevenueCat SDK type

#### Scenario: The answer to a restore maps to its result

- **WHEN** the production mapping receives a restore answer with an active Premium entitlement / an answer without one
- **THEN** it yields `RESTORED` / `NOTHING_TO_RESTORE` respectively

#### Scenario: A failed restore maps to its result

- **WHEN** the production mapping receives a receipt-already-in-use or receipt-in-use-by-other-subscriber error / a cancellation / a network, store or any other error
- **THEN** it yields `OTHER_ACCOUNT` / `CANCELLED` / `FAILED` respectively

### Requirement: PaywallViewModel is a commonMain ViewModel exposing one PaywallUiState StateFlow

The change SHALL ship a `PaywallViewModel` (androidx `ViewModel` in commonMain, obtained via `koinViewModel()`, scoped to the `PaywallRoute` NavEntry per docs/11 §2.2/§2.3) exposing exactly ONE `StateFlow<PaywallUiState>` via `stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), <initial>)`. `PaywallUiState` SHALL be a Compose-free type produced by a pure, unit-testable projection covering: LoadingOfferings, Content (the derived packages + selected period), PurchaseInProgress, PurchasePending (the payment-pending / unconfirmed-entitlement state), Success, Error, Restored (Premium came back, § "The Premium page restores an earlier purchase"), LoadFailed (the prices could not be loaded, § "Prices that failed to load offer a retry"), and Unconfigured. One-shot effects (e.g. the return-on-success signal) SHALL be modelled as nullable state fields consumed via an `onXxxShown()` callback — NOT a `Channel`/`SharedFlow` event bus. The ViewModel SHALL launch all purchase/offering work in `viewModelScope` (no work launched from composables, no `GlobalScope`).

#### Scenario: The ViewModel exposes a single StateFlow and maps offerings deterministically

- **GIVEN** `PaywallViewModel` over a `FakePurchaseController` returning loaded packages
- **WHEN** the offerings load completes
- **THEN** the single `StateFlow<PaywallUiState>` emits LoadingOfferings then Content with the derived packages AND the projection is deterministic (no wall-clock / platform dependency)

#### Scenario: Pending is a state field, not an event

- **WHEN** inspecting `PaywallUiState.Content`
- **THEN** the pending state is a `purchasePending: Boolean` field alongside `purchaseInProgress` / `purchaseError` / `purchaseSucceeded` AND no `Channel`/`SharedFlow` carries it
