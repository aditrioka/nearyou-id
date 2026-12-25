## Context

The purchase flow exists: `PaywallViewModel` binds the RevenueCat identity to the signed-in user, buys, confirms the entitlement, publishes `purchaseConfirmed` and returns to the page that opened the paywall. The server's `subscription_status` follows through the RevenueCat webhook. Restoring joins this flow at "confirm".

Issue #502 asked for a restore action in the settings. The Premium page is where Apple expects it (https://developer.apple.com/app-store/subscriptions/), so it goes there.

## Goals / Non-Goals

**Goals:** restore on the Premium page, with an honest message for each outcome.

**Non-Goals:** a restore row in the settings; restoring without a tap; restoring from the "Premium belum tersedia" and "Tidak bisa terhubung" states, where the store or the network is not there to ask; the parts deferred in the specs.

## Decisions

### D1: `PurchaseController.restore(): RestoreResult`

An enum: `RESTORED`, `NOTHING_TO_RESTORE`, `OTHER_ACCOUNT`, `CANCELLED`, `FAILED`. RevenueCat has no signal for "nothing found": the call succeeds and the entitlement is simply not active, so the implementation reads the entitlement from the answer. When the store has no purchases, the Android SDK (10.8.0) gives that answer from its cache, even without a connection; so without an active entitlement the implementation asks once more with `FETCH_CURRENT`, and no connection becomes `FAILED` instead of "nothing found". Its two errors for a receipt of someone else (`ReceiptAlreadyInUseError`, `ReceiptInUseByOtherSubscriberError`) become `OTHER_ACCOUNT`, because "try again" would never help there. `CANCELLED` is the user closing the store's sign-in sheet; the page shows nothing for it. The error mapping is a pure function like the two next to it.

As with a purchase, the call is refused while RevenueCat is anonymous: the subscription would move to an id that belongs to nobody on the server.

Checked on 25 December 2026: `awaitRestore()` in `purchases-kmp` 3.0.6, the version in use; https://www.revenuecat.com/docs/getting-started/restoring-purchases (only after a tap; check `customerInfo` afterwards).

### D2: Success is its own state

`PaywallUiState.Restored` replaces the whole page with the shared list-state message and "Lanjut". Leaving the plans on screen next to "Premium aktif lagi" would keep a price, a renewal sentence and a buy button for something the user already has. A purchase keeps closing the page at once, because the store's own sheet has just confirmed it; a restore has no such sheet.

"Lanjut" calls the same `onPurchaseComplete` as a purchase. The signal is published when the restore succeeds, not on the tap, so leaving with X or system back works as well.

The page closes only itself: `entry<PaywallRoute>` pops only while it is on top, like `EditProfileRoute`. Without that a second tap on "Lanjut" or X during the closing animation also closed the page underneath.

### D3: The other results stand where "Pembayaran gagal" stands

The footer is always in view and its message is a live region already. In a low window the footer scrolls with the page, so a message comes into view when it appears. Only one message shows at a time: starting a restore or a purchase clears the last one. While one of them runs the other is disabled. While a payment is pending the restore button is hidden: "Cek status pembayaran" does that job.

### D4: Where the button is

A text button of 48 dp, centered below the plans, inside the scrolling part. It is not next to the buy button: that block is always in view and has no room to spare at 200% text.

### D5: Two accounts, one subscription

RevenueCat decides by a dashboard setting what happens when account B restores the subscription of account A (https://www.revenuecat.com/docs/projects/restore-behavior). With the default it moves to B, and the `TRANSFER` event that reports it is not acted on by our webhook. This is not new with the button: the setting applies to purchases too, and `premium-entitlement-lifecycle` noted that it should be chosen before a restore button ships.

The operator chose "Transfer if there are no active subscriptions" (2026-12-25, #770): an active subscription stays with its account, only an expired one moves. So the webhook acknowledges `TRANSFER` with `200` and changes nothing. Before, it refused the event as malformed, because the event has no `app_user_id`, and RevenueCat delivered it five more times. With the default setting the webhook would have to move the Premium status itself, with a check of the entitlement and a change to the ledger. The app side is right for every choice (D1).

The setting has to be made in the RevenueCat project before the first purchase through a real store; until then only RevenueCat's Test Store exists.

## Standards conformance

- State (`docs/11` § 2.2): the existing `PaywallViewModel`; one new exclusive state, two new fields in `Content`. No event stream.
- Vendor SDK only in `:infra:revenuecat`, behind the existing interface.
- Reuse: `ListScrollableState`, `ListMessageContent` (new: `announced`), `PurchaseMessage`, the store names. No new component, no Compose 1.12 API.

**Layers (docs/12):** mobile, plus RevenueCat behind its interface. The backend needs nothing for a restore into the same account: the subscription never left it. When a subscription moves to another account, the webhook acknowledges the event and changes nothing (D5). Admin: none, the subscription status it shows does not change shape.

## Preflight

- **Human-required tasks:** set the chosen RevenueCat restore behavior (#770) before the first real store purchase; write and publish the two legal pages (#769). Neither blocks this change on staging.
- **Cohesion:** no field is added or read. `purchaseConfirmed` already drives every gated surface.
- **Tests:** every scenario maps to a unit, Robolectric, iOS or backend route test. A restore against Google Play or the App Store cannot be tested before those store accounts exist; the operator's check is listed in `tasks.md`.

## Risks / Trade-offs

- [The default RevenueCat setting lets a subscription move while the server does not follow] → D5: another setting is chosen; `docs/10` § 3.4 lists it for each project.
- [RevenueCat may report an expiry up to about an hour late. If the subscription moves within that time, its documentation does not say which account the `EXPIRATION` event names. If it names the second account, the first one could stay Premium, and the second one could lose a Premium it has just bought] → to be checked on a store sandbox with #770.
- [Which error the SDK gives for a subscription that stays with another account is only known from its documentation] → both candidates are mapped; if RevenueCat answers without an error instead, the user reads that no active subscription was found. To be checked with #770.
- [Built on an unmerged change] → the pull request says so and is merged after it.
