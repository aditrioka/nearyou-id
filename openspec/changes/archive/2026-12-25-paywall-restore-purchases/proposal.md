## Why

Someone who already pays for Premium and signs in on a new phone, or reinstalls the app, can land on the Premium page with only a "buy" button. Apple asks for a way to restore purchases (App Review Guidelines 3.1.1) and names it as part of the purchase page; `docs/08` plans the button for the first iOS release. Google Play does not ask for it, but the problem is the same there.

The button on the Premium page was approved on 25 December 2026 as a change of its own, after `compact-onboarding-agegate-paywall`.

## What Changes

- **"Pulihkan pembelian"** on the Premium page, below the plans. It asks the store which purchases belong to the user's store account and gives the signed-in NearYouID account its Premium back.
- **A clear result for every outcome:**
  - Premium found: the page turns into "Premium aktif lagi" with one button, "Lanjut". Nothing to buy is left on it.
  - No active subscription: a sentence that says so and names the store account it looked in.
  - The subscription belongs to another NearYouID account: a sentence that says to sign in with that one.
  - Failed: "Pemulihan gagal. Periksa koneksi, lalu coba lagi."
- A restored subscription opens the Premium features exactly like a fresh purchase does today: same signal, same waiting time for the server.
- The server acknowledges RevenueCat's `TRANSFER` event (a subscription moved from one NearYouID account to another) and changes nothing. The operator chose the RevenueCat setting that keeps an active subscription with its account (#770).

**Not in this change, each with its reason written into the specs:**

- Links to the terms of service and the privacy policy. Neither page exists yet: `nearyou.id` shows the registrar's parked page for every address (#769).
- The check against the real App Store, which needs the paid Apple account.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-paywall`: the restore button, its results, the `restore()` call of `PurchaseController`; two deferred parts.
- `mobile-premium-entitlement`: a restored subscription publishes the same signal as a purchase.
- `subscription-billing-webhook`: a `TRANSFER` event is acknowledged and changes no status.

## Impact

- `:infra:revenuecat`: one new call and one result type.
- `:mobile:app`: `screens/paywall`.
- `:shared:resources`: five texts.
- Docs: `docs/03-UX-Design.md`, `docs/08-Roadmap-Risk.md`, `docs/10-Setup-Checklist.md`, mockup board frame 17.
- Backend: one branch in the RevenueCat webhook and its test. No schema or dependency change. No admin surface.
- Builds on `compact-onboarding-agegate-paywall` and must be merged after it.
